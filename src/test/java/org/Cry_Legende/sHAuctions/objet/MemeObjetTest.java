package org.Cry_Legende.sHAuctions.objet;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Deux objets au même prix, avec le objets.yml livré dans le jar et de vrais objets du serveur. */
class MemeObjetTest {

    private static final MemeObjet.Regles REGLES = regles();

    private static InputStreamReader lire(String chemin) {
        return new InputStreamReader(MemeObjetTest.class.getResourceAsStream(chemin), StandardCharsets.UTF_8);
    }

    private static MemeObjet.Regles regles() {
        try {
            return MemeObjet.lire(lire("/objets.yml"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonObject json(String nom) {
        return JsonParser.parseReader(lire("/objets/" + nom + ".json")).getAsJsonObject();
    }

    private static String cle(String nom) {
        return REGLES.cle(FaitsObjet.depuis(json(nom)));
    }

    private static String cle(String id, String composants) {
        return REGLES.cle(FaitsObjet.depuis(JsonParser.parseString("{\"id\":\"minecraft:" + id + "\",\"count\":1"
            + (composants.isEmpty() ? "" : ",\"components\":{" + composants + "}") + "}").getAsJsonObject()));
    }

    @Test
    void objetsDesPlugins() {
        assertEquals(cle("cle-legendaire"), cle("cle-legendaire-lore-modifiee"), "la même clé, sa description a changé");
        assertNotEquals(cle("cle-legendaire"), cle("cle-autre"));
        assertEquals(cle("fiole-1000-a"), cle("fiole-1000-b"));
        assertEquals(cle("spawner-blaze-a"), cle("spawner-blaze-b"));
        assertNotEquals(cle("spawner-blaze-a"), cle("spawner-autre"));
        assertNotEquals(cle("livre-ae-a"), cle("livre-ae-b"), "un livre à 13 % ne vaut pas un livre à 87 %");
    }

    @Test
    void coffreBoutiqueParNiveau() {
        assertTrue(cle("coffre-boutique-3").startsWith("coffres-boutique|"), cle("coffre-boutique-3"));
        assertEquals(cle("coffre-boutique-3"), cle("coffre-boutique-3-reglages"));
        assertNotEquals(cle("coffre-boutique-3"), cle("coffre-boutique-5"));
        assertNotEquals(cle("coffre-boutique-3"), cle("coffre-ordinaire"));
    }

    @Test
    void quantiteUsureEtNomNeChangentPasLObjet() {
        assertEquals(cle("terre"), cle("terre-64"));
        String epee = "\"minecraft:enchantments\":{\"minecraft:sharpness\":5}";
        assertEquals(cle("diamond_sword", epee), cle("diamond_sword", epee + ",\"minecraft:damage\":120"));
        assertEquals(cle("diamond_sword", epee), cle("diamond_sword", epee + ",\"minecraft:repair_cost\":3,\"minecraft:custom_name\":\"Excalibur\""));
    }

    @Test
    void enchantementsEtDescriptionComptent() {
        assertNotEquals(cle("diamond_sword", "\"minecraft:enchantments\":{\"minecraft:sharpness\":5}"),
            cle("diamond_sword", "\"minecraft:enchantments\":{\"minecraft:sharpness\":4}"));
        assertNotEquals(cle("diamond_sword", "\"minecraft:enchantments\":{\"minecraft:sharpness\":5}"), cle("diamond_sword", ""));
        assertNotEquals(cle("enchanted_book", "\"minecraft:stored_enchantments\":{\"minecraft:mending\":1}"),
            cle("enchanted_book", "\"minecraft:stored_enchantments\":{\"minecraft:unbreaking\":3}"));
        assertNotEquals(cle("paper", ""), cle("paper", "\"minecraft:lore\":[\"Bon pour une île\"]"));
        assertEquals(cle("paper", ""), cle("paper", "\"minecraft:lore\":[\"1000 Niv. d'île\"]"), "ligne montrée par le serveur");
    }
}
