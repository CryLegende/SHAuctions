package org.Cry_Legende.sHAuctions.recherche;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.Reader;
import java.util.HashMap;
import java.util.Map;

/**
 * Noms du jeu dans une langue (assets/noms.yml en français, assets/noms-anglais.yml en anglais, livrés dans le jar et
 * générés depuis les fichiers du client) : objets et blocs, enchantements, effets, créatures, potions. La recherche dans
 * un coffre connaît ainsi les deux langues.
 */
final class NomsObjets {

    private final Map<String, Map<String, String>> tables;

    private NomsObjets(Map<String, Map<String, String>> tables) {
        this.tables = tables;
    }

    public static NomsObjets charger(Reader lecteur) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().pathSeparator('|');
        try {
            yaml.load(lecteur);
        } catch (Exception e) {
            throw new IllegalArgumentException("noms.yml illisible : " + e.getMessage(), e);
        }
        Map<String, Map<String, String>> tables = new HashMap<>();
        for (String section : yaml.getKeys(false)) {
            ConfigurationSection s = yaml.getConfigurationSection(section);
            if (s == null) {
                continue;
            }
            Map<String, String> table = new HashMap<>();
            for (String cle : s.getKeys(false)) {
                String valeur = s.getString(cle);
                if (valeur != null) {
                    table.put(cle, valeur);
                }
            }
            tables.put(section, Map.copyOf(table));
        }
        return new NomsObjets(Map.copyOf(tables));
    }

    private String lire(String table, String cle) {
        Map<String, String> t = this.tables.get(table);
        return t == null ? null : t.get(cle);
    }

    /** Nom d'un objet ou d'un bloc par son identifiant (« dirt »), ou null. */
    public String objet(String id) {
        return lire("objets", id);
    }

    public String enchantement(String id) {
        return lire("enchantements", id);
    }

    public String creature(String id) {
        return lire("creatures", id);
    }

    /** « potion », « splash_potion », « lingering_potion » ou « tipped_arrow » suivi du type de potion (« swiftness »). */
    public String potion(String genre, String type) {
        return lire("potions", genre + "." + type);
    }
}
