package org.Cry_Legende.sHAuctions.objet;

import org.Cry_Legende.socle.FichierConfig;
import org.Cry_Legende.sHAuctions.config.ConfigLoadException;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Quand deux objets sont le même pour comparer leurs prix : même matière, mêmes enchantements, mêmes données de plugin.
 * Les règles sont dans objets.yml, comme pour les shops joueurs : la première famille qui reconnaît un objet (une clé, un
 * spawner, un livre maison…) donne les valeurs qui font sa clé ; un autre objet est comparé à l'identique, sans la quantité ni
 * ce que « ignorer-partout » écarte (usure, nom, description). Utilisable de tout fil.
 */
public final class MemeObjet {

    private static final String FICHIER = "objets.yml";

    /**
     * Une famille : à quoi on la reconnaît (identifiants d'objet, chemins et valeurs attendues, « * » pour « présent ») et les
     * chemins qui font l'objet. « anciens » donne, pour un chemin, celui où l'ancienne forme du même objet range la même valeur.
     */
    private record Famille(String id, Set<String> materiaux, Map<String, String> conditions, List<String> identite,
                           Map<String, String> anciens) {

        boolean reconnait(FaitsObjet faits) {
            if (!materiaux.isEmpty() && !materiaux.contains(faits.materiau())) {
                return false;
            }
            for (Map.Entry<String, String> condition : conditions.entrySet()) {
                String valeur = valeur(faits, condition.getKey());
                if (valeur == null || !condition.getValue().equals("*") && !condition.getValue().equals(valeur)) {
                    return false;
                }
            }
            return true;
        }

        String valeur(FaitsObjet faits, String chemin) {
            String valeur = faits.valeur(chemin);
            return valeur == null && anciens.containsKey(chemin) ? faits.valeur(anciens.get(chemin)) : valeur;
        }
    }

    /** Les règles d'un objets.yml lu en entier. */
    public static final class Regles {
        private final List<Famille> familles;
        private final Set<String> ignorerPartout;
        private final List<Pattern> lignesIgnorees;

        private Regles(List<Famille> familles, Set<String> ignorerPartout, List<Pattern> lignesIgnorees) {
            this.familles = List.copyOf(familles);
            this.ignorerPartout = Set.copyOf(ignorerPartout);
            this.lignesIgnorees = List.copyOf(lignesIgnorees);
        }

        String cle(FaitsObjet objet) {
            FaitsObjet faits = objet.sansLignes(lignesIgnorees);
            for (Famille famille : familles) {
                if (famille.reconnait(faits)) {
                    StringBuilder cle = new StringBuilder(famille.id()).append('|').append(faits.materiau());
                    for (String chemin : famille.identite()) {
                        String valeur = famille.valeur(faits, chemin);
                        cle.append('|').append(valeur == null ? "" : valeur);
                    }
                    return cle.toString();
                }
            }
            return "exact|" + faits.materiau() + "|" + faits.empreinte(ignorerPartout);
        }
    }

    private final JavaPlugin plugin;
    private volatile Regles regles;

    public MemeObjet(JavaPlugin plugin) {
        this.plugin = plugin;
        try {
            regles = lire();
        } catch (ConfigLoadException e) {
            plugin.getLogger().severe(FICHIER + " illisible (" + e.getMessage() + ") : règles du jar utilisées, fichier non modifié.");
            try (InputStream in = plugin.getResource(FICHIER)) {
                regles = lire(new InputStreamReader(in, StandardCharsets.UTF_8));
            } catch (IOException | InvalidConfigurationException | RuntimeException jar) {
                regles = new Regles(List.of(), Set.of(), List.of());
            }
        }
    }

    /** Lit objets.yml sans rien changer aux règles en place. */
    public Regles lire() throws ConfigLoadException {
        try {
            // les familles sont au serveur : celles du jar n'y sont pas ajoutées, et une famille à lui n'est pas une option inconnue
            FichierConfig.charger(plugin, FICHIER, "familles");
            try (Reader lecteur = Files.newBufferedReader(new File(plugin.getDataFolder(), FICHIER).toPath(), StandardCharsets.UTF_8)) {
                return lire(lecteur);
            }
        } catch (InvalidConfigurationException e) {
            throw new ConfigLoadException(FICHIER, e.getCause() instanceof InvalidConfigurationException c ? c : e);
        } catch (IOException | IllegalArgumentException e) {
            throw new ConfigLoadException(FICHIER, e);
        }
    }

    public void regler(Regles nouvelles) {
        regles = nouvelles;
    }

    /** La clé d'un objet : deux objets de même clé se vendent au même prix à l'unité. */
    public String cle(ItemStack objet) {
        return regles.cle(FaitsObjet.depuis(Bukkit.getUnsafe().serializeItemAsJson(objet.asOne())));
    }

    /** Lève IllegalArgumentException avec la clé à corriger si une famille est incomplète. */
    static Regles lire(Reader lecteur) throws IOException, InvalidConfigurationException {
        YamlConfiguration fichier = new YamlConfiguration();
        // les chemins d'un objet peuvent contenir des points : ils ne coupent pas les clés du fichier
        fichier.options().pathSeparator('|');
        fichier.load(lecteur);
        List<Famille> familles = new ArrayList<>();
        ConfigurationSection section = fichier.getConfigurationSection("familles");
        if (section != null) {
            for (String id : section.getKeys(false)) {
                ConfigurationSection f = section.getConfigurationSection(id);
                if (f == null) {
                    throw new IllegalArgumentException("familles." + id + " : section attendue");
                }
                Set<String> materiaux = new LinkedHashSet<>();
                for (String m : f.getStringList("materiaux")) {
                    String nom = m.toLowerCase(Locale.ROOT);
                    materiaux.add(nom.contains(":") ? nom : "minecraft:" + nom);
                }
                Map<String, String> conditions = textes(f.getConfigurationSection("si"));
                List<String> identite = f.getStringList("identite");
                if (identite.isEmpty()) {
                    throw new IllegalArgumentException("familles." + id + ".identite : au moins un chemin");
                }
                if (conditions.isEmpty() && materiaux.isEmpty()) {
                    throw new IllegalArgumentException("familles." + id + " : il faut « si » ou « materiaux »");
                }
                familles.add(new Famille(id, materiaux, conditions, identite, textes(f.getConfigurationSection("anciens-chemins"))));
            }
        }
        List<Pattern> lignes = new ArrayList<>();
        for (String motif : fichier.getStringList("ignorer-lignes")) {
            try {
                lignes.add(Pattern.compile(motif));
            } catch (PatternSyntaxException e) {
                throw new IllegalArgumentException("ignorer-lignes : « " + motif + " » n'est pas une expression valable (" + e.getDescription() + ")");
            }
        }
        return new Regles(familles, new LinkedHashSet<>(fichier.getStringList("ignorer-partout")), lignes);
    }

    private static Map<String, String> textes(ConfigurationSection section) {
        Map<String, String> textes = new LinkedHashMap<>();
        if (section != null) {
            section.getValues(false).forEach((cle, valeur) -> textes.put(cle, String.valueOf(valeur)));
        }
        return textes;
    }
}
