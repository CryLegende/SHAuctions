package org.Cry_Legende.sHAuctions.recherche;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.Cry_Legende.sHAuctions.FichierConfig;
import org.Cry_Legende.sHAuctions.config.ConfigLoadException;
import org.bukkit.Material;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Ce que la recherche de l'historique connaît d'un objet : le nom qu'on lui voit, ses noms français et anglais du jeu, son
 * identifiant, ses enchantements (ceux d'un livre compris), sa potion, la créature d'un spawner et ses lignes de
 * description. Le texte tapé est comparé par {@link RechercheFloue}, réglée par recherche.yml. Utilisable de tout fil.
 */
public final class RechercheObjets {

    private static final String FICHIER = "recherche.yml";
    private static final PlainTextComponentSerializer TEXTE = PlainTextComponentSerializer.plainText();

    /** Le moteur, les noms du jeu et le document de chaque objet du jeu sans nom ni description. */
    private record Reglage(RechercheFloue moteur, NomsObjets francais, NomsObjets anglais,
                           AtomicReferenceArray<RechercheFloue.Document> materiaux) {
    }

    private final JavaPlugin plugin;
    private volatile Reglage reglage;

    public RechercheObjets(JavaPlugin plugin) {
        this.plugin = plugin;
        try {
            FichiersDuJeu.preparer(plugin);
        } catch (IOException e) {
            plugin.getLogger().warning("Fichiers du jeu (assets/) non préparés : " + e.getMessage());
        }
        YamlConfiguration recherche;
        try {
            recherche = lire();
        } catch (ConfigLoadException e) {
            plugin.getLogger().severe(FICHIER + " illisible (" + e.getMessage() + ") : réglages du jar utilisés, fichier non modifié.");
            recherche = duJar();
        }
        regler(recherche);
    }

    /** Lit recherche.yml sans rien changer ; les synonymes d'exemple du jar ne sont jamais ajoutés à ceux du serveur. */
    public YamlConfiguration lire() throws ConfigLoadException {
        try {
            return FichierConfig.charger(plugin, FICHIER, "synonymes");
        } catch (InvalidConfigurationException e) {
            throw new ConfigLoadException(FICHIER, e.getCause() instanceof InvalidConfigurationException c ? c : e);
        } catch (IOException e) {
            throw new ConfigLoadException(FICHIER, e);
        }
    }

    private YamlConfiguration duJar() {
        YamlConfiguration y = new YamlConfiguration();
        try (InputStream in = plugin.getResource(FICHIER)) {
            if (in != null) {
                y.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().warning(FICHIER + " du jar illisible : " + e.getMessage());
        }
        return y;
    }

    /** Met en place recherche.yml et les noms du jeu ; les documents déjà faits avec l'ancien réglage ne valent plus rien. */
    public void regler(YamlConfiguration recherche) {
        mettre(RechercheFloue.lire(recherche));
    }

    private void mettre(RechercheFloue moteur) {
        reglage = new Reglage(moteur, noms("noms.yml"), noms("noms-anglais.yml"), new AtomicReferenceArray<>(Material.values().length));
    }

    private NomsObjets noms(String fichier) {
        try (Reader lecteur = Files.newBufferedReader(FichiersDuJeu.dossier(plugin).resolve(fichier), StandardCharsets.UTF_8)) {
            return NomsObjets.charger(lecteur);
        } catch (IOException | IllegalArgumentException e) {
            plugin.getLogger().warning("assets/" + fichier + " illisible (" + e.getMessage() + ") : la recherche ne connaît que les identifiants.");
            return NomsObjets.charger(new StringReader(""));
        }
    }

    /**
     * Le serveur a changé de version du jeu : noms de assets/ refaits puis relus. Hors du fil principal (téléchargement).
     *
     * @return vrai si les noms ont changé (les documents déjà faits sont à refaire)
     */
    public boolean mettreAJour() {
        if (!FichiersDuJeu.aRefaire(plugin)) {
            return false;
        }
        String version = FichiersDuJeu.versionDuServeur();
        plugin.getLogger().info("Fichiers du jeu : passage à la version " + version + ", noms refaits en arrière-plan.");
        try {
            FichiersDuJeu.refaire(plugin);
        } catch (IOException | InterruptedException | RuntimeException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            plugin.getLogger().warning("Fichiers du jeu " + version + " non refaits (" + e.getMessage()
                + ") : ceux d'avant restent, nouvel essai au prochain démarrage.");
            return false;
        }
        mettre(reglage.moteur());
        plugin.getLogger().info("Fichiers du jeu " + version + " en place.");
        return true;
    }

    public RechercheFloue moteur() {
        return reglage.moteur();
    }

    /** Un nom de joueur, cherché après les noms d'objets. */
    public RechercheFloue.Document pseudo(String nom) {
        return reglage.moteur().document(null, List.of(nom), List.of());
    }

    /** Tous les noms d'un objet : celui qu'on lui voit en premier, puis ceux du jeu, enfin sa description. */
    public RechercheFloue.Document document(ItemStack objet) {
        Reglage r = reglage;
        Material type = objet.getType();
        RechercheFloue.Document base = r.materiaux().get(type.ordinal());
        if (base == null) {
            String id = type.getKey().getKey();
            String fr = r.francais().objet(id);
            List<String> autres = new ArrayList<>(2);
            autres.add(id);
            ajouter(autres, r.anglais().objet(id));
            base = r.moteur().document(fr != null ? fr : id, autres, List.of());
            r.materiaux().set(type.ordinal(), base);
        }
        if (!objet.hasItemMeta()) {
            return base;
        }
        ItemMeta m = objet.getItemMeta();
        String nom = m.hasDisplayName() ? TEXTE.serialize(m.displayName()) : m.hasItemName() ? TEXTE.serialize(m.itemName()) : null;
        List<String> autres = new ArrayList<>();
        for (Enchantment e : m.getEnchants().keySet()) {
            enchantement(r, e, autres);
        }
        if (m instanceof EnchantmentStorageMeta livre) {
            for (Enchantment e : livre.getStoredEnchants().keySet()) {
                enchantement(r, e, autres);
            }
        }
        if (m instanceof PotionMeta potion && potion.getBasePotionType() != null) {
            String genre = type.getKey().getKey();
            String effet = potion.getBasePotionType().getKey().getKey().replaceFirst("^(strong|long)_", "");
            autres.add(effet);
            ajouter(autres, r.francais().potion(genre, effet));
            ajouter(autres, r.anglais().potion(genre, effet));
        }
        if ((type == Material.SPAWNER || type == Material.TRIAL_SPAWNER) && m instanceof BlockStateMeta bloc && bloc.hasBlockState()
            && bloc.getBlockState() instanceof CreatureSpawner spawner && spawner.getSpawnedType() != null) {
            String creature = spawner.getSpawnedType().getKey().getKey();
            autres.add(creature);
            ajouter(autres, r.francais().creature(creature));
            ajouter(autres, r.anglais().creature(creature));
        }
        List<String> lignes = new ArrayList<>();
        List<Component> lore = m.lore();
        if (lore != null) {
            for (Component l : lore) {
                lignes.add(TEXTE.serialize(l));
            }
        }
        if (nom == null && autres.isEmpty() && lignes.isEmpty()) {
            return base;
        }
        RechercheFloue.Document propre = r.moteur().document(nom, autres, lignes);
        // un objet renommé se cherche d'abord par son nom, son nom du jeu ne vient qu'après
        return nom != null ? propre.avec(base.secondaire()) : base.avec(propre);
    }

    private static void enchantement(Reglage r, Enchantment e, List<String> autres) {
        String id = e.getKey().getKey();
        autres.add(id);
        ajouter(autres, r.francais().enchantement(id));
        ajouter(autres, r.anglais().enchantement(id));
    }

    private static void ajouter(List<String> noms, String nom) {
        if (nom != null) {
            noms.add(nom);
        }
    }
}
