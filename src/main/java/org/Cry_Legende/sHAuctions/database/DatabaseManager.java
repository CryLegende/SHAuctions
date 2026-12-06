package org.Cry_Legende.sHAuctions.database;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.database.dao.AuctionDAO;
import org.Cry_Legende.sHAuctions.database.dao.ExpiredItemDAO;
import org.Cry_Legende.sHAuctions.database.dao.SoldItemDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaExpiredItemDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaSoldItemDAO;

import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.BinaryOperator;
import java.util.logging.Level;

/**
 * Base de l'HDV : MariaDB, seul (section {@code base-de-donnees}) ou en réseau (section {@code reseau.base-de-donnees},
 * commune à tous les serveurs). Ouverte au démarrage : tables créées ou complétées, objets à l'ancien format convertis,
 * ancienne base SQLite reprise une fois, annonces en cours chargées en mémoire.
 */
public class DatabaseManager {

    private final SHAuctions plugin;
    private SharedDatabase shared;
    private boolean network;
    private MariaAuctionDAO mariaAuctions;
    private AuctionCache auctionCache;
    private SoldItemDAO soldItemDAO;
    private ExpiredItemDAO expiredItemDAO;

    public DatabaseManager(SHAuctions plugin) {
        this.plugin = plugin;
    }

    /**
     * Ouvre la base (au démarrage, avant l'arrivée des joueurs).
     *
     * @param network vrai en mode réseau (SHNetwork) : la base est commune à plusieurs serveurs
     * @return faux si la base est injoignable ou la reprise de l'ancienne base a échoué (l'HDV reste alors fermé)
     */
    public boolean initialize(String url, String user, String password, int timeoutMs, String serverName, boolean network) {
        if (url == null || url.isBlank() || user == null || user.isBlank()) {
            plugin.getLogger().severe("Base de données non configurée (url et utilisateur à renseigner) : HDV fermé.");
            return false;
        }
        SharedDatabase opened = null;
        try {
            opened = new SharedDatabase(plugin.getLogger(), url, user, password, timeoutMs);
            opened.createTables();
            opened.convertLegacyItems();
            long sequence = importOldDatabase(opened, serverName, network);
            opened.raiseAuctionIdsAboveHistory(sequence);
            this.shared = opened;
            this.network = network;
            BinaryOperator<String> option = (path, def) -> plugin.getConfigManager().getString(path, def);
            this.mariaAuctions = new MariaAuctionDAO(opened, plugin.getLogger(), option);
            this.auctionCache = new AuctionCache(mariaAuctions, plugin.getLogger(), option);
            this.soldItemDAO = new MariaSoldItemDAO(opened, plugin.getLogger(), option);
            this.expiredItemDAO = new MariaExpiredItemDAO(opened, plugin.getLogger(), option);
            if (!auctionCache.reloadAll()) {
                throw new SQLException("annonces en cours illisibles");
            }
            return true;
        } catch (RepriseRefusee e) {
            plugin.getLogger().severe(e.getMessage());
            if (opened != null) {
                opened.close();
            }
            return false;
        } catch (SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Base MariaDB indisponible (" + url + ") : HDV fermé.", e);
            if (opened != null) {
                opened.close();
            }
            return false;
        }
    }

    /** Base visée qui a déjà reçu la reprise d'un autre HDV : l'HDV reste fermé, le fichier SQLite n'est pas touché. */
    private static final class RepriseRefusee extends SQLException {
        RepriseRefusee(String message) {
            super(message);
        }
    }

    /**
     * Reprend l'ancienne base SQLite si elle est là : copiée, objets convertis, chaque ligne relue avant de valider. Une fois
     * la reprise validée, le fichier est supprimé. Une base déjà reprise laisse le fichier tel quel : en réseau, c'est un
     * autre serveur qui l'a reprise ; seul, la base visée n'est pas la bonne (celle d'un autre serveur ou d'un essai) et
     * l'HDV reste fermé plutôt que d'ouvrir sur ses données.
     *
     * @return la dernière annonce numérotée dans l'ancienne base (0 sans reprise)
     */
    private long importOldDatabase(SharedDatabase db, String serverName, boolean network) throws SQLException {
        File sqlite = new File(plugin.getDataFolder(), plugin.getConfigManager().getString("database.filename", "shauctions.db"));
        if (!sqlite.isFile()) {
            return 0;
        }
        SharedDatabase.ImportReport report = db.importSqliteOnce(sqlite, serverName);
        if (report == null) {
            if (!network) {
                throw new RepriseRefusee("Base SQLite " + sqlite.getName() + " encore là, mais la base de base-de-donnees a déjà reçu la reprise "
                    + "d'un HDV (" + db.importMark() + ") : ce n'est sans doute pas la base de ce serveur. HDV fermé, fichier laissé tel quel. "
                    + "Si c'est bien la bonne base, retirer le fichier puis redémarrer.");
            }
            plugin.getLogger().warning("Base SQLite " + sqlite.getName() + " présente mais l'HDV a déjà été repris dans MariaDB : fichier laissé tel quel.");
            return 0;
        }
        plugin.getLogger().info("Ancienne base " + sqlite.getName() + " reprise dans MariaDB et vérifiée ligne par ligne : " + report.auctions()
            + " annonce(s), " + report.sold() + " vente(s), " + report.expired() + " invendu(s), " + report.wanted() + " recherche(s) ; "
            + report.converted() + " objet(s) convertis au format actuel, " + report.keptLegacy() + " gardé(s) à l'ancien format.");
        boolean deleted = true;
        for (String suffix : new String[]{"", "-wal", "-shm", "-journal"}) {
            File f = new File(sqlite.getParentFile(), sqlite.getName() + suffix);
            if (f.exists() && !f.delete()) {
                deleted = false;
            }
        }
        if (deleted) {
            plugin.getLogger().info("Ancienne base " + sqlite.getName() + " supprimée.");
        } else {
            plugin.getLogger().warning("Ancienne base " + sqlite.getName() + " pas supprimée : à retirer à la main (elle ne sera plus jamais relue).");
        }
        return report.auctionSequence();
    }

    public void close() {
        if (shared != null) {
            shared.close();
            shared = null;
        }
    }

    /** Vrai en mode réseau (base commune à plusieurs serveurs). */
    public boolean isShared() {
        return network;
    }

    /** Les opérations de l'HDV qui décident en base (réservation, mise, annulation, règlement). */
    public MariaAuctionDAO getSharedAuctions() {
        return mariaAuctions;
    }

    /** Annonces en cours, lues en mémoire. */
    public AuctionCache getAuctionCache() {
        return auctionCache;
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
