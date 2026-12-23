package org.Cry_Legende.sHAuctions.suivi;

import org.Cry_Legende.sHAuctions.database.DatabaseManager;
import org.Cry_Legende.sHAuctions.database.SharedDatabase;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.function.BiConsumer;

/** Table {@code shauctions_follows} : qui suit quelle enchère. Jamais appelée depuis le fil principal. */
final class SuivisDAO {

    private static final String T = SharedDatabase.FOLLOWS;

    private final DatabaseManager db;

    SuivisDAO(DatabaseManager db) {
        this.db = db;
    }

    /** Crée la table si elle manque, puis donne chaque suivi. */
    void charger(BiConsumer<Long, UUID> suivi) throws SQLException {
        db.createFollows();
        Connection c = db.borrow();
        try (PreparedStatement ps = c.prepareStatement("SELECT auction_id, player_uuid FROM " + T); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                suivi.accept(rs.getLong(1), UUID.fromString(rs.getString(2)));
            }
        } finally {
            db.giveBack(c);
        }
    }

    void ajouter(long enchere, UUID joueur) throws SQLException {
        ecrire("INSERT IGNORE INTO " + T + " (auction_id, player_uuid) VALUES (?, ?)", enchere, joueur);
    }

    void retirer(long enchere, UUID joueur) throws SQLException {
        ecrire("DELETE FROM " + T + " WHERE auction_id = ? AND player_uuid = ?", enchere, joueur);
    }

    /** L'enchère est finie : plus personne ne la suit. */
    void oublier(long enchere) throws SQLException {
        ecrire("DELETE FROM " + T + " WHERE auction_id = ?", enchere, null);
    }

    private void ecrire(String sql, long enchere, UUID joueur) throws SQLException {
        Connection c = db.borrow();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, enchere);
            if (joueur != null) {
                ps.setString(2, joueur.toString());
            }
            ps.executeUpdate();
        } finally {
            db.giveBack(c);
        }
    }
}
