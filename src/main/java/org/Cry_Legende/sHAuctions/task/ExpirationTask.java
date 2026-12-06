package org.Cry_Legende.sHAuctions.task;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.database.AuctionCache;
import org.Cry_Legende.sHAuctions.database.dao.ExpiredItemDAO;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Échéances de l'HDV. Chaque seconde, sur le fil principal, la tâche compare l'heure à la fin la plus proche des annonces
 * en mémoire : rien d'autre. Quand une annonce est finie, ou toutes les {@code tasks.expiration_check_interval_seconds}
 * au plus tard, un passage est lancé hors du fil principal : règlement en base des annonces finies (enchère remportée,
 * vente invendue), puis, au passage complet, purge des vieux invendus. Un seul passage à la fois ; en mode réseau,
 * seul le serveur meneur règle.
 * <p>
 * Chaque passage complet (sur tous les serveurs) relit aussi toutes les annonces en mémoire, comme un passage qui laisse
 * en mémoire une annonce finie : une relecture manquée (base indisponible un instant, message réseau perdu) ne laisse
 * jamais une annonce fantôme dans les menus et les limites, ni un passage relancé toutes les 5 s.
 */
public class ExpirationTask extends BukkitRunnable {

    /** Écart minimal entre deux passages déclenchés par une fin d'annonce (une annonce qui n'a pas pu être réglée attend). */
    private static final long ECART_MIN_SECONDES = 5;

    private final SHAuctions plugin;
    private final long intervalSeconds;
    private final AtomicBoolean enCours = new AtomicBoolean();
    private long prochainComplet;
    private long dernier;

    public ExpirationTask(SHAuctions plugin, long intervalSeconds) {
        this.plugin = plugin;
        this.intervalSeconds = intervalSeconds;
        this.prochainComplet = System.currentTimeMillis() / 1000L + 50;
    }

    @Override
    public void run() {
        if (enCours.get()) {
            return;
        }
        long now = System.currentTimeMillis() / 1000L;
        boolean owner = plugin.isExpiryOwner();
        AuctionCache cache = plugin.getDatabaseManager().getAuctionCache();
        boolean complet = now >= prochainComplet;
        boolean finie = owner && cache.nextExpiry() <= now && now - dernier >= ECART_MIN_SECONDES;
        if (!complet && !finie) {
            return;
        }
        dernier = now;
        if (complet) {
            prochainComplet = now + intervalSeconds;
        }
        enCours.set(true);
        plugin.getFils().flux(() -> {
            try {
                if (owner) {
                    plugin.getAuctionManager().processExpiredAuctions();
                    if (complet) {
                        cleanup();
                    }
                }
                if (complet || cache.nextExpiry() <= System.currentTimeMillis() / 1000L) {
                    cache.reloadAll();
                }
            } finally {
                enCours.set(false);
            }
        });
    }

    /**
     * Purge des invendus : {@code expired_items.cleanup_after_seconds} (-1 = jamais, 0 = seulement ceux déjà récupérés).
     * Un objet d'enchère gagnée ou retiré par le staff n'est jamais détruit tant qu'il n'est pas récupéré.
     */
    private void cleanup() {
        long delay = plugin.getConfigManager().getLong("expired_items.cleanup_after_seconds", 2592000L);
        if (delay == -1) {
            return;
        }
        ExpiredItemDAO dao = plugin.getDatabaseManager().getExpiredItemDAO();
        int cleaned = delay == 0 ? dao.clearExpiredItems(0, true)
            : dao.clearExpiredItems(System.currentTimeMillis() / 1000L - delay, false);
        if (cleaned > 0) {
            plugin.getLogger().info("Invendus purgés : " + cleaned + " (récupérés, ou non récupérés depuis plus de " + delay + " s).");
        }
    }
}
