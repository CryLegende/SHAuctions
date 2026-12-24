package org.Cry_Legende.sHAuctions.model;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Un bouton d'un menu, tel qu'il est écrit dans menus/. */
public class GuiItemDefinition {

    private final int slot;
    private final Material material;
    private final String displayName;
    private final List<String> lore;
    private final String actionType;  // OPEN_MENU, COMMAND, PREVIOUS_PAGE, NEXT_PAGE, FILLER...
    private final String actionValue; // nom du menu, commande...
    private final Map<String, Object> extraData; // action.extra_data du menu
    private final boolean requiresPermission;
    private final String permissionNode;

    public GuiItemDefinition(int slot, Material material, String displayName, List<String> lore,
                             String actionType, String actionValue, Map<String, Object> extraData,
                             boolean requiresPermission, String permissionNode) {
        this.slot = slot;
        this.material = material;
        this.displayName = displayName;
        this.lore = lore;
        this.actionType = actionType;
        this.actionValue = actionValue;
        this.extraData = extraData;
        this.requiresPermission = requiresPermission;
        this.permissionNode = permissionNode;
    }

    public int getSlot() {
        return slot;
    }

    public Material getMaterial() {
        return material;
    }

    public String getDisplayName() {
        return displayName;
    }

    public List<String> getLore() {
        return lore;
    }

    public String getActionType() {
        return actionType;
    }

    public String getActionValue() {
        return actionValue;
    }

    public Map<String, Object> getExtraData() {
        return extraData;
    }

    /** Le joueur peut voir ce bouton et s'en servir. Une permission demandée sans être nommée le ferme à tout le monde. */
    public boolean allows(Player player) {
        return !requiresPermission || permissionNode != null && !permissionNode.isEmpty() && player.hasPermission(permissionNode);
    }

    // Dernier objet construit pour ce bouton et son texte : les menus le reposent tel quel (inventory.setItem copie l'objet)
    private record Construit(String name, List<String> lore, ItemStack item) {
    }

    private volatile Construit construit;

    /** L'objet déjà construit pour ce texte, ou null. */
    public ItemStack built(String name, List<String> lore) {
        Construit c = construit;
        return c != null && Objects.equals(c.name(), name) && Objects.equals(c.lore(), lore) ? c.item() : null;
    }

    public void remember(String name, List<String> lore, ItemStack item) {
        construit = new Construit(name, lore == null ? null : List.copyOf(lore), item.clone());
    }
}
