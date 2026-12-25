package org.Cry_Legende.sHAuctions.database;

import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.BidOutcome;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.BidStatus;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.Settlement;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.SettleKind;
import org.Cry_Legende.sHAuctions.database.impl.MariaExpiredItemDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaOwedDAO;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.Cry_Legende.sHAuctions.model.Owed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Règles « une seule fois » de l'HDV (achat, mise, annulation, règlement, récupération), avec de vraies courses entre fils
 * (chaque fil joue le rôle d'un joueur). Par défaut sur H2 en mode MariaDB ; sur un vrai MariaDB avec
 * SHAU_TEST_URL (base jetable : les tables shauctions_* y sont recréées), SHAU_TEST_USER et SHAU_TEST_PASSWORD.
 */
class SharedDatabaseTest {

    private static final Logger LOG = Logger.getLogger("SharedDatabaseTest");
    private static final String[] TABLES = {"shauctions_auctions", "shauctions_sold_items", "shauctions_expired_items", "shauctions_wanted",
        "shauctions_bids", "shauctions_owed"};
    private static final UUID BUYER = UUID.randomUUID();

    private SharedDatabase db;
    private MariaAuctionDAO auctions;
    private MariaOwedDAO owed;
    private boolean mariadb;

    @BeforeEach
    void setUp() throws Exception {
        String url = System.getenv("SHAU_TEST_URL");
        mariadb = url != null;
        if (url == null) {
            url = "jdbc:h2:mem:shau" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        }
        db = new SharedDatabase(LOG, url, System.getenv("SHAU_TEST_USER"), System.getenv("SHAU_TEST_PASSWORD"), 5000, () -> true);
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            for (String table : TABLES) {
                st.executeUpdate("DROP TABLE IF EXISTS " + table);
            }
        }
        db.createTables();
        auctions = new MariaAuctionDAO(db, LOG, (path, def) -> def);
        owed = new MariaOwedDAO(db);
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    private static String ref() {
        return UUID.randomUUID().toString();
    }

    private static long now() {
        return System.currentTimeMillis() / 1000L;
    }

    private long insert(String type, double price, long expire) throws Exception {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement("INSERT INTO shauctions_auctions (seller_uuid, seller_name, item_serialized, price, "
                 + "list_timestamp, expire_timestamp, type) VALUES (?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setString(2, "Vendeur");
            ps.setString(3, "OBJET");
            ps.setDouble(4, price);
            ps.setLong(5, now());
            ps.setLong(6, expire);
            ps.setString(7, type);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private int count(String sql) throws Exception {
        try (Connection c = db.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private void sql(String sql) throws Exception {
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    /** Lance les tâches toutes en même temps, chacune sur son fil. */
    private static <T> List<T> race(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (Callable<T> task : tasks) {
            futures.add(pool.submit(() -> {
                start.await();
                return task.call();
            }));
        }
        start.countDown();
        List<T> out = new ArrayList<>();
        for (Future<T> f : futures) {
            out.add(f.get());
        }
        pool.shutdown();
        return out;
    }

    @Test
    void oneBuyerWinsAndTheSaleIsWrittenOnce() throws Exception {
        long id = insert("SALE", 1000, now() + 3600);
        List<Callable<String>> buyers = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            String token = UUID.randomUUID().toString();
            buyers.add(() -> auctions.claimForPurchase(id, token, BUYER, 5000) != null ? token : null);
        }
        List<String> winners = race(buyers).stream().filter(t -> t != null).toList();
        assertEquals(1, winners.size(), "une seule réservation");
        assertNull(auctions.getAuctionById(id), "annonce réservée invisible");
        MariaAuctionDAO.Sale sale = new MariaAuctionDAO.Sale(id, UUID.randomUUID(), "Vendeur", UUID.randomUUID(), "Acheteur", "Objet", "OBJET",
            1000, "SALE", false);
        assertFalse(auctions.finalizePurchase(id, UUID.randomUUID().toString(), sale, false, null), "un autre jeton ne finalise rien");
        assertTrue(auctions.finalizePurchase(id, winners.get(0), sale, false, null));
        assertFalse(auctions.finalizePurchase(id, winners.get(0), sale, false, null), "pas deux fois");
        assertEquals(1, count("SELECT COUNT(*) FROM shauctions_sold_items WHERE original_auction_id = " + id));
        assertTrue(auctions.isGone(id));
    }

    @Test
    void releasedReservationIsBuyableAgain() throws Exception {
        long id = insert("SALE", 1000, now() + 3600);
        String token = UUID.randomUUID().toString();
        assertNotNull(auctions.claimForPurchase(id, token, BUYER, 5000));
        assertTrue(auctions.isClaimedBy(id, token));
        assertTrue(auctions.releaseClaim(id, token));
        assertNotNull(auctions.getAuctionById(id));
        assertNotNull(auctions.claimForPurchase(id, UUID.randomUUID().toString(), BUYER, 5000));
    }

    /**
     * Chaque mise acceptée est soit la meilleure à la fin, soit remplacée une fois et une seule (remboursée une fois).
     */
    @Test
    void concurrentBidsRefundEachReplacedBidExactlyOnce() throws Exception {
        long id = insert("BID", 100, now() + 3600);
        List<Callable<Object[]>> bids = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            UUID bidder = UUID.randomUUID();
            double amount = 100 + (i * 37 % 24) * 10;
            bids.add(() -> new Object[]{bidder, amount, auctions.placeBid(id, bidder, "J" + bidder.toString().substring(0, 4), amount, 1, 0, 0,
                UUID.randomUUID().toString(), "Objet")});
        }
        List<Object[]> results = race(bids);
        Map<UUID, Double> accepted = new HashMap<>();
        Map<UUID, Integer> replaced = new HashMap<>();
        for (Object[] r : results) {
            BidOutcome out = (BidOutcome) r[2];
            if (out.status() == BidStatus.OK) {
                accepted.put((UUID) r[0], (Double) r[1]);
                if (out.previousBidder() != null) {
                    replaced.merge(out.previousBidder(), 1, Integer::sum);
                    assertEquals(accepted.getOrDefault(out.previousBidder(), out.previousBid()), out.previousBid(), 0.001);
                }
            }
        }
        assertFalse(accepted.isEmpty());
        Object[] current;
        try (Connection c = db.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT highest_bidder_uuid, highest_bid FROM shauctions_auctions WHERE id = " + id)) {
            rs.next();
            current = new Object[]{UUID.fromString(rs.getString(1)), rs.getDouble(2)};
        }
        for (Map.Entry<UUID, Double> e : accepted.entrySet()) {
            int times = replaced.getOrDefault(e.getKey(), 0);
            if (e.getKey().equals(current[0])) {
                assertEquals(0, times, "la meilleure mise n'est pas remboursée");
                assertEquals(e.getValue(), (Double) current[1], 0.001);
            } else {
                assertEquals(1, times, "mise remplacée remboursée une fois");
            }
        }
        assertEquals(accepted.size(), count("SELECT COUNT(*) FROM shauctions_bids WHERE auction_id = " + id), "une ligne de journal par mise");
        assertEquals(accepted.size() - 1, replaced.values().stream().mapToInt(Integer::intValue).sum());
        // chaque mise remplacée est écrite comme due, une fois, à celui qui l'avait posée
        assertEquals(accepted.size() - 1, count("SELECT COUNT(DISTINCT player_uuid) FROM shauctions_owed WHERE reason = 'BID' AND auction_id = " + id));
        assertEquals(accepted.size() - 1, count("SELECT COUNT(*) FROM shauctions_owed"));
        assertEquals(0, count("SELECT COUNT(*) FROM shauctions_owed WHERE player_uuid = '" + current[0] + "'"), "la meilleure mise n'est pas due");
        for (Owed due : owed.all()) {
            assertEquals(accepted.get(due.player()), due.amount(), 0.001);
        }
    }

    @Test
    void bidRulesAreCheckedOnTheLockedRow() throws Exception {
        long id = insert("BID", 100, now() + 3600);
        UUID a = UUID.randomUUID();
        assertEquals(BidStatus.TOO_LOW, auctions.placeBid(id, a, "A", 99, 10, 0, 0, UUID.randomUUID().toString(), "Objet").status());
        String token = UUID.randomUUID().toString();
        assertEquals(BidStatus.OK, auctions.placeBid(id, a, "A", 100, 10, 0, 0, token, "Objet").status());
        assertTrue(auctions.bidRecorded(token));
        assertFalse(auctions.bidRecorded(UUID.randomUUID().toString()));
        assertEquals(BidStatus.ALREADY_HIGHEST, auctions.placeBid(id, a, "A", 500, 10, 0, 0, UUID.randomUUID().toString(), "Objet").status());
        BidOutcome low = auctions.placeBid(id, UUID.randomUUID(), "B", 105, 10, 0, 0, UUID.randomUUID().toString(), "Objet");
        assertEquals(BidStatus.TOO_LOW, low.status());
        assertEquals(110, low.minRequired(), 0.001);
        long sale = insert("SALE", 100, now() + 3600);
        assertEquals(BidStatus.GONE, auctions.placeBid(sale, a, "A", 1000, 10, 0, 0, UUID.randomUUID().toString(), "Objet").status());
    }

    /** Annulation pendant des mises : l'enchérisseur remboursé à l'annulation est celui de la ligne supprimée. */
    @Test
    void cancelDuringBidsRefundsTheLastBidderOnly() throws Exception {
        long id = insert("BID", 100, now() + 3600);
        List<Callable<Object[]>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            UUID bidder = UUID.randomUUID();
            double amount = 100 + i * 50;
            tasks.add(() -> new Object[]{bidder, amount, auctions.placeBid(id, bidder, "J", amount, 1, 0, 0, UUID.randomUUID().toString(), "Objet")});
        }
        tasks.add(() -> new Object[]{null, 0d, auctions.cancel(id, new MariaAuctionDAO.ExpiredEntry(now(), null), ref(), "Objet")});
        List<Object[]> results = race(tasks);
        AuctionItem removed = null;
        Map<UUID, Integer> refunds = new HashMap<>();
        List<UUID> accepted = new ArrayList<>();
        for (Object[] r : results) {
            if (r[0] == null) {
                removed = (AuctionItem) r[2];
                continue;
            }
            BidOutcome out = (BidOutcome) r[2];
            if (out.status() == BidStatus.OK) {
                accepted.add((UUID) r[0]);
                if (out.previousBidder() != null) {
                    refunds.merge(out.previousBidder(), 1, Integer::sum);
                }
            } else {
                // refusée : plus basse qu'une mise déjà prise, ou arrivée après l'annulation
                assertTrue(out.status() == BidStatus.GONE || out.status() == BidStatus.TOO_LOW, out.status().toString());
            }
        }
        assertNotNull(removed, "l'annulation passe");
        if (removed.hasBid()) {
            refunds.merge(removed.getHighestBidderUuid(), 1, Integer::sum);
        }
        for (UUID bidder : accepted) {
            assertEquals(1, refunds.getOrDefault(bidder, 0), "chaque mise prise est rendue une fois");
        }
        assertEquals(accepted.size(), refunds.values().stream().mapToInt(Integer::intValue).sum());
        assertEquals(accepted.size(), count("SELECT COUNT(DISTINCT player_uuid) FROM shauctions_owed"), "et écrite comme due");
        assertEquals(accepted.size(), count("SELECT COUNT(*) FROM shauctions_owed"));
        assertEquals(1, count("SELECT COUNT(*) FROM shauctions_expired_items WHERE original_auction_id = " + id));
        assertTrue(auctions.isGone(id));
    }

    @Test
    void settlementRunsOnceAndWaitsForAntiSnipe() throws Exception {
        long id = insert("BID", 100, now() + 2);
        UUID winner = UUID.randomUUID();
        BidOutcome bid = auctions.placeBid(id, winner, "Gagnant", 150, 1, 30, 30, UUID.randomUUID().toString(), "Objet");
        assertTrue(bid.extended(), "mise de dernière seconde : échéance repoussée");
        assertNull(auctions.settle(id, u -> false, u -> false, a -> "Objet", ref()), "pas encore échue");
        sql("UPDATE shauctions_auctions SET expire_timestamp = " + (now() - 1) + " WHERE id = " + id);
        List<Callable<Settlement>> leaders = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            leaders.add(() -> auctions.settle(id, u -> false, u -> false, a -> "Objet", ref()));
        }
        List<Settlement> done = race(leaders).stream().filter(s -> s != null).toList();
        assertEquals(1, done.size(), "réglée une seule fois");
        assertEquals(SettleKind.AWARDED, done.get(0).kind());
        assertEquals(winner, done.get(0).auction().getHighestBidderUuid());
        assertTrue(done.get(0).winnerToExpired());
        assertEquals(1, count("SELECT COUNT(*) FROM shauctions_sold_items WHERE original_auction_id = " + id));
        assertEquals(1, count("SELECT COUNT(*) FROM shauctions_expired_items WHERE original_auction_id = " + id
            + " AND owner_uuid = '" + winner + "'"));
        List<Owed> due = owed.ofAuction(id);
        assertEquals(1, due.size(), "le prix est dû une fois, à son vendeur");
        assertEquals(done.get(0).auction().getSellerUuid(), due.get(0).player());
        assertEquals(150, due.get(0).amount());
        assertEquals(Owed.Reason.SALE, due.get(0).reason());
    }

    /** L'enchère du serveur n'est payée à personne, une vente invendue ne doit rien. */
    @Test
    void nothingIsOwedForAServerAuctionOrAnUnsoldListing() throws Exception {
        long server = insert("BID", 100, now() + 60);
        sql("UPDATE shauctions_auctions SET seller_uuid = '" + AuctionItem.SERVER_SELLER + "' WHERE id = " + server);
        assertEquals(BidStatus.OK, auctions.placeBid(server, BUYER, "J", 100, 1, 0, 0, ref(), "Objet").status());
        long unsold = insert("SALE", 100, now() + 60);
        sql("UPDATE shauctions_auctions SET expire_timestamp = " + (now() - 1));
        assertEquals(SettleKind.AWARDED, auctions.settle(server, u -> true, u -> true, a -> "Objet", ref()).kind());
        assertEquals(SettleKind.EXPIRED, auctions.settle(unsold, u -> true, u -> true, a -> "Objet", ref()).kind());
        assertTrue(owed.all().isEmpty());
    }

    /** Un versement : plusieurs essais au même instant n'en font qu'un ; refusé, il attend et se réessaie ; fait, il n'est plus dû. */
    @Test
    void whatIsOwedIsPaidOnce() throws Exception {
        Owed due = Owed.of(ref(), 7, BUYER, "Vendeur", 500, Owed.Reason.SALE, "Objet");
        assertTrue(owed.add(due));
        assertTrue(owed.add(due), "écrite deux fois, elle ne compte qu'une fois");
        assertEquals(List.of(due), owed.all());

        List<Callable<String>> tries = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String token = ref();
            tries.add(() -> owed.claim(due.ref(), token, 1000) ? token : null);
        }
        List<String> winners = race(tries).stream().filter(w -> w != null).toList();
        assertEquals(1, winners.size(), "un seul versement à la fois");
        String token = winners.get(0);
        assertTrue(owed.claim(due.ref(), token, 1000), "le même jeton repasse : une réponse perdue se redemande");
        assertEquals(1000, owed.ofAuction(7).get(0).moneyBefore());

        owed.giveUp(due.ref(), ref());
        assertEquals(token, owed.all().get(0).token(), "un autre jeton ne change rien");
        owed.giveUp(due.ref(), token);
        assertEquals(List.of(due), owed.all(), "refusé : il attend de nouveau");

        assertTrue(owed.claim(due.ref(), token, 1000));
        owed.done(due.ref(), token);
        assertTrue(owed.all().isEmpty());
        assertFalse(owed.claim(due.ref(), ref(), 1000), "versé : plus rien à faire");
    }

    @Test
    void reservedAuctionsAreNeverSettledNorCancelled() throws Exception {
        long id = insert("SALE", 100, now() + 3600);
        String token = UUID.randomUUID().toString();
        assertNotNull(auctions.claimForPurchase(id, token, BUYER, 5000));
        assertNull(auctions.cancel(id, null, ref(), "Objet"));
        sql("UPDATE shauctions_auctions SET expire_timestamp = " + (now() - 1) + " WHERE id = " + id);
        assertNull(auctions.settle(id, u -> false, u -> false, a -> "Objet", ref()));
        assertTrue(auctions.getExpiredAuctions().isEmpty(), "une annonce réservée n'apparaît pas comme échue");
    }

    @Test
    void expiredItemIsClaimedOnce() throws Exception {
        sql("INSERT INTO shauctions_expired_items (original_auction_id, owner_uuid, owner_name, item_serialized, expiration_timestamp) "
            + "VALUES (42, '" + UUID.randomUUID() + "', 'J', 'OBJET', " + now() + ")");
        long expiredId = count("SELECT id FROM shauctions_expired_items WHERE original_auction_id = 42");
        MariaExpiredItemDAO expired = new MariaExpiredItemDAO(db, LOG, (path, def) -> def);
        Callable<Boolean> claim = () -> expired.markAsClaimed(expiredId);
        List<Callable<Boolean>> claims = new ArrayList<>(Collections.nCopies(12, claim));
        assertEquals(1, race(claims).stream().filter(Boolean::booleanValue).count());
        assertEquals(1, expired.clearExpiredItems(0, true));
        sql("INSERT INTO shauctions_expired_items (original_auction_id, owner_uuid, owner_name, item_serialized, expiration_timestamp) "
            + "VALUES (43, '" + UUID.randomUUID() + "', 'J', 'OBJET', 10)");
        assertEquals(1, expired.clearExpiredItems(now(), false), "purge des vieux invendus (requête corrélée)");
    }

    @Test
    void interruptedListingIsReportedAndDeleted() throws Exception {
        long id = insert("SALE", 100, now() + 3600);
        String token = UUID.randomUUID().toString();
        sql("UPDATE shauctions_auctions SET claim_token = '" + token + "', claim_kind = 'LIST', claimed_by = 'local', "
            + "claimed_at = " + (now() - 3600) + " WHERE id = " + id);
        List<MariaAuctionDAO.Reserved> reserved = auctions.reserved();
        assertEquals(1, reserved.size());
        assertEquals(id, reserved.get(0).auction().getId());
        assertEquals(new MariaAuctionDAO.Claim(token, "LIST", null, reserved.get(0).claim().since(), null), reserved.get(0).claim());
        assertFalse(auctions.deleteStaleListing(id, UUID.randomUUID().toString()), "un autre jeton n'efface rien");
        assertTrue(auctions.deleteStaleListing(id, token));
        assertTrue(auctions.isGone(id));
    }

    /** Achat coupé au milieu : la base dit à qui il était, et plusieurs reprises au même instant n'en font qu'une. */
    @Test
    void interruptedPurchaseIsReleasedOnce() throws Exception {
        for (int round = 0; round < 6; round++) {
            long id = insert("SALE", 1000, now() + 3600);
            String token = UUID.randomUUID().toString();
            assertNotNull(auctions.claimForPurchase(id, token, BUYER, 5000));
            MariaAuctionDAO.Dossier dossier = auctions.inspect(id);
            assertEquals(BUYER, dossier.claim().buyer());
            assertEquals("BUY", dossier.claim().kind());
            assertEquals(5000, dossier.claim().buyerMoney());
            MariaAuctionDAO.Sale sale = new MariaAuctionDAO.Sale(id, UUID.randomUUID(), "Vendeur", BUYER, "Acheteur", "Objet", "OBJET", 1000, "SALE", false);
            List<Callable<Boolean>> staff = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                staff.add(() -> auctions.relist(id, token));
                staff.add(() -> auctions.finalizePurchase(id, token, sale, true, null));
            }
            assertEquals(1, race(staff).stream().filter(Boolean::booleanValue).count());
            boolean back = auctions.getAuctionById(id) != null;
            int expected = back ? 0 : 1;
            assertEquals(!back, auctions.isGone(id));
            assertEquals(expected, count("SELECT COUNT(*) FROM shauctions_sold_items WHERE original_auction_id = " + id));
            assertEquals(expected, count("SELECT COUNT(*) FROM shauctions_expired_items WHERE claimed = 0 AND original_auction_id = " + id
                + " AND owner_uuid = '" + BUYER + "'"));
        }
    }

    /** Ce que la base sait d'une annonce, où qu'elle en soit. */
    @Test
    void anAuctionIsFoundWhereverItIs() throws Exception {
        assertEquals(new MariaAuctionDAO.Dossier(null, null, null, null, List.of()), auctions.inspect(999));

        long sold = insert("SALE", 1000, now() + 3600);
        MariaAuctionDAO.Dossier onSale = auctions.inspect(sold);
        assertEquals(1000, onSale.auction().getPrice());
        assertNull(onSale.claim());
        String token = UUID.randomUUID().toString();
        auctions.claimForPurchase(sold, token, BUYER, 5000);
        assertTrue(auctions.finalizePurchase(sold, token, new MariaAuctionDAO.Sale(sold, UUID.randomUUID(), "Vendeur", BUYER, "Acheteur", "Objet",
            "OBJET", 1000, "SALE", false), true, null));
        MariaAuctionDAO.Dossier done = auctions.inspect(sold);
        assertNull(done.auction());
        assertEquals("Acheteur", done.sold().buyer());
        assertEquals("Acheteur", done.stored().owner());
        assertFalse(done.stored().taken());
        sql("UPDATE shauctions_expired_items SET claimed = 1 WHERE original_auction_id = " + sold);
        assertTrue(auctions.inspect(sold).stored().taken());

        long bid = insert("BID", 100, now() + 3600);
        for (int amount = 100; amount <= 700; amount += 100) {
            assertEquals(BidStatus.OK, auctions.placeBid(bid, UUID.randomUUID(), "J" + amount, amount, 1, 0, 0, UUID.randomUUID().toString(), "Objet").status());
        }
        assertEquals(List.of("J700", "J600", "J500", "J400", "J300"),
            auctions.inspect(bid).bids().stream().map(MariaAuctionDAO.Bid::bidder).toList(), "les cinq dernières, la plus récente en premier");
    }

    /** Une base remplie à la main : la numérotation repart au-dessus de tout ce qui existe déjà. */
    @Test
    void newListingsAreNumberedAboveTheHistory() throws Exception {
        Assumptions.assumeTrue(mariadb, "numérotation AUTO_INCREMENT : vérifiée sur MariaDB seulement");
        sql("INSERT INTO shauctions_expired_items (original_auction_id, owner_uuid, owner_name, item_serialized, expiration_timestamp) "
            + "VALUES (5000, '" + UUID.randomUUID() + "', 'J', 'OBJET', " + now() + ")");
        db.raiseAuctionIdsAboveHistory();
        assertTrue(insert("SALE", 1, now() + 60) > 5000);
    }
}
