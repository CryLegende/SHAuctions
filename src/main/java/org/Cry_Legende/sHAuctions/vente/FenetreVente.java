package org.Cry_Legende.sHAuctions.vente;

import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import net.kyori.adventure.text.Component;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.ConfigManager;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.dialog.DialogManager;
import org.Cry_Legende.sHAuctions.dialog.Fenetre;
import org.Cry_Legende.sHAuctions.historique.HistoriqueVentes;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.Cry_Legende.sHAuctions.util.PriceFormatterUtil;
import org.Cry_Legende.sHAuctions.util.TimeUtil;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Fenêtre de mise en vente de l'objet en main ({@code /hdv sell} sans prix, ou le bouton de {@code /hdv}) : le prix le plus
 * bas du même objet chez les autres vendeurs, ses dernières ventes, puis le prix et la durée. La mise en vente elle-même est
 * celle de {@code /hdv sell <prix>}, avec toutes ses vérifications. Les prix se cherchent hors du fil principal. Un client sans
 * dialogue les lit dans le chat, avec la commande à taper.
 */
public final class FenetreVente {

    private static final String CHAMP_PRIX = "prix";
    private static final String CHAMP_DUREE = "duree";

    private final SHAuctions plugin;

    public FenetreVente(SHAuctions plugin) {
        this.plugin = plugin;
    }

    /** Le même objet ailleurs : l'annonce la moins chère à l'unité (null s'il n'y en a pas) et les dernières ventes. */
    private record Marche(AuctionItem moinsCher, List<HistoriqueVentes.PrixPasse> dernieres) {
    }

    /** Ce que le joueur met en vente, et ce qu'il a déjà rempli. */
    private record Saisie(ItemStack objet, Marche marche, String prix, long duree) {
    }

    /** Fil principal. */
    public void ouvrir(Player vendeur) {
        MessageManager messages = plugin.getMessageManager();
        if (!vendeur.hasPermission("shauctions.sell")) {
            messages.sendMessage(vendeur, "no_permission");
            return;
        }
        ItemStack objet = vendeur.getInventory().getItemInMainHand().clone();
        if (!plugin.getAuctionManager().canListSale(vendeur, objet)) {
            return;
        }
        long duree = plugin.getConfigManager().getLong("auction_limits.default_duration_seconds", 86400);
        plugin.getFils().flux(() -> {
            Marche marche = marche(vendeur.getUniqueId(), objet);
            plugin.getFils().plusTard(() -> {
                if (vendeur.isOnline() && enMain(vendeur, objet)) {
                    montrer(vendeur, new Saisie(objet, marche, "", duree), null);
                }
            });
        });
    }

    private Marche marche(UUID vendeur, ItemStack objet) {
        try {
            String cle = plugin.getMemeObjet().cle(objet);
            AuctionItem moinsCher = null;
            for (AuctionItem annonce : plugin.getDatabaseManager().getAuctionDAO().getAllActiveAuctions()) {
                ItemStack autre = annonce.getItemStack();
                if (autre != null && autre.getType() == objet.getType() && !annonce.getSellerUuid().equals(vendeur)
                    && (moinsCher == null || annonce.getUnitPrice() < moinsCher.getUnitPrice()) && cle.equals(plugin.getMemeObjet().cle(autre))) {
                    moinsCher = annonce;
                }
            }
            int nombre = Math.max(0, plugin.getConfigManager().getInt("fenetre-vente.dernieres-ventes", 3));
            return new Marche(moinsCher, plugin.getHistorique().dernieres(cle, nombre));
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Prix du même objet non trouvés pour " + objet.getType(), e);
            return null;
        }
    }

    /** L'objet montré par la fenêtre est toujours celui de la main, en même quantité. */
    private boolean enMain(Player vendeur, ItemStack objet) {
        if (vendeur.getInventory().getItemInMainHand().equals(objet)) {
            return true;
        }
        plugin.getBlindness().close(vendeur);
        plugin.getMessageManager().refuse(vendeur, "vente_objet_change", Map.of());
        return false;
    }

    // ------------------------------------------------------------------ affichage

    private void montrer(Player vendeur, Saisie saisie, Component erreur) {
        MessageManager messages = plugin.getMessageManager();
        ItemStack objet = saisie.objet();
        Map<String, Component> v = new HashMap<>();
        v.put("quantite", MessageManager.text(PriceFormatterUtil.french(objet.getAmount())));
        v.put("objet", objet.effectiveName());
        v.put("monnaie", MessageManager.text(plugin.getEconomyProvider().getCurrencySymbol()));
        List<Component> marche = lignes(saisie, v);

        List<List<Component>> blocs = new ArrayList<>();
        blocs.add(messages.renderedList("dialogues.vente.titre", v));
        blocs.add(marche);
        if (erreur != null) {
            blocs.add(List.of(erreur));
        }
        List<DialogInput> champs = new ArrayList<>();
        champs.add(DialogInput.text(CHAMP_PRIX, messages.rendered(pluriel("dialogues.vente.champ-prix", objet), v)).width(Fenetre.LARGEUR)
            .maxLength(32).initial(saisie.prix()).build());
        List<SingleOptionDialogInput.OptionEntry> durees = new ArrayList<>();
        for (long duree : durees()) {
            durees.add(SingleOptionDialogInput.OptionEntry.create(String.valueOf(duree), MessageManager.text(TimeUtil.words(duree)), duree == saisie.duree()));
        }
        if (durees.size() > 1) {
            champs.add(DialogInput.singleOption(CHAMP_DUREE, messages.rendered("dialogues.vente.champ-duree", v), durees).width(Fenetre.LARGEUR).build());
        }
        if (Fenetre.afficher(plugin, vendeur, blocs, champs, messages.rendered("dialogues.vente.valider", v),
            (joueur, reponse) -> valider(joueur, saisie, reponse), messages.rendered("dialogues.vente.annuler", v), null)) {
            return;
        }
        // client sans dialogue : les prix dans le chat, puis la commande
        vendeur.closeInventory();
        vendeur.sendMessage(messages.rendered("vente_prix_titre", v));
        marche.forEach(vendeur::sendMessage);
        messages.sendMessage(vendeur, "sell_usage");
    }

    /** Le prix le plus bas et les dernières ventes du même objet, à l'unité ; ce qui n'existe pas est dit. */
    private List<Component> lignes(Saisie saisie, Map<String, Component> v) {
        MessageManager messages = plugin.getMessageManager();
        List<Component> lignes = new ArrayList<>();
        Marche marche = saisie.marche();
        if (marche == null) {
            return List.of(messages.rendered("dialogues.vente.prix-inconnus", v));
        }
        AuctionItem moinsCher = marche.moinsCher();
        if (moinsCher == null) {
            lignes.add(messages.rendered("dialogues.vente.plus-bas-aucun", v));
        } else {
            double unite = moinsCher.getUnitPrice();
            Map<String, Component> valeurs = new HashMap<>(v);
            valeurs.put("unite", MessageManager.text(PriceFormatterUtil.french(unite)));
            valeurs.put("total", MessageManager.text(PriceFormatterUtil.french(Math.rint(unite * saisie.objet().getAmount()))));
            lignes.add(messages.rendered(pluriel("dialogues.vente.plus-bas", saisie.objet()), valeurs));
        }
        if (marche.dernieres().isEmpty()) {
            if (plugin.getConfigManager().getInt("fenetre-vente.dernieres-ventes", 3) > 0) {
                lignes.add(messages.rendered("dialogues.vente.dernieres-aucune", v));
            }
            return lignes;
        }
        lignes.add(messages.rendered("dialogues.vente.dernieres", v));
        for (HistoriqueVentes.PrixPasse vente : marche.dernieres()) {
            Map<String, Component> valeurs = new HashMap<>(v);
            valeurs.put("unite", MessageManager.text(PriceFormatterUtil.french(vente.unite())));
            valeurs.put("prix", MessageManager.text(PriceFormatterUtil.french(vente.prix())));
            valeurs.put("vendus", MessageManager.text(PriceFormatterUtil.french(vente.quantite())));
            valeurs.put("age", MessageManager.text(TimeUtil.ago(vente.date())));
            lignes.add(messages.rendered(vente.quantite() == 1 ? "dialogues.vente.derniere-un" : "dialogues.vente.derniere", valeurs));
        }
        return lignes;
    }

    /** Clé au singulier (« -un ») quand un seul objet est en main. */
    private static String pluriel(String cle, ItemStack objet) {
        return objet.getAmount() == 1 ? cle + "-un" : cle;
    }

    /** Durées proposées, dans l'ordre : celles de la config que les limites acceptent, et la durée par défaut. */
    private List<Long> durees() {
        ConfigManager config = plugin.getConfigManager();
        long minimum = config.getLong("auction_limits.min_duration_seconds", 3600);
        long maximum = config.getLong("auction_limits.max_duration_seconds", 604800);
        TreeSet<Long> durees = new TreeSet<>();
        durees.add(config.getLong("auction_limits.default_duration_seconds", 86400));
        for (String duree : config.getStringList("fenetre-vente.durees")) {
            durees.add(TimeUtil.parseDurationFlexible(duree));
        }
        durees.removeIf(duree -> duree < minimum || duree > maximum);
        return new ArrayList<>(durees);
    }

    // ------------------------------------------------------------------ validation

    private void valider(Player vendeur, Saisie saisie, DialogResponseView reponse) {
        if (!enMain(vendeur, saisie.objet())) {
            return;
        }
        String texte = lire(reponse, CHAMP_PRIX);
        long duree = saisie.duree();
        String choisie = lire(reponse, CHAMP_DUREE);
        for (long proposee : durees()) {
            if (choisie.equals(String.valueOf(proposee))) {
                duree = proposee;
            }
        }
        Double prix = DialogManager.parseAmount(texte);
        ConfigManager config = plugin.getConfigManager();
        double minimum = config.getDouble("auction_limits.min_price", 0.01);
        double maximum = config.getDouble("auction_limits.max_price", 0);
        if (prix == null || prix < minimum || maximum > 0 && prix > maximum) {
            String cle = prix == null ? "dialogues.vente.erreur-prix" : maximum > 0 ? "dialogues.vente.erreur-limites" : "dialogues.vente.erreur-minimum";
            config.play(vendeur, config.getString("misc.sound_refus"));
            montrer(vendeur, new Saisie(saisie.objet(), saisie.marche(), texte, duree), plugin.getMessageManager().rendered(cle, Map.of(
                "min", MessageManager.text(PriceFormatterUtil.french(minimum)), "max", MessageManager.text(PriceFormatterUtil.french(maximum)),
                "monnaie", MessageManager.text(plugin.getEconomyProvider().getCurrencySymbol()))));
            return;
        }
        plugin.getBlindness().close(vendeur);
        plugin.getAuctionManager().createAuction(vendeur, vendeur.getInventory().getItemInMainHand(), prix, duree);
    }

    private static String lire(DialogResponseView reponse, String champ) {
        String texte = reponse.getText(champ);
        return texte == null ? "" : texte.trim();
    }
}
