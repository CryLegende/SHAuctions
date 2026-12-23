package org.Cry_Legende.sHAuctions.historique;

import io.papermc.paper.registry.data.dialog.input.DialogInput;
import net.kyori.adventure.text.Component;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.dialog.Fenetre;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Saisie du texte à chercher dans l'historique : le résultat s'ouvre dans le même menu, avec la même portée. */
public final class FenetreRecherche {

    private static final String CHAMP = "texte";

    private FenetreRecherche() {
    }

    /**
     * Fil principal.
     *
     * @param joueur recherche personnelle : ses ventes et ses achats ; sans effet pour l'historique global
     * @param texte  recherche déjà affichée, null s'il n'y en a pas
     */
    public static void ouvrir(SHAuctions plugin, Player spectateur, boolean global, UUID joueur, String texte) {
        MessageManager messages = plugin.getMessageManager();
        List<List<Component>> blocs = List.of(messages.renderedList("dialogues.historique.titre", Map.of()),
            messages.renderedList(global ? "dialogues.historique.corps-global" : "dialogues.historique.corps", Map.of()));
        int longueur = longueur(plugin);
        String initial = texte == null ? "" : couper(plugin, texte);
        DialogInput champ = DialogInput.text(CHAMP, messages.rendered("dialogues.historique.champ", Map.of()))
            .width(Fenetre.LARGEUR).maxLength(longueur).initial(initial).build();
        boolean affichee = Fenetre.afficher(plugin, spectateur, blocs, List.of(champ), messages.rendered("dialogues.historique.valider", Map.of()),
            (p, reponse) -> {
                String saisie = reponse.getText(CHAMP);
                montrer(plugin, p, global, joueur, saisie == null || saisie.isBlank() ? null : saisie.trim());
            }, messages.rendered("dialogues.historique.annuler", Map.of()), () -> montrer(plugin, spectateur, global, joueur, texte));
        if (!affichee) {
            // client sans dialogue : la même recherche par la commande
            spectateur.closeInventory();
            messages.sendMessage(spectateur, "historique_recherche_commande", Map.of("commande", global ? "/hdv history global" : "/hdv history"));
        }
    }

    private static int longueur(SHAuctions plugin) {
        return Math.clamp(plugin.getConfigManager().getInt("recherche-historique.longueur-max", 40), 3, 100);
    }

    /** Le texte cherché, à la longueur de la fenêtre, qu'il vienne d'elle ou de la commande ; {@code null} : pas de recherche. */
    public static String couper(SHAuctions plugin, String texte) {
        return texte == null ? null : texte.substring(0, Math.min(texte.length(), longueur(plugin))).trim();
    }

    private static void montrer(SHAuctions plugin, Player spectateur, boolean global, UUID joueur, String texte) {
        plugin.getGuiManager().openSalesHistoryMenu(spectateur, 1, global, joueur, texte, true);
    }
}
