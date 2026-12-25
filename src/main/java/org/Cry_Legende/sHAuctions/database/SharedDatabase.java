package org.Cry_Legende.sHAuctions.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Base MariaDB de l'HDV (tables {@code shauctions_*}) : HikariCP et le pilote MariaDB viennent de {@code libraries:}
 * dans plugin.yml.
 *
 * <p>Les annonces portent un jeton de réservation ({@code claim_token}) : une annonce réservée est invisible et ne
 * peut être ni achetée, ni annulée, ni expirée par une autre opération. C'est la base qui décide qui agit.</p>
 */
public final class SharedDatabase {

    public static final String AUCTIONS = "shauctions_auctions";
    public static final String SOLD = "shauctions_sold_items";
    public static final String EXPIRED = "shauctions_expired_items";
    public static final String WANTED = "shauctions_wanted";
    public static final String BIDS = "shauctions_bids";
    public static final String FOLLOWS = "shauctions_follows";
    public static final String OWED = "shauctions_owed";
    /** Écrit dans la colonne server, et dans claimed_by pour une mise en vente (un achat y met son acheteur) : la base ne sert qu'à un serveur. */
    public static final String SERVER = "local";

    private final Logger logger;
    private final HikariDataSource pool;
    private final BooleanSupplier running;

    /** @param running faux dès que le plugin s'arrête : plus personne n'attend le retour de la base */
    public SharedDatabase(Logger logger, String url, String user, String password, int timeoutMs, BooleanSupplier running) {
        this.logger = logger;
        this.running = running;
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("SHAuctions");
        hikari.setJdbcUrl(url);
        hikari.setUsername(user);
        hikari.setPassword(password);
        // Le pilote vient de libraries: (plugin.yml) : jamais celui d'un autre plugin
        if (url.startsWith("jdbc:mariadb:")) {
            hikari.setDriverClassName("org.mariadb.jdbc.Driver");
        }
        hikari.addDataSourceProperty("connectTimeout", String.valueOf(timeoutMs));
        hikari.addDataSourceProperty("socketTimeout", String.valueOf(timeoutMs));
        hikari.setMaximumPoolSize(6);
        hikari.setMinimumIdle(1);
        hikari.setConnectionTimeout(timeoutMs);
        hikari.setKeepaliveTime(60_000);
        this.pool = new HikariDataSource(hikari);
    }

    public Connection getConnection() throws SQLException {
        return pool.getConnection();
    }

    /**
     * Connexion d'une écriture qui bouge un objet ou de l'argent. Une base lente finit par la faire, même quand plus personne n'attend sa
     * réponse : abandonnée au bout de quelques secondes, elle se ferait après que l'objet a été rendu ou l'argent remboursé. La
     * réponse est donc attendue tant que la connexion tient. Hors du fil principal.
     */
    public Connection getWriteConnection() throws SQLException {
        Connection c = pool.getConnection();
        try {
            c.setNetworkTimeout(Runnable::run, 0);
            return c;
        } catch (SQLException e) {
            c.close();
            throw e;
        }
    }

    /** Une question à la base, ou une écriture qui se refait sans danger. */
    public interface Request<T> {
        T ask(Connection c) throws SQLException;
    }

    /**
     * Repose la question chaque seconde jusqu'à ce que la base réponde : coupée ou redémarrée au milieu d'une écriture, elle seule sait
     * si elle l'a faite. Hors du fil principal.
     *
     * @return sa réponse, ou null si le plugin s'arrête avant
     */
    public <T> T insist(String what, Request<T> request) {
        for (boolean first = true; ; first = false) {
            try (Connection c = getWriteConnection()) {
                return request.ask(c);
            } catch (SQLException e) {
                if (first) {
                    logger.log(Level.WARNING, "Base muette (" + what + ") : question reposée jusqu'à son retour", e);
                }
            }
            if (!running.getAsBoolean()) {
                logger.severe("Base toujours muette (" + what + ") : abandon.");
                return null;
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }

    public void close() {
        pool.close();
    }

    /** Crée les tables qui manquent. Une table déjà là ne demande aucun droit CREATE. */
    public void createTables() throws SQLException {
        try (Connection c = getConnection(); Statement st = c.createStatement()) {
            creer(c, st, "CREATE TABLE IF NOT EXISTS " + AUCTIONS + " ("
                + "id BIGINT NOT NULL AUTO_INCREMENT,"
                + "seller_uuid CHAR(36) NOT NULL,"
                + "seller_name VARCHAR(32) NOT NULL,"
                + "item_serialized MEDIUMTEXT NOT NULL,"
                + "price DOUBLE NOT NULL,"
                + "list_timestamp BIGINT NOT NULL,"
                + "expire_timestamp BIGINT NOT NULL,"
                + "type VARCHAR(8) NOT NULL DEFAULT 'SALE',"
                + "highest_bid DOUBLE NULL,"
                + "highest_bidder_uuid CHAR(36) NULL,"
                + "highest_bidder_name VARCHAR(32) NULL,"
                + "claim_token CHAR(36) NULL,"
                + "claim_kind VARCHAR(8) NULL,"
                + "claimed_by VARCHAR(32) NULL,"
                + "claimed_at BIGINT NULL,"
                + "buyer_money DOUBLE NULL,"
                + "PRIMARY KEY (id),"
                + "KEY idx_auctions_type_expire (type, expire_timestamp),"
                + "KEY idx_auctions_seller (seller_uuid),"
                + "KEY idx_auctions_claim (claim_token)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci");
            // Une annonce n'est vendue qu'une fois : la clé unique sur original_auction_id le garantit aussi en base.
            creer(c, st, "CREATE TABLE IF NOT EXISTS " + SOLD + " ("
                + "id BIGINT NOT NULL AUTO_INCREMENT,"
                + "original_auction_id BIGINT NULL,"
                + "seller_uuid CHAR(36) NOT NULL,"
                + "seller_name VARCHAR(32) NOT NULL,"
                + "buyer_uuid CHAR(36) NOT NULL,"
                + "buyer_name VARCHAR(32) NOT NULL,"
                + "item_name TEXT NOT NULL,"
                + "item_serialized MEDIUMTEXT NOT NULL,"
                + "price DOUBLE NOT NULL,"
                + "sold_timestamp BIGINT NOT NULL,"
                + "type VARCHAR(8) NOT NULL DEFAULT 'SALE',"
                + "seller_notified TINYINT NOT NULL DEFAULT 1,"
                + "PRIMARY KEY (id),"
                + "UNIQUE KEY uq_sold_original (original_auction_id),"
                + "KEY idx_sold_seller (seller_uuid, sold_timestamp),"
                + "KEY idx_sold_time (sold_timestamp),"
                + "KEY idx_sold_buyer (buyer_uuid),"
                + "KEY idx_sold_notified (seller_uuid, seller_notified)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci");
            creer(c, st, "CREATE TABLE IF NOT EXISTS " + EXPIRED + " ("
                + "id BIGINT NOT NULL AUTO_INCREMENT,"
                + "original_auction_id BIGINT NOT NULL,"
                + "owner_uuid CHAR(36) NOT NULL,"
                + "owner_name VARCHAR(32) NOT NULL,"
                + "item_serialized MEDIUMTEXT NOT NULL,"
                + "expiration_timestamp BIGINT NOT NULL,"
                + "claimed TINYINT NOT NULL DEFAULT 0,"
                + "cancel_reason TEXT NULL,"
                + "PRIMARY KEY (id),"
                + "UNIQUE KEY uq_expired_original (original_auction_id),"
                + "KEY idx_expired_owner (owner_uuid, claimed)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci");
            creer(c, st, "CREATE TABLE IF NOT EXISTS " + WANTED + " ("
                + "id BIGINT NOT NULL AUTO_INCREMENT,"
                + "owner_uuid CHAR(36) NOT NULL,"
                + "owner_name VARCHAR(32) NOT NULL,"
                + "text VARCHAR(512) NOT NULL,"
                + "created_at BIGINT NOT NULL,"
                + "expires_at BIGINT NOT NULL,"
                + "PRIMARY KEY (id),"
                + "KEY idx_wanted_expires (expires_at),"
                + "KEY idx_wanted_owner (owner_uuid)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci");
            // Journal des mises acceptées : chaque mise payée y laisse une ligne écrite dans la même transaction que
            // l'enchère, ce qui permet de savoir à coup sûr si une mise a été prise quand la base n'a pas répondu.
            creer(c, st, "CREATE TABLE IF NOT EXISTS " + BIDS + " ("
                + "id BIGINT NOT NULL AUTO_INCREMENT,"
                + "auction_id BIGINT NOT NULL,"
                + "bidder_uuid CHAR(36) NOT NULL,"
                + "bidder_name VARCHAR(32) NOT NULL,"
                + "amount DOUBLE NOT NULL,"
                + "replaced_uuid CHAR(36) NULL,"
                + "replaced_amount DOUBLE NULL,"
                + "token CHAR(36) NOT NULL,"
                + "server VARCHAR(32) NOT NULL,"
                + "placed_at BIGINT NOT NULL,"
                + "PRIMARY KEY (id),"
                + "UNIQUE KEY uq_bids_token (token),"
                + "KEY idx_bids_auction (auction_id)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci");
            // Argent dû à un joueur, pas encore versé : écrit dans la même transaction que ce qui le fait naître.
            creer(c, st, "CREATE TABLE IF NOT EXISTS " + OWED + " ("
                + "ref CHAR(36) NOT NULL,"
                + "auction_id BIGINT NOT NULL,"
                + "player_uuid CHAR(36) NOT NULL,"
                + "player_name VARCHAR(32) NOT NULL,"
                + "amount DOUBLE NOT NULL,"
                + "reason VARCHAR(16) NOT NULL,"
                + "item TEXT NOT NULL,"
                + "created_at BIGINT NOT NULL,"
                + "claim_token CHAR(36) NULL,"
                + "claimed_at BIGINT NULL,"
                + "money_before DOUBLE NULL,"
                + "PRIMARY KEY (ref),"
                + "KEY idx_owed_auction (auction_id)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci");
        }
    }

    /**
     * Crée la table des enchères suivies. À part des autres : sans elle, les suivis ne tiennent que jusqu'au redémarrage, mais
     * l'HDV fonctionne.
     */
    public void createFollows() throws SQLException {
        try (Connection c = getConnection(); Statement st = c.createStatement()) {
            creer(c, st, "CREATE TABLE IF NOT EXISTS " + FOLLOWS + " ("
                + "auction_id BIGINT NOT NULL,"
                + "player_uuid CHAR(36) NOT NULL,"
                + "PRIMARY KEY (auction_id, player_uuid)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci");
        }
    }

    private static final String DEBUT = "CREATE TABLE IF NOT EXISTS ";

    /** Crée la table si elle manque, puis lui ajoute les colonnes de sa définition qui lui manquent. */
    private void creer(Connection c, Statement st, String sql) throws SQLException {
        st.executeUpdate(sql);
        int ouvre = sql.indexOf('(');
        int ferme = sql.lastIndexOf(") ENGINE");
        if (ouvre < 0 || ferme < ouvre) {
            return;
        }
        String table = sql.substring(DEBUT.length(), ouvre).trim();
        java.util.Set<String> presentes = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    presentes.add(rs.getString(1).toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        if (presentes.isEmpty()) {
            return;
        }
        // Une colonne ajoutée à la définition d'une table arrive toute seule dans une base d'une version plus ancienne
        for (String partie : parties(sql.substring(ouvre + 1, ferme))) {
            String colonne = partie.split("\\s+", 2)[0];
            String mot = colonne.toUpperCase(java.util.Locale.ROOT);
            if (mot.equals("PRIMARY") || mot.equals("KEY") || mot.equals("UNIQUE") || mot.equals("INDEX")
                || mot.equals("CONSTRAINT") || mot.equals("FOREIGN") || presentes.contains(colonne.toLowerCase(java.util.Locale.ROOT))) {
                continue;
            }
            try {
                st.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + partie);
                logger.info("Colonne " + colonne + " ajoutée à " + table + ".");
            } catch (SQLException e) {
                logger.severe("Colonne " + colonne + " pas ajoutée à " + table + " (" + e.getMessage() + ").");
            }
        }
    }

    /** Les éléments d'une définition de table, coupés aux virgules hors parenthèses. */
    private static java.util.List<String> parties(String corps) {
        java.util.List<String> out = new java.util.ArrayList<>();
        int profondeur = 0;
        int debut = 0;
        for (int i = 0; i < corps.length(); i++) {
            char ch = corps.charAt(i);
            if (ch == '(') {
                profondeur++;
            } else if (ch == ')') {
                profondeur--;
            } else if (ch == ',' && profondeur == 0) {
                out.add(corps.substring(debut, i).trim());
                debut = i + 1;
            }
        }
        out.add(corps.substring(debut).trim());
        return out;
    }

    /**
     * Numérote les nouvelles annonces au-delà de toutes celles déjà connues (annonces en cours, ventes, invendus) : la vente
     * ou le retour aux invendus d'une nouvelle annonce ne heurte jamais la clé unique sur original_auction_id, même dans une
     * base remplie à la main. Ne fait que monter le compteur, jamais le baisser.
     */
    public void raiseAuctionIdsAboveHistory() {
        try (Connection c = getConnection(); Statement st = c.createStatement()) {
            long highest;
            try (ResultSet rs = st.executeQuery("SELECT GREATEST("
                + "COALESCE((SELECT MAX(id) FROM " + AUCTIONS + "), 0), "
                + "COALESCE((SELECT MAX(original_auction_id) FROM " + SOLD + "), 0), "
                + "COALESCE((SELECT MAX(original_auction_id) FROM " + EXPIRED + "), 0))")) {
                highest = rs.next() ? rs.getLong(1) : 0L;
            }
            long next = 0L;
            try (ResultSet rs = st.executeQuery("SELECT AUTO_INCREMENT FROM information_schema.TABLES "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = '" + AUCTIONS + "'")) {
                if (rs.next()) {
                    next = rs.getLong(1);
                }
            }
            if (next <= highest) {
                st.executeUpdate("ALTER TABLE " + AUCTIONS + " AUTO_INCREMENT = " + (highest + 1));
                logger.info("Numérotation des annonces reprise à " + (highest + 1) + " (au-delà des ventes et invendus déjà en base).");
            }
        } catch (SQLException e) {
            logger.warning("Numérotation des annonces non vérifiée (droit ALTER manquant ?) : " + e.getMessage());
        }
    }
}
