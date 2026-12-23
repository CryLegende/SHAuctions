package org.Cry_Legende.sHAuctions.objet;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;

/**
 * Lecture du format texte des données d'objets du jeu (SNBT, par exemple {luckyblock_type:"yellow",bCraft:1b}) vers
 * un arbre JSON. Les nombres perdent leur suffixe de type (1b, 20s, 1000.0d deviennent 1, 20, 1000.0) : seule leur
 * valeur compte pour reconnaître un objet.
 */
final class Snbt {

    private final String texte;
    private int position;

    private Snbt(String texte) {
        this.texte = texte;
    }

    /** Lit un texte SNBT complet ; lève IllegalArgumentException s'il est mal formé. */
    static JsonElement lire(String texte) {
        Snbt lecteur = new Snbt(texte);
        JsonElement valeur = lecteur.valeur();
        lecteur.espaces();
        if (lecteur.position != texte.length()) {
            throw lecteur.erreur("texte en trop");
        }
        return valeur;
    }

    private JsonElement valeur() {
        espaces();
        if (this.position >= this.texte.length()) {
            throw erreur("valeur attendue");
        }
        char c = this.texte.charAt(this.position);
        if (c == '{') {
            return compose();
        }
        if (c == '[') {
            return liste();
        }
        if (c == '"' || c == '\'') {
            return new JsonPrimitive(chaine());
        }
        return litteral();
    }

    private JsonObject compose() {
        JsonObject objet = new JsonObject();
        this.position++;
        espaces();
        if (peek() == '}') {
            this.position++;
            return objet;
        }
        while (true) {
            espaces();
            String cle = peek() == '"' || peek() == '\'' ? chaine() : mot();
            espaces();
            attendre(':');
            objet.add(cle, valeur());
            espaces();
            char c = suivant();
            if (c == '}') {
                return objet;
            }
            if (c != ',') {
                throw erreur("« , » ou « } » attendu");
            }
        }
    }

    private JsonArray liste() {
        JsonArray liste = new JsonArray();
        this.position++;
        espaces();
        // Tableaux typés : [I;1,2], [B;1b], [L;5L]
        if (this.position + 1 < this.texte.length() && this.texte.charAt(this.position + 1) == ';'
                && "BIL".indexOf(this.texte.charAt(this.position)) >= 0) {
            this.position += 2;
        }
        espaces();
        if (peek() == ']') {
            this.position++;
            return liste;
        }
        while (true) {
            liste.add(valeur());
            espaces();
            char c = suivant();
            if (c == ']') {
                return liste;
            }
            if (c != ',') {
                throw erreur("« , » ou « ] » attendu");
            }
        }
    }

    private String chaine() {
        char guillemet = suivant();
        StringBuilder sortie = new StringBuilder();
        while (true) {
            if (this.position >= this.texte.length()) {
                throw erreur("chaîne non fermée");
            }
            char c = this.texte.charAt(this.position++);
            if (c == '\\') {
                if (this.position >= this.texte.length()) {
                    throw erreur("échappement incomplet");
                }
                sortie.append(this.texte.charAt(this.position++));
            } else if (c == guillemet) {
                return sortie.toString();
            } else {
                sortie.append(c);
            }
        }
    }

    private String mot() {
        int debut = this.position;
        while (this.position < this.texte.length() && estCaractereDeMot(this.texte.charAt(this.position))) {
            this.position++;
        }
        if (debut == this.position) {
            throw erreur("nom attendu");
        }
        return this.texte.substring(debut, this.position);
    }

    private JsonPrimitive litteral() {
        String mot = mot();
        String sansSuffixe = mot;
        char dernier = Character.toLowerCase(mot.charAt(mot.length() - 1));
        if (mot.length() > 1 && "bslfd".indexOf(dernier) >= 0 && (Character.isDigit(mot.charAt(mot.length() - 2)) || mot.charAt(mot.length() - 2) == '.')) {
            sansSuffixe = mot.substring(0, mot.length() - 1);
        }
        try {
            return new JsonPrimitive(new BigDecimal(sansSuffixe));
        } catch (NumberFormatException e) {
            if (mot.equals("true")) {
                return new JsonPrimitive(1);
            }
            if (mot.equals("false")) {
                return new JsonPrimitive(0);
            }
            return new JsonPrimitive(mot);
        }
    }

    private static boolean estCaractereDeMot(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.' || c == '+';
    }

    private void espaces() {
        while (this.position < this.texte.length() && Character.isWhitespace(this.texte.charAt(this.position))) {
            this.position++;
        }
    }

    private char peek() {
        return this.position < this.texte.length() ? this.texte.charAt(this.position) : '\0';
    }

    private char suivant() {
        if (this.position >= this.texte.length()) {
            throw erreur("fin inattendue");
        }
        return this.texte.charAt(this.position++);
    }

    private void attendre(char c) {
        if (suivant() != c) {
            throw erreur("« " + c + " » attendu");
        }
    }

    private IllegalArgumentException erreur(String quoi) {
        return new IllegalArgumentException("SNBT illisible (" + quoi + ", position " + this.position + ")");
    }
}
