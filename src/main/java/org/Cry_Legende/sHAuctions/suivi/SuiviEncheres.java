package org.Cry_Legende.sHAuctions.suivi;

import net.kyori.adventure.text.Component;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.database.AuctionCache;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.Cry_Legende.sHAuctions.util.TimeUtil;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Enchères suivies : un clic droit dans la page Enchères, et le joueur reçoit un message cliquable un peu avant la fin
 * (section encheres-suivies de config.yml), où qu'il soit sur le serveur. Hors ligne à ce moment-là, il le reçoit s'il se
 * connecte avant la fin. Un suivi tient d'un redémarrage à l'autre et s'oublie avec l'enchère.
 */
public final class SuiviEncheres {

    /** Un joueur qui vient d'arriver reçoit d'abord ses messages de connexion. */
    private static final long APRES_CONNEXION_MS = 5_000;

    private final SHAuctions plugin;
    private final SuivisDAO dao;
    private final ListeSuivis liste = new ListeSuivis();

    public SuiviEncheres(SHAuctions plugin) {
        this.plugin = plugin;
        this.dao = new SuivisDAO(plugin.getDatabaseManager());
    }

    /** Une action en base, hors du fil principal. */
    @FunctionalInterface
    private interface Ecriture {
        void faire() throws SQLException;
    }

    public void demarrer() {
        enregistrer(() -> dao.charger((enchere, joueur) -> liste.ajouter(joueur, enchere)));
        Bukkit.getScheduler().runTaskTimer(plugin, this::passer, 100L, 20L);
    }

    private void enregistrer(Ecriture ecriture) {
        plugin.getFils().flux(() -> {
            try {
                ecriture.faire();
            } catch (SQLException e) {
                plugin.getLogger().log(Level.WARNING, "Enchères suivies : base indisponible, elles sont oubliées au prochain redémarrage", e);
            }
        });
    }

    private long avertissement() {
        return Math.max(10, plugin.getConfigManager().getLong("encheres-suivies.avertissement-secondes", 120));
    }

    private boolean actif() {
        return plugin.getConfigManager().getBoolean("encheres-suivies.actif", true);
    }

    /** Vrai si ce joueur suit cette enchère ou peut la suivre : pas la sienne, et sa fin n'est pas déjà toute proche. */
    public boolean proposee(Player joueur, AuctionItem enchere) {
        return actif() && (liste.suit(joueur.getUniqueId(), enchere.getId())
            || !enchere.getSellerUuid().equals(joueur.getUniqueId())
            && enchere.getExpireTimestamp() - System.currentTimeMillis() / 1000L > avertissement());
    }

    /** Le staff annule une enchère d'un clic droit : il la suit avec Maj + clic droit. */
    public static boolean clicStaff(Player joueur) {
        return joueur.hasPermission("shauctions.cancel.others");
    }

    /** Lignes du menu pour {suivi} : comment suivre l'enchère, ou qu'elle l'est déjà (vide si rien à dire). */
    public List<String> lignes(Player joueur, AuctionItem enchere) {
        if (!proposee(joueur, enchere)) {
            return List.of();
        }
        boolean suivie = liste.suit(joueur.getUniqueId(), enchere.getId());
        MessageManager messages = plugin.getMessageManager();
        String clic = messages.getRaw(clicStaff(joueur) ? "suivi_clic_staff" : "suivi_clic", "Clic droit");
        List<String> lignes = new ArrayList<>();
        for (String ligne : messages.getRawList(suivie ? "suivi_lore_suivie" : "suivi_lore_suivre")) {
            lignes.add(MessageManager.translateColors(ligne.replace("%clic%", clic).replace("%duree%", TimeUtil.words(avertissement()))));
        }
        return lignes;
    }

    /**
     * Suit l'enchère, ou ne la suit plus.
     *
     * @return faux si rien n'a changé (le joueur a reçu la raison)
     */
    public boolean basculer(Player joueur, AuctionItem enchere) {
        UUID uuid = joueur.getUniqueId();
        long id = enchere.getId();
        int maximum = Math.max(1, plugin.getConfigManager().getInt("encheres-suivies.maximum", 10));
        switch (liste.basculer(uuid, id, maximum)) {
            case SUIVIE -> enregistrer(() -> dao.ajouter(id, uuid));
            case PLUS_SUIVIE -> enregistrer(() -> dao.retirer(id, uuid));
            case MAXIMUM -> {
                plugin.getMessageManager().refuse(joueur, "suivi_maximum", Map.of("max", String.valueOf(maximum)));
                return false;
            }
        }
        plugin.getConfigManager().play(joueur, plugin.getConfigManager().getString("misc.sound_click"));
        return true;
    }

    /** Chaque seconde, sur le fil principal, tout en mémoire : seulement les enchères que quelqu'un suit. */
    private void passer() {
        List<Long> encheres = liste.encheres();
        if (encheres.isEmpty() || !actif()) {
            return;
        }
        AuctionCache cache = plugin.getDatabaseManager().getAuctionCache();
        long maintenant = System.currentTimeMillis();
        for (long id : encheres) {
            AuctionItem enchere = cache.getAuctionById(id);
            if (enchere == null) {
                liste.oublier(id);
                enregistrer(() -> dao.oublier(id));
                continue;
            }
            long reste = enchere.getExpireTimestamp() - maintenant / 1000L;
            if (reste > avertissement()) {
                continue;
            }
            for (UUID uuid : liste.aPrevenir(id)) {
                Player joueur = Bukkit.getPlayer(uuid);
                if (joueur == null || maintenant - joueur.getLastLogin() < APRES_CONNEXION_MS) {
                    continue;
                }
                liste.prevenu(uuid, id);
                enregistrer(() -> dao.retirer(id, uuid));
                prevenir(joueur, enchere, reste);
            }
        }
    }

    private void prevenir(Player joueur, AuctionItem enchere, long reste) {
        MessageManager messages = plugin.getMessageManager();
        String cle = enchere.hasBid() && joueur.getUniqueId().equals(enchere.getHighestBidderUuid()) ? "suivi_fin_en_tete" : "suivi_fin";
        ItemStack objet = enchere.getItemStack();
        Component nom = objet == null ? MessageManager.text(messages.getRaw("objet-inconnu", "")) : objet.effectiveName();
        joueur.sendMessage(messages.clickable(cle, Map.of("item_name", nom, "temps", MessageManager.text(TimeUtil.words(reste))),
            "/hdv encheres " + enchere.getId(), cle + "_survol"));
        plugin.getConfigManager().play(joueur, plugin.getConfigManager().getString("misc.sound_on_follow_end"));
    }
}
