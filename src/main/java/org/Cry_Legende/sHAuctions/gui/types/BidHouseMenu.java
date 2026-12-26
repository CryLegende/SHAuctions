package org.Cry_Legende.sHAuctions.gui.types;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.ConfigManager;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.database.dao.AuctionDAO;
import org.Cry_Legende.sHAuctions.dialog.DialogManager;
import org.Cry_Legende.sHAuctions.gui.AbstractMenu;
import org.Cry_Legende.sHAuctions.gui.GUIManager;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.Cry_Legende.sHAuctions.model.GuiItemDefinition;
import org.Cry_Legende.sHAuctions.suivi.SuiviEncheres;
import org.Cry_Legende.sHAuctions.util.ItemUtil;
import org.Cry_Legende.sHAuctions.util.PlaceholderUtil;
import org.Cry_Legende.sHAuctions.util.PriceFormatterUtil;
import org.Cry_Legende.sHAuctions.util.TimeUtil;

import org.Cry_Legende.socle.Voile;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Menu des enchères (type BID). Structure identique à l'HDV direct mais alimenté par les
 * annonces de type BID. Cliquer un item ne l'achète pas : cela demande au joueur de saisir
 * un montant d'enchère : dans un dialogue pour les clients 1.21.6+ (DialogManager), sinon dans le chat
 * (géré par ChatInputManager/ChatInputListener).
 */
public class BidHouseMenu extends AbstractMenu {

    private final AuctionDAO auctionDAO;
    private final ConfigManager configManager;
    private List<AuctionItem> currentBidPageItems;

    public BidHouseMenu(SHAuctions plugin, GUIManager guiManager, Player viewer) {
        super(plugin, guiManager, "auction_bids", viewer);
        this.auctionDAO = plugin.getDatabaseManager().getAuctionDAO();
        this.configManager = plugin.getConfigManager();
        this.currentBidPageItems = new ArrayList<>();
    }

    public List<AuctionItem> getCurrentBidPageItems() {
        return currentBidPageItems;
    }

    @Override
    public void preparePageData() {
        if (menuDefinition == null) {
            this.totalPages = 1;
            this.currentPage = 1;
            plugin.getLogger().warning("BidHouseMenu: menuDefinition is null during preparePageData for " + viewer.getName());
            return;
        }
        List<Integer> bidSlots = menuDefinition.getAuctionItemSlots();
        int itemsPerPage = (bidSlots != null && !bidSlots.isEmpty()) ? bidSlots.size() : 1;
        if (itemsPerPage == 0) itemsPerPage = 1;

        int totalActiveBids = auctionDAO.countActiveBidAuctions();
        setTotalPages((int) Math.ceil((double) totalActiveBids / itemsPerPage));
        this.currentPage = Math.max(1, Math.min(this.currentPage, this.totalPages));
    }

    @Override
    public void initializeItems() {
        if (menuDefinition == null || inventory == null) {
            plugin.getLogger().warning("Menu definition or inventory is null for BidHouseMenu during initializeItems. Viewer: " + viewer.getName());
            if (viewer.getOpenInventory().getTopInventory().getHolder(false) == this) {
                viewer.closeInventory();
                MessageManager.send(viewer, plugin.getMessageManager().getMessage("gui_error_bid_house", false));
            }
            return;
        }

        List<Integer> bidSlots = menuDefinition.getAuctionItemSlots();
        if (bidSlots == null || bidSlots.isEmpty()) {
            plugin.getLogger().warning("No 'auction_item_slots' defined in menu: " + menuName + " for BidHouseMenu.");
        } else {
            int itemsPerPage = bidSlots.size();
            this.currentBidPageItems = auctionDAO.getActiveBidAuctions(this.currentPage, itemsPerPage);

            GuiItemDefinition bidItemFormat = menuDefinition.getAuctionItemFormat();
            if (bidItemFormat == null) {
                plugin.getLogger().warning("No 'auction_item_format' defined in menu: " + menuName + ". Cannot display bid items.");
            } else {
                for (int i = 0; i < currentBidPageItems.size(); i++) {
                    if (i >= bidSlots.size()) break;
                    inventory.setItem(bidSlots.get(i), display(currentBidPageItems.get(i), bidItemFormat));
                }
            }
        }
        populateStaticItems();
    }

    /** L'objet mis aux enchères, avec le nom et les lignes du menu pour ce joueur. */
    private ItemStack display(AuctionItem auctionItem, GuiItemDefinition bidItemFormat) {
        boolean isStaff = viewer.hasPermission("shauctions.cancel.others");
        // Déjà la meilleure offre : miser est refusé tant que personne ne surenchérit
        boolean leading = viewer.getUniqueId().equals(auctionItem.getHighestBidderUuid());
        boolean canBid = !leading && !viewer.getUniqueId().equals(auctionItem.getSellerUuid());
        ItemStack originalItemFromAuction = auctionItem.getItemStack();
        ItemStack displayItem;
        if (originalItemFromAuction == null) {
            displayItem = ItemUtil.createItemStack(Material.BARRIER, plugin.getMessageManager().getRaw("gui_item_error_listing_name", ""),
                List.of(plugin.getMessageManager().getRaw("gui_item_error_listing_lore", "")));
        } else {
            displayItem = originalItemFromAuction.clone();
        }

        ItemMeta meta = displayItem.getItemMeta();
        if (meta == null && displayItem.getType() != Material.AIR) {
            meta = Bukkit.getItemFactory().getItemMeta(displayItem.getType());
        }

        if (meta != null) {
            Map<String, String> placeholders = getItemSpecificPlaceholders(auctionItem);
            String nameFormatFromConfig = bidItemFormat.getDisplayName();
            String originalItemCustomName = ItemUtil.getItemName(originalItemFromAuction);

            if (originalItemCustomName != null && !originalItemCustomName.isEmpty()) {
                if (nameFormatFromConfig != null && !nameFormatFromConfig.isEmpty()) {
                    String finalName = nameFormatFromConfig.replace("{ItemName}", originalItemCustomName);
                    meta.setDisplayName(PlaceholderUtil.applyPlaceholders(finalName, placeholders));
                } else {
                    meta.setDisplayName(originalItemCustomName);
                }
            } else {
                if (nameFormatFromConfig != null && !nameFormatFromConfig.isEmpty() && !nameFormatFromConfig.equals("{ItemName}")) {
                    String finalName = nameFormatFromConfig.replace("{ItemName}", "");
                    meta.setDisplayName(PlaceholderUtil.applyPlaceholders(finalName, placeholders));
                } else {
                    if (meta.hasDisplayName()) meta.setDisplayName(null);
                }
            }

            List<String> configLore = bidItemFormat.getLore();
            List<String> finalLore = new ArrayList<>();
            if (configLore != null && !configLore.isEmpty()) {
                for (String line : configLore) {
                    // Ligne staff : visible seulement avec la permission d'annulation.
                    if (line.contains("{staff}")) {
                        if (!isStaff) continue;
                        line = line.replace("{staff}", "");
                    }
                    if (line.contains("{encherir}")) {
                        if (!canBid) continue;
                        line = line.replace("{encherir}", "");
                    }
                    if (line.contains("{en_tete}")) {
                        if (!leading) continue;
                        line = line.replace("{en_tete}", "");
                    }
                    if (line.contains("{suivi}")) {
                        finalLore.addAll(plugin.getSuivis().lignes(viewer, auctionItem));
                    } else if (line.contains("{ItemLore}")) {
                        List<String> originalLore = ItemUtil.getItemLore(originalItemFromAuction);
                        if (originalLore != null && !originalLore.isEmpty()) {
                            finalLore.addAll(PlaceholderUtil.applyPlaceholdersInList(originalLore, placeholders));
                        }
                    } else {
                        finalLore.add(PlaceholderUtil.applyPlaceholders(line, placeholders));
                    }
                }
            }
            meta.setLore(finalLore);
            displayItem.setItemMeta(meta);
        }
        return leading ? Voile.poser(viewer, displayItem, null) : displayItem;
    }

    private Map<String, String> getItemSpecificPlaceholders(AuctionItem auctionItem) {
        Map<String, String> placeholders = getGlobalPlaceholders();
        ItemStack actualItem = auctionItem.getItemStack();
        String itemNameForPlaceholder = ItemUtil.getItemName(actualItem);
        placeholders.put("{ItemName}", itemNameForPlaceholder != null ? itemNameForPlaceholder : "");
        placeholders.put("{CurrencySymbol}", configManager.getString("economy.currency_symbol", "$"));
        placeholders.put("{OwnerName}", auctionItem.getSellerName());
        placeholders.put("{OwnerTitle}", plugin.titleOf(auctionItem.getSellerName()));
        placeholders.put("{SellerUUID}", auctionItem.getSellerUuid().toString());
        placeholders.put("{ListTime}", TimeUtil.formatDate(auctionItem.getListTimestamp()));
        placeholders.put("{ExpireTime}", TimeUtil.formatDate(auctionItem.getExpireTimestamp()));
        placeholders.put("{RemainingTime}", TimeUtil.formatDuration(auctionItem.getExpireTimestamp() - (System.currentTimeMillis() / 1000L)));
        // Placeholders spécifiques aux enchères.
        placeholders.put("{StartingPrice}", PriceFormatterUtil.formatPrice(auctionItem.getStartingPrice()));
        placeholders.put("{Price}", PriceFormatterUtil.formatPrice(auctionItem.getCurrentBidOrStart()));
        placeholders.put("{CurrentBid}", auctionItem.hasBid()
            ? PriceFormatterUtil.formatPrice(auctionItem.getHighestBid())
            : configManager.getString("bids.no_bid_placeholder", "Aucune offre"));
        placeholders.put("{HighestBidder}", auctionItem.hasBid() && auctionItem.getHighestBidderName() != null
            ? auctionItem.getHighestBidderName()
            : configManager.getString("bids.no_bidder_placeholder", "—"));
        double minIncrement = plugin.getAuctionManager().minBidIncrement(auctionItem);
        double nextMin = auctionItem.hasBid() ? auctionItem.getHighestBid() + minIncrement : auctionItem.getStartingPrice();
        placeholders.put("{NextMinBid}", PriceFormatterUtil.formatPrice(nextMin));
        return placeholders;
    }

    @Override
    public void handleClick(int slot, ItemStack clickedItem, ClickType clickType) {
        if (menuDefinition == null) return;
        GuiItemDefinition staticItemDef = menuDefinition.getItem(slot);
        if (staticItemDef != null) {
            guiManager.executeItemAction(viewer, staticItemDef, this, clickType);
            return;
        }
        List<Integer> bidSlots = menuDefinition.getAuctionItemSlots();
        if (bidSlots != null && bidSlots.contains(slot)) {
            int itemIndex = bidSlots.indexOf(slot);
            if (itemIndex >= 0 && itemIndex < currentBidPageItems.size()) {
                AuctionItem auctionItem = currentBidPageItems.get(itemIndex);
                handleBidItemClick(auctionItem, slot, clickType);
            }
        }
    }

    private void handleBidItemClick(AuctionItem auctionItem, int slot, ClickType clickType) {
        if (clickType.isRightClick()) {
            // Suivre l'enchère : clic droit, Maj + clic droit pour le staff (le sien annule l'enchère)
            if ((clickType.isShiftClick() || !SuiviEncheres.clicStaff(viewer)) && plugin.getSuivis().proposee(viewer, auctionItem)) {
                if (plugin.getSuivis().basculer(viewer, auctionItem)) {
                    inventory.setItem(slot, display(auctionItem, menuDefinition.getAuctionItemFormat()));
                }
                return;
            }
            if (viewer.hasPermission("shauctions.cancel.others") && !auctionItem.getSellerUuid().equals(viewer.getUniqueId())) {
                // Annulation staff : raison saisie dans un dialogue (clients 1.21.6+)...
                DialogManager dialogs = plugin.getDialogManager();
                if (dialogs != null && dialogs.openCancelReason(viewer, auctionItem)) {
                    return;
                }
                // ... sinon dans le chat.
                plugin.getChatInputManager().awaitCancelReason(viewer.getUniqueId(), auctionItem.getId());
                viewer.closeInventory();
                plugin.getMessageManager().sendMessage(viewer, "cancel_reason_prompt");
                return;
            } else if (auctionItem.getSellerUuid().equals(viewer.getUniqueId()) && plugin.getConfigManager().getBoolean("misc.allow_self_cancel", true)) {
                plugin.getAuctionManager().cancelAuction(viewer, auctionItem.getId(), false, null, this::refresh);
                return;
            }
        }

        // Clic gauche (ou tout autre clic non-staff) : enchérir, si le joueur y a droit et si l'objet n'est pas le sien.
        if (!viewer.hasPermission("shauctions.bid")) {
            plugin.getMessageManager().sendMessage(viewer, "no_permission");
            return;
        }
        if (auctionItem.getSellerUuid().equals(viewer.getUniqueId())) {
            plugin.getMessageManager().sendMessage(viewer, "cannot_bid_own_item");
            return;
        }
        // Clients 1.21.6+ : la mise se saisit dans un dialogue (mêmes vérifications dans AuctionManager#placeBid).
        DialogManager dialogs = plugin.getDialogManager();
        if (dialogs != null && dialogs.openBid(viewer, auctionItem)) {
            return;
        }
        // Placer le joueur en attente de saisie du montant.
        plugin.getChatInputManager().awaitBid(viewer.getUniqueId(), auctionItem.getId());
        viewer.closeInventory();
        double minIncrement = plugin.getAuctionManager().minBidIncrement(auctionItem);
        double nextMin = auctionItem.hasBid() ? auctionItem.getHighestBid() + minIncrement : auctionItem.getStartingPrice();
        Map<String, String> ph = new java.util.HashMap<>();
        ph.put("item_name", plugin.getAuctionManager().getItemNameForMessage(auctionItem.getItemStack()));
        ph.put("min_bid", plugin.getEconomyProvider().formatCurrency(nextMin));
        plugin.getMessageManager().sendMessage(viewer, "bid_prompt", ph);
    }
}
