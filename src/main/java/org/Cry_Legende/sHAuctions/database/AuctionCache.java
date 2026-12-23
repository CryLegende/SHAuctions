package org.Cry_Legende.sHAuctions.database;

import org.Cry_Legende.sHAuctions.database.dao.AuctionDAO;
import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.bukkit.inventory.ItemStack;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BinaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Les annonces en cours, en mémoire, objets déjà lus : les menus, les dialogues et les limites de mise en vente les
 * lisent sans jamais toucher à la base, depuis n'importe quel fil.
 * <p>
 * La base reste la référence. Chaque changement fait par ce serveur ou annoncé par un autre ({@link #reload(long)}) relit
 * la ligne concernée, et tout est relu à chaque passage complet de la tâche des échéances ({@link #reloadAll()}). Ces
 * relectures se font hors du fil principal.
 * Les écritures de l'interface passent par la base, puis relisent la ligne.
 */
public final class AuctionCache implements AuctionDAO {

    /** Plus ancienne d'abord ; les menus en ordre décroissant lisent la liste à l'envers. */
    private static final Comparator<AuctionItem> ORDRE = Comparator.comparingLong(AuctionItem::getListTimestamp).thenComparingLong(AuctionItem::getId);

    /** Moins chère d'abord, à l'unité ; à prix égal, la plus récente. */
    private static final Comparator<AuctionItem> PRIX = Comparator.comparingDouble(AuctionItem::getUnitPrice).thenComparing(ORDRE.reversed());

    private final MariaAuctionDAO db;
    private final Logger logger;
    private final BinaryOperator<String> option;
    private final ConcurrentHashMap<Long, AuctionItem> parId = new ConcurrentHashMap<>();
    // Instantané trié, remplacé d'un bloc à chaque changement : une lecture ne voit jamais une liste à moitié faite
    private volatile List<AuctionItem> triees = List.of();
    private volatile List<AuctionItem> parPrix = List.of();
    // Début (System.nanoTime) de la lecture qui a fait l'état actuel : dernière lecture complète, et annonces relues seules
    // depuis ; sous le verrou de l'objet
    private Long lectureComplete;
    private final java.util.Map<Long, Long> luesSeules = new java.util.HashMap<>();

    public AuctionCache(MariaAuctionDAO db, Logger logger, BinaryOperator<String> option) {
        this.db = db;
        this.logger = logger;
        this.option = option;
    }

    private static long now() {
        return System.currentTimeMillis() / 1000L;
    }

    // ------------------------------------------------------------------ relectures (hors du fil principal)

    /** Relit toutes les annonces. Rend faux si la base n'a pas répondu (le cache garde alors son contenu). */
    public boolean reloadAll() {
        long lu = System.nanoTime();
        List<AuctionItem> rows;
        try {
            rows = db.loadVisible();
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Annonces en cours non relues", e);
            return false;
        }
        applyAll(rows, lu);
        return true;
    }

    /**
     * Remplace le contenu par une lecture complète commencée à {@code lu} (System.nanoTime). Une annonce relue seule par
     * une lecture commencée après celle-ci garde son état, plus récent ; une lecture complète plus récente déjà appliquée
     * l'emporte.
     */
    void applyAll(List<AuctionItem> rows, long lu) {
        synchronized (this) {
            if (lectureComplete != null && lu - lectureComplete < 0) {
                return;
            }
            java.util.Map<Long, AuctionItem> lues = new java.util.HashMap<>();
            for (AuctionItem row : rows) {
                AuctionItem known = parId.get(row.getId());
                lues.put(row.getId(), known != null && same(known, row) ? known : prepared(row));
            }
            for (java.util.Map.Entry<Long, Long> e : luesSeules.entrySet()) {
                if (e.getValue() - lu > 0) {
                    AuctionItem current = parId.get(e.getKey());
                    if (current != null) {
                        lues.put(e.getKey(), current);
                    } else {
                        lues.remove(e.getKey());
                    }
                }
            }
            parId.keySet().retainAll(lues.keySet());
            parId.putAll(lues);
            lectureComplete = lu;
            luesSeules.values().removeIf(t -> t - lu <= 0);
            rebuild();
        }
    }

    /** Relit une annonce après un changement : présente, elle est mise à jour, sinon elle sort du cache. */
    public void reload(long id) {
        long lu = System.nanoTime();
        AuctionItem row;
        try {
            row = db.loadVisible(id);
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Annonce " + id + " non relue : elle le sera au prochain passage", e);
            return;
        }
        apply(id, row, lu);
    }

    /**
     * Met à jour une annonce d'après une lecture commencée à {@code lu} (System.nanoTime), null = plus en vente. Deux
     * relectures qui se croisent (deux mises, une vente pendant un passage complet) ne remettent jamais un état plus
     * ancien par-dessus un plus récent.
     */
    void apply(long id, AuctionItem row, long lu) {
        synchronized (this) {
            Long seule = luesSeules.get(id);
            if ((lectureComplete != null && lu - lectureComplete < 0) || (seule != null && lu - seule < 0)) {
                return;
            }
            if (row == null) {
                parId.remove(id);
            } else {
                AuctionItem known = parId.get(id);
                parId.put(id, known != null && same(known, row) ? known : prepared(row));
            }
            luesSeules.put(id, lu);
            rebuild();
        }
    }

    /** L'annonce n'est plus en vente (retirée par ce serveur) : elle sort du cache sans relecture. */
    public void forget(long id) {
        apply(id, null, System.nanoTime());
    }

    /** Même ligne, même état : l'objet déjà lu est gardé. */
    private static boolean same(AuctionItem a, AuctionItem b) {
        return a.getExpireTimestamp() == b.getExpireTimestamp() && Double.compare(a.getHighestBid(), b.getHighestBid()) == 0
            && java.util.Objects.equals(a.getHighestBidderUuid(), b.getHighestBidderUuid()) && Double.compare(a.getPrice(), b.getPrice()) == 0;
    }

    /** L'objet est lu une fois, ici, hors du fil principal. */
    private static AuctionItem prepared(AuctionItem row) {
        ItemStack ignored = row.getItemStack();
        return row;
    }

    private void rebuild() {
        List<AuctionItem> all = new ArrayList<>(parId.values());
        all.sort(ORDRE);
        triees = List.copyOf(all);
        all.sort(PRIX);
        parPrix = List.copyOf(all);
    }

    /** Fin la plus proche parmi les annonces en mémoire (Long.MAX_VALUE s'il n'y en a pas). */
    public long nextExpiry() {
        long min = Long.MAX_VALUE;
        for (AuctionItem a : triees) {
            min = Math.min(min, a.getExpireTimestamp());
        }
        return min;
    }

    // ------------------------------------------------------------------ lectures (tout fil)

    private boolean descending(String key) {
        return !"ASC".equalsIgnoreCase(String.valueOf(option.apply("display_options." + key, "DESC")));
    }

    /** Annonces encore en cours d'un type (null = les deux), dans l'ordre d'affichage. */
    private List<AuctionItem> active(String type, UUID seller, String sortKey) {
        return active(triees, descending(sortKey), type, seller);
    }

    private static List<AuctionItem> active(List<AuctionItem> snapshot, boolean desc, String type, UUID seller) {
        long now = now();
        List<AuctionItem> out = new ArrayList<>();
        for (int i = 0; i < snapshot.size(); i++) {
            AuctionItem a = snapshot.get(desc ? snapshot.size() - 1 - i : i);
            if (a.getExpireTimestamp() > now && (type == null || type.equalsIgnoreCase(a.getType()))
                && (seller == null || seller.equals(a.getSellerUuid()))) {
                out.add(a);
            }
        }
        return out;
    }

    private static List<AuctionItem> page(List<AuctionItem> all, int page, int itemsPerPage) {
        int from = Math.max(0, (Math.max(1, page) - 1) * itemsPerPage);
        if (from >= all.size()) {
            return new ArrayList<>();
        }
        return new ArrayList<>(all.subList(from, Math.min(all.size(), from + itemsPerPage)));
    }

    @Override
    public AuctionItem getAuctionById(long id) {
        AuctionItem a = parId.get(id);
        return a != null && a.getExpireTimestamp() > now() ? a : null;
    }

    @Override
    public List<AuctionItem> getAllActiveAuctions() {
        return active(AuctionItem.TYPE_SALE, null, "auction_house_sort_order");
    }

    @Override
    public List<AuctionItem> getActiveAuctions(int page, int itemsPerPage) {
        return page(active(AuctionItem.TYPE_SALE, null, "auction_house_sort_order"), page, itemsPerPage);
    }

    /** Une page des ventes directes en cours, du prix à l'unité le plus bas au plus haut. */
    public List<AuctionItem> getActiveAuctionsByPrice(int page, int itemsPerPage) {
        return page(active(parPrix, false, AuctionItem.TYPE_SALE, null), page, itemsPerPage);
    }

    @Override
    public int countActiveAuctions() {
        return active(AuctionItem.TYPE_SALE, null, "auction_house_sort_order").size();
    }

    @Override
    public List<AuctionItem> getActiveBidAuctions(int page, int itemsPerPage) {
        return page(active(AuctionItem.TYPE_BID, null, "auction_house_sort_order"), page, itemsPerPage);
    }

    @Override
    public int countActiveBidAuctions() {
        return active(AuctionItem.TYPE_BID, null, "auction_house_sort_order").size();
    }

    @Override
    public List<AuctionItem> getAuctionsBySeller(UUID sellerUuid) {
        return active(null, sellerUuid, "own_sales_sort_order");
    }

    @Override
    public int countAuctionsBySeller(UUID sellerUuid) {
        return active(null, sellerUuid, "own_sales_sort_order").size();
    }

    @Override
    public int countSaleAuctionsBySeller(UUID sellerUuid) {
        return active(AuctionItem.TYPE_SALE, sellerUuid, "own_sales_sort_order").size();
    }

    @Override
    public int countBidAuctionsBySeller(UUID sellerUuid) {
        return active(AuctionItem.TYPE_BID, sellerUuid, "own_sales_sort_order").size();
    }

    // ------------------------------------------------------------------ écritures (hors du fil principal)

    @Override
    public long addAuction(UUID sellerUuid, String sellerName, ItemStack item, double price, long durationSeconds) {
        long id = db.addAuction(sellerUuid, sellerName, item, price, durationSeconds);
        if (id > 0) {
            reload(id);
        }
        return id;
    }

    @Override
    public long addBidAuction(UUID sellerUuid, String sellerName, ItemStack item, double startingPrice, long durationSeconds) {
        long id = db.addBidAuction(sellerUuid, sellerName, item, startingPrice, durationSeconds);
        if (id > 0) {
            reload(id);
        }
        return id;
    }

    @Override
    public boolean updateHighestBid(long id, double bid, UUID bidderUuid, String bidderName) {
        boolean done = db.updateHighestBid(id, bid, bidderUuid, bidderName);
        reload(id);
        return done;
    }

    @Override
    public boolean setExpireTimestamp(long id, long newExpireTimestamp) {
        boolean done = db.setExpireTimestamp(id, newExpireTimestamp);
        reload(id);
        return done;
    }

    @Override
    public boolean removeAuction(long id) {
        boolean done = db.removeAuction(id);
        forget(id);
        return done;
    }

    /** Lecture de référence, en base : les échéances se décident sur la base, pas sur le cache. */
    @Override
    public List<AuctionItem> getExpiredAuctions() {
        return db.getExpiredAuctions();
    }
}
