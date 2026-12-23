package org.Cry_Legende.sHAuctions.dialog;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickCallback;
import org.Cry_Legende.sHAuctions.DialogBlindness;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.logging.Level;

/**
 * Une fenêtre de saisie de l'HDV (dialogue natif, clients 1.21.6 et plus) : des lignes de texte, des champs, un bouton pour
 * valider et un pour annuler. Le clic, à usage unique, revient sur le fil principal.
 */
public final class Fenetre {

    public static final int LARGEUR = 300;
    private static final int BOUTON = 150;

    private Fenetre() {
    }

    /**
     * Affiche la fenêtre. L'action d'un bouton doit toujours finir par autre chose à l'écran (fenêtre, menu) ou par
     * {@link DialogBlindness#close}.
     *
     * @param blocs   paragraphes de texte, chacun fait de ses lignes : le client écarte les paragraphes, pas les lignes
     * @param annuler ce qui suit « Annuler » et Échap, null pour simplement fermer
     * @return faux si ce joueur ne peut pas la recevoir (client trop ancien, dialogues coupés) : rien n'est affiché
     */
    public static boolean afficher(SHAuctions plugin, Player joueur, List<List<Component>> blocs, List<DialogInput> champs, Component libelleValider,
                                   BiConsumer<Player, DialogResponseView> valider, Component libelleAnnuler, Runnable annuler) {
        DialogManager dialogues = plugin.getDialogManager();
        if (dialogues == null || !dialogues.supports(joueur)) {
            return false;
        }
        try {
            List<DialogBody> corps = new ArrayList<>();
            for (List<Component> lignes : blocs) {
                corps.add(DialogBody.plainMessage(Component.join(JoinConfiguration.newlines(), lignes), LARGEUR));
            }
            ActionButton oui = bouton(plugin, joueur.getUniqueId(), libelleValider, valider);
            ActionButton non = annuler == null ? ActionButton.builder(libelleAnnuler).width(BOUTON).action(DialogBlindness.closeAction()).build()
                : bouton(plugin, joueur.getUniqueId(), libelleAnnuler, (p, reponse) -> annuler.run());
            // gardée ouverte au clic : la fenêtre suivante (erreur de saisie) la remplace sans clignoter, sinon elle est fermée
            DialogBase base = DialogBlindness.stayOpen(DialogBase.builder(Component.empty())).canCloseWithEscape(true).body(corps)
                .inputs(champs).build();
            Dialog fenetre = Dialog.create(f -> f.empty().base(base).type(DialogType.confirmation(oui, non)));
            plugin.getChatInputManager().cancel(joueur.getUniqueId());
            joueur.closeInventory();
            plugin.getBlindness().show(joueur, fenetre);
            return true;
        } catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.WARNING, "Fenêtre impossible pour " + joueur.getName(), e);
            return false;
        }
    }

    private static ActionButton bouton(SHAuctions plugin, UUID joueur, Component libelle, BiConsumer<Player, DialogResponseView> action) {
        long validite = Math.max(10L, plugin.getConfigManager().getLong("dialogues.expiration-secondes", 300));
        ClickCallback.Options uneFois = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofSeconds(validite)).build();
        return ActionButton.builder(libelle).width(BOUTON).action(DialogAction.customClick((reponse, audience) ->
            plugin.getFils().plusTard(() -> {
                Player present = Bukkit.getPlayer(joueur);
                if (present != null) {
                    // la fenêtre reste affichée jusqu'à la suite : une autre fenêtre, un menu, ou sa fermeture par l'action
                    plugin.getBlindness().awaitReply(present);
                    action.accept(present, reponse);
                }
            }), uneFois)).build();
    }
}
