package org.Cry_Legende.sHAuctions.manager;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.ConfigManager;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.database.dao.AuctionDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.BidOutcome;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.ExpiredEntry;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.Sale;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.Settlement;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.SettleKind;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.StaleClaim;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.UncertainCommit;
import org.Cry_Legende.sHAuctions.economy.EconomyProvider;
import org.Cry_Legende.sHAuctions.event.AuctionItemCancelledEvent;
import org.Cry_Legende.sHAuctions.event.AuctionItemExpiredEvent;
import org.Cry_Legende.sHAuctions.event.AuctionItemPurchasedEvent;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.Cry_Legende.sHAuctions.model.ExpiredItem;
import org.Cry_Legende.sHAuctions.network.NetBus;
import org.Cry_Legende.sHAuctions.util.Fils;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Les opérations de l'HDV, sur un serveur seul comme en réseau : c'est la base MariaDB qui décide.
 *
 * <ul>
 *   <li><b>Achat</b> : l'annonce est d'abord réservée (UPDATE conditionnel, un seul acheteur et un seul serveur
 *   gagnent), puis l'acheteur paie, le vendeur est payé, et l'annonce est supprimée avec l'écriture de la vente dans une
 *   seule transaction. Un achat qui échoue en route rend l'argent et libère la réservation.</li>
 *   <li><b>Mise</b> : l'argent est mis de côté, puis une transaction verrouille l'enchère, revérifie tout et rend
 *   l'enchérisseur qu'elle remplace : c'est lui, et lui seul, qui est remboursé.</li>
 *   <li><b>Annulation</b> et <b>échéance</b> : transaction qui verrouille, supprime et range l'objet ; le
 *   remboursement ou le paiement se calcule sur la ligne verrouillée. En réseau, les échéances ne tournent que sur le
 *   serveur meneur.</li>
 *   <li><b>Joueur sur un autre serveur</b> : les avis (surenchère, vente, enchère gagnée, annulation) lui sont envoyés
 *   par le bus ; les menus ouverts partout se rafraîchissent.</li>
 * </ul>
 *
 * <p>Fils : les vérifications de départ se font sur le fil principal, puis l'opération continue sur un fil de flux
 * ({@link Fils}) : les requêtes y tournent, et chaque étape de jeu (argent, inventaire, messages, menus) repasse sur le
 * fil principal. Le fil principal n'attend jamais la base.</p>
 */
public final class SharedFlows {

    /** Rendu par {@link #list} quand l'objet n'était plus entièrement dans l'inventaire. */
    public static final long ITEM_NOT_REMOVED = -2;
    /** Une réservation plus vieille que ce délai est orpheline (serveur arrêté au milieu d'une opération). */
    private static final long STALE_SECONDS = 600;
    private static final String LEADER_TASK = "shauctions-echeances";

    private final SHAuctions plugin;
    private final AuctionManager am;
    private final NetBus bus;
    private final MariaAuctionDAO auctions;
    private final String channel;
    private final Fils fils;
    private final Set<Long> staleWarned = ConcurrentHashMap.newKeySet();
    private NetBus.Leader leader;

    public SharedFlows(SHAuctions plugin, AuctionManager am, NetBus bus, MariaAuctionDAO auctions, String channel) {
        this.plugin = plugin;
        this.am = am;
        this.bus = bus;
        this.auctions = auctions;
        this.channel = channel;
        this.fils = plugin.getFils();
    }

    public void enable() {
        bus.listen(channel, this::onMessage);
        leader = bus.leader(LEADER_TASK,
            () -> plugin.getLogger().info("Ce serveur règle les échéances de l'HDV pour tout le réseau."),
            () -> plugin.getLogger().info("Ce serveur ne règle plus les échéances de l'HDV."));
    }

    public void disable() {
        if (leader != null) {
            leader.release();
            leader = null;
        }
    }

    /** Vrai si ce serveur règle les échéances (toujours seul, le meneur en réseau). */
    public boolean isExpiryOwner() {
        NetBus.Leader current = leader;
        return current != null && current.isLeader();
    }

    private ConfigManager config() {
        return plugin.getConfigManager();
    }

    private MessageManager messages() {
        return plugin.getMessageManager();
    }

    private EconomyProvider economy() {
        return plugin.getEconomyProvider();
    }

    private AuctionDAO dao() {
        return plugin.getDatabaseManager().getAuctionDAO();
    }

    private static long now() {
        return System.currentTimeMillis() / 1000L;
    }

    /** Détail d'erreur montré au joueur (messages.yml, erreurs-detail.*). */
    private Map<String, String> detail(String key) {
        return Map.of("error_details", messages().getMessage("erreurs-detail." + key, false));
    }

    // ------------------------------------------------------------------ présence

    private static Player local(UUID uuid) {
        Player player = uuid == null ? null : Bukkit.getPlayer(uuid);
        return player != null && player.isOnline() ? player : null;
    }

    /** Connecté sur un autre serveur du réseau. */
    private boolean elsewhere(UUID uuid) {
        if (uuid == null || local(uuid) != null) {
            return false;
        }
        String server = bus.serverOf(uuid);
        return server != null && !server.equals(bus.serverName());
    }

    private boolean onlineAnywhere(UUID uuid) {
        return local(uuid) != null || elsewhere(uuid);
    }

    // ------------------------------------------------------------------ bus

    /**
     * Message à un joueur : direct s'il est ici, par le bus s'il est sur un autre serveur, rien s'il est hors ligne.
     * Fil principal.
     *
     * @param soundKey clé de config du son (misc.sound_on_...), ou null
     */
    private void notify(UUID target, String key, Map<String, String> placeholders, String soundKey) {
        Player player = local(target);
        if (player != null) {
            messages().sendMessage(player, key, placeholders);
            if (soundKey != null) {
                am.playSound(player, config().getString(soundKey));
            }
            return;
        }
        if (!elsewhere(target)) {
            return;
        }
        JsonObject o = new JsonObject();
        o.addProperty("type", "notice");
        o.addProperty("uuid", target.toString());
        o.addProperty("key", key);
        JsonObject ph = new JsonObject();
        placeholders.forEach(ph::addProperty);
        o.add("ph", ph);
        if (soundKey != null) {
            o.addProperty("sound", soundKey);
        }
        bus.publish(channel, o);
    }

    /**
     * Une annonce a changé : le cache la relit (fil de flux), puis les autres serveurs sont prévenus pour leurs menus.
     */
    private void changed(String kind, long id, UUID seller, UUID buyer) {
        plugin.getDatabaseManager().getAuctionCache().reload(id);
        JsonObject o = new JsonObject();
        o.addProperty("type", "changed");
        o.addProperty("kind", kind);
        o.addProperty("id", id);
        o.addProperty("seller", seller.toString());
        if (buyer != null) {
            o.addProperty("buyer", buyer.toString());
        }
        bus.publish(channel, o);
    }

    /** Annonce d'une enchère sur les autres serveurs. */
    void announce(String sellerName, AuctionItem auction) {
        String item = auction.getItemSerialized();
        if (item == null) {
            return;
        }
        JsonObject o = new JsonObject();
        o.addProperty("type", "announce");
        o.addProperty("seller", sellerName);
        o.addProperty("sellerUuid", auction.getSellerUuid().toString());
        o.addProperty("id", auction.getId());
        o.addProperty("price", auction.getPrice());
        o.addProperty("expire", auction.getExpireTimestamp());
        o.addProperty("kind", auction.getType());
        o.addProperty("item", item);
        bus.publish(channel, o);
    }

    /** Nouvelle annonce du serveur (fil de flux) : cache, menus ouverts et annonce sur les autres serveurs. */
    public void serverListed(AuctionItem auction) {
        changed("listed", auction.getId(), auction.getSellerUuid(), null);
        announce(auction.getSellerName(), auction);
    }

    /** Message à tous les joueurs des autres serveurs (résultat d'une enchère du serveur). */
    public void broadcast(String key, Map<String, String> placeholders) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "broadcast");
        o.addProperty("key", key);
        JsonObject ph = new JsonObject();
        placeholders.forEach(ph::addProperty);
        o.add("ph", ph);
        bus.publish(channel, o);
    }

    /** Message d'un autre serveur (fil principal). */
    private void onMessage(JsonObject o) {
        String type = text(o, "type");
        if (type == null) {
            return;
        }
        try {
            switch (type) {
                case "notice" -> {
                    Player player = local(UUID.fromString(text(o, "uuid")));
                    if (player == null) {
                        return;
                    }
                    messages().sendMessage(player, text(o, "key"), placeholders(o));
                    String sound = text(o, "sound");
                    if (sound != null) {
                        am.playSound(player, config().getString(sound));
                    }
                }
                case "changed" -> {
                    String buyer = text(o, "buyer");
                    long id = o.get("id").getAsLong();
                    UUID seller = UUID.fromString(text(o, "seller"));
                    UUID buyerUuid = buyer == null ? null : UUID.fromString(buyer);
                    String kind = text(o, "kind");
                    // relue hors du fil principal, puis les menus ouverts ici se rafraîchissent
                    fils.flux(() -> {
                        plugin.getDatabaseManager().getAuctionCache().reload(id);
                        fils.plusTard(() -> plugin.getMenuRefreshListener().refreshFromNetwork(kind, id, seller, buyerUuid));
                    });
                }
                case "announce" -> {
                    long expire = o.has("expire") ? o.get("expire").getAsLong() : 0L;
                    String kind = text(o, "kind") != null ? text(o, "kind") : AuctionItem.TYPE_BID;
                    AuctionItem auction = new AuctionItem(o.get("id").getAsLong(), UUID.fromString(text(o, "sellerUuid")), text(o, "seller"),
                        text(o, "item"), o.get("price").getAsDouble(), 0L, expire, kind, -1, null, null);
                    am.sendBidAnnouncement(text(o, "seller"), auction);
                }
                case "broadcast" -> plugin.getServerAuctions().broadcastLocal(text(o, "key"), placeholders(o));
                default -> {
                    // type inconnu : message d'une version plus récente, ignoré
                }
            }
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Message réseau de l'HDV illisible : " + o, e);
        }
    }

    private static Map<String, String> placeholders(JsonObject o) {
        Map<String, String> ph = new HashMap<>();
        if (o.has("ph") && o.get("ph").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("ph").entrySet()) {
                ph.put(e.getKey(), e.getValue().getAsString());
            }
        }
        return ph;
    }

    private static String text(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    // ------------------------------------------------------------------ mise en vente

    /**
     * Met en vente (fil de flux) : l'annonce est écrite réservée (invisible), l'objet quitte l'inventaire (fil principal),
     * puis l'annonce devient visible. Personne ne peut donc acheter un objet encore dans l'inventaire du vendeur, et un
     * vendeur parti entre-temps garde son objet.
     *
     * @param itemToSell copie de l'objet, faite sur le fil principal au moment de la commande
     * @return l'id de l'annonce, -1 si la base a refusé, {@link #ITEM_NOT_REMOVED} si l'objet n'y était plus
     */
    long list(Player seller, ItemStack itemToSell, double price, long duration, String type) {
        String token = UUID.randomUUID().toString();
        long id = auctions.insertListing(seller.getUniqueId(), seller.getName(), itemToSell, price, duration, type, token, bus.serverName());
        if (id == -1) {
            return -1;
        }
        int wanted = itemToSell.getAmount();
        int missing = fils.principal(() -> {
            if (!seller.isOnline()) {
                return wanted;
            }
            int left = seller.getInventory().removeItem(itemToSell.clone()).values().stream().mapToInt(ItemStack::getAmount).sum();
            int removed = wanted - left;
            if (left > 0 && removed > 0) {
                // une partie seulement : elle est rendue, l'annonce n'aura pas lieu
                ItemStack back = itemToSell.clone();
                back.setAmount(removed);
                am.giveOrDrop(seller, back);
            }
            return left;
        });
        if (missing > 0) {
            if (!auctions.deleteClaimed(id, token)) {
                plugin.getLogger().warning("Listing " + id + " by " + seller.getName() + " stays reserved and invisible; it will be deleted by the expiry task.");
            }
            plugin.getLogger().warning("Listing " + id + " by " + seller.getName() + " cancelled: the item was no longer fully in the inventory.");
            return ITEM_NOT_REMOVED;
        }
        if (!auctions.releaseClaim(id, token) && !auctions.releaseClaim(id, token)) {
            // Base injoignable : l'annonce reste invisible, l'objet est rendu et la tâche des échéances la supprimera
            fils.principal(() -> am.giveOrDrop(seller, itemToSell.clone()));
            auctions.deleteClaimed(id, token);
            plugin.getLogger().severe("Listing " + id + " by " + seller.getName() + " could not be published (database); item given back.");
            return -1;
        }
        changed("listed", id, seller.getUniqueId(), null);
        return id;
    }

    // ------------------------------------------------------------------ achat

    /** Achat d'une vente directe (fil principal) : vérifications, puis la suite hors du fil principal. */
    void purchase(Player buyer, long auctionId) {
        if (!buyer.hasPermission("shauctions.buy")) {
            messages().sendMessage(buyer, "no_permission");
            return;
        }
        AuctionItem listed = dao().getAuctionById(auctionId);
        if (listed == null || listed.isBid()) {
            messages().sendMessage(buyer, "item_not_found");
            return;
        }
        if (listed.getSellerUuid().equals(buyer.getUniqueId())) {
            messages().sendMessage(buyer, "cannot_buy_own_item");
            return;
        }
        if (listed.isExpired()) {
            messages().sendMessage(buyer, "item_not_found_or_expired");
            return;
        }
        // Vente du serveur : le prix n'est versé à personne, et un inventaire plein envoie le lot dans les invendus
        boolean server = listed.isServerAuction();
        if (!economy().isEconomyReady()) {
            messages().sendMessage(buyer, "economy_disabled_error");
            return;
        }
        if (!economy().hasEnough(buyer, listed.getPrice())) {
            messages().sendMessage(buyer, "not_enough_money", Map.of("price", economy().formatCurrency(listed.getPrice())));
            return;
        }
        if (!server && buyer.getInventory().firstEmpty() == -1) {
            messages().sendMessage(buyer, "inventory_full");
            return;
        }
        if (listed.getItemStack() == null) {
            plugin.getLogger().severe("Critical error: Failed to deserialize item for auction " + auctionId + " during purchase (pre-transaction).");
            messages().sendMessage(buyer, "generic_error_occurred", detail("objet-illisible"));
            return;
        }
        fils.flux(() -> purchaseFlow(buyer, auctionId));
    }

    private void purchaseFlow(Player buyer, long auctionId) {
        // 1. Réservation : un seul acheteur, un seul serveur l'obtient
        String token = UUID.randomUUID().toString();
        AuctionItem auction;
        try {
            auction = auctions.claimForPurchase(auctionId, token, bus.serverName());
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "Purchase of auction " + auctionId + " by " + buyer.getName() + ": reservation failed", e);
            fils.principal(() -> messages().sendMessage(buyer, "generic_error_occurred", detail("base")));
            return;
        }
        if (auction == null) {
            fils.principal(() -> messages().sendMessage(buyer, "item_not_found"));
            return;
        }
        ItemStack item = auction.getItemStack();
        double price = auction.getPrice();
        boolean server = auction.isServerAuction();
        if (item == null) {
            auctions.releaseClaim(auctionId, token);
            fils.principal(() -> messages().sendMessage(buyer, "generic_error_occurred", detail("objet-illisible")));
            return;
        }

        // 2. Argent (fil principal) : l'acheteur paie, le vendeur est payé ; un échec rend tout et libère la réservation
        OfflinePlayer seller = Bukkit.getOfflinePlayer(auction.getSellerUuid());
        Boolean sellerOnline = fils.principal(() -> {
            if (!buyer.isOnline()) {
                return null;
            }
            if (!economy().withdraw(buyer, price)) {
                messages().sendMessage(buyer, "generic_error_occurred", detail("retrait"));
                return null;
            }
            if (!server && !economy().deposit(seller, price)) {
                economy().deposit(buyer, price);
                plugin.getLogger().severe("Critical error: Failed to deposit money to seller " + auction.getSellerName() + " (UUID: " + auction.getSellerUuid()
                    + ") for auction " + auctionId + ". Buyer " + buyer.getName() + " was refunded.");
                messages().sendMessage(buyer, "generic_error_occurred", detail("versement"));
                return null;
            }
            return local(auction.getSellerUuid()) != null;
        });
        if (sellerOnline == null) {
            auctions.releaseClaim(auctionId, token);
            return;
        }

        // 3. Annonce supprimée et vente écrite ensemble
        String itemName = am.getItemNameForMessage(item);
        boolean sellerNotified = server || sellerOnline || elsewhere(auction.getSellerUuid());
        Sale sale = new Sale(auctionId, auction.getSellerUuid(), auction.getSellerName(), buyer.getUniqueId(), buyer.getName(), itemName,
            auction.getItemSerialized(), price, AuctionItem.TYPE_SALE, sellerNotified);
        Boolean finalized = finalizePurchase(auctionId, token, sale);
        if (Boolean.FALSE.equals(finalized)) {
            // La réservation a disparu sans nous : rien n'est livré, les deux virements sont repris
            fils.principal(() -> {
                if (!server && !economy().withdraw(seller, price)) {
                    plugin.getLogger().severe("Critical error: auction " + auctionId + " lost its reservation and " + economy().formatCurrency(price)
                        + " could not be taken back from seller " + auction.getSellerUuid() + ". Manual check needed.");
                }
                economy().deposit(buyer, price);
                messages().sendMessage(buyer, "item_not_found");
            });
            return;
        }
        if (finalized == null) {
            plugin.getLogger().severe("Critical error: auction " + auctionId + " was paid by " + buyer.getName() + " (" + logPrice(price) + ") and is delivered, "
                + "but the database did not confirm its removal: row stays reserved (claim BUY), delete it and add the sale by hand.");
        }
        changed("removed", auctionId, auction.getSellerUuid(), buyer.getUniqueId());

        // 4. Livraison et avis (fil principal) ; un acheteur parti entre-temps reçoit l'objet dans ses invendus
        boolean delivered = fils.principal(() -> {
            am.invalidateDialogs(auctionId);
            if (!buyer.isOnline()) {
                return false;
            }
            boolean sentToExpired = false;
            if (server) {
                sentToExpired = !(buyer.getInventory().firstEmpty() != -1 && plugin.getServerAuctions().deliver(buyer, item, auctionId));
            } else {
                am.giveOrDrop(buyer, item.clone());
            }
            am.writeLog("achats", "achats", "%buyer% -> achète %amount% x %item% à %seller% (%price% SHCoins)",
                "%buyer%", buyer.getName(),
                "%seller%", auction.getSellerName(),
                "%amount%", String.valueOf(item.getAmount()),
                "%item%", itemName,
                "%price%", logPrice(price));
            messages().sendMessage(buyer, "item_purchased_successfully", Map.of("item_name", itemName,
                "price", economy().formatCurrency(price), "seller", auction.getSellerName()));
            am.playSound(buyer, config().getString("misc.sound_on_purchase"));
            if (sentToExpired) {
                messages().sendMessage(buyer, "server_sale_sent_to_expired", Map.of("item_name", itemName));
            }
            if (!server) {
                notify(auction.getSellerUuid(), "item_sold_successfully", Map.of("item_name", itemName,
                    "price", economy().formatCurrency(price)), "misc.sound_on_sell");
            }
            if (config().getBoolean("misc.log_transactions", true)) {
                plugin.getLogger().info(String.format("ACHAT: %s a acheté %d x %s de %s pour %s. (ID Enchère: %d)", buyer.getName(), item.getAmount(),
                    itemName, auction.getSellerName(), economy().formatCurrency(price), auctionId));
            }
            AuctionItem snapshot = new AuctionItem(auctionId, auction.getSellerUuid(), auction.getSellerName(), item.clone(), price,
                auction.getListTimestamp(), auction.getExpireTimestamp());
            Bukkit.getPluginManager().callEvent(new AuctionItemPurchasedEvent(snapshot, buyer));
            return !sentToExpired;
        });
        if (!delivered) {
            toExpired(auctionId, buyer.getUniqueId(), buyer.getName(), item);
        }
    }

    /**
     * @return vrai si l'annonce est supprimée et la vente écrite, faux si la réservation n'est plus la nôtre (rien
     *         n'a été écrit), null si la base n'a pas pu confirmer
     */
    private Boolean finalizePurchase(long auctionId, String token, Sale sale) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return auctions.finalizePurchase(auctionId, token, sale);
            } catch (SQLException e) {
                plugin.getLogger().log(Level.WARNING, "Purchase of auction " + auctionId + ": finalization failed (attempt " + (attempt + 1) + ")", e);
                Boolean stillOurs = auctions.isClaimedBy(auctionId, token);
                if (Boolean.FALSE.equals(stillOurs)) {
                    // la réservation n'est plus là : la transaction a bien été enregistrée
                    return Boolean.TRUE.equals(auctions.isGone(auctionId)) ? Boolean.TRUE : null;
                }
                if (stillOurs == null) {
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * Range un objet dans les invendus de son nouveau propriétaire (fil de flux) : acheteur ou gagnant parti au mauvais
     * moment, lot du serveur sans place libre. Dernier recours si la base refuse : {@link AuctionManager#rescueItem}.
     */
    private void toExpired(long auctionId, UUID owner, String ownerName, ItemStack item) {
        if (!plugin.getDatabaseManager().getExpiredItemDAO().addExpiredItem(auctionId, owner, ownerName, item.clone(), now())) {
            fils.principal(() -> am.rescueItem(owner, item, auctionId));
        }
    }

    // ------------------------------------------------------------------ mise

    /**
     * Mise sur une enchère (fil principal) : vérifications et argent mis de côté, puis la transaction hors du fil
     * principal. {@code result} reçoit, sur le fil principal, vrai si la mise est prise.
     */
    void placeBid(Player bidder, long auctionId, double amount, Consumer<Boolean> result) {
        AuctionItem auction = dao().getAuctionById(auctionId);
        if (auction == null || !auction.isBid()) {
            refuse(bidder, "item_not_found_or_expired", Map.of(), result);
            return;
        }
        if (auction.isExpired()) {
            refuse(bidder, "bid_auction_ended", Map.of(), result);
            return;
        }
        if (auction.getSellerUuid().equals(bidder.getUniqueId())) {
            refuse(bidder, "cannot_bid_own_item", Map.of(), result);
            return;
        }
        if (auction.hasBid() && bidder.getUniqueId().equals(auction.getHighestBidderUuid())) {
            refuse(bidder, "already_highest_bidder", Map.of(), result);
            return;
        }
        double minIncrement = am.minBidIncrement(auction);
        double minRequired = auction.hasBid() ? auction.getHighestBid() + minIncrement : auction.getStartingPrice();
        if (amount < minRequired) {
            refuse(bidder, "bid_too_low", Map.of("min_bid", economy().formatCurrency(minRequired)), result);
            return;
        }
        if (!economy().isEconomyReady()) {
            refuse(bidder, "economy_disabled_error", Map.of(), result);
            return;
        }
        if (!economy().hasEnough(bidder, amount)) {
            refuse(bidder, "not_enough_money", Map.of("price", economy().formatCurrency(amount)), result);
            return;
        }
        // L'argent est mis de côté avant la transaction ; il est rendu si la mise n'est pas prise
        if (!economy().withdraw(bidder, amount)) {
            refuse(bidder, "generic_error_occurred", detail("retrait"), result);
            return;
        }
        long antiSnipe = config().getLong("bids.anti_snipe_seconds", 30);
        long extension = config().getLong("bids.anti_snipe_extension_seconds", 30);
        fils.flux(() -> bidFlow(bidder, auctionId, amount, minIncrement, antiSnipe, extension, result));
    }

    private void refuse(Player bidder, String key, Map<String, String> placeholders, Consumer<Boolean> result) {
        messages().sendMessage(bidder, key, placeholders);
        result.accept(false);
    }

    private void bidFlow(Player bidder, long auctionId, double amount, double minIncrement, long antiSnipe, long extension, Consumer<Boolean> result) {
        String token = UUID.randomUUID().toString();
        BidOutcome outcome;
        try {
            outcome = auctions.placeBid(auctionId, bidder.getUniqueId(), bidder.getName(), amount, minIncrement, antiSnipe, extension,
                token, bus.serverName());
        } catch (UncertainCommit e) {
            Boolean recorded = auctions.bidRecorded(token);
            if (Boolean.TRUE.equals(recorded)) {
                outcome = (BidOutcome) e.result();
            } else if (Boolean.FALSE.equals(recorded)) {
                refunded(bidder, amount, "bid_failed_retry", Map.of(), result);
                return;
            } else {
                plugin.getLogger().severe("Critical error: bid of " + logPrice(amount) + " by " + bidder.getName() + " on auction " + auctionId
                    + " not confirmed by the database; money kept. Check shauctions_bids token " + token + " by hand.");
                fils.principal(() -> {
                    messages().sendMessage(bidder, "generic_error_occurred", detail("base"));
                    result.accept(false);
                });
                return;
            }
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "Bid on auction " + auctionId + " by " + bidder.getName() + " failed; refunded", e);
            refunded(bidder, amount, "bid_failed_retry", Map.of(), result);
            return;
        }

        switch (outcome.status()) {
            case OK -> {
            }
            case GONE -> {
                refunded(bidder, amount, "item_not_found_or_expired", Map.of(), result);
                return;
            }
            case ENDED -> {
                refunded(bidder, amount, "bid_auction_ended", Map.of(), result);
                return;
            }
            case OWN -> {
                refunded(bidder, amount, "cannot_bid_own_item", Map.of(), result);
                return;
            }
            case ALREADY_HIGHEST -> {
                refunded(bidder, amount, "already_highest_bidder", Map.of(), result);
                return;
            }
            case TOO_LOW -> {
                double minRequired = outcome.minRequired();
                refunded(bidder, amount, "bid_too_low", Map.of("min_bid", fils.principal(() -> economy().formatCurrency(minRequired))), result);
                return;
            }
        }

        AuctionItem row = outcome.auction();
        changed("bid", auctionId, row.getSellerUuid(), null);
        BidOutcome taken = outcome;
        fils.principal(() -> {
            String itemName = am.getItemNameForMessage(row.getItemStack());
            // L'enchérisseur remplacé est celui de la ligne verrouillée : remboursé une fois, ici
            if (taken.previousBidder() != null) {
                OfflinePlayer previous = Bukkit.getOfflinePlayer(taken.previousBidder());
                if (!economy().deposit(previous, taken.previousBid())) {
                    plugin.getLogger().severe("Critical error: outbid " + taken.previousBidderName() + " (" + taken.previousBidder() + ") could not be refunded "
                        + logPrice(taken.previousBid()) + " for auction " + auctionId + ". Refund by hand.");
                }
                notify(taken.previousBidder(), "bid_outbid", Map.of("item_name", itemName,
                    "amount", economy().formatCurrency(taken.previousBid())), "misc.sound_on_outbid");
            }
            if (bidder.isOnline()) {
                messages().sendMessage(bidder, "bid_placed_successfully", Map.of("item_name", itemName, "amount", economy().formatCurrency(amount)));
                am.playSound(bidder, config().getString("misc.sound_on_sell"));
                if (taken.extended()) {
                    messages().sendMessage(bidder, "bid_time_extended", Map.of("seconds", String.valueOf(extension)));
                }
            }
            if (taken.extended() && config().getBoolean("misc.log_transactions", true)) {
                plugin.getLogger().info(String.format("ANTI-SNIPE: enchère %d prolongée de %ds (offre de dernière seconde).", auctionId, extension));
            }
            am.logBid(bidder, row, amount);
            if (config().getBoolean("misc.log_transactions", true)) {
                plugin.getLogger().info(String.format("ENCHÈRE: %s a enchéri %s sur l'enchère %d.", bidder.getName(), economy().formatCurrency(amount), auctionId));
            }
            plugin.getGuiManager().refreshOpenBidMenus();
            result.accept(true);
        });
    }

    /** Mise non prise (fil de flux) : l'argent mis de côté est rendu, puis le refus est dit au joueur. */
    private void refunded(Player bidder, double amount, String key, Map<String, String> placeholders, Consumer<Boolean> result) {
        fils.principal(() -> {
            economy().deposit(bidder, amount);
            if (bidder.isOnline()) {
                messages().sendMessage(bidder, key, placeholders);
            }
            result.accept(false);
        });
    }

    // ------------------------------------------------------------------ annulation

    /**
     * Annulation par le vendeur ou le staff (fil principal) : vérifications, puis la transaction hors du fil principal.
     * {@code done} est lancé sur le fil principal si l'annonce a été retirée.
     */
    void cancel(Player canceller, long auctionId, boolean isAdminCancel, String reason, Runnable done) {
        AuctionItem listed = dao().getAuctionById(auctionId);
        if (listed == null) {
            messages().sendMessage(canceller, "item_not_found");
            return;
        }
        boolean canCancel = false;
        if (listed.getSellerUuid().equals(canceller.getUniqueId()) && canceller.hasPermission("shauctions.cancel.self")
            && config().getBoolean("misc.allow_self_cancel", true)) {
            canCancel = true;
        } else if (isAdminCancel && canceller.hasPermission("shauctions.cancel.others") && config().getBoolean("misc.allow_admin_cancel", true)) {
            canCancel = true;
        }
        if (!canCancel) {
            messages().sendMessage(canceller, "no_permission_cancel");
            return;
        }
        if (listed.getItemStack() == null) {
            plugin.getLogger().severe("Critical error: Failed to deserialize item for auction " + auctionId + " during cancellation.");
            messages().sendMessage(canceller, "generic_error_occurred", detail("objet-illisible"));
            return;
        }
        boolean isStaffCancel = isAdminCancel && !listed.getSellerUuid().equals(canceller.getUniqueId());
        String storedReason = isStaffCancel ? reason : null;
        // Une annulation staff passe toujours par les invendus pour que le vendeur voie la raison
        Player sellerHere = local(listed.getSellerUuid());
        boolean returnDirect = !isStaffCancel && sellerHere != null && sellerHere.getInventory().firstEmpty() != -1;
        boolean server = listed.isServerAuction();
        fils.flux(() -> cancelFlow(canceller, auctionId, reason, isStaffCancel, storedReason, returnDirect, server, done));
    }

    private void cancelFlow(Player canceller, long auctionId, String reason, boolean isStaffCancel, String storedReason, boolean returnDirect,
                            boolean server, Runnable done) {
        AuctionItem removed;
        try {
            // Enchère du serveur : l'objet affiché n'est rangé chez personne
            removed = auctions.cancel(auctionId, returnDirect || server ? null : new ExpiredEntry(now(), storedReason));
        } catch (UncertainCommit e) {
            Boolean gone = auctions.isGone(auctionId);
            if (Boolean.TRUE.equals(gone)) {
                removed = (AuctionItem) e.result();
            } else {
                if (gone == null) {
                    plugin.getLogger().severe("Critical error: cancellation of auction " + auctionId + " by " + canceller.getName()
                        + " not confirmed by the database. Check by hand whether it is still listed.");
                }
                fils.principal(() -> messages().sendMessage(canceller, "generic_error_occurred", detail("base")));
                return;
            }
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "Cancellation of auction " + auctionId + " failed", e);
            fils.principal(() -> messages().sendMessage(canceller, "generic_error_occurred", detail("base")));
            return;
        }
        if (removed == null) {
            fils.principal(() -> messages().sendMessage(canceller, "item_not_found"));
            return;
        }
        changed("removed", auctionId, removed.getSellerUuid(), null);
        AuctionItem row = removed;
        ItemStack itemToReturn = row.getItemStack();
        boolean returned = fils.principal(() -> {
            am.invalidateDialogs(auctionId);
            String itemName = am.getItemNameForMessage(itemToReturn);
            // Remboursement de l'offre en séquestre, lue sur la ligne verrouillée
            if (row.isBid() && row.hasBid() && row.getHighestBidderUuid() != null) {
                if (!economy().deposit(Bukkit.getOfflinePlayer(row.getHighestBidderUuid()), row.getHighestBid())) {
                    plugin.getLogger().severe("Critical error: bidder " + row.getHighestBidderName() + " could not be refunded "
                        + logPrice(row.getHighestBid()) + " after cancellation of auction " + auctionId + ". Refund by hand.");
                }
                notify(row.getHighestBidderUuid(), "bid_refunded_cancel", Map.of("item_name", itemName,
                    "amount", economy().formatCurrency(row.getHighestBid())), null);
            }
            boolean given = false;
            if (returnDirect) {
                Player seller = local(row.getSellerUuid());
                if (seller != null) {
                    am.giveOrDrop(seller, itemToReturn.clone());
                    messages().sendMessage(seller, "auction_cancelled_self", Map.of("item_name", itemName));
                    am.playSound(seller, config().getString("misc.sound_on_cancel"));
                    given = true;
                }
            }
            String why = (reason != null && !reason.isEmpty()) ? reason : messages().getMessage("erreurs-detail.sans-raison", false);
            if (isStaffCancel) {
                am.writeLog("staff", "staff", "%staff% -> annule l'annonce de %seller% (%amount% x %item%, raison : %reason%)",
                    "%staff%", canceller.getName(),
                    "%seller%", row.getSellerName(),
                    "%amount%", String.valueOf(itemToReturn.getAmount()),
                    "%item%", itemName,
                    "%reason%", why);
                if (canceller.isOnline()) {
                    messages().sendMessage(canceller, "admin_item_cancelled", Map.of("item_name", itemName, "seller", row.getSellerName(), "reason", why));
                }
                notify(row.getSellerUuid(), "auction_cancelled_admin", Map.of("item_name", itemName, "reason", why), null);
            } else {
                am.writeLog("retraits", "retraits", "%player% -> retire son annonce (%amount% x %item%)",
                    "%player%", canceller.getName(),
                    "%amount%", String.valueOf(itemToReturn.getAmount()),
                    "%item%", itemName);
                if (row.getSellerUuid().equals(canceller.getUniqueId()) && !given && canceller.isOnline()) {
                    messages().sendMessage(canceller, "item_sent_to_expired_after_cancel", Map.of("item_name", itemName));
                }
            }
            plugin.getLogger().info(String.format("ANNULATION: Enchère %d (%d x %s par %s) annulée par %s.%s", auctionId, itemToReturn.getAmount(),
                itemName, row.getSellerName(), canceller.getName(), (storedReason != null ? " Raison: " + storedReason : "")));
            AuctionItem snapshot = new AuctionItem(auctionId, row.getSellerUuid(), row.getSellerName(), itemToReturn.clone(), row.getPrice(),
                row.getListTimestamp(), row.getExpireTimestamp());
            Bukkit.getPluginManager().callEvent(new AuctionItemCancelledEvent(snapshot, canceller));
            if (done != null && canceller.isOnline()) {
                done.run();
            }
            return given;
        });
        // Rendu direct prévu mais vendeur parti entre-temps : l'objet va dans ses invendus
        if (returnDirect && !server && !returned) {
            toExpired(auctionId, row.getSellerUuid(), row.getSellerName(), itemToReturn);
        }
    }

    // ------------------------------------------------------------------ échéances (meneur seulement, fil de flux)

    void processExpired() {
        recoverStaleClaims();
        List<AuctionItem> expired = auctions.getExpiredAuctions();
        if (expired.isEmpty()) {
            return;
        }
        int processed = 0;
        for (AuctionItem candidate : expired) {
            ItemStack item = candidate.getItemStack();
            if (item == null) {
                if (am.unreadableWarned.add(candidate.getId())) {
                    plugin.getLogger().warning("Could not deserialize item for expired auction ID: " + candidate.getId() + ". Skipping (left in database).");
                }
                continue;
            }
            if (candidate.isBid() && candidate.hasBid() && !economy().isEconomyReady()) {
                continue; // le vendeur doit être payé : on attend l'économie
            }
            // État des joueurs lu sur le fil principal, avant la transaction
            UUID winner = candidate.hasBid() ? candidate.getHighestBidderUuid() : null;
            boolean[] presence = fils.principal(() -> new boolean[]{canReceiveNow(winner), local(candidate.getSellerUuid()) != null});
            boolean sellerNotified = presence[1] || elsewhere(candidate.getSellerUuid());
            Settlement settlement;
            try {
                settlement = auctions.settle(candidate.getId(), u -> u.equals(winner) && presence[0], u -> sellerNotified,
                    row -> am.getItemNameForMessage(row.getItemStack()));
            } catch (UncertainCommit e) {
                Boolean gone = auctions.isGone(candidate.getId());
                if (Boolean.TRUE.equals(gone)) {
                    settlement = (Settlement) e.result();
                } else {
                    if (gone == null) {
                        plugin.getLogger().severe("Critical error: settlement of auction " + candidate.getId() + " not confirmed by the database. "
                            + "If it is gone from " + "shauctions_auctions, pay the seller and give the item by hand.");
                    }
                    continue;
                }
            } catch (SQLException e) {
                plugin.getLogger().log(Level.WARNING, "Expired auction " + candidate.getId() + " could not be settled; retried next cycle", e);
                continue;
            }
            if (settlement == null) {
                // prolongée par l'anti-snipe, ou déjà réglée : le cache relit sa fin
                plugin.getDatabaseManager().getAuctionCache().reload(candidate.getId());
                continue;
            }
            AuctionItem row = settlement.auction();
            changed("removed", row.getId(), row.getSellerUuid(), settlement.kind() == SettleKind.AWARDED ? row.getHighestBidderUuid() : null);
            if (settlement.kind() == SettleKind.AWARDED) {
                award(settlement, item);
            } else {
                expire(settlement, item);
            }
            processed++;
        }
        if (processed > 0) {
            plugin.getLogger().info("Successfully processed " + processed + " expired auctions.");
        }
    }

    /** Le gagnant peut-il recevoir l'objet tout de suite, sur ce serveur ? Fil principal. */
    private boolean canReceiveNow(UUID winner) {
        Player player = local(winner);
        return player != null && player.getInventory().firstEmpty() != -1;
    }

    private void award(Settlement settlement, ItemStack item) {
        AuctionItem row = settlement.auction();
        long id = row.getId();
        double winningBid = row.getHighestBid();
        UUID winnerUuid = row.getHighestBidderUuid();
        String winnerName = row.getHighestBidderName() != null ? row.getHighestBidderName() : "?";
        // Enchère du serveur : l'offre gagnante (déjà prélevée) n'est versée à personne
        boolean server = row.isServerAuction();
        boolean delivered = fils.principal(() -> {
            String itemName = am.getItemNameForMessage(item);
            if (!server && !economy().deposit(Bukkit.getOfflinePlayer(row.getSellerUuid()), winningBid)) {
                plugin.getLogger().severe("Critical error: seller " + row.getSellerName() + " (" + row.getSellerUuid() + ") could not be paid "
                    + logPrice(winningBid) + " for won auction " + id + ". Pay by hand.");
            }
            am.invalidateDialogs(id);
            boolean given = true;
            if (!settlement.winnerToExpired()) {
                Player winner = local(winnerUuid);
                if (winner != null) {
                    if (server) {
                        plugin.getServerAuctions().deliver(winner, item, id);
                    } else {
                        am.giveOrDrop(winner, item.clone());
                    }
                    messages().sendMessage(winner, "bid_won", Map.of("item_name", itemName, "price", economy().formatCurrency(winningBid)));
                    am.playSound(winner, config().getString("misc.sound_on_bid_won"));
                } else {
                    given = false;
                }
            } else {
                notify(winnerUuid, "bid_won_sent_to_expired", Map.of("item_name", itemName), "misc.sound_on_bid_won");
            }
            am.writeLog("encheres", "encheres", "%winner% -> remporte %amount% x %item% de %seller% (%price% SHCoins)",
                "%winner%", winnerName,
                "%seller%", row.getSellerName(),
                "%amount%", String.valueOf(item.getAmount()),
                "%item%", itemName,
                "%price%", logPrice(winningBid));
            if (server) {
                plugin.getServerAuctions().announceResult(winnerName, item, winningBid);
            } else {
                notify(row.getSellerUuid(), "bid_sold_to_winner", Map.of("item_name", itemName,
                    "price", economy().formatCurrency(winningBid), "buyer", winnerName), "misc.sound_on_sell");
            }
            AuctionItem snapshot = new AuctionItem(id, row.getSellerUuid(), row.getSellerName(), item.clone(), winningBid, row.getListTimestamp(),
                row.getExpireTimestamp(), AuctionItem.TYPE_BID, winningBid, winnerUuid, row.getHighestBidderName());
            Bukkit.getPluginManager().callEvent(new AuctionItemPurchasedEvent(snapshot, local(winnerUuid)));
            plugin.getLogger().info(String.format("ENCHÈRE REMPORTÉE: %s remporte %d x %s pour %s (vendeur %s, ID %d).",
                winnerName, item.getAmount(), itemName, economy().formatCurrency(winningBid), row.getSellerName(), id));
            return given;
        });
        // Gagnant parti entre la transaction et la livraison : l'objet va dans ses invendus
        if (!delivered) {
            toExpired(id, winnerUuid, winnerName, item);
        }
    }

    private void expire(Settlement settlement, ItemStack item) {
        AuctionItem row = settlement.auction();
        long id = row.getId();
        fils.principal(() -> {
            am.invalidateDialogs(id);
            if (row.isServerAuction()) {
                plugin.getServerAuctions().endedWithoutBid(row, item);
                return;
            }
            String itemName = am.getItemNameForMessage(item);
            plugin.getLogger().info(String.format("EXPIRATION: Enchère %d (%d x %s par %s) a expiré.", id, item.getAmount(), itemName, row.getSellerName()));
            notify(row.getSellerUuid(), "item_sent_to_expired", Map.of("item_name", itemName), null);
            AuctionItem snapshot = new AuctionItem(id, row.getSellerUuid(), row.getSellerName(), item.clone(), row.getPrice(), row.getListTimestamp(),
                row.getExpireTimestamp());
            ExpiredItem entry = new ExpiredItem(-1, id, row.getSellerUuid(), row.getSellerName(), row.getItemSerialized(), row.getExpireTimestamp(), false);
            Bukkit.getPluginManager().callEvent(new AuctionItemExpiredEvent(snapshot, entry));
        });
    }

    /**
     * Réservations orphelines : une mise en vente interrompue est supprimée (l'objet est resté chez le vendeur), un
     * achat interrompu est signalé une fois pour une vérification à la main (on ne sait pas si l'argent a bougé).
     */
    private void recoverStaleClaims() {
        long olderThan = now() - STALE_SECONDS;
        List<StaleClaim> stale;
        try {
            stale = auctions.staleClaims(olderThan);
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Stale reservations could not be read", e);
            return;
        }
        for (StaleClaim claim : stale) {
            if ("LIST".equals(claim.kind())) {
                try {
                    if (auctions.deleteStaleListing(claim.id(), olderThan)) {
                        plugin.getLogger().warning("Interrupted listing " + claim.id() + " by " + claim.sellerName() + " (server " + claim.server()
                            + ") deleted: it was never published.");
                    }
                } catch (SQLException e) {
                    plugin.getLogger().log(Level.WARNING, "Interrupted listing " + claim.id() + " could not be deleted", e);
                }
            } else if (staleWarned.add(claim.id())) {
                plugin.getLogger().severe("Interrupted purchase of auction " + claim.id() + " (" + claim.sellerName() + ", " + logPrice(claim.price())
                    + ") reserved by " + claim.server() + " since " + claim.claimedAt() + ": check the buyer's and seller's balances, "
                    + "then delete the row or clear its claim_token by hand.");
            }
        }
    }

    private static String logPrice(double price) {
        return AuctionManager.logPrice(price);
    }
}
