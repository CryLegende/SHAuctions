package org.Cry_Legende.sHAuctions.manager;

import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.Bid;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.Claim;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.Dossier;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.Reserved;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.Sale;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.Cry_Legende.sHAuctions.model.Owed;
import org.Cry_Legende.sHAuctions.util.Fils;
import org.Cry_Legende.sHAuctions.util.TimeUtil;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.stream.Stream;

/**
 * Annonces bloquées : encore réservées alors que plus personne ne s'en occupe, parce que le serveur s'est coupé au milieu d'une mise en
 * vente ou d'un achat. Elles ne se voient plus dans l'HDV.
 *
 * <p>Ce qui est sûr se règle tout seul. Une mise en vente jamais publiée est effacée : l'objet est resté chez le vendeur. Un achat est
 * rejugé au démarrage ({@link #weigh}) : l'argent de l'acheteur, gardé avec la réservation, dit s'il a payé (le vendeur, lui, n'est payé
 * qu'une fois la vente enregistrée). Quand les comptes ne tombent pas juste, l'annonce attend {@code /shauctions release} : le staff
 * vérifie et choisit. Chaque écriture porte le jeton de la réservation : une annonce n'est débloquée qu'une fois, même si deux personnes
 * tapent la commande ensemble. La même commande verse l'argent qu'un joueur attend ({@link OwedMoney}).</p>
 *
 * <p>Serveur arrêté pendant une panne de la base : ce qu'un joueur a reçu sans elle est noté sur lui, dans la même sauvegarde que l'objet, et
 * la base est mise d'accord au démarrage suivant. Rien n'est donné deux fois.</p>
 */
public final class BlockedListings {

    /** Suite donnée à un achat ou à un versement coupé au milieu, au démarrage ou par le staff. */
    public enum Choice {
        /** L'acheteur n'a pas payé : l'annonce revient en vente. */
        RELIST,
        /** L'acheteur a payé : l'objet va dans ses invendus et le vendeur est payé. */
        SOLD,
        /** Le joueur à qui l'argent est dû n'a rien reçu : il lui est versé. */
        PAY,
        /** Il l'a déjà reçu, avant l'arrêt ou à la main : rien n'est versé, la dette est effacée. */
        CLEAR;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Le choix de ce nom, ou null. */
        public static Choice of(String id) {
            for (Choice choice : values()) {
                if (choice.id().equalsIgnoreCase(id)) {
                    return choice;
                }
            }
            return null;
        }
    }

    /** Ce qui est arrivé à une annonce bloquée ; le nom est celui de son message (release.*) et de sa ligne de journal (release.log.*). */
    private enum Outcome {
        LISTING, DELIVERED, DOUBT, RELISTED, SOLD, CHANGED;

        String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Une annonce finie est réglée en quelques secondes, une réservation aussi : au-delà de ce délai, quelque chose les bloque. */
    private static final long STALE_SECONDS = 600;
    /** Au démarrage, seules les annonces plus récentes ont pu être rendues à l'arrêt précédent. */
    private static final long RETURNED_SECONDS = 172_800;
    private static final LegacyComponentSerializer SECTION = LegacyComponentSerializer.legacySection();

    private final SHAuctions plugin;
    private final AuctionManager am;
    private final MariaAuctionDAO auctions;
    private final SharedFlows flows;
    private final OwedMoney owed;
    private final Fils fils;
    /** Posée sur un acheteur : numéro de l'annonce qu'il a payée et reçue sans que la base ait pu l'enregistrer. */
    private final NamespacedKey delivered;
    /** Posée sur un vendeur : numéro de l'annonce dont l'objet lui a été rendu sans que la base ait pu l'effacer. */
    private final NamespacedKey returned;
    private final long started = System.currentTimeMillis() / 1000L;
    private final Set<Long> warned = ConcurrentHashMap.newKeySet();
    /** Numéros des annonces bloquées à la dernière lecture, pour la complétion. */
    private volatile List<String> seen = List.of();

    BlockedListings(SHAuctions plugin, AuctionManager am, MariaAuctionDAO auctions, SharedFlows flows, OwedMoney owed) {
        this.plugin = plugin;
        this.am = am;
        this.auctions = auctions;
        this.flows = flows;
        this.owed = owed;
        this.fils = plugin.getFils();
        this.delivered = new NamespacedKey(plugin, "achat_livre");
        this.returned = new NamespacedKey(plugin, "annonce_rendue");
    }

    private MessageManager messages() {
        return plugin.getMessageManager();
    }

    public List<String> seen() {
        return seen;
    }

    /** L'acheteur a payé et reçoit l'objet, mais la base n'a rien confirmé : noté sur lui, dans la même sauvegarde que l'objet. Fil principal. */
    void markDelivered(Player buyer, long id) {
        buyer.getPersistentDataContainer().set(delivered, PersistentDataType.LONG, id);
    }

    /** L'objet d'une mise en vente que la base n'a pas confirmée va être rendu à son vendeur, s'il est là : noté sur lui. Fil principal. */
    void markReturned(UUID seller, long id) {
        Player player = Bukkit.getPlayer(seller);
        if (player != null) {
            player.getPersistentDataContainer().set(returned, PersistentDataType.LONG, id);
        }
    }

    /** Ce joueur, présent ou non, porte-t-il cette note pour cette annonce ? */
    private boolean marked(UUID player, NamespacedKey key, long id) {
        return player != null && fils.principal(() -> {
            Long last = Bukkit.getOfflinePlayer(player).getPersistentDataContainer().get(key, PersistentDataType.LONG);
            return last != null && last == id;
        });
    }

    /** Annonces réservées dont plus aucune opération ne s'occupe (fil de flux). */
    private List<Reserved> orphans() throws SQLException {
        // Relevés avant la lecture : une opération qui finit pendant ne laisse pas croire à un blocage
        Set<String> live = flows.liveTokens();
        return auctions.reserved().stream()
            .filter(r -> !live.contains(r.claim().token()) && !flows.liveTokens().contains(r.claim().token())).toList();
    }

    /**
     * Au démarrage, avant que quelqu'un ne joue (fil principal ; la base s'y lit une fois, comme le reste du démarrage) : l'argent est tel
     * que l'arrêt l'a laissé, il dit si un achat ou un versement coupé au milieu a eu lieu.
     */
    public void weigh() {
        fils.flux(this::dropReturned);
        if (!plugin.getEconomyProvider().isEconomyReady()) {
            return;
        }
        try {
            for (Reserved orphan : auctions.reserved()) {
                OfflinePlayer buyer = orphan.claim().buyer() == null ? null : Bukkit.getOfflinePlayer(orphan.claim().buyer());
                Choice choice = buyer == null || !plugin.getEconomyProvider().knows(buyer) ? null
                    : verdict(orphan.claim(), orphan.auction().getPrice(), plugin.getEconomyProvider().balance(buyer));
                if (choice != null) {
                    fils.flux(() -> settleAtStart(orphan, choice));
                }
            }
            owed.weigh();
        } catch (SQLException | RuntimeException e) {
            // l'HDV s'ouvre quand même : ce qui est bloqué le reste et se voit dans /shauctions blocked
            plugin.getLogger().log(Level.WARNING, "Reserved auctions or owed money could not be read", e);
        }
    }

    /** Annonces que la base a publiées après l'arrêt, alors que leur objet venait d'être rendu : elles partent (fil de flux). */
    private void dropReturned() {
        try {
            for (AuctionItem auction : auctions.loadVisible()) {
                long id = auction.getId();
                if (!auction.isServerAuction() && auction.getListTimestamp() > started - RETURNED_SECONDS
                    && marked(auction.getSellerUuid(), returned, id) && auctions.deleteClaimed(id, "")) {
                    flows.changed(id);
                    plugin.getLogger().warning("Annonce " + id + " de " + auction.getSellerName() + " retirée : son objet lui avait été rendu à l'arrêt du serveur.");
                    Reserved gone = new Reserved(auction, new Claim("", "LIST", null, auction.getListTimestamp(), null));
                    fils.principal(() -> journal(plugin.getName(), gone, Outcome.LISTING));
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Auctions given back during the last stop could not be checked", e);
        }
    }

    /**
     * L'acheteur d'un achat coupé au milieu a-t-il payé ? Son argent est comparé à celui d'avant l'achat.
     *
     * @return la suite qui s'impose, ou null si les comptes ne tombent pas juste
     */
    static Choice verdict(Claim claim, double price, double buyerNow) {
        Boolean paid = claim.buyerMoney() == null ? null : OwedMoney.received(claim.buyerMoney(), -price, buyerNow);
        return paid == null ? null : paid ? Choice.SOLD : Choice.RELIST;
    }

    static boolean same(double a, double b) {
        return Math.abs(a - b) < 0.01;
    }

    private void settleAtStart(Reserved orphan, Choice choice) {
        AuctionItem auction = orphan.auction();
        try {
            Outcome outcome = settle(orphan, choice);
            if (outcome != Outcome.CHANGED) {
                fils.principal(() -> plugin.getLogger().warning("Annonce " + auction.getId() + " de " + auction.getSellerName()
                    + ", achat coupé par l'arrêt du serveur : " + journal(plugin.getName(), orphan, outcome) + "."));
            }
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Interrupted purchase of auction " + auction.getId() + " could not be settled", e);
        }
    }

    /** À chaque passage de la tâche des échéances (fil de flux) : ce qui est sûr est fait, le reste est signalé une fois dans la console. */
    void recover() {
        List<Long> left = new ArrayList<>();
        try {
            for (Reserved orphan : orphans()) {
                AuctionItem auction = orphan.auction();
                long id = auction.getId();
                Outcome outcome = orphan.claim().since() < started || stale(orphan.claim().since()) ? settleKnown(orphan) : Outcome.CHANGED;
                switch (outcome) {
                    case LISTING -> {
                        plugin.getLogger().warning("Interrupted listing " + id + " by " + auction.getSellerName() + " deleted: it was never published.");
                        fils.principal(() -> journal(plugin.getName(), orphan, outcome));
                    }
                    case DELIVERED -> {
                        plugin.getLogger().info("Sale " + id + " recorded: " + name(orphan.claim().buyer()) + " had paid and received the item.");
                        fils.principal(() -> journal(plugin.getName(), orphan, outcome));
                    }
                    case DOUBT -> {
                        left.add(id);
                        if (warned.add(id)) {
                            plugin.getLogger().severe("Interrupted purchase of auction " + id + " (" + auction.getSellerName() + ", "
                                + AuctionManager.logPrice(auction.getPrice()) + ") reserved since " + TimeUtil.formatDate(orphan.claim().since())
                                + ": type /shauctions release " + id + " to see what to check.");
                        }
                    }
                    default -> {
                        // réglée entre-temps, ou trop récente
                    }
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Reserved auctions could not be read or settled", e);
            return;
        }
        see(left.stream(), owed.retry());
    }

    /** Retient, pour la complétion, les numéros de ce qui attend. */
    private void see(Stream<Long> blocked, List<Owed> debts) {
        seen = Stream.concat(blocked, debts.stream().map(Owed::auctionId)).distinct().map(String::valueOf).toList();
    }

    private static boolean stale(long since) {
        return since < System.currentTimeMillis() / 1000L - STALE_SECONDS;
    }

    /** Ce qui est sûr se fait sans demander (fil de flux). */
    private Outcome settleKnown(Reserved orphan) throws SQLException {
        long id = orphan.auction().getId();
        if ("LIST".equals(orphan.claim().kind())) {
            return auctions.deleteStaleListing(id, orphan.claim().token()) ? Outcome.LISTING : Outcome.CHANGED;
        }
        if (!marked(orphan.claim().buyer(), delivered, id)) {
            return Outcome.DOUBT;
        }
        return recordSale(orphan, false) ? Outcome.DELIVERED : Outcome.CHANGED;
    }

    /**
     * Enregistre la vente d'une annonce encore réservée, puis paie son vendeur (fil de flux).
     *
     * @param toExpired l'objet va dans les invendus de l'acheteur
     * @return faux si elle n'est plus réservée
     */
    private boolean recordSale(Reserved orphan, boolean toExpired) {
        AuctionItem auction = orphan.auction();
        UUID buyer = orphan.claim().buyer();
        boolean sellerNotified = auction.isServerAuction() || toExpired && fils.principal(() -> SharedFlows.local(auction.getSellerUuid()) != null);
        String token = orphan.claim().token();
        Sale sale = new Sale(auction.getId(), auction.getSellerUuid(), auction.getSellerName(), buyer, name(buyer),
            am.getItemNameForMessage(auction.getItemStack()), auction.getItemSerialized(), auction.getPrice(), AuctionItem.TYPE_SALE, sellerNotified);
        Owed due = Owed.toSeller(auction, auction.getPrice(), token, sale.itemName());
        if (!Boolean.TRUE.equals(flows.finalizePurchase(auction.getId(), token, sale, toExpired, due))) {
            return false;
        }
        if (due != null) {
            owed.pay(due);
        }
        return true;
    }

    private static String name(UUID player) {
        String name = player == null ? null : Bukkit.getOfflinePlayer(player).getName();
        return name != null ? name : player == null ? "?" : player.toString();
    }

    // ------------------------------------------------------------------ /shauctions blocked

    /** Liste les annonces bloquées avec leur raison (fil principal). */
    public void list(CommandSender sender) {
        fils.flux(() -> {
            List<Reserved> orphans;
            List<Owed> debts;
            try {
                orphans = orphans();
                debts = owed.pending(null);
            } catch (SQLException e) {
                failed(sender, "blocked", e);
                return;
            }
            List<AuctionItem> unsettled = auctions.getExpiredAuctions().stream().filter(a -> stale(a.getExpireTimestamp())).toList();
            see(orphans.stream().map(o -> o.auction().getId()), debts);
            fils.principal(() -> {
                int count = orphans.size() + debts.size() + unsettled.size();
                messages().sendMessage(sender, count == 0 ? "blocked.none" : "blocked.header", Map.of("count", String.valueOf(count)));
                for (Reserved orphan : orphans) {
                    line(sender, orphan.auction(), "LIST".equals(orphan.claim().kind()) ? "listing" : "purchase",
                        name(orphan.claim().buyer()), orphan.claim().since());
                }
                for (Owed due : debts) {
                    owed.line(sender, due);
                }
                for (AuctionItem auction : unsettled) {
                    line(sender, auction, auction.getItemStack() == null ? "unreadable" : "unsettled", "", auction.getExpireTimestamp());
                }
            });
        });
    }

    private void line(CommandSender sender, AuctionItem auction, String reason, String buyer, long since) {
        Map<String, String> values = values(auction, buyer, since);
        values.put("reason", messages().getMessage("blocked.reason." + reason, false, values));
        clickable(sender, messages().getMessage("blocked.line", false, values), "/shauctions release " + auction.getId());
    }

    // ------------------------------------------------------------------ /shauctions release

    /**
     * Demande à la base ce qui est arrivé à cette annonce, puis la débloque si c'est sûr, et verse l'argent qu'elle doit encore (fil
     * principal). Un doute ne change rien : il est dit, avec les suites possibles, et {@code choice} donne celle que le staff a choisie.
     */
    public void release(CommandSender sender, long id, Choice choice) {
        fils.flux(() -> {
            try {
                Dossier dossier = auctions.inspect(id);
                List<Owed> debts = owed.pending(id);
                for (Owed due : debts) {
                    owed.release(sender, due, choice);
                }
                if (dossier.claim() == null) {
                    if (debts.isEmpty()) {
                        fils.principal(() -> notBlocked(sender, id, dossier));
                    }
                } else if (flows.liveTokens().contains(dossier.claim().token())) {
                    fils.principal(() -> messages().sendMessage(sender, "release.busy", Map.of("id", String.valueOf(id))));
                } else {
                    release(sender, new Reserved(dossier.auction(), dossier.claim()), choice);
                }
            } catch (SQLException e) {
                failed(sender, "release " + id, e);
            }
        });
    }

    private void release(CommandSender sender, Reserved orphan, Choice choice) throws SQLException {
        Outcome outcome = settle(orphan, choice);
        fils.principal(() -> {
            Map<String, String> values = values(orphan);
            boolean server = orphan.auction().isServerAuction();
            if (outcome == Outcome.DOUBT) {
                doubt(sender, orphan, values);
            } else {
                String variant = outcome == Outcome.RELISTED && orphan.auction().isExpired() ? "-ended" : outcome == Outcome.SOLD && server ? "-server" : "";
                messages().sendMessage(sender, "release." + outcome.key() + variant, values);
            }
            if (outcome == Outcome.SOLD) {
                tellPlayers(orphan, values);
            }
            if (outcome != Outcome.CHANGED) {
                journal(sender.getName(), orphan, outcome);
            }
        });
    }

    /** Écrit dans SHLogs ce qui a été fait, même quand c'est rien, et rend la fin de la ligne. Fil principal. */
    private String journal(String author, Reserved orphan, Outcome outcome) {
        Map<String, String> values = values(orphan);
        String result = messages().getMessage("release.log." + outcome.key(), false, values);
        am.writeLog("deblocages", "staff", "%staff% -> annonce bloquée %id% de %seller% (%amount% x %item%, prix %price%, acheteur %buyer%) : %result%",
            "%staff%", author,
            "%id%", values.get("id"),
            "%seller%", values.get("seller"),
            "%amount%", values.get("amount"),
            "%item%", values.get("item"),
            "%price%", AuctionManager.logPrice(orphan.auction().getPrice()),
            "%buyer%", values.get("buyer"),
            "%result%", result);
        return result;
    }

    /** Fait ce qui est sûr, sinon la suite choisie si elle est possible (fil de flux). */
    private Outcome settle(Reserved orphan, Choice choice) throws SQLException {
        Outcome known = settleKnown(orphan);
        Outcome outcome = known == Outcome.DOUBT && choice != null && choices(orphan).contains(choice) ? apply(orphan, choice) : known;
        if (outcome != Outcome.DOUBT) {
            long id = orphan.auction().getId();
            flows.changed(id);
            seen = seen.stream().filter(s -> !s.equals(String.valueOf(id))).toList();
        }
        return outcome;
    }

    /** Les suites possibles : sans acheteur connu, seulement la remise en vente. */
    private static List<Choice> choices(Reserved orphan) {
        return orphan.claim().buyer() == null ? List.of(Choice.RELIST) : List.of(Choice.RELIST, Choice.SOLD);
    }

    /** Donne cette suite à un achat coupé (fil de flux). */
    private Outcome apply(Reserved orphan, Choice choice) throws SQLException {
        if (choice == Choice.RELIST) {
            return auctions.relist(orphan.auction().getId(), orphan.claim().token()) ? Outcome.RELISTED : Outcome.CHANGED;
        }
        return recordSale(orphan, true) ? Outcome.SOLD : Outcome.CHANGED;
    }

    /** L'acheteur et le vendeur connectés apprennent que la vente est conclue ; absents, ils le lisent à leur retour. Fil principal. */
    private void tellPlayers(Reserved orphan, Map<String, String> values) {
        Player buyer = SharedFlows.local(orphan.claim().buyer());
        if (buyer != null) {
            messages().sendMessage(buyer, "release.buyer", values);
        }
        Player seller = orphan.auction().isServerAuction() ? null : SharedFlows.local(orphan.auction().getSellerUuid());
        if (seller != null) {
            messages().sendMessage(seller, "item_sold_successfully", Map.of("item_name", values.get("item"), "price", values.get("price")));
        }
    }

    private void doubt(CommandSender sender, Reserved orphan, Map<String, String> values) {
        for (String key : List.of("auction", "purchase", "money", "check")) {
            MessageManager.send(sender, messages().getMessage("release.doubt." + key, false, values));
        }
        for (Choice choice : choices(orphan)) {
            String variant = choice == Choice.SOLD && orphan.auction().isServerAuction() ? "-server" : "";
            clickable(sender, messages().getMessage("release.choice." + choice.id() + variant, false, values),
                "/shauctions release " + values.get("id") + " " + choice.id());
        }
    }

    /** Annonce qui n'est pas bloquée : rien à faire, sinon dire tout ce que la base en sait. Fil principal. */
    private void notBlocked(CommandSender sender, long id, Dossier dossier) {
        messages().sendMessage(sender, "release.not-blocked", Map.of("id", String.valueOf(id)));
        AuctionItem auction = dossier.auction();
        if (auction != null) {
            fact(sender, auction.getItemStack() == null ? "unreadable" : auction.isExpired() ? "ended" : auction.isBid() ? "on-bid" : "on-sale",
                values(auction, "", auction.getExpireTimestamp()));
        }
        if (dossier.sold() != null) {
            fact(sender, "sold-to", Map.of("buyer", dossier.sold().buyer(), "price", format(dossier.sold().price()),
                "date", TimeUtil.formatDate(dossier.sold().at())));
        }
        if (dossier.stored() != null) {
            fact(sender, dossier.stored().taken() ? "taken" : "stored", Map.of("owner", dossier.stored().owner(),
                "date", TimeUtil.formatDate(dossier.stored().at())));
        }
        if (auction == null && dossier.sold() == null && dossier.stored() == null) {
            fact(sender, "unknown", Map.of());
        }
        for (Bid bid : dossier.bids()) {
            fact(sender, "bid", Map.of("buyer", bid.bidder(), "price", format(bid.amount()), "date", TimeUtil.formatDate(bid.at())));
        }
    }

    private void fact(CommandSender sender, String key, Map<String, String> values) {
        MessageManager.send(sender, messages().getMessage("release.fact." + key, false, values));
    }

    // ------------------------------------------------------------------ textes

    private String format(double price) {
        return plugin.getEconomyProvider().formatCurrency(price);
    }

    private Map<String, String> values(Reserved orphan) {
        Claim claim = orphan.claim();
        Map<String, String> values = values(orphan.auction(), "LIST".equals(claim.kind()) ? "-" : name(claim.buyer()), claim.since());
        values.put("buyer_money", claim.buyerMoney() == null ? "?" : format(claim.buyerMoney()));
        return values;
    }

    private Map<String, String> values(AuctionItem auction, String buyer, long date) {
        ItemStack item = auction.getItemStack();
        Map<String, String> values = new HashMap<>();
        values.put("id", String.valueOf(auction.getId()));
        values.put("amount", item == null ? "?" : String.valueOf(item.getAmount()));
        values.put("item", am.getItemNameForMessage(item));
        values.put("seller", auction.getSellerName());
        values.put("price", format(auction.getPrice()));
        values.put("buyer", buyer);
        values.put("date", TimeUtil.formatDate(date));
        return values;
    }

    /** Un clic écrit la commande dans la saisie du chat, sans la lancer. */
    static void clickable(CommandSender sender, String text, String command) {
        if (!text.isEmpty()) {
            sender.sendMessage(SECTION.deserialize(text).clickEvent(ClickEvent.suggestCommand(command)));
        }
    }

    private void failed(CommandSender sender, String command, SQLException e) {
        plugin.getLogger().log(Level.WARNING, "/shauctions " + command + ": the database did not answer", e);
        fils.principal(() -> messages().sendMessage(sender, "generic_error_occurred",
            Map.of("error_details", messages().getMessage("erreurs-detail.base", false))));
    }
}
