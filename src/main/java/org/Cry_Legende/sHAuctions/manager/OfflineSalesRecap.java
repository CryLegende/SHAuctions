package org.Cry_Legende.sHAuctions.manager;

import org.Cry_Legende.sHAuctions.database.dao.SoldItemDAO;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Ventes faites pendant l'absence de chaque vendeur connecté : lues en base à sa connexion, gardées jusqu'à son départ.
 * Elles sont notées comme annoncées quand elles sont montrées (message du chat, ou première lecture du placeholder) : un
 * vendeur reparti avant de les voir les retrouve à sa connexion suivante. Utilisable de n'importe quel fil.
 */
public final class OfflineSalesRecap {

    private record Entry(SoldItemDAO.OfflineSales sales, String line, AtomicBoolean told) {
    }

    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    private final SoldItemDAO dao;
    private final Consumer<Runnable> background;
    private final Function<SoldItemDAO.OfflineSales, String> writer;

    /**
     * @param background lance un travail hors du fil principal
     * @param writer     écrit la ligne courte de ces ventes
     */
    public OfflineSalesRecap(SoldItemDAO dao, Consumer<Runnable> background, Function<SoldItemDAO.OfflineSales, String> writer) {
        this.dao = dao;
        this.background = background;
        this.writer = writer;
    }

    /**
     * Lit les ventes pas encore annoncées à ce vendeur. Accès base : à appeler hors du fil principal.
     *
     * @return faux s'il n'y en a aucune
     */
    public boolean load(UUID seller) {
        SoldItemDAO.OfflineSales sales = dao.getOfflineSales(seller);
        if (sales == null) {
            return false;
        }
        entries.put(seller, new Entry(sales, writer.apply(sales), new AtomicBoolean()));
        return true;
    }

    /**
     * Ventes à écrire dans le chat, notées comme annoncées. Accès base : à appeler hors du fil principal.
     *
     * @return null s'il n'y en a pas, ou si la base n'a pas pu les noter (elles reviendront à la prochaine connexion)
     */
    public SoldItemDAO.OfflineSales announce(UUID seller) {
        Entry e = entries.get(seller);
        if (e == null || e.told().compareAndSet(false, true) && !dao.markOfflineSalesNotified(seller, e.sales().lastId())) {
            return null;
        }
        return e.sales();
    }

    /** La ligne courte de ce vendeur, vide s'il n'y a rien à dire. */
    public String line(UUID seller) {
        Entry e = entries.get(seller);
        if (e == null) {
            return "";
        }
        if (e.told().compareAndSet(false, true)) {
            background.accept(() -> dao.markOfflineSalesNotified(seller, e.sales().lastId()));
        }
        return e.line();
    }

    /** Oublie un vendeur (départ, ou nouvelle connexion avant la lecture). */
    public void forget(UUID seller) {
        entries.remove(seller);
    }
}
