package org.Cry_Legende.sHAuctions.historique;

import org.Cry_Legende.sHAuctions.database.dao.SoldItemDAO;
import org.Cry_Legende.sHAuctions.model.SoldItem;
import org.Cry_Legende.sHAuctions.recherche.RechercheFloue;
import org.bukkit.ChatColor;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Toutes les ventes passées, en mémoire et sans leurs objets : ce qu'il faut pour les chercher (noms de l'objet, vendeur,
 * acheteur) et pour comparer les prix du même objet. La base est lue une fois en entier, ensuite seulement les ventes
 * nouvelles, juste avant chaque usage : rien n'est à prévenir quand une vente se fait.
 * <p>
 * Toutes les méthodes lisent la base : jamais sur le fil principal.
 */
public final class HistoriqueVentes {

    /** Lignes lues d'un coup. */
    private static final int LOT = 500;
    /** Deux ventes au même instant peuvent être validées dans le désordre : les derniers numéros sont relus à chaque fois. */
    private static final int RECOUVREMENT = 20;

    /** Une vente passée. cle : ce que donne la règle « même objet », null si l'objet est illisible. */
    private record Vente(long id, UUID vendeur, UUID acheteur, String cle, int quantite, double prix, long date,
                         RechercheFloue.Document objet, RechercheFloue.Document nomVendeur, RechercheFloue.Document nomAcheteur) {
    }

    /** Prix payé pour une pile du même objet (date en secondes). */
    public record PrixPasse(double prix, int quantite, long date) {
        public double unite() {
            return prix / Math.max(1, quantite);
        }
    }

    /** Un objet déjà lu : les mêmes objets reviennent souvent (fioles, clés). */
    private record Lu(String cle, int quantite, RechercheFloue.Document document) {
    }

    private final SoldItemDAO dao;
    private final Supplier<RechercheFloue> moteur;
    private final Function<ItemStack, RechercheFloue.Document> documents;
    private final Function<ItemStack, String> cles;
    private final Logger logger;
    // Dans l'ordre des numéros ; remplacée d'un bloc à chaque lecture
    private volatile List<Vente> ventes = List.of();

    /**
     * @param moteur    recherche réglée par recherche.yml
     * @param documents noms sous lesquels un objet se cherche
     * @param cles      clé d'un objet pour comparer ses prix
     */
    public HistoriqueVentes(SoldItemDAO dao, Supplier<RechercheFloue> moteur, Function<ItemStack, RechercheFloue.Document> documents,
                            Function<ItemStack, String> cles, Logger logger) {
        this.dao = dao;
        this.moteur = moteur;
        this.documents = documents;
        this.cles = cles;
        this.logger = logger;
    }

    /** Lit les ventes nouvelles (toutes, la première fois). Base injoignable : ce qui est déjà connu reste utilisable. */
    public synchronized void actualiser() {
        long debut = System.nanoTime();
        List<Vente> connues = ventes;
        long dernier = connues.isEmpty() ? 0 : connues.getLast().id();
        long depuis = Math.max(0, dernier - RECOUVREMENT);
        Set<Long> deja = new HashSet<>();
        for (int i = connues.size() - 1; i >= 0 && connues.get(i).id() > depuis; i--) {
            deja.add(connues.get(i).id());
        }
        List<Vente> nouvelles = new ArrayList<>();
        Map<String, Lu> lus = new HashMap<>();
        Map<String, RechercheFloue.Document> pseudos = new HashMap<>();
        while (true) {
            List<SoldItem> lignes = dao.getSalesAfter(depuis, LOT);
            if (lignes == null || lignes.isEmpty()) {
                break;
            }
            for (SoldItem ligne : lignes) {
                depuis = ligne.getId();
                if (!deja.contains(depuis)) {
                    nouvelles.add(vente(ligne, lus, pseudos));
                }
            }
            if (lignes.size() < LOT) {
                break;
            }
        }
        if (nouvelles.isEmpty()) {
            return;
        }
        List<Vente> toutes = new ArrayList<>(connues.size() + nouvelles.size());
        toutes.addAll(connues);
        toutes.addAll(nouvelles);
        toutes.sort(Comparator.comparingLong(Vente::id));
        ventes = List.copyOf(toutes);
        if (connues.isEmpty()) {
            logger.info("Historique : " + toutes.size() + " vente(s) prêtes pour la recherche en " + (System.nanoTime() - debut) / 1_000_000 + " ms.");
        }
    }

    /** Règles de recherche ou d'objets relues, noms du jeu refaits : tout est relu au prochain usage. */
    public synchronized void oublier() {
        ventes = List.of();
    }

    private Vente vente(SoldItem ligne, Map<String, Lu> lus, Map<String, RechercheFloue.Document> pseudos) {
        // le nom gardé avec la vente compte aussi : c'est lui qui sert quand l'objet ne se lit pas
        Lu lu = lus.computeIfAbsent(ligne.getItemNameDisplay() + '\n' + ligne.getItemSerialized(), k -> lire(ligne));
        return new Vente(ligne.getId(), ligne.getSellerUuid(), ligne.getBuyerUuid(), lu.cle(), lu.quantite(), ligne.getPrice(),
            ligne.getSoldTimestamp(), lu.document(), pseudo(ligne.getSellerName(), pseudos), pseudo(ligne.getBuyerName(), pseudos));
    }

    private Lu lire(SoldItem ligne) {
        try {
            ItemStack objet = ligne.getItemStack();
            if (objet != null && !objet.isEmpty()) {
                return new Lu(cles.apply(objet), objet.getAmount(), documents.apply(objet));
            }
        } catch (RuntimeException e) {
            logger.warning("Vente passée #" + ligne.getId() + " : objet non reconnu (" + e + "), elle ne se cherche que par son nom.");
        }
        String nom = ligne.getItemNameDisplay() == null ? "" : ChatColor.stripColor(ligne.getItemNameDisplay());
        return new Lu(null, 1, moteur.get().document(nom, List.of(), List.of()));
    }

    private RechercheFloue.Document pseudo(String nom, Map<String, RechercheFloue.Document> pseudos) {
        return pseudos.computeIfAbsent(String.valueOf(nom), n -> moteur.get().document(null, List.of(n), List.of()));
    }

    /**
     * Numéros des ventes qui répondent au texte : les plus proches d'abord, puis dans l'ordre de l'historique.
     *
     * @param joueur        null : toutes les ventes ; sinon celles qu'il a faites et ses achats, son propre pseudo ne comptant pas
     * @param recentesAvant ordre de l'historique
     */
    public List<Long> rechercher(String texte, UUID joueur, boolean recentesAvant) {
        actualiser();
        List<Vente> toutes = ventes;
        List<Vente> siennes = new ArrayList<>();
        for (int i = 0; i < toutes.size(); i++) {
            Vente v = toutes.get(recentesAvant ? toutes.size() - 1 - i : i);
            if (joueur == null || joueur.equals(v.vendeur()) || joueur.equals(v.acheteur())) {
                siennes.add(v);
            }
        }
        return moteur.get().classer(texte, siennes, v -> {
            RechercheFloue.Document d = v.objet();
            if (!v.vendeur().equals(joueur)) {
                d = d.avec(v.nomVendeur());
            }
            return v.acheteur().equals(joueur) ? d : d.avec(v.nomAcheteur());
        }, 0).trouves().stream().map(Vente::id).toList();
    }

    /** Les dernières ventes du même objet, de la plus récente à la plus ancienne. */
    public List<PrixPasse> dernieres(String cle, int nombre) {
        actualiser();
        List<Vente> toutes = ventes;
        List<PrixPasse> dernieres = new ArrayList<>();
        for (int i = toutes.size() - 1; i >= 0 && dernieres.size() < nombre; i--) {
            Vente v = toutes.get(i);
            if (cle.equals(v.cle())) {
                dernieres.add(new PrixPasse(v.prix(), v.quantite(), v.date()));
            }
        }
        return dernieres;
    }
}
