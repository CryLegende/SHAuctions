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
 * Une base coupée au milieu a fait ce qu'on lui demandait mais sa réponse n'arrive pas : l'objet n'est ni doublé, ni perdu, ni bloqué.
 * Le pilote d'essai passe tout à H2 et, sur les écritures choisies, lève l'erreur d'une connexion perdue ; il peut aussi rester muet
 * quelques secondes ensuite, comme une base qui redémarre.
 */
class ReponsePerdueTest {

    private static final Logger LOG = Logger.getLogger("ReponsePerdueTest");
    private static final String A = "a".repeat(36);
    private static final String B = "b".repeat(36);
    private static final UUID ACHETEUR = UUID.randomUUID();

    /** Texte des écritures touchées, combien le seront encore, et si H2 les fait quand même. */
    private static String cible = "";
    private static int restantes;
    private static boolean faites;
    /** Silence de la base après une réponse perdue, en ms, et sa fin (System.nanoTime). */
    private static long silenceMs;
    private static volatile Long retour;
    /** La connexion se perd quand elle est remise en état, juste après la validation d'une transaction. */
    private static boolean perdueApresValidation;

    private static void muette() throws SQLException {
        Long fin = retour;
        if (fin != null && System.nanoTime() - fin < 0) {
            throw new SQLException("Connection refused", "08000");
        }
    }

    static final class Pilote implements Driver {
        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            if (!acceptsURL(url)) {
                return null;
            }
            muette();
            return enveloppe(Connection.class, DriverManager.getConnection("jdbc:h2:" + url.substring(12), info), null);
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
            if (methode.getName().startsWith("execute") || methode.getName().equals("prepareStatement") || methode.getName().equals("isValid")) {
                muette();
            }
            if (perdueApresValidation && methode.getName().equals("setAutoCommit") && args[0].equals(true)) {
                perdueApresValidation = false;
                throw new SQLException("Connection reset", "08000");
            }
            if (sql != null && methode.getName().equals("executeUpdate") && restantes > 0 && sql.contains(cible)) {
                restantes--;
                if (faites) {
                    appeler(methode, vrai, args);
                }
                if (silenceMs > 0) {
                    retour = System.nanoTime() + silenceMs * 1_000_000;
                }
                throw new SQLException("Connection reset", "08000");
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
    private boolean enMarche;

    @BeforeEach
    void ouvrir() throws SQLException {
        restantes = 0;
        silenceMs = 0;
        retour = null;
        perdueApresValidation = false;
        enMarche = true;
        DriverManager.registerDriver(pilote);
        db = new SharedDatabase(LOG, "jdbc:perdue:mem:" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", null, null, 500, () -> enMarche);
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
        assertThrows(SQLException.class, () -> auctions.claimForPurchase(id, A, ACHETEUR, 1000));
        assertEquals(1, compte("claim_token = '" + A + "'"));
        assertTrue(auctions.releaseClaim(id, A));
        assertNotNull(auctions.claimForPurchase(id, B, ACHETEUR, 1000));
    }

    /** Mise en vente : l'annonce publiée sans réponse est bien en vente, l'objet ne doit pas être rendu en plus. */
    @Test
    void uneAnnoncePublieeSansReponseEstEnVente() throws Exception {
        long id = vente(A);
        perdre("SET claim_token = NULL", 1, true);
        assertTrue(auctions.releaseClaim(id, A));
        assertEquals(1, compte("claim_token IS NULL"));
    }

    /** Base redémarrée au milieu : rien n'est décidé avant son retour, faite ou non l'écriture ne compte qu'une fois. */
    @Test
    void leRetourDeLaBaseEstAttendu() throws Exception {
        for (boolean travailFait : new boolean[]{true, false}) {
            long id = vente(A);
            perdre("SET claim_token = NULL", 1, travailFait);
            silenceMs = 1500;
            assertTrue(auctions.releaseClaim(id, A));
            assertEquals(1, compte("id = " + id + " AND claim_token IS NULL"));
        }
    }

    /** Connexion perdue juste après la validation : l'annonce est retirée, ce n'est pas un échec qui la laisserait en vente. */
    @Test
    void unePerteApresLaValidationNestPasUnEchec() throws Exception {
        long id = vente(null);
        perdueApresValidation = true;
        assertNotNull(auctions.cancel(id, null, A, "Objet"));
        assertEquals(0, compte("id = " + id));
    }

    /** Serveur qui s'arrête pendant que la base est muette : personne n'attend son retour, l'objet est rendu tout de suite. */
    @Test
    void larretNattendPasUneBaseMuette() throws Exception {
        long id = vente(A);
        perdre("SET claim_token = NULL", 1, false);
        silenceMs = 60_000;
        enMarche = false;
        long debut = System.nanoTime();
        assertFalse(auctions.releaseClaim(id, A));
        assertFalse(auctions.deleteClaimed(id, A));
        assertTrue(System.nanoTime() - debut < 10_000_000_000L);
    }

    /** Une écriture qui n'a pas été faite est refaite une fois. */
    @Test
    void uneAnnonceNonPublieeEstPublieeAuDeuxiemeEssai() throws Exception {
        long id = vente(A);
        perdre("SET claim_token = NULL", 1, false);
        assertTrue(auctions.releaseClaim(id, A));
        assertEquals(1, compte("claim_token IS NULL"));
    }

    /** Publication refusée deux fois : l'objet est rendu, donc l'annonce part, même si un essai sans réponse l'avait rendue visible. */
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
