package org.Cry_Legende.sHAuctions.model;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiItemDefinitionTest {

    /** Un joueur dont on ne connaît que les permissions. */
    private static Player joueur(String... permissions) {
        return (Player) Proxy.newProxyInstance(GuiItemDefinitionTest.class.getClassLoader(), new Class<?>[]{Player.class}, (p, methode, args) -> {
            assertEquals("hasPermission", methode.getName());
            return List.of(permissions).contains(String.valueOf(args[0]));
        });
    }

    private static GuiItemDefinition bouton(boolean demande, String permission) {
        return new GuiItemDefinition(0, Material.STONE, "Bouton", List.of(), "OPEN_MENU", "auction_bids", Map.of(), demande, permission);
    }

    /** Le même droit décide de l'affichage et du clic : un bouton montré grisé ne s'utilise pas. */
    @Test
    void unBoutonSansLeDroitEstFerme() {
        assertTrue(bouton(false, "").allows(joueur()));
        assertTrue(bouton(false, "shauctions.menu.bids").allows(joueur()));
        assertFalse(bouton(true, "shauctions.menu.bids").allows(joueur()));
        assertTrue(bouton(true, "shauctions.menu.bids").allows(joueur("shauctions.menu.bids")));
        assertFalse(bouton(true, "").allows(joueur("shauctions.menu.bids")));
        assertFalse(bouton(true, null).allows(joueur("shauctions.menu.bids")));
    }
}
