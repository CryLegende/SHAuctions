package org.Cry_Legende.sHAuctions.gui;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.ConfigManager;
import org.Cry_Legende.sHAuctions.config.MenuConfigManager;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.model.GuiItemDefinition;
import org.Cry_Legende.sHAuctions.model.MenuDefinition;
import org.Cry_Legende.sHAuctions.util.ItemUtil;
import org.Cry_Legende.sHAuctions.util.PlaceholderUtil;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public abstract class AbstractMenu implements InventoryHolder {

    protected final SHAuctions plugin;
    protected final GUIManager guiManager;
    protected final MenuConfigManager menuConfigManager;
    protected final Player viewer;
    protected Inventory inventory;
    protected MenuDefinition menuDefinition;
    protected String menuName;

    protected int currentPage = 1;
    protected int totalPages = 1;

    /** Temps restant affiché par case, pour le compte à rebours (fil principal). */
    public final Map<Integer, String> shownRemaining = new HashMap<>();

    public AbstractMenu(SHAuctions plugin, GUIManager guiManager, String menuName, Player viewer) {
        this.plugin = plugin;
        this.guiManager = guiManager;
        this.menuConfigManager = plugin.getMenuConfigManager();
        this.viewer = viewer;
        this.menuName = menuName;
        this.menuDefinition = menuConfigManager.getMenuDefinition(menuName);

        if (this.menuDefinition == null) {
            plugin.getLogger().severe("Cannot create menu: Menu definition for '" + menuName + "' not found for player " + viewer.getName());
        }
    }

    public abstract void initializeItems();

    protected abstract void preparePageData();

    public abstract void handleClick(int slot, ItemStack clickedItem, org.bukkit.event.inventory.ClickType clickType);

    /** Vrai si le menu lit la base avant de s'afficher (historique, invendus, recherches). */
    protected boolean readsDatabase() {
        return false;
    }

    /** Lecture en base faite avant l'affichage, sur un fil de flux (jamais sur le fil principal). */
    protected void loadData() {
    }

    /**
     * Ouvre le menu sans bruit (commande, ou reconstruction après une action).
     */
    public void open() {
        open(false);
    }

    /**
     * Ouvre ou rafraîchit le menu.
     *
     * @param navigation Si true, le joueur vient d'un autre menu (sous-menu, retour) : joue le son de navigation de la config
     *                   (misc.sound_navigation). Une ouverture par commande ne fait aucun bruit.
     */
    public void open(boolean navigation) {
        if (menuDefinition == null) {
            viewer.sendMessage(plugin.getMessageManager().getMessage("gui_menu_missing", false, Map.of("menu", String.valueOf(menuName))));
            if (viewer.getOpenInventory().getTopInventory().getHolder(false) == this) {
                viewer.closeInventory();
            }
            return;
        }
        if (readsDatabase()) {
            // Lu hors du fil principal, une lecture à la fois par joueur, affiché au tick suivant
            org.Cry_Legende.sHAuctions.util.Fils fils = plugin.getFils();
            fils.lire(viewer.getUniqueId(), () -> {
                loadData();
                fils.plusTard(() -> show(navigation));
            });
            return;
        }
        show(navigation);
    }

    private void show(boolean navigation) {
        if (viewer == null || !viewer.isOnline()) {
            return;
        }

        shownRemaining.clear();
        preparePageData(); // Calcule totalPages, ajuste currentPage
        String title = PlaceholderUtil.applyPlaceholders(menuDefinition.getTitle(), getGlobalPlaceholders());

        // Toujours recréer l'inventaire pour s'assurer que le titre est à jour et que c'est "propre"
        this.inventory = Bukkit.createInventory(this, menuDefinition.getSize(), title);

        initializeItems(); // Remplit this.inventory (appelle populateStaticItems à la fin)

        if (viewer == null || !viewer.isOnline()) {
            plugin.getLogger().warning("Viewer for menu " + menuName + " became invalid before opening inventory.");
            guiManager.removeOpenMenu(viewer);
            return;
        }

        viewer.openInventory(this.inventory);
        guiManager.getOpenMenus().put(viewer.getUniqueId(), this);

        if (navigation) {
            playNavigationSound();
        }
    }

    /** Son de navigation de la config : changement de page, sous-menu, retour. */
    public void playNavigationSound() {
        plugin.getConfigManager().play(viewer, plugin.getConfigManager().getString("misc.sound_navigation"));
    }

    /**
     * Rafraîchit le contenu du menu actuel sans jouer le son d'ouverture.
     * S'assure que le joueur a toujours ce menu ouvert.
     */
    public void refresh() {
        if (viewer == null || !viewer.isOnline() || guiManager.getOpenMenu(viewer) != this) {
            // Le joueur a fermé le menu ou a ouvert un autre menu entre-temps, ou est hors ligne.
            // Ne pas tenter de rafraîchir.
            if (viewer != null) guiManager.removeOpenMenu(viewer); // Nettoyer s'il est encore dans la map
            return;
        }
        // Appeler open() avec playOpenSound = false pour reconstruire et rouvrir.
        open(false);
    }

    @SuppressWarnings("unchecked")
    protected void populateStaticItems() {
        if (menuDefinition == null || inventory == null) return;
        Map<String, String> placeholders = getGlobalPlaceholders();
        for (Map.Entry<Integer, GuiItemDefinition> entry : menuDefinition.getItems().entrySet()) {
            int slot = entry.getKey();
            if (slot < 0) continue; // item spécial, placé par le menu lui-même
            GuiItemDefinition itemDef = entry.getValue();
            if (itemDef.isRequiresPermission() && (itemDef.getPermissionNode() == null || itemDef.getPermissionNode().isEmpty() || !viewer.hasPermission(itemDef.getPermissionNode()))) {
                String replacementType = itemDef.getExtraData() != null ? (String) itemDef.getExtraData().get("replacement_if_no_perm_type") : null;
                if ("SHOW_DISABLED".equalsIgnoreCase(replacementType)) {
                    Material replacementMat = Material.matchMaterial(itemDef.getExtraData().getOrDefault("replacement_material", "BARRIER").toString());
                    if (replacementMat == null) replacementMat = Material.BARRIER;
                    String replacementName = itemDef.getExtraData().containsKey("replacement_name") ?
                        MessageManager.translateColors(itemDef.getExtraData().get("replacement_name").toString()) :
                        PlaceholderUtil.applyPlaceholders(itemDef.getDisplayName(), placeholders);
                    List<String> replacementLore = itemDef.getExtraData().containsKey("replacement_lore") ?
                        PlaceholderUtil.applyPlaceholdersInList((List<String>) itemDef.getExtraData().get("replacement_lore"), placeholders) :
                        List.of(plugin.getMessageManager().getMessage("gui_permission_required", false));
                    ItemStack disabledItem = ItemUtil.createItemStack(replacementMat, replacementName, replacementLore);
                    inventory.setItem(slot, disabledItem);
                }
                continue;
            }
            ItemStack itemStack = null;
            boolean hideItem = false;
            Map<String, Object> extraData = itemDef.getExtraData() != null ? itemDef.getExtraData() : new HashMap<>();
            String onUnavailableAction = (String) extraData.getOrDefault("on_unavailable", "SHOW");
            if ("PREVIOUS_PAGE".equals(itemDef.getActionType()) && currentPage <= 1) {
                if ("HIDE_IF_UNAVAILABLE".equalsIgnoreCase(onUnavailableAction)) hideItem = true;
                else if ("DISABLE_IF_UNAVAILABLE".equalsIgnoreCase(onUnavailableAction)) {
                    Material disabledMat = Material.matchMaterial(extraData.getOrDefault("disabled_material", "GRAY_DYE").toString());
                    if (disabledMat == null) disabledMat = Material.GRAY_DYE;
                    itemStack = ItemUtil.createItemStack(disabledMat, PlaceholderUtil.applyPlaceholders(itemDef.getDisplayName(), placeholders), List.of(plugin.getMessageManager().getMessage("gui_first_page", false)));
                }
            }
            if ("NEXT_PAGE".equals(itemDef.getActionType()) && currentPage >= totalPages) {
                if ("HIDE_IF_UNAVAILABLE".equalsIgnoreCase(onUnavailableAction)) hideItem = true;
                else if ("DISABLE_IF_UNAVAILABLE".equalsIgnoreCase(onUnavailableAction)) {
                    Material disabledMat = Material.matchMaterial(extraData.getOrDefault("disabled_material", "GRAY_DYE").toString());
                    if (disabledMat == null) disabledMat = Material.GRAY_DYE;
                    itemStack = ItemUtil.createItemStack(disabledMat, PlaceholderUtil.applyPlaceholders(itemDef.getDisplayName(), placeholders), List.of(plugin.getMessageManager().getMessage("gui_last_page", false)));
                }
            }
            if (hideItem) {
                inventory.setItem(slot, null);
                continue;
            }
            if (itemStack == null) {
                String name = PlaceholderUtil.applyPlaceholders(itemDef.getDisplayName(), placeholders);
                List<String> lore = PlaceholderUtil.applyPlaceholdersInList(itemDef.getLore(), placeholders);
                // Même texte que la dernière fois (vitres, boutons) : l'objet déjà construit est repris
                itemStack = itemDef.built(name, lore);
                if (itemStack == null) {
                    itemStack = ItemUtil.createItemStack(itemDef.getMaterial(), 1, name, lore);
                    if (itemDef.getMaterial() == Material.PLAYER_HEAD && extraData.containsKey("texture")) {
                        itemStack = guiManager.applyHeadTexture(itemStack, (String) extraData.get("texture"));
                    }
                    itemDef.remember(name, lore, itemStack);
                }
            }
            inventory.setItem(slot, itemStack);
        }
    }

    /**
     * Nom et description de messages.yml ({@code cle_name}, {@code cle_lore}) posés sur le bouton de cette action, dont le texte
     * dépend de l'état du menu. À appeler après {@link #populateStaticItems()} ; sans ce bouton dans le menu, ne fait rien.
     */
    protected void dressButton(String actionType, String key, Map<String, String> placeholders) {
        for (Map.Entry<Integer, GuiItemDefinition> entry : menuDefinition.getItems().entrySet()) {
            if (entry.getKey() < 0 || !actionType.equalsIgnoreCase(entry.getValue().getActionType())) {
                continue;
            }
            MessageManager messages = plugin.getMessageManager();
            inventory.setItem(entry.getKey(), ItemUtil.createItemStack(entry.getValue().getMaterial(),
                PlaceholderUtil.applyPlaceholders(messages.getRaw(key + "_name", ""), placeholders),
                PlaceholderUtil.applyPlaceholdersInList(messages.getRawList(key + "_lore"), placeholders)));
        }
    }

    public Map<String, String> getGlobalPlaceholders() {
        Map<String, String> placeholders = new HashMap<>();
        placeholders.put("{currentPage}", String.valueOf(currentPage));
        placeholders.put("{totalPages}", String.valueOf(totalPages));
        placeholders.put("{playerName}", viewer.getName());
        return placeholders;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    public Player getViewer() {
        return viewer;
    }

    public MenuDefinition getMenuDefinition() {
        return menuDefinition;
    }

    public String getMenuName() {
        return menuName;
    }

    public int getCurrentPage() {
        return currentPage;
    }

    public void setCurrentPage(int currentPage) {
        this.currentPage = Math.max(1, currentPage);
    }

    public int getTotalPages() {
        return totalPages;
    }

    public void setTotalPages(int totalPages) {
        this.totalPages = Math.max(1, totalPages);
    }

    public SHAuctions getPluginReference() {
        return plugin;
    }
}
