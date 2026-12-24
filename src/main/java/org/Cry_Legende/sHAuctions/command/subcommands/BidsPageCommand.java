package org.Cry_Legende.sHAuctions.command.subcommands;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.model.AuctionItem;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * /hdv encheres : ouvre directement la page Enchères (clic sur l'annonce d'une enchère du serveur). Suivi d'un numéro (clic
 * sur le message de fin d'une enchère suivie), ouvre la saisie d'une mise sur cette enchère, sinon la page où elle se trouve.
 */
public class BidsPageCommand implements SubCommand {

    private final SHAuctions plugin;

    public BidsPageCommand(SHAuctions plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getName() {
        return "encheres";
    }

    @Override
    public List<String> getAliases() {
        return List.of("enchères", "bids");
    }

    @Override
    public String getDescription() {
        return "Ouvre la page des enchères.";
    }

    @Override
    public String getUsage() {
        return "";
    }

    @Override
    public String getPermission() {
        return "shauctions.menu.bids";
    }

    @Override
    public boolean isPlayerOnly() {
        return true;
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
        Player player = (Player) sender;
        if (!player.hasPermission("shauctions.use")) {
            plugin.getMessageManager().sendMessage(player, "no_permission");
            return;
        }
        if (args.length == 0 || !args[0].matches("\\d{1,18}")) {
            plugin.getGuiManager().openBidHouseMenu(player, 1);
            return;
        }
        AuctionItem auction = plugin.getDatabaseManager().getAuctionDAO().getAuctionById(Long.parseLong(args[0]));
        if (auction == null || !auction.isBid()) {
            plugin.getMessageManager().sendMessage(player, "bid_auction_ended");
            return;
        }
        boolean canBid = player.hasPermission("shauctions.bid") && !player.getUniqueId().equals(auction.getSellerUuid())
            && !player.getUniqueId().equals(auction.getHighestBidderUuid());
        if (canBid && plugin.getDialogManager() != null && plugin.getDialogManager().openBid(player, auction)) {
            return;
        }
        plugin.getGuiManager().openBidHouseMenuAt(player, auction.getId());
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        return List.of();
    }
}
