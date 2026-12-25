package org.Cry_Legende.sHAuctions.database;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.database.dao.AuctionDAO;
import org.Cry_Legende.sHAuctions.database.dao.ExpiredItemDAO;
import org.Cry_Legende.sHAuctions.database.dao.SoldItemDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaExpiredItemDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaOwedDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaSoldItemDAO;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.BinaryOperator;
import java.util.logging.Level;

/**
 * Base de l'HDV : MariaDB (section {@code base-de-donnees}). Ouverte au démarrage : tables créées ou complétées, annonces en
 * cours chargées en mémoire.
 */
public class DatabaseManager {

    private final SHAuctions plugin;
    private SharedDatabase shared;
    private MariaAuctionDAO mariaAuctions;
    private MariaOwedDAO owed;
    private AuctionCache auctionCache;
    private SoldItemDAO soldItemDAO;
    private ExpiredItemDAO expiredItemDAO;

    public DatabaseManager(SHAuctions plugin) {
        this.plugin = plugin;
    }

    /**
     * Ouvre la base (au démarrage, avant l'arrivée des joueurs).
     *
     * @return faux si la base est injoignable (l'HDV reste alors fermé)
     */
    public boolean initialize(String url, String user, String password, int timeoutMs) {
        if (url == null || url.isBlank() || user == null || user.isBlank()) {
            plugin.getLogger().severe("Base de données non configurée (url et utilisateur à renseigner) : HDV fermé.");
            return false;
        }
        SharedDatabase opened = null;
        try {
            opened = new SharedDatabase(plugin.getLogger(), url, user, password, timeoutMs, plugin::isEnabled);
            opened.createTables();
            opened.raiseAuctionIdsAboveHistory();
            this.shared = opened;
            BinaryOperator<String> option = (path, def) -> plugin.getConfigManager().getString(path, def);
            this.mariaAuctions = new MariaAuctionDAO(opened, plugin.getLogger(), option);
            this.owed = new MariaOwedDAO(opened);
            this.auctionCache = new AuctionCache(mariaAuctions, plugin.getLogger(), option);
            this.soldItemDAO = new MariaSoldItemDAO(opened, plugin.getLogger(), option);
            this.expiredItemDAO = new MariaExpiredItemDAO(opened, plugin.getLogger(), option);
            if (!auctionCache.reloadAll()) {
                throw new SQLException("annonces en cours illisibles");
            }
            return true;
        } catch (SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Base MariaDB indisponible (" + url + ") : HDV fermé.", e);
            if (opened != null) {
                opened.close();
            }
            return false;
        }
    }

    public void close() {
        if (shared != null) {
            shared.close();
            shared = null;
        }
    }

    /** Les opérations de l'HDV qui décident en base (réservation, mise, annulation, règlement). */
    public MariaAuctionDAO getSharedAuctions() {
        return mariaAuctions;
    }

    /** Argent dû aux joueurs, pas encore versé. */
    public MariaOwedDAO getOwed() {
        return owed;
    }

    /** Annonces en cours, lues en mémoire. */
    public AuctionCache getAuctionCache() {
        return auctionCache;
    }

    /** Table des enchères suivies, créée si elle manque. */
    public void createFollows() throws SQLException {
        shared.createFollows();
    }

    /** Une connexion de la réserve, à rendre avec {@link #giveBack(Connection)}. Jamais sur le fil principal. */
    public Connection borrow() throws SQLException {
        return shared.getConnection();
    }

    public void giveBack(Connection connection) {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // déjà rendue
            }
        }
    }

    public AuctionDAO getAuctionDAO() {
        return auctionCache;
    }

    public SoldItemDAO getSoldItemDAO() {
        return soldItemDAO;
    }

    public ExpiredItemDAO getExpiredItemDAO() {
        return expiredItemDAO;
    }
}
