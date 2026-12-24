package org.Cry_Legende.sHAuctions.gui;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.gui.types.*;
import org.Cry_Legende.sHAuctions.historique.FenetreRecherche;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.Cry_Legende.sHAuctions.model.GuiItemDefinition;
import org.Cry_Legende.sHAuctions.model.MenuDefinition;
import org.Cry_Legende.sHAuctions.util.PlaceholderUtil;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

public class GUIManager {

    private final SHAuctions plugin;
    private final Map<UUID, AbstractMenu> openMenus = new java.util.concurrent.ConcurrentHashMap<>();
    // Joueurs qui trient les ventes par prix, jusqu'à leur départ
    private final java.util.Set<UUID> priceSorted = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public GUIManager(SHAuctions plugin) {
        this.plugin = plugin;
    }

    /** Vrai si ce joueur trie les ventes par prix à l'unité. */
    public boolean isPriceSort(Player player) {
        return priceSorted.contains(player.getUniqueId());
    }

    /** Départ du joueur : son tri est oublié. */
    public void forget(UUID player) {
        priceSorted.remove(player);
    }

    // Les ouvertures par commande ne font aucun bruit ; navigation = true quand le joueur vient d'un autre menu.
    public void openAuctionHouseMenu(Player player, int page) {
        openAuctionHouseMenu(player, page, false);
    }

    public void openAuctionHouseMenu(Player player, int page, boolean navigation) {
        AuctionHouseMenu menu = new AuctionHouseMenu(plugin, this, player);
        menu.setCurrentPage(page);
        menu.open(navigation);
    }

    public void openBidHouseMenu(Player player, int page) {
        openBidHouseMenu(player, page, false);
    }

    public void openBidHouseMenu(Player player, int page, boolean navigation) {
        BidHouseMenu menu = new BidHouseMenu(plugin, this, player);
        menu.setCurrentPage(page);
        menu.open(navigation);
    }

    /** Page Enchères ouverte là où se trouve cette enchère. */
    public void openBidHouseMenuAt(Player player, long auctionId) {
        MenuDefinition definition = plugin.getMenuConfigManager().getMenuDefinition("auction_bids");
        int perPage = definition == null ? 1 : Math.max(1, definition.getAuctionItemSlots().size());
        java.util.List<AuctionItem> bids = plugin.getDatabaseManager().getAuctionDAO().getActiveBidAuctions(1, Integer.MAX_VALUE);
        int index = 0;
        while (index < bids.size() && bids.get(index).getId() != auctionId) {
            index++;
        }
        openBidHouseMenu(player, index < bids.size() ? index / perPage + 1 : 1);
    }

    /**
     * Rafraîchit tous les menus d'enchères actuellement ouverts (après un placement d'enchère).
     */
    public void refreshOpenBidMenus() {
        // Copie défensive : refresh() peut muter openMenus (ConcurrentModificationException sinon).
        for (AbstractMenu menu : new java.util.ArrayList<>(openMenus.values())) {
            if (menu instanceof BidHouseMenu) {
                menu.refresh();
            }
        }
    }

    public void openConfirmPurchaseMenu(Player player, long auctionId) {
        openConfirmPurchaseMenu(player, auctionId, false);
    }

    public void openConfirmPurchaseMenu(Player player, long auctionId, boolean navigation) {
        ConfirmPurchaseMenu menu = new ConfirmPurchaseMenu(plugin, this, player, auctionId);
        menu.open(navigation);
    }

    public void openExpiredItemsMenu(Player player, int page) {
        openExpiredItemsMenu(player, page, false);
    }

    public void openExpiredItemsMenu(Player player, int page, boolean navigation) {
        ExpiredItemsMenu menu = new ExpiredItemsMenu(plugin, this, player);
        menu.setCurrentPage(page);
        menu.open(navigation);
    }

    public void openOwnSalesMenu(Player player, int page) {
        openOwnSalesMenu(player, page, false);
    }

    public void openOwnSalesMenu(Player player, int page, boolean navigation) {
        OwnSalesMenu menu = new OwnSalesMenu(plugin, this, player);
        menu.setCurrentPage(page);
        menu.open(navigation);
    }

    /**
     * @param targetPlayerUuid joueur visé, sans effet pour l'historique global
     * @param search           texte cherché, null pour tout l'historique
     */
    public void openSalesHistoryMenu(Player player, int page, boolean global, UUID targetPlayerUuid, String search, boolean navigation) {
        SalesHistoryMenu menu = new SalesHistoryMenu(plugin, this, player, global, targetPlayerUuid, FenetreRecherche.couper(plugin, search));
        menu.setCurrentPage(page);
        menu.open(navigation);
    }

    public void openWantedMenu(Player player, int page) {
        openWantedMenu(player, page, false);
    }

    public void openWantedMenu(Player player, int page, boolean navigation) {
        org.Cry_Legende.sHAuctions.gui.types.WantedMenu menu = new org.Cry_Legende.sHAuctions.gui.types.WantedMenu(plugin, this, player, false);
        menu.setCurrentPage(page);
        menu.open(navigation);
    }

    /** Vue « Vos recherches » : les recherches en cours du joueur, un clic pour annuler. */
    public void openOwnWantedMenu(Player player, int page) {
        openOwnWantedMenu(player, page, false);
    }

    public void openOwnWantedMenu(Player player, int page, boolean navigation) {
        org.Cry_Legende.sHAuctions.gui.types.WantedMenu menu = new org.Cry_Legende.sHAuctions.gui.types.WantedMenu(plugin, this, player, true);
        menu.setCurrentPage(page);
        menu.open(navigation);
    }

    public void openMenuByName(Player player, String menuName) {
        plugin.getLogger().fine("Attempting to open menu by name: " + menuName + " for player " + player.getName());
        int defaultPage = 1;

        // Ouverture par son nom : clic sur un item d'un autre menu (sous-menu, retour), donc son de navigation.
        switch (menuName.toLowerCase()) {
            case "main_auction_house":
                openAuctionHouseMenu(player, defaultPage, true);
                break;
            case "auction_bids":
                openBidHouseMenu(player, defaultPage, true);
                break;
            case "expired_items":
                openExpiredItemsMenu(player, defaultPage, true);
                break;
            case "own_sales":
                openOwnSalesMenu(player, defaultPage, true);
                break;
            case "sales_history":
                openSalesHistoryMenu(player, defaultPage, false, player.getUniqueId(), null, true);
                break;
            case "wanted_requests":
                openWantedMenu(player, defaultPage, true);
                break;
            case "own_wanted_requests":
                openOwnWantedMenu(player, defaultPage, true);
                break;
            default:
                MessageManager.send(player, plugin.getMessageManager().getMessage("gui_menu_not_direct", false, Map.of("menu", String.valueOf(menuName))));
                plugin.getLogger().warning("No direct open method in GUIManager for menu name: " + menuName);
                break;
        }
    }

    private void playClick(Player player) {
        plugin.getConfigManager().play(player, plugin.getConfigManager().getString("misc.sound_click"));
    }

    public Map<UUID, AbstractMenu> getOpenMenus() {
        return openMenus;
    }

    public AbstractMenu getOpenMenu(Player player) {
        return openMenus.get(player.getUniqueId());
    }

    public void removeOpenMenu(Player player) {
        openMenus.remove(player.getUniqueId());
        plugin.getLogger().fine("Removed open menu for player: " + player.getName());
    }

    public ItemStack applyHeadTexture(ItemStack head, String base64Texture) {
        if (head == null || head.getType() != Material.PLAYER_HEAD || base64Texture == null || base64Texture.isEmpty()) {
            return head;
        }
        SkullMeta skullMeta = (SkullMeta) head.getItemMeta();
        if (skullMeta == null) return head;
        // API de profils de Paper : le champ « profile » de CraftMetaSkull n'est plus un GameProfile depuis 1.20.5,
        // l'ancienne réflexion levait une IllegalArgumentException qui empêchait l'ouverture du menu.
        try {
            PlayerProfile profile = Bukkit.createProfile(UUID.randomUUID(), null);
            profile.setProperty(new ProfileProperty("textures", base64Texture));
            skullMeta.setPlayerProfile(profile);
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Could not set player head texture", e);
        }
        head.setItemMeta(skullMeta);
        return head;
    }

    public void executeItemAction(Player player, GuiItemDefinition itemDef, AbstractMenu currentMenuContext, ClickType clickType) {
        if (itemDef == null || itemDef.getActionType() == null) {
            return;
        }
        // Montré grisé (SHOW_DISABLED) ou droit perdu depuis l'ouverture : le bouton ne fait rien
        if (!itemDef.allows(player)) {
            plugin.getMessageManager().sendMessage(player, "no_permission");
            return;
        }
        String actionType = itemDef.getActionType().toUpperCase();
        String actionValue = itemDef.getActionValue();
        plugin.getLogger().fine("Executing action: " + actionType + " (value: " + actionValue + ", slot: " + itemDef.getSlot() + ") for player " + player.getName() + " in menu " + currentMenuContext.getMenuName());
        Map<String, String> globalPlaceholders = currentMenuContext.getGlobalPlaceholders();
        if (actionValue != null) {
            actionValue = PlaceholderUtil.applyPlaceholders(actionValue, globalPlaceholders);
        }

        switch (actionType) {
            case "NONE":
            case "FILLER":
            case "INFO":
            case "DISPLAY_ITEM_TO_PURCHASE":
                break;
            case "OPEN_MENU": // Changement ici
                if (actionValue != null && !actionValue.isEmpty()) {
                    // NE PAS player.closeInventory(); Bukkit gère la transition.
                    openMenuByName(player, actionValue);
                } else {
                    plugin.getLogger().warning("OPEN_MENU action in menu '" + currentMenuContext.getMenuName() + "' slot " + itemDef.getSlot() + " has no action_value.");
                }
                break;
            case "COMMAND":
                if (actionValue != null && !actionValue.isEmpty()) {
                    player.closeInventory();
                    String finalActionValue = actionValue;
                    Bukkit.getScheduler().runTaskLater(plugin, () -> {
                        if (finalActionValue.toLowerCase().startsWith("player:")) {
                            player.performCommand(finalActionValue.substring("player:".length()).trim());
                        } else if (finalActionValue.toLowerCase().startsWith("console:")) {
                            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), finalActionValue.substring("console:".length()).trim());
                        } else {
                            player.performCommand(finalActionValue);
                        }
                    }, 1L);
                }
                break;
            case "CLOSE_MENU":
                player.closeInventory();
                currentMenuContext.playNavigationSound();
                break;
            case "PREVIOUS_PAGE":
                if (currentMenuContext.getCurrentPage() > 1) {
                    currentMenuContext.setCurrentPage(currentMenuContext.getCurrentPage() - 1);
                    currentMenuContext.refresh(); // refresh : le menu est reconstruit sans bruit d'ouverture
                    currentMenuContext.playNavigationSound();
                }
                break;
            case "NEXT_PAGE":
                if (currentMenuContext.getCurrentPage() < currentMenuContext.getTotalPages()) {
                    currentMenuContext.setCurrentPage(currentMenuContext.getCurrentPage() + 1);
                    currentMenuContext.refresh(); // refresh : le menu est reconstruit sans bruit d'ouverture
                    currentMenuContext.playNavigationSound();
                }
                break;
            case "SWITCH_HISTORY_SCOPE":
                if (currentMenuContext instanceof SalesHistoryMenu) {
                    SalesHistoryMenu historyMenu = (SalesHistoryMenu) currentMenuContext;

                    if (historyMenu.isGlobalHistory()) {
                        // Passe à la vue personnelle
                        this.openSalesHistoryMenu(player, 1, false, player.getUniqueId(), historyMenu.getSearch(), true);
                    } else {
                        // Passe à la vue globale, si permission
                        if (player.hasPermission("shauctions.history.global")) {
                            this.openSalesHistoryMenu(player, 1, true, null, historyMenu.getSearch(), true);
                        } else {
                            plugin.getMessageManager().sendMessage(player, "no_permission");
                        }
                    }
                }
                break;
            case "SEARCH_HISTORY":
                if (currentMenuContext instanceof SalesHistoryMenu historyMenu) {
                    if (historyMenu.getSearch() != null && clickType.isRightClick()) {
                        openSalesHistoryMenu(player, 1, historyMenu.isGlobalHistory(), historyMenu.getTargetPlayerUuid(), null, true);
                    } else {
                        playClick(player);
                        FenetreRecherche.ouvrir(plugin, player, historyMenu.isGlobalHistory(), historyMenu.getTargetPlayerUuid(), historyMenu.getSearch());
                    }
                }
                break;
            case "TOGGLE_SORT":
                if (!priceSorted.remove(player.getUniqueId())) {
                    priceSorted.add(player.getUniqueId());
                }
                playClick(player);
                currentMenuContext.setCurrentPage(1);
                currentMenuContext.refresh();
                break;
            case "OPEN_SELL_WINDOW":
                playClick(player);
                plugin.getFenetreVente().ouvrir(player);
                break;
            default:
                plugin.getLogger().warning("Unknown action type '" + actionType + "' for item in menu '" + currentMenuContext.getMenuName() + "' slot " + itemDef.getSlot() + ".");
                break;
        }
    }
}
