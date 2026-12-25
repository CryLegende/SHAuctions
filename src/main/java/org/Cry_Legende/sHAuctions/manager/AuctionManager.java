package org.Cry_Legende.sHAuctions.manager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.Cry_Legende.socle.Dons;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.ConfigManager;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.database.dao.AuctionDAO;
import org.Cry_Legende.sHAuctions.database.dao.ExpiredItemDAO;
import org.Cry_Legende.sHAuctions.database.dao.SoldItemDAO;
import org.Cry_Legende.sHAuctions.dialog.DialogManager;
import org.Cry_Legende.sHAuctions.economy.EconomyProvider;
import org.Cry_Legende.sHAuctions.event.AuctionItemListedEvent;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.Cry_Legende.sHAuctions.model.ExpiredItem;
import org.Cry_Legende.sHAuctions.serverauction.ServerAuctionManager;
import org.Cry_Legende.sHAuctions.util.ActionLog;
import org.Cry_Legende.sHAuctions.util.Fils;
import org.Cry_Legende.sHAuctions.util.ItemUtil;
import org.Cry_Legende.sHAuctions.util.SerializationUtil;
import org.Cry_Legende.sHAuctions.util.TimeUtil;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Règles de l'HDV côté joueur : vérifications d'une mise en vente, textes et annonces, journaux. Les opérations
 * elles-mêmes (achat, mise, annulation, échéances) sont dans {@link SharedFlows}, qui décide en base.
 */
public class AuctionManager {

    private static final LegacyComponentSerializer SECTION = LegacyComponentSerializer.legacySection();

    private final SHAuctions plugin;
    private final ConfigManager configManager;
    private final MessageManager messageManager;
    private final AuctionDAO auctionDAO;
    private final SoldItemDAO soldItemDAO;
    private final ExpiredItemDAO expiredItemDAO;
    private final EconomyProvider economyProvider;
    private final PermissionManager permissionManager;
    private final Fils fils;

    // Annonces expirées illisibles déjà signalées : un seul avertissement par annonce
    final Set<Long> unreadableWarned = ConcurrentHashMap.newKeySet();
    // Mises en vente parties en base mais pas encore visibles, par vendeur : comptées dans ses limites
    private final ConcurrentHashMap<UUID, Integer> listingsInFlight = new ConcurrentHashMap<>();
    // Invendus en cours de récupération : un double clic n'en lance pas un second
    private final Set<Long> claimsInFlight = ConcurrentHashMap.newKeySet();
    // Ventes faites pendant l'absence des vendeurs connectés
    private final OfflineSalesRecap offlineSales;
    private SharedFlows shared;

    public AuctionManager(SHAuctions plugin) {
        this.plugin = plugin;
        this.configManager = plugin.getConfigManager();
        this.messageManager = plugin.getMessageManager();
        this.auctionDAO = plugin.getDatabaseManager().getAuctionDAO();
        this.soldItemDAO = plugin.getDatabaseManager().getSoldItemDAO();
        this.expiredItemDAO = plugin.getDatabaseManager().getExpiredItemDAO();
        this.economyProvider = plugin.getEconomyProvider();
        this.permissionManager = plugin.getPermissionManager();
        this.fils = plugin.getFils();
        // le montant s'écrit par l'économie (Vault), donc sur le fil principal
        this.offlineSales = new OfflineSalesRecap(soldItemDAO, fils::flux, sales -> fils.principal(() ->
            messageManager.getMessage(sales.count() == 1 ? "offline_sale_line" : "offline_sales_line", false, placeholders(sales))));
    }

    /** Branche les flux de l'HDV (appelé une fois, à l'activation). */
    public void setShared(SharedFlows shared) {
        this.shared = shared;
    }

    /**
     * L'enchère n'existe plus : les saisies par dialogue qui la visaient sont annulées (sans effet sur la saisie par chat).
     */
    void invalidateDialogs(long auctionId) {
        DialogManager dialogs = plugin.getDialogManager();
        if (dialogs != null) {
            dialogs.invalidateAuction(auctionId);
        }
    }

    public String getItemNameForMessage(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return messageManager.getMessage("objet-inconnu", false);
        }
        String name = ItemUtil.getItemName(item);
        if (name == null || name.isEmpty()) {
            ItemMeta meta = item.getItemMeta();
            name = meta != null && meta.hasItemName() ? meta.getItemName() : plugin.nomDuJeu(item);
        }
        return (name != null && !name.isEmpty()) ? name : ItemUtil.getMaterialNameFallback(item.getType());
    }

    /**
     * Écrit une ligne dans SHLogs : fichier et format lus dans la section logs de config.yml,
     * variables passées par paires (nom, valeur).
     */
    public void writeLog(String key, String defaultFile, String defaultFormat, String... variables) {
        String line = configManager.getString("logs." + key + ".format", defaultFormat);
        for (int i = 0; i + 1 < variables.length; i += 2) {
            line = line.replace(variables[i], String.valueOf(variables[i + 1]));
        }
        ActionLog.write(plugin, configManager.getString("logs." + key + ".file", defaultFile), line);
    }

    /**
     * Montant écrit tel quel dans les logs : exact, sans abréviation (1,234,567.5).
     */
    public static String logPrice(double price) {
        return new java.text.DecimalFormat("#,##0.##", java.text.DecimalFormatSymbols.getInstance(Locale.US)).format(price);
    }

    /**
     * Propose au vendeur d'annoncer publiquement l'enchère qu'il vient de lister, via deux boutons
     * cliquables dans le chat (Annoncer / Ignorer). Aucun ID n'est exposé : la commande exécutée ne
     * porte pas d'identifiant, l'enchère à annoncer est mémorisée côté serveur (map UUID -> id).
     */
    private void promptAnnounce(Player seller, long auctionId) {
        plugin.getChatInputManager().awaitAnnounce(seller.getUniqueId(), auctionId);
        messageManager.sendMessage(seller, "announce_prompt");
        Component yes = SECTION.deserialize(messageManager.getMessage("announce_yes_button", false))
            .clickEvent(ClickEvent.runCommand("/hdv announce"))
            .hoverEvent(HoverEvent.showText(SECTION.deserialize(messageManager.getMessage("announce_yes_hover", false))));
        Component no = SECTION.deserialize(messageManager.getMessage("announce_no_button", false))
            .clickEvent(ClickEvent.runCommand("/hdv announce no"))
            .hoverEvent(HoverEvent.showText(SECTION.deserialize(messageManager.getMessage("announce_no_hover", false))));
        seller.sendMessage(Component.text().append(yes).append(Component.text("  ")).append(no).build());
    }

    /**
     * Diffuse l'annonce d'une enchère à tous les joueurs connectés. Le nom de l'item est survolable : nom et description.
     */
    public void broadcastBidAnnouncement(Player seller, AuctionItem auctionItem) {
        if (auctionItem == null) return;
        ItemStack item = auctionItem.getItemStack();
        Map<String, String> placeholders = new HashMap<>();
        placeholders.put("player", seller.getName());
        placeholders.put("price", economyProvider.formatCurrencyDetailed(auctionItem.getPrice()));
        // %item_name% est gardé tel quel pour être remplacé par le nom survolable
        String template = messageManager.getMessage("bid_announcement", false, placeholders);
        Component message = itemAnnouncement(template, item, getItemNameForMessage(item), null, null);
        for (Player online : Bukkit.getOnlinePlayers()) {
            online.sendMessage(message);
        }
    }

    /**
     * Ligne d'annonce : %item_name% devient le nom de l'objet, survolable (nom et description). Avec une commande,
     * toute la ligne est cliquable et le reste de la ligne affiche {@code clickHover} au survol.
     */
    public Component itemAnnouncement(String template, ItemStack item, String itemLabel, String clickCommand, String clickHover) {
        StringBuilder hoverText = new StringBuilder(itemLabel);
        if (item != null) {
            ItemMeta meta = item.getItemMeta();
            if (meta != null && meta.hasLore()) {
                for (String loreLine : meta.getLore()) {
                    hoverText.append("\n").append(loreLine);
                }
            }
        }
        // Nom en jaune comme le reste de l'annonce, sauf si l'objet a ses propres couleurs
        Component name = SECTION.deserialize("§e" + itemLabel).hoverEvent(HoverEvent.showText(SECTION.deserialize(hoverText.toString())));
        String marker = "%item_name%";
        int idx = template.indexOf(marker);
        Component before;
        Component after;
        if (idx < 0) {
            before = SECTION.deserialize(template + " ");
            after = Component.empty();
        } else {
            before = SECTION.deserialize(template.substring(0, idx));
            after = SECTION.deserialize(template.substring(idx + marker.length()));
        }
        if (clickCommand != null) {
            ClickEvent click = ClickEvent.runCommand(clickCommand);
            HoverEvent<Component> hover = clickHover != null && !clickHover.isEmpty() ? HoverEvent.showText(SECTION.deserialize(clickHover)) : null;
            before = before.clickEvent(click).hoverEvent(hover);
            after = after.clickEvent(click).hoverEvent(hover);
            name = name.clickEvent(click);
        }
        return Component.text().append(before).append(name).append(after).build();
    }

    /**
     * Écart minimal entre deux mises : celui du lot pour une enchère du serveur, sinon bids.min_bid_increment.
     */
    public double minBidIncrement(AuctionItem auction) {
        double global = configManager.getDouble("bids.min_bid_increment", 1.0);
        if (auction == null || !auction.isServerAuction()) {
            return global;
        }
        ServerAuctionManager.LotData lot = plugin.getServerAuctions().lotOf(auction.getItemStack());
        return lot != null && lot.increment() > 0 ? lot.increment() : global;
    }

    /** Ligne SHLogs d'une mise acceptée. */
    void logBid(Player bidder, AuctionItem auction, double amount) {
        ItemStack item = auction.getItemStack();
        writeLog("mises", "encheres", "%player% -> mise %price% SHCoins sur %amount% x %item% de %seller%",
            "%player%", bidder.getName(),
            "%seller%", auction.getSellerName(),
            "%amount%", String.valueOf(item != null ? item.getAmount() : 1),
            "%item%", ChatColor.stripColor(getItemNameForMessage(item)),
            "%price%", logPrice(amount));
    }

    // ------------------------------------------------------------------ mise en vente

    /** Annonces du vendeur d'un type, en cours ou en train de partir en base. */
    private int listingsOf(Player seller, boolean bid) {
        int listed = bid ? auctionDAO.countBidAuctionsBySeller(seller.getUniqueId()) : auctionDAO.countSaleAuctionsBySeller(seller.getUniqueId());
        return listed + listingsInFlight.getOrDefault(seller.getUniqueId(), 0);
    }

    /** Cet objet peut être mis en vente directe par ce joueur ; sinon il en reçoit la raison (fil principal). */
    public boolean canListSale(Player seller, ItemStack itemInHand) {
        if (itemInHand == null || itemInHand.getType().isAir()) {
            messageManager.sendMessage(seller, "no_item_in_hand");
            return false;
        }
        if (isItemBlacklisted(itemInHand)) {
            messageManager.sendMessage(seller, "item_blacklisted", Map.of("item_name", getItemNameForMessage(itemInHand)));
            return false;
        }
        // Limite des ventes directes uniquement (les enchères ont leur propre limite séparée).
        int maxListings = permissionManager.getPlayerMaxListings(seller);
        if (maxListings != Integer.MAX_VALUE && listingsOf(seller, false) >= maxListings) {
            messageManager.sendMessage(seller, "auction_limit_reached", Map.of("limit", String.valueOf(maxListings)));
            return false;
        }
        int maxGlobalListings = configManager.getInt("auction_limits.max_global_listings", 0);
        if (maxGlobalListings > 0 && auctionDAO.countActiveAuctions() >= maxGlobalListings) {
            messageManager.sendMessage(seller, "global_auction_limit_reached");
            return false;
        }
        return true;
    }

    /** Vente directe de l'objet en main (fil principal) : vérifications, puis la mise en vente hors du fil principal. */
    public boolean createAuction(Player seller, ItemStack itemInHand, double price, long durationInSeconds) {
        if (!priceAllowed(seller, price, false) || !canListSale(seller, itemInHand) || !durationAllowed(seller, durationInSeconds)) {
            return false;
        }
        list(seller, itemInHand, price, durationInSeconds, AuctionItem.TYPE_SALE);
        return true;
    }

    /**
     * Met un item aux enchères (type BID). Le plus offrant remportera l'item à l'expiration.
     */
    public boolean createBidAuction(Player seller, ItemStack itemInHand, double startingPrice, long durationInSeconds) {
        if (itemInHand == null || itemInHand.getType().isAir()) {
            messageManager.sendMessage(seller, "no_item_in_hand");
            return false;
        }
        if (!priceAllowed(seller, startingPrice, true)) {
            return false;
        }
        if (isItemBlacklisted(itemInHand)) {
            messageManager.sendMessage(seller, "item_blacklisted", Map.of("item_name", getItemNameForMessage(itemInHand)));
            return false;
        }
        // Limite d'enchères séparée des ventes directes (perm shauctions.bidlimit.X / config bids.default_max_bid_listings_per_player).
        int maxBidListings = permissionManager.getPlayerMaxBidListings(seller);
        if (maxBidListings != Integer.MAX_VALUE && listingsOf(seller, true) >= maxBidListings) {
            messageManager.sendMessage(seller, "bid_limit_reached", Map.of("limit", String.valueOf(maxBidListings)));
            return false;
        }
        if (!durationAllowed(seller, durationInSeconds)) {
            return false;
        }
        list(seller, itemInHand, startingPrice, durationInSeconds, AuctionItem.TYPE_BID);
        return true;
    }

    /** Prix d'une vente ou départ d'une enchère accepté ; sinon le joueur reçoit les limites. {@code NaN} : prix illisible. */
    private boolean priceAllowed(Player seller, double price, boolean bid) {
        double min = configManager.getDouble("auction_limits.min_price", 0.01);
        double max = configManager.getDouble("auction_limits.max_price", 0);
        if (bid) {
            min = configManager.getDouble("bids.min_starting_price", min);
            max = configManager.getDouble("bids.max_starting_price", max);
        }
        // Un prix qui n'est pas un nombre passerait les comparaisons, l'infini rendrait l'annonce invendable
        if (Double.isFinite(price) && price > 0 && price >= min && (max <= 0 || price <= max)) {
            return true;
        }
        messageManager.sendMessage(seller, "invalid_price", Map.of(
            "min_price", economyProvider.formatCurrency(min),
            "max_price", economyProvider.formatCurrency(max)));
        return false;
    }

    /** Durée acceptée ; sinon le joueur reçoit les limites. */
    private boolean durationAllowed(Player seller, long durationInSeconds) {
        long minDuration = configManager.getLong("auction_limits.min_duration_seconds", 3600);
        long maxDurationConf = configManager.getLong("auction_limits.max_duration_seconds", 604800);
        if (durationInSeconds < minDuration || durationInSeconds > maxDurationConf) {
            messageManager.sendMessage(seller, "invalid_duration", Map.of(
                "min_duration", TimeUtil.formatDuration(minDuration),
                "max_duration", TimeUtil.formatDuration(maxDurationConf)));
            return false;
        }
        return true;
    }

    /** L'annonce part en base (fil de flux) ; la réponse au joueur revient sur le fil principal. */
    private void list(Player seller, ItemStack itemInHand, double price, long duration, String type) {
        // Une pile au-dessus de la limite du jeu ne peut pas être enregistrée : refusée ici avec sa raison, objet gardé
        if (itemInHand.getAmount() > SerializationUtil.MAX_AMOUNT) {
            messageManager.sendMessage(seller, "generic_error_occurred", Map.of("error_details",
                messageManager.getMessage("erreurs-detail.pile-trop-grande", false)));
            return;
        }
        ItemStack itemToSell = itemInHand.clone();
        UUID uuid = seller.getUniqueId();
        listingsInFlight.merge(uuid, 1, Integer::sum);
        fils.flux(() -> {
            long id;
            try {
                id = shared.list(seller, itemToSell, price, duration, type);
            } finally {
                listingsInFlight.computeIfPresent(uuid, (k, n) -> n > 1 ? n - 1 : null);
            }
            long listedId = id;
            fils.principal(() -> afterListing(seller, itemToSell, price, duration, type, listedId));
        });
    }

    private void afterListing(Player seller, ItemStack itemToSell, double price, long duration, String type, long id) {
        if (id == SharedFlows.ITEM_NOT_REMOVED || id < 0) {
            messageManager.sendMessage(seller, "generic_error_occurred", Map.of("error_details",
                messageManager.getMessage(id == SharedFlows.ITEM_NOT_REMOVED ? "erreurs-detail.retrait-inventaire" : "erreurs-detail.enregistrement", false)));
            return;
        }
        saveNow(seller);
        boolean bid = AuctionItem.TYPE_BID.equals(type);
        String itemName = getItemNameForMessage(itemToSell);
        if (bid) {
            writeLog("mises-aux-encheres", "mises-en-vente", "%player% -> met aux enchères %amount% x %item% (départ %price% SHCoins, durée %duration%)",
                "%player%", seller.getName(), "%amount%", String.valueOf(itemToSell.getAmount()), "%item%", itemName,
                "%price%", logPrice(price), "%duration%", TimeUtil.formatDuration(duration));
        } else {
            writeLog("mises-en-vente", "mises-en-vente", "%player% -> met en vente %amount% x %item% (%price% SHCoins, durée %duration%)",
                "%player%", seller.getName(), "%amount%", String.valueOf(itemToSell.getAmount()), "%item%", itemName,
                "%price%", logPrice(price), "%duration%", TimeUtil.formatDuration(duration));
        }
        if (seller.isOnline()) {
            messageManager.sendMessage(seller, bid ? "bid_listed_successfully" : "item_listed_successfully", Map.of(
                "item_name", itemName,
                "amount", String.valueOf(itemToSell.getAmount()),
                "price", economyProvider.formatCurrency(price),
                "duration", TimeUtil.formatDuration(duration)));
            messageManager.sendMessage(seller, "listing_promo_warning");
            if (bid) {
                promptAnnounce(seller, id);
            }
            playSound(seller, configManager.getString("misc.sound_on_sell"));
        }
        plugin.getLogger().info(String.format(bid ? "MISE EN ENCHÈRE: %s a listé %d x %s (départ %s) pendant %s. (ID: %d)"
                : "MISE EN VENTE: %s a listé %d x %s pour %s pendant %s. (ID: %d)",
            seller.getName(), itemToSell.getAmount(), itemName, economyProvider.formatCurrency(price), TimeUtil.formatDuration(duration), id));
        AuctionItem listed = auctionDAO.getAuctionById(id);
        if (listed != null) {
            Bukkit.getPluginManager().callEvent(new AuctionItemListedEvent(listed));
        }
    }

    // ------------------------------------------------------------------ opérations (voir SharedFlows)

    /**
     * Mise sur une enchère, saisie au chat ou dans un dialogue (fil principal). {@code result} reçoit, sur le fil
     * principal, vrai si la mise a été prise.
     */
    public void placeBid(Player bidder, long auctionId, double amount, Consumer<Boolean> result) {
        shared.placeBid(bidder, auctionId, amount, result);
    }

    public void placeBid(Player bidder, long auctionId, double amount) {
        placeBid(bidder, auctionId, amount, accepted -> {
        });
    }

    /** Achat d'une vente directe (fil principal). */
    public void purchaseAuction(Player buyer, long auctionId) {
        shared.purchase(buyer, auctionId);
    }

    /**
     * Annule une vente ou une enchère (fil principal). {@code done} est lancé sur le fil principal une fois l'annonce
     * retirée.
     *
     * @param reason Raison d'annulation staff (obligatoire pour une annulation admin d'autrui), null sinon : elle est
     *               gardée avec l'invendu pour que le vendeur sache que l'objet a été retiré par le staff.
     */
    public void cancelAuction(Player canceller, long auctionId, boolean isAdminCancel, String reason, Runnable done) {
        shared.cancel(canceller, auctionId, isAdminCancel, reason, done);
    }

    public void cancelAuction(Player canceller, long auctionId, boolean isAdminCancel, String reason) {
        cancelAuction(canceller, auctionId, isAdminCancel, reason, null);
    }

    /** Échéances : appelé par la tâche des échéances, sur un fil de flux. */
    public void processExpiredAuctions() {
        shared.processExpired();
    }

    /** Annonces bloquées par un arrêt au milieu d'une vente ou d'un achat (/shauctions blocked, release). */
    public BlockedListings blockedListings() {
        return shared.blocked();
    }

    /** Argent dû aux joueurs, que l'économie n'a pas encore pu verser. */
    public OwedMoney owedMoney() {
        return shared.owed();
    }

    /** Ventes faites pendant l'absence de chaque vendeur connecté. */
    public OfflineSalesRecap offlineSales() {
        return offlineSales;
    }

    /**
     * Connexion d'un vendeur : ses ventes pas encore annoncées sont lues hors du fil principal, puis écrites dans le chat
     * {@code delayTicks} ticks plus tard si {@code absence.message} le demande.
     */
    public void loadOfflineSales(Player player, long delayTicks) {
        offlineSales.forget(player.getUniqueId());
        fils.flux(() -> {
            if (!offlineSales.load(player.getUniqueId())) {
                return;
            }
            if (!player.isOnline()) {
                offlineSales.forget(player.getUniqueId());
            } else if (plugin.isEnabled() && configManager.getBoolean("absence.message", true)) {
                Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, () -> notifyOfflineSales(player), delayTicks);
            }
        });
    }

    /** Récapitulatif dans le chat. Accès base : à appeler hors du fil principal. */
    private void notifyOfflineSales(Player player) {
        SoldItemDAO.OfflineSales sales = player.isOnline() ? offlineSales.announce(player.getUniqueId()) : null;
        if (sales == null) {
            return;
        }
        fils.plusTard(() -> {
            if (!player.isOnline()) {
                return;
            }
            messageManager.sendMessage(player, sales.count() == 1 ? "offline_sale_single" : "offline_sales_recap", placeholders(sales));
            playSound(player, configManager.getString("misc.sound_on_sell"));
        });
    }

    private Map<String, String> placeholders(SoldItemDAO.OfflineSales sales) {
        return Map.of("count", String.valueOf(sales.count()), "item_name", String.valueOf(sales.lastItem()),
            "price", economyProvider.formatCurrency(sales.total()));
    }

    /**
     * Récupère un invendu (fil principal) : place vérifiée ici, l'invendu est marqué récupéré en base (une seule fois,
     * même avec deux clics), puis l'objet est donné sur le fil principal. {@code done} est lancé ensuite.
     */
    public void claimExpiredItem(Player player, long expiredItemId, Runnable done) {
        if (player.getInventory().firstEmpty() == -1) {
            messageManager.sendMessage(player, "inventory_full");
            return;
        }
        if (!claimsInFlight.add(expiredItemId)) {
            return;
        }
        fils.flux(() -> {
            try {
                claimFlow(player, expiredItemId, done);
            } finally {
                claimsInFlight.remove(expiredItemId);
            }
        });
    }

    private void claimFlow(Player player, long expiredItemId, Runnable done) {
        ExpiredItem expiredItem = expiredItemDAO.getUnclaimedExpiredItemById(expiredItemId);
        if (expiredItem == null) {
            fils.principal(() -> messageManager.sendMessage(player, "expired_item_not_found_or_claimed"));
            return;
        }
        if (!expiredItem.getOwnerUuid().equals(player.getUniqueId())) {
            fils.principal(() -> messageManager.sendMessage(player, "not_your_expired_item"));
            return;
        }
        ItemStack itemStack = expiredItem.getItemStack();
        if (itemStack == null) {
            plugin.getLogger().severe("Could not deserialize expired item ID: " + expiredItemId + " for player " + player.getName());
            fils.principal(() -> messageManager.sendMessage(player, "generic_error_occurred",
                Map.of("error_details", messageManager.getMessage("erreurs-detail.objet-illisible", false))));
            return;
        }
        // Marquer d'abord (UPDATE conditionnel) : si la base échoue ou si c'est déjà fait, rien n'est donné
        if (!expiredItemDAO.markAsClaimed(expiredItemId)) {
            plugin.getLogger().warning("Expired item ID " + expiredItemId + " could not be marked as claimed for " + player.getName()
                + " (already claimed or DB error). Nothing was given.");
            fils.principal(() -> messageManager.sendMessage(player, "expired_item_not_found_or_claimed"));
            return;
        }
        boolean given = fils.principal(() -> {
            if (!Fils.present(player) || plugin.getServerAuctions().mustWait(itemStack)) {
                return false;
            }
            // Lot d'une enchère du serveur : ses commandes, jamais l'objet affiché
            if (!plugin.getServerAuctions().deliver(player, itemStack, expiredItem.getOriginalAuctionId())) {
                giveOrDrop(player, itemStack.clone());
            }
            String itemName = getItemNameForMessage(itemStack);
            writeLog("retraits-invendus", "retraits", "%player% -> récupère ses invendus (%amount% x %item%)",
                "%player%", player.getName(),
                "%amount%", String.valueOf(itemStack.getAmount()),
                "%item%", itemName);
            messageManager.sendMessage(player, "expired_item_claimed", Map.of("item_name", itemName));
            playSound(player, configManager.getString("misc.sound_on_expire_claim"));
            plugin.getLogger().info(String.format("RÉCLAMATION: %s a réclamé l'item expiré %d x %s (ID Expiré: %d, ID Enchère Orig.: %d).",
                player.getName(), itemStack.getAmount(), itemName, expiredItemId, expiredItem.getOriginalAuctionId()));
            if (done != null) {
                done.run();
            }
            return true;
        });
        // Joueur parti avant de recevoir l'objet, ou serveur qui s'arrête : l'invendu redevient récupérable. Si la purge des
        // invendus récupérés (passage complet, autre fil) l'a effacé entre-temps, il est réécrit tel qu'il était.
        if (!given && !expiredItemDAO.markAsUnclaimed(expiredItemId)
            && !expiredItemDAO.addExpiredItem(expiredItem.getOriginalAuctionId(), expiredItem.getOwnerUuid(), expiredItem.getOwnerName(),
                itemStack, expiredItem.getExpirationTimestamp(), expiredItem.getCancelReason())) {
            plugin.getLogger().severe("Expired item ID " + expiredItemId + " was marked as claimed but " + player.getName()
                + " left before receiving it: give back by hand " + itemStack.getAmount() + " x " + getItemNameForMessage(itemStack) + ".");
        }
    }

    private boolean isItemBlacklisted(ItemStack item) {
        return item != null && configManager.isBlacklisted(item.getType());
    }

    /** Joue un son de la config (NOM ou NOM;volume;hauteur, vide ou none = aucun son). */
    public void playSound(Player player, String soundSpec) {
        configManager.play(player, soundSpec);
    }

    /**
     * Donne l'objet au joueur, comme /give : ce qui ne rentre pas est posé sur lui, à son nom, au lieu d'être perdu.
     */
    void giveOrDrop(Player player, ItemStack item) {
        Dons.donner(player, item);
        saveNow(player);
    }

    /**
     * Écrit tout de suite l'inventaire du joueur, que le serveur n'enregistre sinon que toutes les quelques minutes. La base a déjà
     * changé : sans cela, un serveur coupé net rendrait au vendeur un objet déjà en vente, ou perdrait celui qu'un acheteur a payé.
     * Fil principal.
     */
    public void saveNow(Player player) {
        if (Fils.present(player)) {
            player.saveData();
        }
    }

    /**
     * Dernier recours quand un objet ne peut pas être rangé dans les invendus (erreur base), sur le fil principal : il est
     * donné au propriétaire s'il est en ligne, sinon écrit dans la console (Base64) pour être restauré à la main.
     */
    void rescueItem(UUID ownerUuid, ItemStack item, long auctionId) {
        Player owner = Bukkit.getPlayer(ownerUuid);
        if (owner != null && owner.isOnline()) {
            if (!plugin.getServerAuctions().deliver(owner, item, auctionId)) {
                giveOrDrop(owner, item.clone());
            }
            plugin.getLogger().warning("Item of auction " + auctionId + " could not be stored in expired items; given directly to " + owner.getName() + ".");
        } else if (plugin.getServerAuctions().lotOf(item) != null) {
            plugin.getLogger().severe("Critical error: server auction lot " + auctionId + " could not be stored in expired items for winner " + ownerUuid
                + ". Run by hand once they are online: " + plugin.getServerAuctions().commandsFor(item, "<pseudo>"));
        } else {
            plugin.getLogger().severe("Critical error: item of auction " + auctionId + " could not be stored in expired items for owner " + ownerUuid
                + ". Serialized item: " + SerializationUtil.serializeItemStack(item));
        }
    }
}
