package org.Cry_Legende.sHAuctions.config;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MessageManager {

    private final SHAuctions plugin;
    // Remplacés d'un bloc par le reload : les commandes et les menus gardent la référence du MessageManager
    private volatile FileConfiguration messagesConfig = new YamlConfiguration();
    private final File messagesFile;
    private volatile String prefix = "";

    // Pour les placeholders spécifiques aux messages (non ceux des items de GUI)
    private final Pattern placeholderPattern = Pattern.compile("%([^%]+)%");
    // Compilés une fois : translateColors est appelée pour chaque ligne de chaque menu
    private static final Pattern HEX_PATTERN = Pattern.compile("&#([A-Fa-f0-9]{6})");
    private static final Pattern LEGACY_HEX_PATTERN = Pattern.compile("&x(&[A-Fa-f0-9]){6}");


    public MessageManager(SHAuctions plugin) {
        this.plugin = plugin;
        this.messagesFile = new File(plugin.getDataFolder(), "messages.yml");
    }

    /**
     * Lecture au démarrage. Un fichier illisible n'est jamais réécrit : les messages du jar servent le temps que le
     * fichier soit corrigé.
     */
    public void loadMessages() {
        try {
            YamlConfiguration loaded = read();
            loaded.options().copyDefaults(true);
            try {
                loaded.save(messagesFile);
            } catch (IOException e) {
                plugin.getLogger().log(Level.SEVERE, "Could not save messages.yml after adding defaults", e);
            }
            apply(loaded);
        } catch (ConfigLoadException e) {
            plugin.getLogger().severe("messages.yml illisible (" + e.getMessage() + ") : messages du jar utilisés, fichier non modifié.");
            YamlConfiguration fallback = new YamlConfiguration();
            attachDefaults(fallback);
            apply(fallback);
        }
    }

    /** Lit messages.yml dans un objet à part, avec les valeurs du jar pour toute clé absente. Ne modifie rien. */
    public YamlConfiguration read() throws ConfigLoadException {
        if (!messagesFile.exists()) {
            plugin.saveResource("messages.yml", false);
            plugin.getLogger().info("messages.yml not found, created a default one.");
        }
        YamlConfiguration loaded = new YamlConfiguration();
        try {
            loaded.load(messagesFile);
        } catch (IOException | InvalidConfigurationException e) {
            throw new ConfigLoadException("messages.yml", e);
        }
        attachDefaults(loaded);
        return loaded;
    }

    /** Remplace les messages en mémoire par ceux que {@link #read()} a validés. */
    public void apply(YamlConfiguration loaded) {
        this.messagesConfig = loaded;
        this.prefix = translateColors(loaded.getString("plugin_prefix", "&8[&6SHAuctions&8] &r"));
    }

    private void attachDefaults(YamlConfiguration target) {
        try (InputStream in = plugin.getResource("messages.yml")) {
            if (in != null) {
                target.setDefaults(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
            }
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "messages.yml de référence illisible", e);
        }
    }

    public String getMessage(String key) {
        return getMessage(key, true, new HashMap<>());
    }

    public String getMessage(String key, boolean withPrefix) {
        return getMessage(key, withPrefix, new HashMap<>());
    }

    public String getMessage(String key, Map<String, String> placeholders) {
        return getMessage(key, true, placeholders);
    }

    public String getMessage(String key, boolean withPrefix, Map<String, String> placeholders) {
        String message = messagesConfig.getString(key);
        if (message == null || message.isEmpty()) {
            plugin.getLogger().warning("Missing message for key: " + key + " in messages.yml");
            return translateColors("&cMissing message: " + key);
        }

        // Remplacer les placeholders %placeholder%
        Matcher matcher = placeholderPattern.matcher(message);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String placeholderKey = matcher.group(1);
            String replacement = placeholders.getOrDefault(placeholderKey, "%" + placeholderKey + "%"); // Garde le placeholder s'il n'est pas trouvé
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        message = sb.toString();

        if (withPrefix) {
            return translateColors(prefix + message);
        }
        return translateColors(message);
    }

    public void sendMessage(CommandSender sender, String key) {
        sender.sendMessage(getMessage(key));
        playRefusal(sender, key);
    }

    public void sendMessage(CommandSender sender, String key, Map<String, String> placeholders) {
        sender.sendMessage(getMessage(key, true, placeholders));
        playRefusal(sender, key);
    }

    /** Message de refus (clé listée dans misc.sound_refus_messages) : le joueur seul entend le son misc.sound_refus. */
    private void playRefusal(CommandSender sender, String key) {
        if (!(sender instanceof Player player)) return;
        ConfigManager cfg = plugin.getConfigManager();
        if (cfg != null && cfg.getStringList("misc.sound_refus_messages").contains(key)) {
            cfg.play(player, cfg.getString("misc.sound_refus"));
        }
    }

    public void sendMessageNoPrefix(CommandSender sender, String key) {
        sender.sendMessage(getMessage(key, false, new HashMap<>()));
    }

    public void sendMessageNoPrefix(CommandSender sender, String key, Map<String, String> placeholders) {
        sender.sendMessage(getMessage(key, false, placeholders));
    }

    public void sendPlayerTitle(Player player, String titleKey, String subtitleKey, int fadeIn, int stay, int fadeOut) {
        sendPlayerTitle(player, titleKey, subtitleKey, fadeIn, stay, fadeOut, new HashMap<>(), new HashMap<>());
    }

    public void sendPlayerTitle(Player player, String titleKey, String subtitleKey, int fadeIn, int stay, int fadeOut, Map<String, String> titlePlaceholders, Map<String, String> subtitlePlaceholders) {
        String title = messagesConfig.getString("titles." + titleKey, "");
        String subtitle = messagesConfig.getString("titles." + subtitleKey, "");

        // Remplacer les placeholders pour le titre
        Matcher titleMatcher = placeholderPattern.matcher(title);
        StringBuffer titleSb = new StringBuffer();
        while (titleMatcher.find()) {
            String placeholderKey = titleMatcher.group(1);
            String replacement = titlePlaceholders.getOrDefault(placeholderKey, "%" + placeholderKey + "%");
            titleMatcher.appendReplacement(titleSb, Matcher.quoteReplacement(replacement));
        }
        titleMatcher.appendTail(titleSb);
        title = translateColors(titleSb.toString());

        // Remplacer les placeholders pour le sous-titre
        Matcher subtitleMatcher = placeholderPattern.matcher(subtitle);
        StringBuffer subtitleSb = new StringBuffer();
        while (subtitleMatcher.find()) {
            String placeholderKey = subtitleMatcher.group(1);
            String replacement = subtitlePlaceholders.getOrDefault(placeholderKey, "%" + placeholderKey + "%");
            subtitleMatcher.appendReplacement(subtitleSb, Matcher.quoteReplacement(replacement));
        }
        subtitleMatcher.appendTail(subtitleSb);
        subtitle = translateColors(subtitleSb.toString());

        player.sendTitle(title, subtitle, fadeIn, stay, fadeOut);
    }


    public static String translateColors(String message) {
        if (message == null) return "";
        // Support des codes couleurs standards &
        message = ChatColor.translateAlternateColorCodes('&', message);

        // Support des codes couleurs hexadécimaux #RRGGBB (depuis 1.16+)
        // (ChatColor.valueOf de Bukkit ne connaît que les 22 couleurs nommées : le code restait affiché tel quel)
        Matcher matcher = HEX_PATTERN.matcher(message);
        while (matcher.find()) {
            try {
                message = message.replace(matcher.group(), net.md_5.bungee.api.ChatColor.of("#" + matcher.group(1)).toString());
            } catch (Exception e) {
                // Ignorer si le code hex n'est pas valide, ou si sur une version < 1.16
            }
        }
        // Support des codes couleurs hexadécimaux &x&R&R&G&G&B&B (format commun)
        matcher = LEGACY_HEX_PATTERN.matcher(message);
        while (matcher.find()) {
            try {
                String hexString = matcher.group().replace("&x", "").replace("&", "");
                if (hexString.length() == 6) {
                    message = message.replace(matcher.group(), net.md_5.bungee.api.ChatColor.of("#" + hexString).toString());
                }
            } catch (NoClassDefFoundError | Exception e) {
                // Ignorer si md_5.bungee.api.ChatColor n'est pas disponible (versions très anciennes ou environnement de test sans)
                // ou si le code hex n'est pas valide.
            }
        }
        return message;
    }

    public String getPrefix() {
        return prefix;
    }

    /**
     * Texte brut de messages.yml (sans préfixe ni conversion des couleurs), ou la valeur par défaut s'il manque.
     */
    public String getRaw(String path, String def) {
        String value = messagesConfig.getString(path);
        return value == null ? def : value;
    }

    /**
     * Liste de textes bruts de messages.yml (vide si la clé n'existe pas).
     */
    public List<String> getRawList(String path) {
        return messagesConfig.getStringList(path);
    }
}