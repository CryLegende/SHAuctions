package org.Cry_Legende.sHAuctions.database.dao;

import org.Cry_Legende.sHAuctions.model.SoldItem;

import java.util.List;
import java.util.UUID;

public interface SoldItemDAO {

    /**
     * Ventes pas encore annoncées à ce vendeur.
     *
     * @return le récapitulatif, ou null s'il n'y en a aucune ou en cas d'erreur base.
     */
    OfflineSales getOfflineSales(UUID sellerUuid);

    /**
     * Marque comme annoncées les ventes de ce vendeur jusqu'à {@code lastId} inclus.
     *
     * @return true si l'écriture a réussi.
     */
    boolean markOfflineSalesNotified(UUID sellerUuid, long lastId);

    /**
     * Ventes faites pendant l'absence d'un vendeur.
     *
     * @param count    nombre de ventes.
     * @param total    somme encaissée.
     * @param lastItem nom du dernier item vendu.
     * @param lastId   id de la dernière vente lue.
     */
    record OfflineSales(int count, double total, String lastItem, long lastId) {
    }

    /**
     * Récupère l'historique des ventes d'un joueur (en tant que vendeur).
     *
     * @param sellerUuid   L'UUID du vendeur.
     * @param page         Le numéro de la page.
     * @param itemsPerPage Le nombre d'items par page.
     * @return Une liste de SoldItems.
     */
    List<SoldItem> getSalesBySeller(UUID sellerUuid, int page, int itemsPerPage);

    /**
     * Compte le nombre total de ventes pour un vendeur.
     *
     * @param sellerUuid L'UUID du vendeur.
     * @return Le nombre de ventes.
     */
    int countSalesBySeller(UUID sellerUuid);

    /**
     * Récupère l'historique global des ventes (pour les admins).
     *
     * @param page         Le numéro de la page.
     * @param itemsPerPage Le nombre d'items par page.
     * @return Une liste de SoldItems.
     */
    List<SoldItem> getGlobalSalesHistory(int page, int itemsPerPage);

    /**
     * Compte le nombre total d'items dans l'historique global des ventes.
     *
     * @return Le nombre total de ventes enregistrées.
     */
    int countGlobalSalesHistory();

    /**
     * Ventes numérotées après {@code id}, dans l'ordre de leur numéro.
     *
     * @return null si la base n'a pas répondu
     */
    List<SoldItem> getSalesAfter(long id, int limit);

    /**
     * Ces ventes, dans l'ordre demandé (celles qui n'existent plus manquent).
     */
    List<SoldItem> getSalesByIds(List<Long> ids);

}
