package org.Cry_Legende.sHAuctions.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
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
    /** Écrit dans les colonnes claimed_by et server : la base ne sert qu'à un serveur. */
    public static final String SERVER = "local";
    private static final String STATE = "shauctions_state";

    private final Logger logger;
    private final HikariDataSource pool;

    public SharedDatabase(Logger logger, String url, String user, String password, int timeoutMs) {
        this.logger = logger;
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
            creer(c, st, "CREATE TABLE IF NOT EXISTS " + STATE + " ("
                + "k VARCHAR(64) NOT NULL,"
                + "v VARCHAR(255) NULL,"
                + "PRIMARY KEY (k)"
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

    /** Bilan d'une reprise de l'ancienne base SQLite. */
    public record ImportReport(int auctions, int sold, int expired, int wanted, int converted, int keptLegacy, long auctionSequence) {
        public int rows() {
            return auctions + sold + expired + wanted;
        }
    }

    /**
     * Reprend une seule fois l'ancienne base SQLite de l'HDV (annonces, ventes, invendus, recherches) en gardant les
     * identifiants. Chaque objet est converti au format actuel et vérifié ; un objet que la conversion ne rend pas à
     * l'identique garde son ancien enregistrement (toujours lisible). Avant de valider, chaque ligne copiée est relue et
     * comparée à l'originale. Tout se fait dans une transaction : au moindre écart, rien n'est écrit, et le fichier SQLite
     * n'est jamais modifié. Le drapeau {@code import_sqlite} est posé dans la même transaction : une base déjà reprise
     * n'est pas reprise une seconde fois.
     *
     * @return le bilan, ou null si l'importation avait déjà été faite
     */
    public ImportReport importSqliteOnce(File sqliteFile, String serverName) throws SQLException {
        try (Connection c = getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("INSERT IGNORE INTO " + STATE + " (k, v) VALUES ('import_sqlite', ?)")) {
                    ps.setString(1, serverName + " " + System.currentTimeMillis());
                    if (ps.executeUpdate() == 0) {
                        c.rollback();
                        return null;
                    }
                }
                Copie copie = new Copie();
                long sequence = 0;
                try (Connection lite = DriverManager.getConnection("jdbc:sqlite:" + sqliteFile.getAbsolutePath())) {
                    copie.copy(lite, c, "auctions", AUCTIONS, new String[]{"id", "seller_uuid", "seller_name", "item_serialized", "price",
                        "list_timestamp", "expire_timestamp", "type", "highest_bid", "highest_bidder_uuid", "highest_bidder_name"},
                        new String[]{null, null, null, null, null, null, null, "'SALE'", "NULL", "NULL", "NULL"}, false);
                    copie.copy(lite, c, "sold_items", SOLD, new String[]{"id", "original_auction_id", "seller_uuid", "seller_name", "buyer_uuid",
                        "buyer_name", "item_name", "item_serialized", "price", "sold_timestamp", "type", "seller_notified"},
                        new String[]{null, null, null, null, null, null, null, null, null, null, "'SALE'", "1"}, true);
                    copie.copy(lite, c, "expired_items", EXPIRED, new String[]{"id", "original_auction_id", "owner_uuid", "owner_name",
                        "item_serialized", "expiration_timestamp", "claimed", "cancel_reason"},
                        new String[]{null, null, null, null, null, null, "0", "NULL"}, false);
                    copie.copy(lite, c, "wanted_requests", WANTED, new String[]{"id", "owner_uuid", "owner_name", "text", "created_at", "expires_at"},
                        new String[]{null, null, null, null, null, null}, false);
                    if (hasTable(lite, "sqlite_sequence")) {
                        try (Statement st = lite.createStatement();
                             ResultSet rs = st.executeQuery("SELECT seq FROM sqlite_sequence WHERE name = 'auctions'")) {
                            sequence = rs.next() ? rs.getLong(1) : 0;
                        }
                    }
                }
                copie.verify(c);
                c.commit();
                return new ImportReport(copie.count(AUCTIONS), copie.count(SOLD), copie.count(EXPIRED), copie.count(WANTED),
                    copie.converted, copie.keptLegacy, sequence);
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** Qui a fait la reprise de l'ancienne base et quand (« serveur horodatage en ms »), ou null si elle n'a pas eu lieu. */
    public String importMark() throws SQLException {
        try (Connection c = getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT v FROM " + STATE + " WHERE k = 'import_sqlite'")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    /** Lignes copiées pendant une reprise, gardées pour les relire avant de valider. */
    private final class Copie {
        private final java.util.Map<String, java.util.List<Object[]>> ecrites = new java.util.LinkedHashMap<>();
        private final java.util.Map<String, String[]> colonnes = new java.util.HashMap<>();
        int converted;
        int keptLegacy;

        int count(String table) {
            return ecrites.getOrDefault(table, java.util.List.of()).size();
        }

        /**
         * Copie une table ; une colonne absente de l'ancienne base prend la valeur par défaut donnée (bases créées avant
         * l'ajout des enchères, des raisons d'annulation ou du récapitulatif des ventes).
         */
        void copy(Connection lite, Connection c, String source, String target, String[] cols, String[] defaults, boolean ignoreDuplicates) throws SQLException {
            colonnes.put(target, cols);
            java.util.List<Object[]> rows = ecrites.computeIfAbsent(target, k -> new java.util.ArrayList<>());
            if (!hasTable(lite, source)) {
                return;
            }
            StringBuilder select = new StringBuilder("SELECT ");
            for (int i = 0; i < cols.length; i++) {
                select.append(i == 0 ? "" : ", ").append(defaults[i] == null ? cols[i] : col(lite, source, cols[i], defaults[i]));
            }
            String insert = "INSERT " + (ignoreDuplicates ? "IGNORE " : "") + "INTO " + target + " (" + String.join(", ", cols) + ") VALUES ("
                + "?,".repeat(cols.length - 1) + "?)";
            int item = java.util.Arrays.asList(cols).indexOf("item_serialized");
            try (Statement st = lite.createStatement(); ResultSet rs = st.executeQuery(select + " FROM " + source);
                 PreparedStatement ps = c.prepareStatement(insert)) {
                while (rs.next()) {
                    Object[] row = new Object[cols.length];
                    for (int i = 0; i < cols.length; i++) {
                        row[i] = normalize(cols[i], rs.getObject(i + 1));
                    }
                    if (item >= 0 && org.Cry_Legende.sHAuctions.util.SerializationUtil.isLegacy((String) row[item])) {
                        String now = org.Cry_Legende.sHAuctions.util.SerializationUtil.convertLegacy((String) row[item]);
                        if (now != null) {
                            row[item] = now;
                            converted++;
                        } else {
                            keptLegacy++;
                            logger.warning("Reprise : objet de " + source + " #" + row[0] + " gardé à l'ancien format (conversion pas identique ou objet illisible).");
                        }
                    }
                    for (int i = 0; i < cols.length; i++) {
                        ps.setObject(i + 1, row[i]);
                    }
                    if (ps.executeUpdate() > 0) {
                        rows.add(row);
                    } else {
                        logger.warning("Reprise : " + source + " #" + row[0] + " ignorée (annonce déjà vendue).");
                    }
                }
            }
        }

        /** Relit chaque ligne écrite et la compare à l'originale ; un écart lève une erreur (la transaction est annulée). */
        void verify(Connection c) throws SQLException {
            for (java.util.Map.Entry<String, java.util.List<Object[]>> table : ecrites.entrySet()) {
                String[] cols = colonnes.get(table.getKey());
                java.util.Map<Long, Object[]> attendues = new java.util.HashMap<>();
                for (Object[] row : table.getValue()) {
                    attendues.put(((Number) row[0]).longValue(), row);
                }
                int lues = 0;
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT " + String.join(", ", cols) + " FROM " + table.getKey())) {
                    while (rs.next()) {
                        Object[] attendue = attendues.get(rs.getLong(1));
                        if (attendue == null) {
                            throw new SQLException("Reprise : ligne " + table.getKey() + " #" + rs.getLong(1) + " en trop dans la base");
                        }
                        for (int i = 0; i < cols.length; i++) {
                            Object lu = normalize(cols[i], rs.getObject(i + 1));
                            if (!java.util.Objects.equals(lu, attendue[i])) {
                                throw new SQLException("Reprise : " + table.getKey() + " #" + rs.getLong(1) + ", colonne " + cols[i] + " différente après copie");
                            }
                        }
                        lues++;
                    }
                }
                if (lues != attendues.size()) {
                    throw new SQLException("Reprise : " + table.getKey() + " compte " + lues + " ligne(s) au lieu de " + attendues.size());
                }
            }
        }
    }

    /** Même représentation des deux côtés : entiers en long, nombres à virgule en double, booléens en 0/1. */
    private static Object normalize(String column, Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean b) {
            return b ? 1L : 0L;
        }
        if (value instanceof Number n) {
            boolean decimal = column.equals("price") || column.equals("highest_bid");
            return decimal ? (Object) n.doubleValue() : (Object) n.longValue();
        }
        return value.toString();
    }

    /**
     * Convertit au format actuel les objets encore à l'ancien format dans la base MariaDB (remplie par
     * une version précédente). Chaque objet est vérifié avant d'être écrit, et la ligne n'est réécrite que si elle n'a pas
     * changé entre-temps. Un objet que la conversion ne rend pas à l'identique reste à l'ancien format (toujours lisible).
     *
     * @return nombre d'objets convertis
     */
    public int convertLegacyItems() throws SQLException {
        int converted = 0;
        int kept = 0;
        try (Connection c = getConnection()) {
            for (String table : new String[]{AUCTIONS, SOLD, EXPIRED}) {
                java.util.List<Object[]> todo = new java.util.ArrayList<>();
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT id, item_serialized FROM " + table + " WHERE item_serialized LIKE 'rO0%'")) {
                    while (rs.next()) {
                        todo.add(new Object[]{rs.getLong(1), rs.getString(2)});
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE " + table + " SET item_serialized = ? WHERE id = ? AND item_serialized = ?");
                     PreparedStatement history = c.prepareStatement("UPDATE " + table + " SET item_serialized = ?, item_name = CONCAT(item_name, ?) "
                         + "WHERE id = ? AND item_serialized = ?")) {
                    for (Object[] row : todo) {
                        String now = org.Cry_Legende.sHAuctions.util.SerializationUtil.convertLegacy((String) row[1]);
                        if (now == null && SOLD.equals(table)) {
                            // Vente passée d'une pile plus grande que le jeu n'en enregistre (ancien format, ex. 1 899 pierres) :
                            // l'historique garde la pile à la taille du jeu et la quantité vendue dans le nom, rien d'autre ne change
                            org.Cry_Legende.sHAuctions.util.SerializationUtil.Capped capped =
                                org.Cry_Legende.sHAuctions.util.SerializationUtil.convertLegacyCapped((String) row[1]);
                            if (capped != null) {
                                history.setString(1, capped.serialized());
                                history.setString(2, " (x" + capped.originalAmount() + ")");
                                history.setLong(3, (Long) row[0]);
                                history.setString(4, (String) row[1]);
                                int done = history.executeUpdate();
                                converted += done;
                                if (done > 0) {
                                    logger.info("Vente passée #" + row[0] + " : pile de " + capped.originalAmount()
                                        + " ramenée à la taille d'une pile, quantité gardée dans le nom.");
                                }
                                continue;
                            }
                        }
                        if (now == null) {
                            kept++;
                            continue;
                        }
                        ps.setString(1, now);
                        ps.setLong(2, (Long) row[0]);
                        ps.setString(3, (String) row[1]);
                        converted += ps.executeUpdate();
                    }
                }
            }
        }
        if (converted > 0 || kept > 0) {
            logger.info("Objets à l'ancien format : " + converted + " converti(s), " + kept + " gardé(s) tels quels (conversion pas identique ou objet illisible).");
        }
        return converted;
    }

    /**
     * Numérote les nouvelles annonces au-delà de toutes celles déjà connues (annonces en cours, ventes, invendus, et la
     * numérotation de l'ancienne base reprise) : la vente ou le retour aux invendus d'une nouvelle annonce ne heurte jamais
     * la clé unique sur original_auction_id. Ne fait que monter le compteur, jamais le baisser.
     */
    public void raiseAuctionIdsAboveHistory(long atLeast) {
        try (Connection c = getConnection(); Statement st = c.createStatement()) {
            long highest;
            try (ResultSet rs = st.executeQuery("SELECT GREATEST("
                + "COALESCE((SELECT MAX(id) FROM " + AUCTIONS + "), 0), "
                + "COALESCE((SELECT MAX(original_auction_id) FROM " + SOLD + "), 0), "
                + "COALESCE((SELECT MAX(original_auction_id) FROM " + EXPIRED + "), 0))")) {
                highest = rs.next() ? rs.getLong(1) : 0L;
            }
            highest = Math.max(highest, atLeast);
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

    private static boolean hasTable(Connection lite, String table) throws SQLException {
        try (PreparedStatement ps = lite.prepareStatement("SELECT name FROM sqlite_master WHERE type='table' AND name=?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * Colonne lue telle quelle si elle existe dans l'ancienne base, sinon remplacée par une valeur par défaut.
     */
    private static String col(Connection lite, String table, String column, String fallback) throws SQLException {
        try (Statement st = lite.createStatement(); ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return column;
                }
            }
        }
        return fallback + " AS " + column;
    }
}
