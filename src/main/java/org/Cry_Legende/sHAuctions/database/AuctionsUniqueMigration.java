package org.Cry_Legende.sHAuctions.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Retire de la table SQLite {@code auctions} la contrainte UNIQUE (seller_uuid, item_serialized, list_timestamp) que
 * créaient les premières versions. Avec elle, deux lots identiques mis en vente par le même joueur dans la même seconde
 * (bouteilles d'XP vendues par paquets de 10, commande relancée à la chaîne) faisaient refuser le second
 * (« Could not add auction to database »), l'objet restant dans la main. Rien ne s'appuie sur elle et la base réseau ne
 * l'a jamais eue.
 * <p>
 * SQLite ne sait pas retirer une contrainte : la table est recréée sans elle, dans une transaction, avec les mêmes
 * colonnes, lignes et identifiants. Le compteur AUTOINCREMENT garde sa plus haute valeur, pour qu'un identifiant déjà
 * vendu ou expiré ne soit jamais redonné ({@code expired_items.original_auction_id} est UNIQUE). Les index de la table
 * sont recréés ensuite par {@code DatabaseManager.createIndexes}.
 */
final class AuctionsUniqueMigration {

    private static final Pattern LEGACY_UNIQUE = Pattern.compile(
        ",\\s*UNIQUE\\s*\\(\\s*seller_uuid\\s*,\\s*item_serialized\\s*,\\s*list_timestamp\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TABLE_NAME = Pattern.compile("^CREATE TABLE\\s+(\"?)auctions\\1\\s*\\(", Pattern.CASE_INSENSITIVE);

    private AuctionsUniqueMigration() {
    }

    /**
     * @return le nombre d'annonces gardées, ou -1 quand la table n'a pas cette contrainte (rien n'est touché)
     */
    static int run(Connection conn) throws SQLException {
        String sql;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'auctions'")) {
            sql = rs.next() ? rs.getString(1) : null;
        }
        if (sql == null || !LEGACY_UNIQUE.matcher(sql).find() || !TABLE_NAME.matcher(sql).find()) {
            return -1;
        }
        String rebuilt = TABLE_NAME.matcher(LEGACY_UNIQUE.matcher(sql).replaceFirst(""))
            .replaceFirst(Matcher.quoteReplacement("CREATE TABLE auctions_rebuild ("));

        boolean autoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try (Statement st = conn.createStatement()) {
            long seq = 0;
            try (ResultSet rs = st.executeQuery("SELECT seq FROM sqlite_sequence WHERE name = 'auctions'")) {
                if (rs.next()) {
                    seq = rs.getLong(1);
                }
            }
            st.execute(rebuilt);
            int rows = st.executeUpdate("INSERT INTO auctions_rebuild SELECT * FROM auctions");
            st.execute("DROP TABLE auctions");
            // le compteur de auctions_rebuild suit le renommage
            st.execute("ALTER TABLE auctions_rebuild RENAME TO auctions");
            int updated;
            try (PreparedStatement ps = conn.prepareStatement("UPDATE sqlite_sequence SET seq = MAX(seq, ?) WHERE name = 'auctions'")) {
                ps.setLong(1, seq);
                updated = ps.executeUpdate();
            }
            if (updated == 0 && seq > 0) {
                try (PreparedStatement ps = conn.prepareStatement("INSERT INTO sqlite_sequence(name, seq) VALUES('auctions', ?)")) {
                    ps.setLong(1, seq);
                    ps.executeUpdate();
                }
            }
            conn.commit();
            return rows;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(autoCommit);
        }
    }
}
