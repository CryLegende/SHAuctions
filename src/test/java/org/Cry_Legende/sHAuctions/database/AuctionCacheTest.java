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
            + ";MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", null, null, 5000);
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
}
