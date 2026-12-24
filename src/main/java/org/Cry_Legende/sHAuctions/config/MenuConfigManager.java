package org.Cry_Legende.sHAuctions.config;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.model.GuiItemDefinition;
import org.Cry_Legende.sHAuctions.model.MenuDefinition;
import org.Cry_Legende.socle.FichierConfig;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.stream.Collectors;

public class MenuConfigManager {

    private static final List<String> MENUS = List.of("main_auction_house.yml", "auction_bids.yml", "confirm_purchase.yml",
        "expired_items.yml", "own_sales.yml", "sales_history.yml", "wanted_requests.yml", "own_wanted_requests.yml");

    private final SHAuctions plugin;
    private final File menusFolder;
    // Remplacée d'un bloc par le reload : un menu déjà ouvert garde sa définition jusqu'à sa fermeture
    private volatile Map<String, MenuDefinition> menuDefinitions = new HashMap<>();

    public MenuConfigManager(SHAuctions plugin) {
        this.plugin = plugin;
        this.menusFolder = new File(plugin.getDataFolder(), "menus");
    }

    /** Lecture au démarrage : un menu illisible (jamais réécrit) laisse la place à celui du jar. */
    public void loadMenus() {
        try {
            this.menuDefinitions = readMenus(false);
        } catch (ConfigLoadException e) {
            // Inatteignable hors mode strict
            plugin.getLogger().severe(e.getFile() + " : " + e.getMessage());
        }
    }

    /** Lit tous les menus dans une table à part ; le premier fichier illisible interrompt la lecture. */
    public Map<String, MenuDefinition> readMenusStrict() throws ConfigLoadException {
        return readMenus(true);
    }

    /** Remplace les menus en mémoire par ceux que {@link #readMenusStrict()} a validés. */
    public void apply(Map<String, MenuDefinition> loaded) {
        this.menuDefinitions = loaded;
        plugin.getLogger().info("Menu configurations reloaded (" + loaded.size() + ").");
    }

    private Map<String, MenuDefinition> readMenus(boolean strict) throws ConfigLoadException {
        Map<String, MenuDefinition> loaded = new HashMap<>();
        // Un menu qui manque (première installation, fichier supprimé) est remis depuis le jar : le plugin les ouvre tous par leur nom
        MENUS.forEach(this::saveDefaultMenuIfNotExists);
        File[] menuFiles = menusFolder.listFiles((dir, name) -> name.toLowerCase().endsWith(".yml"));
        if (menuFiles == null) {
            plugin.getLogger().severe("Could not read " + menusFolder.getPath() + ": GUIs will be unavailable.");
            return loaded;
        }

        for (File menuFile : menuFiles) {
            String menuName = menuFile.getName().replace(".yml", "");
            YamlConfiguration menuConfig;
            try {
                menuConfig = FichierConfig.lire(menuFile.toPath());
            } catch (IOException | InvalidConfigurationException e) {
                ConfigLoadException failure = new ConfigLoadException("menus/" + menuFile.getName(), e);
                if (strict) {
                    throw failure;
                }
                plugin.getLogger().severe(failure.getFile() + " illisible (" + failure.getMessage() + ") : menu du jar utilisé, fichier non modifié.");
                menuConfig = ConfigManager.fromJar(plugin, "menus/" + menuFile.getName());
                if (menuConfig.getKeys(false).isEmpty()) {
                    continue;
                }
            }

            try {
                MenuDefinition definition = parseMenuDefinition(menuName, menuConfig, menuFile);
                if (definition != null) {
                    loaded.put(menuName, definition);
                }
            } catch (Exception e) {
                if (strict) {
                    throw new ConfigLoadException("menus/" + menuFile.getName(), e);
                }
                plugin.getLogger().log(Level.SEVERE, "Error parsing menu file: " + menuFile.getName(), e);
            }
        }
        return loaded;
    }

    private void saveDefaultMenuIfNotExists(String fileName) {
        File menuFile = new File(menusFolder, fileName);
        if (!menuFile.exists()) {
            try (InputStream in = plugin.getResource("menus/" + fileName)) {
                if (in == null) {
                    plugin.getLogger().warning("Default menu resource not found: menus/" + fileName);
                    return;
                }
                plugin.saveResource("menus/" + fileName, false);
                plugin.getLogger().info("Created default menu file: " + fileName);
            } catch (Exception e) {
                plugin.getLogger().log(Level.SEVERE, "Could not save default menu: " + fileName, e);
            }
        }
    }


    private MenuDefinition parseMenuDefinition(String menuName, FileConfiguration config, File fileOrigin) {
        String title = MessageManager.translateColors(config.getString("title", "&cMenu Title Missing"));
        int size = config.getInt("size", 54);
        if (size % 9 != 0 || size < 9 || size > 54) {
            plugin.getLogger().warning("Invalid size (" + size + ") for menu '" + menuName + "' in " + fileOrigin.getName() + ". Defaulting to 54. Size must be a multiple of 9 between 9 and 54.");
            size = 54;
        }

        Map<Integer, GuiItemDefinition> items = new TreeMap<>();
        ConfigurationSection itemsSection = config.getConfigurationSection("items");
        if (itemsSection != null) {
            for (String slotKey : itemsSection.getKeys(false)) {
                try {
                    int slot = Integer.parseInt(slotKey);
                    // Slots négatifs = items spéciaux (-1, -2, -3, -99 : "aucun item"), placés par chaque menu
                    if (slot >= size) {
                        plugin.getLogger().warning("Invalid slot '" + slotKey + "' for menu '" + menuName + "' in " + fileOrigin.getName() + ". Slot is out of bounds for size " + size + ". Skipping item.");
                        continue;
                    }

                    ConfigurationSection itemConfig = itemsSection.getConfigurationSection(slotKey);
                    if (itemConfig == null) continue;

                    String materialName = itemConfig.getString("material", "STONE");
                    Material material = Material.matchMaterial(materialName);
                    if (material == null) {
                        plugin.getLogger().warning("Invalid material '" + materialName + "' for item in slot " + slot + " of menu '" + menuName + "'. Defaulting to STONE.");
                        material = Material.STONE;
                    }

                    String displayName = MessageManager.translateColors(itemConfig.getString("name"));
                    List<String> lore = itemConfig.getStringList("lore").stream()
                        .map(MessageManager::translateColors)
                        .collect(Collectors.toList());

                    String actionType = itemConfig.getString("action.type", "NONE").toUpperCase();
                    String actionValue = itemConfig.getString("action.value");
                    Map<String, Object> extraData = itemConfig.getConfigurationSection("action.extra_data") != null ?
                        itemConfig.getConfigurationSection("action.extra_data").getValues(true) : new HashMap<>();

                    boolean requiresPermission = itemConfig.getBoolean("requires_permission", false);
                    String permissionNode = itemConfig.getString("permission_node", "");


                    GuiItemDefinition itemDef = new GuiItemDefinition(slot, material, displayName, lore,
                        actionType, actionValue, extraData, requiresPermission, permissionNode);
                    items.put(slot, itemDef);

                } catch (NumberFormatException e) {
                    plugin.getLogger().warning("Invalid slot key '" + slotKey + "' in menu '" + menuName + "' in " + fileOrigin.getName() + ". Must be an integer. Skipping item.");
                } catch (Exception e) {
                    plugin.getLogger().log(Level.WARNING, "Error parsing item in slot " + slotKey + " for menu '" + menuName + "' in " + fileOrigin.getName() + ". Skipping item.", e);
                }
            }
        }

        Map<String, Object> options = config.getConfigurationSection("options") != null ?
            config.getConfigurationSection("options").getValues(true) : new HashMap<>();

        List<Integer> auctionItemSlots = config.getIntegerList("auction_item_slots");
        GuiItemDefinition auctionItemFormat = null;
        ConfigurationSection auctionItemFormatSection = config.getConfigurationSection("auction_item_format");
        if (auctionItemFormatSection != null) {
            String materialName = auctionItemFormatSection.getString("material", "PAPER");
            Material material = Material.matchMaterial(materialName);
            if (material == null) material = Material.PAPER;

            String displayName = MessageManager.translateColors(auctionItemFormatSection.getString("name", "&f{ItemName}"));
            List<String> lore = auctionItemFormatSection.getStringList("lore").stream()
                .map(MessageManager::translateColors)
                .collect(Collectors.toList());
            auctionItemFormat = new GuiItemDefinition(-1, material, displayName, lore, "AUCTION_ITEM_DISPLAY", null, new HashMap<>(), false, null);
        }


        return new MenuDefinition(menuName, title, size, items, options, auctionItemSlots, auctionItemFormat);
    }

    public MenuDefinition getMenuDefinition(String menuName) {
        MenuDefinition def = menuDefinitions.get(menuName);
        if (def == null) {
            plugin.getLogger().warning("Attempted to get non-existent menu definition: " + menuName);
        }
        return def;
    }
}
