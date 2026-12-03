package org.Cry_Legende.sHAuctions.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Table auctions telle qu'elle est sur Opale (schéma copié de shauctions.db le 2026-12-03) : la contrainte part, les
 * annonces, leurs identifiants, les valeurs par défaut et le compteur AUTOINCREMENT restent.
 */
class AuctionsUniqueMigrationTest {

    private static final String OPALE_SCHEMA = "CREATE TABLE auctions (id INTEGER PRIMARY KEY AUTOINCREMENT,seller_uuid TEXT NOT NULL,"
        + "seller_name TEXT NOT NULL,item_serialized TEXT NOT NULL,price REAL NOT NULL,list_timestamp INTEGER NOT NULL,"
        + "expire_timestamp INTEGER NOT NULL, type TEXT NOT NULL DEFAULT 'SALE', highest_bid REAL, highest_bidder_uuid TEXT,"
        + " highest_bidder_name TEXT,UNIQUE (seller_uuid, item_serialized, list_timestamp))";

    private File file;
    private Connection conn;

    @BeforeEach
    void open() throws Exception {
        file = Files.createTempFile("shauctions", ".db").toFile();
        conn = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
        try (Statement st = conn.createStatement()) {
            st.execute(OPALE_SCHEMA);
            st.execute("CREATE INDEX idx_auctions_seller ON auctions(seller_uuid)");
            st.execute("INSERT INTO auctions VALUES (5, 'u1', 'LAPRAI', 'xp', 500000, 100, 400, 'SALE', NULL, NULL, NULL)");
            st.execute("INSERT INTO auctions VALUES (7, 'u2', 'Godef', 'epee', 10, 100, 200, 'BID', 12, 'u3', 'Xilase')");
            // des annonces plus récentes ont été vendues et retirées de la table
            st.execute("UPDATE sqlite_sequence SET seq = 15853 WHERE name = 'auctions'");
        }
    }

    @AfterEach
    void close() throws Exception {
        conn.close();
        Files.deleteIfExists(file.toPath());
    }

    @Test
    void sameLotTwiceInTheSameSecondIsAcceptedOnceMigrated() throws Exception {
        assertThrows(SQLException.class, () -> insertSale("u1", "xp", 100));

        assertEquals(2, AuctionsUniqueMigration.run(conn));

        assertEquals(15854, insertSale("u1", "xp", 100));
        assertEquals(15855, insertSale("u1", "xp", 100));
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT seller_name, price, type, highest_bid, highest_bidder_name FROM auctions WHERE id = 7")) {
            rs.next();
            assertEquals("Godef", rs.getString(1));
            assertEquals(10.0, rs.getDouble(2));
            assertEquals("BID", rs.getString(3));
            assertEquals(12.0, rs.getDouble(4));
            assertEquals("Xilase", rs.getString(5));
        }
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT type FROM auctions WHERE id = 15854")) {
            rs.next();
            assertEquals("SALE", rs.getString(1));
        }
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT count(*) FROM sqlite_master WHERE name LIKE 'auctions_rebuild%' OR sql LIKE '%UNIQUE%'")) {
            rs.next();
            assertEquals(0, rs.getInt(1));
        }
        assertTrue(conn.getAutoCommit());
        assertEquals(-1, AuctionsUniqueMigration.run(conn));
    }

    private long insertSale(String seller, String item, long listed) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
            "INSERT INTO auctions(seller_uuid, seller_name, item_serialized, price, list_timestamp, expire_timestamp) VALUES(?,?,?,?,?,?)",
            Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, seller);
            ps.setString(2, "LAPRAI");
            ps.setString(3, item);
            ps.setDouble(4, 500000);
            ps.setLong(5, listed);
            ps.setLong(6, listed + 259200);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }
}
