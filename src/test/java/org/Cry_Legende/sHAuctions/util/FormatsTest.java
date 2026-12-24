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
        assertEquals("1,5 M", PriceFormatterUtil.abbreviate(1_500_000));
        assertEquals("2 Md", PriceFormatterUtil.abbreviate(2_000_000_000));
        assertEquals("12,35 k", PriceFormatterUtil.abbreviate(12_345));
        assertEquals("999", PriceFormatterUtil.abbreviate(999));
    }

    @Test
    void prixALaFrancaise() {
        assertEquals("1\u00A0234\u00A0567", PriceFormatterUtil.french(1_234_567));
        assertEquals("12,5", PriceFormatterUtil.french(12.5));
        assertEquals("0,05", PriceFormatterUtil.french(0.05));
        assertEquals("333,33", PriceFormatterUtil.french(1000 / 3.0));
        assertEquals("500", PriceFormatterUtil.french(500));
    }

    @Test
    void dureesEnMots() {
        java.util.function.UnaryOperator<String> mots = cle -> cle.substring(cle.indexOf('.') + 1);
        assertEquals("45 secondes", TimeUtil.words(45, mots));
        assertEquals("1 seconde", TimeUtil.words(1, mots));
        assertEquals("1 minute", TimeUtil.words(60, mots));
        assertEquals("2 minutes", TimeUtil.words(120, mots));
        assertEquals("2 minutes", TimeUtil.words(75, mots), "une minute commencée compte");
        assertEquals("1 heure 30 minutes", TimeUtil.words(5400, mots));
        assertEquals("12 heures", TimeUtil.words(43200, mots));
        assertEquals("1 jour", TimeUtil.words(86400, mots));
        assertEquals("2 jours 12 heures", TimeUtil.words(216000, mots));
    }

    @Test
    void ageDUneVente() {
        java.util.function.UnaryOperator<String> textes = cle -> cle.substring(cle.indexOf('.') + 1) + " %n%";
        assertEquals("instant 0", TimeUtil.ago(1000, 1059, textes));
        assertEquals("instant 0", TimeUtil.ago(1000, 900, textes), "horloge en avance");
        assertEquals("minutes 5", TimeUtil.ago(1000, 1000 + 5 * 60 + 30, textes));
        assertEquals("heures 23", TimeUtil.ago(1000, 1000 + 86399, textes));
        assertEquals("jour 1", TimeUtil.ago(1000, 1000 + 86400, textes));
        assertEquals("jours 59", TimeUtil.ago(1000, 1000 + 59 * 86400, textes));
        assertEquals("mois 4", TimeUtil.ago(1000, 1000 + 125 * 86400, textes));
    }

    @Test
    void formatDesObjets() {
        assertTrue(SerializationUtil.isLegacy("rO0ABXNyABpvcmcuYnVra2l0LnV0aWwuaW8uV3JhcHBlcvI"), "flux d'objets Java de Bukkit");
        assertFalse(SerializationUtil.isLegacy("H4sIAAAAAAAA/+NiYGBgZGBkAAA="), "format de Paper (serializeAsBytes)");
        assertFalse(SerializationUtil.isLegacy(null));
        assertFalse(SerializationUtil.isLegacy(""));
    }

    /** Les prix des menus s'écrivent comme partout ailleurs sur le serveur : « 110 000 », jamais « 110,000 ». */
    @Test
    void pricesInFrench() {
        assertEquals("110\u00A0000,00", PriceFormatterUtil.formatPrice(110_000));
    }
}
