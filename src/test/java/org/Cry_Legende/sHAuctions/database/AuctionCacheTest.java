package org.Cry_Legende.sHAuctions.database;

import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Le cache des annonces en cours répond comme les requêtes qu'il remplace : tri, pages, comptes, fin, réservations. */
class AuctionCacheTest {

    private static final Logger LOG = Logger.getLogger("AuctionCacheTest");
    private SharedDatabase db;
    private AuctionCache cache;
    private final Map<String, String> options = new HashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        db = new SharedDatabase(LOG, "jdbc:h2:mem:cache" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", null, null, 5000, () -> true);
        db.createTables();
        cache = new AuctionCache(new MariaAuctionDAO(db, LOG, (path, def) -> def), LOG, (path, def) -> options.getOrDefault(path, def));
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    private static long now() {
        return System.currentTimeMillis() / 1000L;
    }

    private long insert(UUID seller, String type, long listed, long expire) throws Exception {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement("INSERT INTO shauctions_auctions (seller_uuid, seller_name, item_serialized, price, "
                 + "list_timestamp, expire_timestamp, type) VALUES (?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, seller.toString());
            ps.setString(2, "V");
            ps.setString(3, "OBJET");
            ps.setDouble(4, 100);
            ps.setLong(5, listed);
            ps.setLong(6, expire);
            ps.setString(7, type);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private void sql(String sql) throws Exception {
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    @Test
    void pagesTriesEtComptes() throws Exception {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        long t = now();
        long a1 = insert(a, "SALE", t - 30, t + 3600);
        long a2 = insert(a, "SALE", t - 20, t + 3600);
        long b1 = insert(b, "SALE", t - 10, t + 3600);
        long bid = insert(b, "BID", t - 5, t + 3600);
        insert(b, "SALE", t - 1, t - 1); // finie, pas encore réglée : jamais affichée
        assertTrue(cache.reloadAll());

        List<AuctionItem> page1 = cache.getActiveAuctions(1, 2);
        assertEquals(List.of(b1, a2), page1.stream().map(AuctionItem::getId).toList(), "plus récente d'abord (DESC par défaut)");
        assertEquals(List.of(a1), cache.getActiveAuctions(2, 2).stream().map(AuctionItem::getId).toList());
        assertTrue(cache.getActiveAuctions(3, 2).isEmpty());
        assertEquals(3, cache.countActiveAuctions());
        assertEquals(1, cache.countActiveBidAuctions());
        assertEquals(List.of(bid), cache.getActiveBidAuctions(1, 10).stream().map(AuctionItem::getId).toList());
        assertEquals(2, cache.countSaleAuctionsBySeller(a));
        assertEquals(1, cache.countBidAuctionsBySeller(b));
        assertEquals(2, cache.getAuctionsBySeller(b).size());

        options.put("display_options.auction_house_sort_order", "ASC");
        assertEquals(List.of(a1, a2), cache.getActiveAuctions(1, 2).stream().map(AuctionItem::getId).toList(), "ordre ASC de la config");
        assertTrue(cache.nextExpiry() <= t, "la fin passée est vue pour la tâche des échéances");
    }

    @Test
    void triParPrix() throws Exception {
        UUID a = UUID.randomUUID();
        long t = now();
        long cher = insert(a, "SALE", t - 40, t + 3600);
        long ancienne = insert(a, "SALE", t - 30, t + 3600);
        long recente = insert(a, "SALE", t - 20, t + 3600);
        long moinsCher = insert(a, "SALE", t - 10, t + 3600);
        long enchere = insert(a, "BID", t, t + 3600);
        sql("UPDATE shauctions_auctions SET price = 900 WHERE id = " + cher);
        sql("UPDATE shauctions_auctions SET price = 5 WHERE id = " + moinsCher);
        sql("UPDATE shauctions_auctions SET price = 1 WHERE id = " + enchere);
        assertTrue(cache.reloadAll());
        assertEquals(List.of(moinsCher, recente, ancienne), cache.getActiveAuctionsByPrice(1, 3).stream().map(AuctionItem::getId).toList(),
            "du moins cher au plus cher, la plus récente d'abord à prix égal, sans les enchères");
        assertEquals(List.of(cher), cache.getActiveAuctionsByPrice(2, 3).stream().map(AuctionItem::getId).toList());
        options.put("display_options.auction_house_sort_order", "ASC");
        assertEquals(moinsCher, cache.getActiveAuctionsByPrice(1, 1).getFirst().getId(), "l'ordre de la config n'y change rien");
    }

    @Test
    void changementsRelus() throws Exception {
        UUID a = UUID.randomUUID();
        long id = insert(a, "SALE", now(), now() + 3600);
        assertTrue(cache.reloadAll());
        assertNotNull(cache.getAuctionById(id));

        sql("UPDATE shauctions_auctions SET claim_token = 'x', claim_kind = 'BUY' WHERE id = " + id);
        cache.reload(id);
        assertNull(cache.getAuctionById(id), "réservée par un achat : plus affichée");

        sql("UPDATE shauctions_auctions SET claim_token = NULL WHERE id = " + id);
        cache.reload(id);
        assertNotNull(cache.getAuctionById(id), "réservation rendue : de nouveau en vente");

        sql("DELETE FROM shauctions_auctions WHERE id = " + id);
        cache.reload(id);
        assertNull(cache.getAuctionById(id));
        assertEquals(0, cache.countActiveAuctions());
    }

    @Test
    void relectureManqueeRattrapeeParLePassageComplet() throws Exception {
        UUID a = UUID.randomUUID();
        long t = now();
        long vendue = insert(a, "SALE", t - 60, t + 3600);
        long finie = insert(a, "SALE", t - 60, t - 1);
        assertTrue(cache.reloadAll());
        assertEquals(1, cache.countSaleAuctionsBySeller(a));
        assertTrue(cache.nextExpiry() <= t);

        // Achat et règlement faits en base, mais leurs relectures ont échoué (base indisponible un instant)
        sql("DELETE FROM shauctions_auctions WHERE id IN (" + vendue + ", " + finie + ")");
        assertNotNull(cache.getAuctionById(vendue), "fantôme tant que rien ne relit");
        assertTrue(cache.nextExpiry() <= t, "la tâche des échéances relancerait un passage toutes les 5 s");

        assertTrue(cache.reloadAll());
        assertNull(cache.getAuctionById(vendue));
        assertEquals(0, cache.countSaleAuctionsBySeller(a), "la limite du vendeur ne compte plus le fantôme");
        assertEquals(Long.MAX_VALUE, cache.nextExpiry());
    }

    private static AuctionItem row(long id, UUID seller, String type, double bid, long expire) {
        return new AuctionItem(id, seller, "V", "OBJET", 100, now(), expire, type, bid, bid > 0 ? UUID.randomUUID() : null, bid > 0 ? "M" : null);
    }

    @Test
    void relecturesQuiSeCroisent() throws Exception {
        UUID a = UUID.randomUUID();
        long fin = now() + 3600;
        long enchere = insert(a, "BID", now(), fin);
        assertTrue(cache.reloadAll());
        long t = System.nanoTime();

        // deux mises : la relecture de la première arrive après celle de la seconde
        cache.apply(enchere, row(enchere, a, "BID", 200, fin), t + 2_000);
        cache.apply(enchere, row(enchere, a, "BID", 100, fin), t + 1_000);
        assertEquals(200, cache.getAuctionById(enchere).getHighestBid(), 0.001, "jamais une mise plus ancienne par-dessus");

        // vente faite pendant un passage complet qui avait lu la base avant elle
        cache.apply(enchere, null, t + 4_000);
        cache.applyAll(List.of(row(enchere, a, "BID", 200, fin)), t + 3_000);
        assertNull(cache.getAuctionById(enchere), "le passage complet ne fait pas revenir une annonce vendue");

        // annonce publiée pendant un passage complet qui ne l'avait pas encore lue
        long nouvelle = 999;
        cache.apply(nouvelle, row(nouvelle, a, "SALE", -1, fin), t + 6_000);
        cache.applyAll(List.of(), t + 5_000);
        assertNotNull(cache.getAuctionById(nouvelle), "le passage complet ne fait pas disparaître une annonce toute neuve");

        // relecture seule commencée avant un passage complet déjà appliqué : ignorée
        cache.applyAll(List.of(row(nouvelle, a, "SALE", -1, fin)), t + 8_000);
        cache.apply(nouvelle, null, t + 7_000);
        assertNotNull(cache.getAuctionById(nouvelle));
        assertEquals(1, cache.countActiveAuctions());
    }
}
