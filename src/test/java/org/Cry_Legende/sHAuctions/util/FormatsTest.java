package org.Cry_Legende.sHAuctions.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lectures et affichages purs de l'HDV : durées des commandes, temps restant, prix abrégés, format des objets. */
class FormatsTest {

    @Test
    void dureesDesCommandes() {
        assertEquals(3 * 86400, TimeUtil.parseDurationFlexible("3j"));
        assertEquals(3 * 86400, TimeUtil.parseDurationFlexible("3d"));
        assertEquals(5400, TimeUtil.parseDurationFlexible("1h30m"));
        assertEquals(120, TimeUtil.parseDurationFlexible("2m"));
        assertEquals(7200, TimeUtil.parseDurationFlexible("2"), "un nombre seul compte en heures");
        assertEquals(-1, TimeUtil.parseDurationFlexible("abc"));
        assertEquals(-1, TimeUtil.parseDurationFlexible("0"), "zéro heure refusé");
        assertEquals(-1, TimeUtil.parseDurationFlexible("3x"));
    }

    @Test
    void tempsRestant() {
        assertEquals("2j 3h 15m 30s", TimeUtil.formatDuration(2 * 86400 + 3 * 3600 + 15 * 60 + 30, "j", "h", "m", "s"));
        assertEquals("1h 5m", TimeUtil.formatDuration(3900, "j", "h", "m", "s"));
        assertEquals("1j", TimeUtil.formatDuration(86400, "j", "h", "m", "s"));
        assertEquals("0s", TimeUtil.formatDuration(0, "j", "h", "m", "s"));
        assertEquals("N/A", TimeUtil.formatDuration(-5, "j", "h", "m", "s"));
    }

    @Test
    void prixAbreges() {
        assertEquals("1.5 M", PriceFormatterUtil.abbreviate(1_500_000));
        assertEquals("2 Md", PriceFormatterUtil.abbreviate(2_000_000_000));
        assertEquals("12.35 k", PriceFormatterUtil.abbreviate(12_345));
        assertEquals("999", PriceFormatterUtil.abbreviate(999));
    }

    @Test
    void formatDesObjets() {
        assertTrue(SerializationUtil.isLegacy("rO0ABXNyABpvcmcuYnVra2l0LnV0aWwuaW8uV3JhcHBlcvI"), "flux d'objets Java de Bukkit");
        assertFalse(SerializationUtil.isLegacy("H4sIAAAAAAAA/+NiYGBgZGBkAAA="), "format de Paper (serializeAsBytes)");
        assertFalse(SerializationUtil.isLegacy(null));
        assertFalse(SerializationUtil.isLegacy(""));
    }
}
