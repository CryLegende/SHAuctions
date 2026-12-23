package org.Cry_Legende.sHAuctions.hook;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.bukkit.OfflinePlayer;

/**
 * Placeholder %shauctions_absence% : les ventes faites pendant l'absence du joueur, en une ligne courte, vide s'il n'y en a
 * pas. Tout se lit en mémoire. Seule classe qui touche à PlaceholderAPI : jamais chargée sans lui.
 */
public final class PapiExpansion extends PlaceholderExpansion {

    private final SHAuctions plugin;

    private PapiExpansion(SHAuctions plugin) {
        this.plugin = plugin;
    }

    /**
     * Déclare les placeholders.
     *
     * @return ce qui les retire (à l'arrêt du plugin)
     */
    public static Runnable enable(SHAuctions plugin) {
        PapiExpansion expansion = new PapiExpansion(plugin);
        expansion.register();
        return expansion::unregister;
    }

    @Override
    public String getIdentifier() {
        return "shauctions";
    }

    @Override
    public String getAuthor() {
        return "Cry_Legende";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        if (!params.equalsIgnoreCase("absence")) {
            return null;
        }
        return player == null ? "" : plugin.getAuctionManager().offlineSales().line(player.getUniqueId());
    }
}
