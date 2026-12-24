package org.Cry_Legende.sHAuctions.listener;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.manager.ChatInputManager;
import org.Cry_Legende.sHAuctions.model.AuctionItem;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.UUID;

/**
 * Intercepte les messages de chat des joueurs en attente d'une saisie (enchère ou raison d'annulation).
 *
 * <p>Le message est lu sur le fil du chat ; la mise ou l'annulation repart du fil principal, comme un clic de menu.</p>
 *
 * <p>Écoute {@link AsyncPlayerChatEvent} en LOWEST : Paper le lance avant l'évènement de chat moderne, donc la saisie est
 * prise avant le mute (Essentials, LiteBans), le chat d'île, les régions WorldGuard et le chat de SHChatControl, et le
 * montant tapé n'est jamais vu ni diffusé par eux.</p>
 */
public class ChatInputListener implements Listener {

    private final SHAuctions plugin;
    private final ChatInputManager chatInputManager;
    private final MessageManager messageManager;

    // Mots-clés permettant d'annuler la saisie en cours.

    public ChatInputListener(SHAuctions plugin) {
        this.plugin = plugin;
        this.chatInputManager = plugin.getChatInputManager();
        this.messageManager = plugin.getMessageManager();
    }

    @SuppressWarnings("deprecation") // voir la description de la classe : l'évènement moderne passe après tous les autres
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlayerChat(AsyncPlayerChatEvent event) {
        final Player player = event.getPlayer();
        ChatInputManager.PendingInput pending = chatInputManager.peek(player.getUniqueId());
        if (pending == null) {
            return; // Le joueur n'attend aucune saisie : chat normal.
        }

        // Empêcher la diffusion du message dans le chat public.
        event.setCancelled(true);

        final String raw = event.getMessage().trim();

        // Annulation par mot-clé.
        if (isCancelKeyword(raw)) {
            chatInputManager.cancel(player.getUniqueId());
            messageManager.sendMessage(player, "chat_input_cancelled");
            return;
        }

        final ChatInputManager.InputType type = pending.getType();
        final long auctionId = pending.getAuctionId();

        if (type == ChatInputManager.InputType.BID) {
            final Double amount = parseAmount(raw);
            if (amount == null) {
                // Saisie invalide (texte, NaN, infini, nul ou négatif) : on garde l'état en attente pour une nouvelle tentative.
                messageManager.sendMessage(player, "bid_invalid_amount");
                return;
            }
            // L'attente reste active pendant le traitement : elle n'est retirée qu'une fois la mise acceptée
            // (ou devenue impossible). Une mise refusée (trop basse, solde...) redemande, au lieu de laisser
            // le montant retapé partir dans le chat public.
            plugin.getFils().plusTard(() -> processBid(player, auctionId, amount));
        } else if (type == ChatInputManager.InputType.CANCEL_REASON) {
            if (raw.isEmpty()) {
                messageManager.sendMessage(player, "cancel_reason_empty");
                return;
            }
            chatInputManager.consume(player.getUniqueId());
            final String reason = raw;
            plugin.getFils().plusTard(() -> {
                if (player.isOnline()) {
                    plugin.getAuctionManager().cancelAuction(player, auctionId, true, reason);
                }
            });
        }
    }

    /**
     * Départ du joueur : ses saisies et sa proposition d'annonce en attente sont oubliées (sinon les cartes
     * gardent une entrée par joueur jusqu'à sa prochaine saisie).
     */
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        chatInputManager.cancel(uuid);
        chatInputManager.cancelAnnounce(uuid);
    }

    /**
     * Traite une mise saisie au chat (thread principal). Mise acceptée ou devenue impossible : l'attente est retirée.
     * Mise refusée alors que l'enchère reste ouverte au joueur : l'attente repart pour un délai complet et le joueur
     * est invité à retaper un montant.
     */
    private void processBid(Player player, long auctionId, double amount) {
        final ChatInputManager.InputType type = ChatInputManager.InputType.BID;
        if (!player.isOnline()) {
            chatInputManager.finish(player.getUniqueId(), type, auctionId);
            return;
        }
        plugin.getAuctionManager().placeBid(player, auctionId, amount, accepted -> {
            boolean retry = !accepted && player.isOnline() && canStillBid(player, auctionId);
            if (retry) {
                messageManager.sendMessage(player, "bid_retry_prompt");
                chatInputManager.refresh(player.getUniqueId(), type, auctionId);
            } else {
                chatInputManager.finish(player.getUniqueId(), type, auctionId);
            }
        });
    }

    /** L'enchère est-elle toujours ouverte à une mise de ce joueur ? (sinon inutile de continuer à attendre) */
    private boolean canStillBid(Player player, long auctionId) {
        AuctionItem auction = plugin.getDatabaseManager().getAuctionDAO().getAuctionById(auctionId);
        return player.hasPermission("shauctions.bid") && auction != null && auction.isBid() && !auction.isExpired()
                && !auction.getSellerUuid().equals(player.getUniqueId())
                && !(auction.hasBid() && player.getUniqueId().equals(auction.getHighestBidderUuid()));
    }

    /** Montant saisi : virgule décimale et espaces tolérés, fini et strictement positif (sinon null). */
    static Double parseAmount(String raw) {
        try {
            double value = Double.parseDouble(raw.replace(",", ".").replace(" ", ""));
            if (Double.isNaN(value) || Double.isInfinite(value) || value <= 0) {
                return null;
            }
            return value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean isCancelKeyword(String message) {
        for (String kw : plugin.getMessageManager().getRawList("chat_cancel_words")) {
            if (kw.equalsIgnoreCase(message)) return true;
        }
        return false;
    }
}
