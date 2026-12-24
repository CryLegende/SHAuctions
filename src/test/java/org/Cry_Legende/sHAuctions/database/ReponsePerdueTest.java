package org.Cry_Legende.sHAuctions.database;

import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaExpiredItemDAO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Une base lente fait ce qu'on lui demande mais sa réponse n'arrive pas à temps : l'objet n'est ni doublé, ni perdu, ni bloqué.
 * Le pilote d'essai passe tout à H2 et, sur les écritures choisies, lève l'erreur d'un délai dépassé.
 */
class ReponsePerdueTest {

    private static final Logger LOG = Logger.getLogger("ReponsePerdueTest");
    private static final String A = "a".repeat(36);
    private static final String B = "b".repeat(36);

    /** Texte des écritures touchées, combien le seront encore, et si H2 les fait quand même. */
    private static String cible = "";
    private static int restantes;
    private static boolean faites;

    static final class Pilote implements Driver {
        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            return acceptsURL(url) ? enveloppe(Connection.class, DriverManager.getConnection("jdbc:h2:" + url.substring(12), info), null) : null;
        }

        @Override
        public boolean acceptsURL(String url) {
            return url.startsWith("jdbc:perdue:");
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() {
            return LOG;
        }
    }

    private static <T> T enveloppe(Class<T> type, T vrai, String sql) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, methode, args) -> {
            if (sql != null && methode.getName().equals("executeUpdate") && restantes > 0 && sql.contains(cible)) {
                restantes--;
                if (faites) {
                    appeler(methode, vrai, args);
                }
                throw new SQLException("Read timed out", "08000");
            }
            Object rendu = appeler(methode, vrai, args);
            return methode.getName().equals("prepareStatement") ? enveloppe(PreparedStatement.class, (PreparedStatement) rendu, (String) args[0]) : rendu;
        }));
    }

    private static Object appeler(Method methode, Object vrai, Object[] args) throws Throwable {
        try {
            return methode.invoke(vrai, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private final Driver pilote = new Pilote();
    private SharedDatabase db;
    private MariaAuctionDAO auctions;

    @BeforeEach
    void ouvrir() throws SQLException {
        restantes = 0;
        DriverManager.registerDriver(pilote);
        db = new SharedDatabase(LOG, "jdbc:perdue:mem:" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", null, null, 5000);
        db.createTables();
        auctions = new MariaAuctionDAO(db, LOG, (path, def) -> def);
    }

    @AfterEach
    void fermer() throws SQLException {
        db.close();
        DriverManager.deregisterDriver(pilote);
    }

    private static void perdre(String texte, int combien, boolean travailFait) {
        cible = texte;
        restantes = combien;
        faites = travailFait;
    }

    /** Une vente à 100, réservée par ce jeton ou visible (null). */
    private long vente(String jeton) throws SQLException {
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement("INSERT INTO shauctions_auctions (seller_uuid, seller_name, "
            + "item_serialized, price, list_timestamp, expire_timestamp, type, claim_token) VALUES (?,'Vendeur','OBJET',100,0,?,'SALE',?)",
            Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setLong(2, System.currentTimeMillis() / 1000L + 3600);
            ps.setString(3, jeton);
            ps.executeUpdate();
            try (ResultSet cles = ps.getGeneratedKeys()) {
                cles.next();
                return cles.getLong(1);
            }
        }
    }

    private int compte(String ou) throws SQLException {
        try (Connection c = db.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM shauctions_auctions WHERE " + ou)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /** Achat : l'acheteur lit une erreur ; la réservation prise sans réponse est rendue et l'annonce reste à vendre. */
    @Test
    void uneAnnonceNeRestePasReserveePourRien() throws Exception {
        long id = vente(null);
        perdre("claim_kind = 'BUY'", 1, true);
        assertThrows(SQLException.class, () -> auctions.claimForPurchase(id, A));
        assertEquals(1, compte("claim_token = '" + A + "'"));
        assertTrue(auctions.releaseClaim(id, A));
        assertNotNull(auctions.claimForPurchase(id, B));
    }

    /** Mise en vente : l'annonce publiée sans réponse est bien en vente, l'objet ne doit pas être rendu en plus. */
    @Test
    void uneAnnoncePublieeSansReponseEstEnVente() throws Exception {
        long id = vente(A);
        perdre("SET claim_token = NULL", 1, true);
        assertTrue(auctions.releaseClaim(id, A));
        assertEquals(1, compte("claim_token IS NULL"));
    }

    /** Une écriture qui n'a pas été faite est refaite une fois. */
    @Test
    void uneAnnonceNonPublieeEstPublieeAuDeuxiemeEssai() throws Exception {
        long id = vente(A);
        perdre("SET claim_token = NULL", 1, false);
        assertTrue(auctions.releaseClaim(id, A));
        assertEquals(1, compte("claim_token IS NULL"));
    }

    /** Base muette : l'objet est rendu, donc l'annonce part, même si un essai sans réponse l'avait rendue visible. */
    @Test
    void uneAnnonceRendueNeResteJamaisEnVente() throws Exception {
        long refusee = vente(A);
        perdre("SET claim_token = NULL", 2, false);
        assertFalse(auctions.releaseClaim(refusee, A));
        assertTrue(auctions.deleteClaimed(refusee, A));
        assertTrue(auctions.deleteClaimed(vente(null), A));
        assertFalse(auctions.deleteClaimed(vente(B), A));
        assertEquals(1, compte("1 = 1"));
    }

    /** Invendu : marqué récupéré sans réponse, il n'a pas été donné ; il se récupère au clic suivant. */
    @Test
    void unInvenduNonDonneResteARecuperer() throws Exception {
        MariaExpiredItemDAO invendus = new MariaExpiredItemDAO(db, LOG, (path, def) -> def);
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO shauctions_expired_items (original_auction_id, owner_uuid, owner_name, item_serialized, expiration_timestamp) "
                + "VALUES (1,'" + UUID.randomUUID() + "','Vendeur','OBJET',0)");
        }
        perdre("SET claimed = 1", 1, true);
        assertFalse(invendus.markAsClaimed(1));
        assertNotNull(invendus.getUnclaimedExpiredItemById(1));
        assertTrue(invendus.markAsClaimed(1));
    }
}
