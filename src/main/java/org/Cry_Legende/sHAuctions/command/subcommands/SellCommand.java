package org.Cry_Legende.sHAuctions.command.subcommands;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.ConfigManager;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.manager.AuctionManager;
import org.Cry_Legende.sHAuctions.util.TimeUtil;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class SellCommand implements SubCommand {

    private final SHAuctions plugin;
    private final AuctionManager auctionManager;
    private final MessageManager messageManager;
    private final ConfigManager configManager;

    public SellCommand(SHAuctions plugin) {
        this.plugin = plugin;
        this.auctionManager = plugin.getAuctionManager();
        this.messageManager = plugin.getMessageManager();
        this.configManager = plugin.getConfigManager();
    }

    @Override
    public String getName() {
        return "sell";
    }

    @Override
    public List<String> getAliases() {
        return List.of("s", "vendre");
    }

    @Override
    public String getDescription() {
        return "Met en vente l'item que vous tenez en main (sans prix : fenêtre avec les prix du même objet).";
    }

    @Override
    public String getUsage() {
        return "[prix] [durée]";
    }

    @Override
    public String getPermission() {
        return "shauctions.sell";
    }

    @Override
    public boolean isPlayerOnly() {
        return true;
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
        Player player = (Player) sender; // Garanti par isPlayerOnly() et la vérification dans AuctionCommand

        if (args.length < 1) {
            plugin.getFenetreVente().ouvrir(player);
            return;
        }

        ItemStack itemInHand = player.getInventory().getItemInMainHand();
        if (itemInHand == null || itemInHand.getType().isAir()) {
            messageManager.sendMessage(player, "no_item_in_hand");
            return;
        }

        double price = price(args[0]);

        long durationSeconds;
        if (args.length >= 2) {
            durationSeconds = TimeUtil.parseDurationFlexible(args[1]);
            if (durationSeconds == -1) {
                messageManager.sendMessage(player, "invalid_duration_format");
                return;
            }
        } else {
            durationSeconds = configManager.getLong("auction_limits.default_duration_seconds", 86400); // 24h par défaut
        }

        // Vérifie le prix, l'objet, les limites et la durée, prévient le joueur et retire l'objet de l'inventaire
        auctionManager.createAuction(player, itemInHand, price, durationSeconds);
    }

    /** Prix écrit par le joueur, {@code NaN} s'il ne se lit pas : il est alors refusé avec les limites. */
    static double price(String raw) {
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            // Proposer un exemple de prix ou "<prix>"
            return Collections.singletonList("<prix>");
        }
        if (args.length == 2) {
            // Proposer des exemples de durée
            List<String> suggestions = new ArrayList<>();
            suggestions.add("1h");
            suggestions.add("12h");
            suggestions.add("1j"); // Ou "1d"
            suggestions.add("30m");
            suggestions.add("[durée]");
            return suggestions.stream()
                .filter(s -> s.toLowerCase().startsWith(args[1].toLowerCase()))
                .collect(java.util.stream.Collectors.toList());
        }
        return Collections.emptyList();
    }
}
