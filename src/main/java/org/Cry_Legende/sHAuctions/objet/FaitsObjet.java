package org.Cry_Legende.sHAuctions.objet;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Un objet vu sous forme d'arbre : le JSON que donne le serveur (id, count, components), où les données des plugins et
 * des blocs (custom_data, block_entity_data, entity_data, bucket_entity_data, écrites en SNBT) sont dépliées pour
 * qu'un chemin puisse y entrer, par exemple components/minecraft:custom_data/PublicBukkitValues/shcrates:shcrates_keyid.
 * Aucun autre texte n'est déplié : un nom tapé à l'enclume qui ressemble à du SNBT reste un texte.
 */
final class FaitsObjet {

    /** Les seuls composants écrits en SNBT dans le JSON du serveur. */
    private static final Set<String> DONNEES_SNBT = Set.of(
            "components/minecraft:custom_data",
            "components/minecraft:block_entity_data",
            "components/minecraft:entity_data",
            "components/minecraft:bucket_entity_data");

    private final JsonObject racine;

    private FaitsObjet(JsonObject racine) {
        this.racine = racine;
    }

    static FaitsObjet depuis(JsonObject json) {
        return new FaitsObjet(json);
    }

    /** Identifiant de l'objet, par exemple minecraft:dirt. */
    String materiau() {
        JsonElement id = this.racine.get("id");
        return id == null ? "" : id.getAsString();
    }

    /**
     * Valeur au bout d'un chemin (segments séparés par /), ou null si le chemin n'existe pas. Un texte ou un nombre
     * est rendu tel quel (sans guillemets, nombre sans zéros inutiles), un objet ou une liste sous forme canonique.
     */
    String valeur(String chemin) {
        JsonElement courant = this.racine;
        String parcouru = "";
        for (String segment : chemin.split("/")) {
            if (courant == null || !courant.isJsonObject()) {
                return null;
            }
            courant = courant.getAsJsonObject().get(segment);
            parcouru = parcouru.isEmpty() ? segment : parcouru + "/" + segment;
            courant = deplier(courant, parcouru);
        }
        if (courant == null || courant.isJsonNull()) {
            return null;
        }
        if (courant.isJsonPrimitive()) {
            return texte(courant.getAsJsonPrimitive());
        }
        return canonique(courant, parcouru, Set.of()).toString();
    }

    /**
     * Le même objet sans les lignes de description dont le texte correspond à l'une de ces expressions (la ligne
     * entière) ; plus de description du tout si aucune ne reste. Rien ne change si aucune ligne ne correspond.
     */
    FaitsObjet sansLignes(java.util.List<java.util.regex.Pattern> lignesIgnorees) {
        if (lignesIgnorees.isEmpty()) {
            return this;
        }
        JsonElement composants = this.racine.get("components");
        if (composants == null || !composants.isJsonObject()) {
            return this;
        }
        JsonElement lore = composants.getAsJsonObject().get("minecraft:lore");
        if (lore == null || !lore.isJsonArray()) {
            return this;
        }
        JsonArray gardees = new JsonArray();
        for (JsonElement ligne : lore.getAsJsonArray()) {
            String texte = texteDe(ligne).replace(' ', ' ').replace(' ', ' ').strip();
            if (lignesIgnorees.stream().noneMatch(p -> p.matcher(texte).matches())) {
                gardees.add(ligne);
            }
        }
        if (gardees.size() == lore.getAsJsonArray().size()) {
            return this;
        }
        JsonObject copie = this.racine.deepCopy();
        JsonObject composantsCopie = copie.getAsJsonObject("components");
        if (gardees.isEmpty()) {
            composantsCopie.remove("minecraft:lore");
            if (composantsCopie.isEmpty()) {
                copie.remove("components");
            }
        } else {
            composantsCopie.add("minecraft:lore", gardees);
        }
        return new FaitsObjet(copie);
    }

    /** Texte simple d'un composant de texte (texte, puis ses morceaux « extra »). */
    private static String texteDe(JsonElement composant) {
        if (composant == null || composant.isJsonNull()) {
            return "";
        }
        if (composant.isJsonPrimitive()) {
            return composant.getAsString();
        }
        StringBuilder texte = new StringBuilder();
        if (composant.isJsonArray()) {
            for (JsonElement e : composant.getAsJsonArray()) {
                texte.append(texteDe(e));
            }
            return texte.toString();
        }
        JsonObject objet = composant.getAsJsonObject();
        if (objet.has("text")) {
            texte.append(texteDe(objet.get("text")));
        }
        if (objet.has("extra")) {
            texte.append(texteDe(objet.get("extra")));
        }
        return texte.toString();
    }

    /** Empreinte de l'objet entier, sans la quantité ni la version des données, ni les chemins ignorés. */
    String empreinte(Set<String> cheminsIgnores) {
        JsonElement canon = canonique(this.racine, "", cheminsIgnores);
        try {
            byte[] hache = MessageDigest.getInstance("SHA-1").digest(canon.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hache);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Déplie le texte SNBT ({…} ou […]) d'un composant de données ; laisse tout le reste tel quel. */
    private static JsonElement deplier(JsonElement element, String chemin) {
        if (DONNEES_SNBT.contains(chemin) && element != null && element.isJsonPrimitive()
                && element.getAsJsonPrimitive().isString()) {
            String texte = element.getAsString();
            if (texte.length() >= 2 && (texte.charAt(0) == '{' && texte.endsWith("}") || texte.charAt(0) == '[' && texte.endsWith("]"))) {
                try {
                    return Snbt.lire(texte);
                } catch (IllegalArgumentException e) {
                    return element;
                }
            }
        }
        return element;
    }

    /**
     * Forme canonique : clés triées, données SNBT dépliées, nombres normalisés (1.0 et 1 se valent, mais un nombre
     * n'est jamais le texte du même nombre), sans count / DataVersion à la racine ni chemins ignorés.
     */
    private static JsonElement canonique(JsonElement element, String chemin, Set<String> cheminsIgnores) {
        element = deplier(element, chemin);
        if (element == null || element.isJsonNull()) {
            return element;
        }
        if (element.isJsonObject()) {
            TreeMap<String, JsonElement> tries = new TreeMap<>();
            for (Map.Entry<String, JsonElement> entree : element.getAsJsonObject().entrySet()) {
                String sousChemin = chemin.isEmpty() ? entree.getKey() : chemin + "/" + entree.getKey();
                if (chemin.isEmpty() && (entree.getKey().equals("count") || entree.getKey().equals("DataVersion"))) {
                    continue;
                }
                if (cheminsIgnores.contains(sousChemin)) {
                    continue;
                }
                JsonElement avant = deplier(entree.getValue(), sousChemin);
                JsonElement valeur = canonique(avant, sousChemin, cheminsIgnores);
                // vidé par les chemins ignorés (seulement de l'usure, un nom) : comme s'il n'y était pas
                if (valeur != null && valeur.isJsonObject() && valeur.getAsJsonObject().isEmpty() && !avant.getAsJsonObject().isEmpty()) {
                    continue;
                }
                tries.put(entree.getKey(), valeur);
            }
            JsonObject sortie = new JsonObject();
            tries.forEach(sortie::add);
            return sortie;
        }
        if (element.isJsonArray()) {
            JsonArray sortie = new JsonArray();
            for (JsonElement e : element.getAsJsonArray()) {
                sortie.add(canonique(e, chemin, cheminsIgnores));
            }
            return sortie;
        }
        JsonPrimitive primitive = element.getAsJsonPrimitive();
        return primitive.isNumber() ? new JsonPrimitive(new BigDecimal(texte(primitive))) : primitive;
    }

    private static String texte(JsonPrimitive primitive) {
        if (primitive.isNumber()) {
            BigDecimal nombre = primitive.getAsBigDecimal();
            return nombre.signum() == 0 ? "0" : nombre.stripTrailingZeros().toPlainString();
        }
        return primitive.getAsString();
    }
}
