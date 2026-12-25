package org.Cry_Legende.sHAuctions.database.impl;

import org.Cry_Legende.sHAuctions.database.SharedDatabase;
import org.Cry_Legende.sHAuctions.model.Owed;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * L'argent dû aux joueurs, en MariaDB. Il est écrit dans la même transaction que la vente, la mise ou l'annulation qui le fait naître
 * ({@link #insert}) et effacé une fois versé : un arrêt brutal ne le perd pas. Chaque versement est d'abord réservé par un jeton : deux
 * essais au même moment n'en font qu'un, et celui qu'un arrêt a coupé reste marqué, avec l'argent que le joueur avait avant.
 */
public final class MariaOwedDAO {

    private static final String T = SharedDatabase.OWED;

    private final SharedDatabase db;

    public MariaOwedDAO(SharedDatabase db) {
        this.db = db;
    }

    /** Écrit cette dette dans la transaction de l'appelant ; null : personne n'est à payer. */
    static void insert(Connection c, Owed due) throws SQLException {
        if (due == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT IGNORE INTO " + T
            + " (ref, auction_id, player_uuid, player_name, amount, reason, item, created_at) VALUES (?,?,?,?,?,?,?,?)")) {
            ps.setString(1, due.ref());
            ps.setLong(2, due.auctionId());
            ps.setString(3, due.player().toString());
            ps.setString(4, due.name());
            ps.setDouble(5, due.amount());
            ps.setString(6, due.reason().name());
            ps.setString(7, due.item());
            ps.setLong(8, due.since());
            ps.executeUpdate();
        }
    }

    /** Écrit une dette que rien d'autre n'accompagne. Faux si le plugin s'arrête avant le retour de la base. */
    public boolean add(Owed due) {
        return Boolean.TRUE.equals(db.insist("argent dû à " + due.name(), c -> {
            insert(c, due);
            return true;
        }));
    }

    /** Tout ce qui est dû, du plus ancien au plus récent. */
    public List<Owed> all() throws SQLException {
        return read("ORDER BY created_at", null);
    }

    /** Ce qui est dû à cause de cette annonce. */
    public List<Owed> ofAuction(long id) throws SQLException {
        return read("WHERE auction_id = ? ORDER BY created_at", id);
    }

    private List<Owed> read(String where, Long id) throws SQLException {
        List<Owed> out = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT * FROM " + T + " " + where)) {
            if (id != null) {
                ps.setLong(1, id);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    double before = rs.getDouble("money_before");
                    boolean unknown = rs.wasNull();
                    out.add(new Owed(rs.getString("ref"), rs.getLong("auction_id"), UUID.fromString(rs.getString("player_uuid")),
                        rs.getString("player_name"), rs.getDouble("amount"), Owed.Reason.valueOf(rs.getString("reason")), rs.getString("item"),
                        rs.getLong("created_at"), rs.getString("claim_token"), rs.getLong("claimed_at"), unknown ? null : before));
                }
            }
        }
        return out;
    }

    /** Réserve ce versement avant de le faire. Faux s'il est déjà fait ou en cours, ou si le plugin s'arrête sans la base. */
    public boolean claim(String ref, String token, double moneyBefore) {
        return Boolean.TRUE.equals(db.insist("versement à faire", c -> {
            // le même jeton passe deux fois : une réponse perdue se redemande sans risque
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + T + " SET claim_token = ?, claimed_at = ?, money_before = ? "
                + "WHERE ref = ? AND (claim_token IS NULL OR claim_token = ?)")) {
                ps.setString(1, token);
                ps.setLong(2, System.currentTimeMillis() / 1000L);
                ps.setDouble(3, moneyBefore);
                ps.setString(4, ref);
                ps.setString(5, token);
                return ps.executeUpdate() > 0;
            }
        }));
    }

    /** Le versement réservé par ce jeton est fait : la dette est effacée. */
    public void done(String ref, String token) {
        write("versement fait", "DELETE FROM " + T, ref, token);
    }

    /** Le versement réservé par ce jeton n'a pas eu lieu : l'argent attend de nouveau. */
    public void giveUp(String ref, String token) {
        write("versement refusé", "UPDATE " + T + " SET claim_token = NULL, claimed_at = NULL, money_before = NULL", ref, token);
    }

    private void write(String what, String sql, String ref, String token) {
        db.insist(what, c -> {
            try (PreparedStatement ps = c.prepareStatement(sql + " WHERE ref = ? AND claim_token = ?")) {
                ps.setString(1, ref);
                ps.setString(2, token);
                return ps.executeUpdate();
            }
        });
    }
}
