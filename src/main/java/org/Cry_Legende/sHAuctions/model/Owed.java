package org.Cry_Legende.sHAuctions.model;

import java.util.UUID;

/**
 * De l'argent que l'HDV doit à un joueur.
 *
 * @param ref         désigne cette dette : écrite deux fois, elle ne compte qu'une fois
 * @param item        nom de l'objet, pour les messages
 * @param since       depuis quand, en secondes
 * @param token       jeton du versement en cours, ou null
 * @param tokenSince  début de ce versement, en secondes
 * @param moneyBefore argent du joueur juste avant ce versement, ou null
 */
public record Owed(String ref, long auctionId, UUID player, String name, double amount, Reason reason, String item, long since,
                   String token, long tokenSince, Double moneyBefore) {

    public enum Reason {
        /** Le prix d'une vente ou d'une enchère gagnée, dû à son vendeur. */
        SALE,
        /** Une mise dépassée, refusée, ou d'une enchère annulée. */
        BID,
        /** Un achat annulé après paiement. */
        PURCHASE
    }

    public static Owed of(String ref, long auctionId, UUID player, String name, double amount, Reason reason, String item) {
        return new Owed(ref, auctionId, player, name != null ? name : "?", amount, reason, item, System.currentTimeMillis() / 1000L, null, 0, null);
    }

    /** Le prix dû au vendeur de cette annonce, ou null si c'est le serveur : il n'est versé à personne. */
    public static Owed toSeller(AuctionItem auction, double price, String ref, String item) {
        return auction.isServerAuction() ? null
            : of(ref, auction.getId(), auction.getSellerUuid(), auction.getSellerName(), price, Reason.SALE, item);
    }

    /** La mise à rendre au meilleur enchérisseur de cette annonce, ou null s'il n'y en a pas. */
    public static Owed toBidder(AuctionItem auction, String ref, String item) {
        return auction.isBid() && auction.hasBid() && auction.getHighestBidderUuid() != null
            ? of(ref, auction.getId(), auction.getHighestBidderUuid(), auction.getHighestBidderName(), auction.getHighestBid(), Reason.BID, item) : null;
    }
}
