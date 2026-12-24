package org.Cry_Legende.sHAuctions.command.subcommands;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.gui.GUIManager;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.List;

public class OwnSalesCommand implements SubCommand {

    private final GUIManager guiManager;

    public OwnSalesCommand(SHAuctions plugin) {
        this.guiManager = plugin.getGuiManager();
    }

    @Override
    public String getName() {
        return "ownsales";
    }

    @Override
    public List<String> getAliases() {
        return List.of("mysales", "ventes");
    }

    @Override
    public String getPermission() {
        // Celle de la commande ; le bouton des menus passe par shauctions.menu.ownsales
        return "shauctions.ownsales.view";
    }

    @Override
    public boolean isPlayerOnly() {
        return true; // C'est un GUI
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
        Player player = (Player) sender;
        guiManager.openOwnSalesMenu(player, 1);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        return Collections.emptyList();
    }
}