package org.Cry_Legende.sHAuctions.config;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.Cry_Legende.sHAuctions.FichierConfig;
import org.Cry_Legende.sHAuctions.NomsJeu;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;

public class ConfigManager {

    private final SHAuctions plugin;
    // Remplacé d'un bloc par le reload : les menus et les tâches gardent la référence du ConfigManager, pas de la config
    private volatile FileConfiguration config;
    private final File configFile;

    /** Listes faites d'entrées du serveur : les exemples du jar n'y sont jamais ajoutés. */
    private static final String[] CONTENUS = {"encheres-serveur.lots", "ventes-serveur.lots", "item_blacklist",
        "recherches.mots-interdits"};

    // Objets interdits à la vente, relus avec la config
    private volatile Set<Material> blacklist = Set.of();

    public ConfigManager(SHAuctions plugin) {
        this.plugin = plugin;
        this.configFile = new File(plugin.getDataFolder(), "config.yml");
        this.config = new YamlConfiguration();
    }

    /**
     * Lecture au démarrage. Un fichier illisible n'est jamais réécrit : le plugin tourne sur les valeurs du jar le
     * temps que le fichier soit corrigé.
     */
    public void load() {
        try {
            use(read());
        } catch (ConfigLoadException e) {
            plugin.getLogger().severe("config.yml illisible (" + e.getMessage() + ") : valeurs du jar utilisées, fichier non modifié.");
            YamlConfiguration fallback = new YamlConfiguration();
            attachDefaults(fallback);
            use(fallback);
        }
    }

    /**
     * Lit config.yml dans un objet à part, avec les valeurs du jar pour toute clé absente. Les options nouvelles du jar
     * sont ajoutées au fichier (texte et commentaires, rien d'autre ne change) ; un fichier illisible n'est pas touché.
     */
    public YamlConfiguration read() throws ConfigLoadException {
        if (!configFile.exists()) {
            plugin.getLogger().info("config.yml not found, created a default one.");
        }
        try {
            return FichierConfig.charger(plugin, "config.yml", CONTENUS);
        } catch (InvalidConfigurationException e) {
            throw new ConfigLoadException("config.yml", e.getCause() instanceof InvalidConfigurationException c ? c : e);
        } catch (IOException e) {
            throw new ConfigLoadException("config.yml", e);
        }
    }

    /** Remplace la configuration en mémoire par celle que {@link #read()} a validée. */
    public void apply(YamlConfiguration loaded) {
        use(loaded);
        plugin.getLogger().info("config.yml reloaded.");
    }

    private void use(FileConfiguration loaded) {
        Set<Material> lus = EnumSet.noneOf(Material.class);
        for (String name : loaded.getStringList("item_blacklist")) {
            Material material = NomsJeu.materiau(name, plugin.getLogger(), "config.yml, item_blacklist");
            if (material != null) {
                lus.add(material);
            }
        }
        this.blacklist = Collections.unmodifiableSet(lus);
        this.config = loaded;
    }

    /** Vrai si ce matériau est dans item_blacklist. */
    public boolean isBlacklisted(Material material) {
        return blacklist.contains(material);
    }

    private void attachDefaults(YamlConfiguration target) {
        try (InputStream in = plugin.getResource("config.yml")) {
            if (in != null) {
                target.setDefaults(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
            }
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "config.yml de référence illisible", e);
        }
    }

    public String getString(String path) {
        return config.getString(path, "");
    }

    public String getString(String path, String def) {
        return config.getString(path, def);
    }

    public int getInt(String path) {
        return config.getInt(path, 0);
    }

    public int getInt(String path, int def) {
        return config.getInt(path, def);
    }

    public long getLong(String path) { // << NOUVELLE MÉTHODE
        return config.getLong(path, 0L);
    }

    public long getLong(String path, long def) { // << NOUVELLE MÉTHODE
        return config.getLong(path, def);
    }

    public double getDouble(String path) {
        return config.getDouble(path, 0.0);
    }

    public double getDouble(String path, double def) {
        return config.getDouble(path, def);
    }

    public boolean getBoolean(String path) {
        return config.getBoolean(path, false);
    }

    public boolean getBoolean(String path, boolean def) {
        return config.getBoolean(path, def);
    }

    public List<String> getStringList(String path) {
        return config.getStringList(path);
    }

    public List<String> getStringList(String path, List<String> def) {
        List<String> list = config.getStringList(path);
        return list.isEmpty() && !config.contains(path) ? def : list;
    }

    public Material getMaterial(String path, Material def) {
        String materialName = getString(path);
        if (materialName == null || materialName.isEmpty()) {
            return def;
        }
        Material material = NomsJeu.materiau(materialName, plugin.getLogger(), "config.yml, " + path);
        return material == null ? def : material;
    }

    public FileConfiguration getRawConfig() {
        return config;
    }

    /**
     * Joue un son de la config au joueur : NOM, ou NOM;volume;hauteur (NOM seul = volume et hauteur à 1, comme avant).
     * Vide ou none : aucun son.
     */
    public void play(Player player, String spec) {
        if (player == null || spec == null || spec.isBlank() || spec.trim().equalsIgnoreCase("none")) return;
        String[] parts = spec.split(";");
        Sound sound = sound(parts[0]);
        if (sound == null) {
            plugin.getLogger().warning("Invalid sound name in config: " + spec);
            return;
        }
        float volume = 1.0f;
        float pitch = 1.0f;
        try {
            if (parts.length > 1) volume = Float.parseFloat(parts[1].trim());
            if (parts.length > 2) pitch = Float.parseFloat(parts[2].trim());
        } catch (NumberFormatException e) {
            plugin.getLogger().warning("Invalid sound volume or pitch in config: " + spec);
            return;
        }
        player.playSound(player.getLocation(), sound, volume, pitch);
    }

    /**
     * Son lu en config : ancien nom (ENTITY_PLAYER_LEVELUP) ou clé (minecraft:entity.player.levelup).
     *
     * @return le son, ou null s'il est inconnu
     */
    public static Sound sound(String raw) {
        return NomsJeu.chercher(RegistryAccess.registryAccess().getRegistry(RegistryKey.SOUND_EVENT), raw, null, null, "son");
    }
}