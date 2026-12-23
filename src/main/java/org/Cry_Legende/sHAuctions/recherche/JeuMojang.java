package org.Cry_Legende.sHAuctions.recherche;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Les fichiers du jeu d'une version donnée, chez Mojang : sa description et une langue (index des ressources). Chaque
 * téléchargement est vérifié par l'empreinte SHA-1 que donne Mojang. Aussi : l'anglais livré dans le
 * serveur, les tables de noms (objets, enchantements, effets, créatures, potions) écrites au format de assets/noms*.yml,
 * et l'écriture d'un dossier de fichiers du jeu avec sa version.
 */
final class JeuMojang {

    private static final String MANIFESTE = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final String RESSOURCES = "https://resources.download.minecraft.net/";
    private static final Duration DELAI = Duration.ofSeconds(60);
    /** Fichier du dossier qui dit de quelle version du jeu viennent les autres. */
    public static final String FICHIER_VERSION = "version";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private final String agent;

    public JeuMojang(String agent) {
        this.agent = agent;
    }

    /** Description d'une version du jeu (« 26.3 ») ; IOException si Mojang ne la connaît pas. */
    public JsonObject version(String id) throws IOException, InterruptedException {
        JsonObject manifeste = json(telecharger(MANIFESTE, null));
        for (JsonElement v : manifeste.getAsJsonArray("versions")) {
            JsonObject o = v.getAsJsonObject();
            if (id.equals(o.get("id").getAsString())) {
                return json(telecharger(o.get("url").getAsString(), texte(o, "sha1")));
            }
        }
        throw new IOException("version " + id + " inconnue de Mojang");
    }

    /** Fichier de langue (« fr_fr ») de cette version. */
    public byte[] langue(JsonObject version, String code) throws IOException, InterruptedException {
        JsonObject index = version.getAsJsonObject("assetIndex");
        JsonObject objets = json(telecharger(index.get("url").getAsString(), texte(index, "sha1"))).getAsJsonObject("objects");
        JsonObject fichier = objets == null ? null : objets.getAsJsonObject("minecraft/lang/" + code + ".json");
        if (fichier == null) {
            throw new IOException("langue " + code + " absente de la version");
        }
        String hash = fichier.get("hash").getAsString();
        return telecharger(RESSOURCES + hash.substring(0, 2) + "/" + hash, hash);
    }

    /** L'anglais livré dans le serveur (assets/minecraft/lang/en_us.json), ou null s'il n'y est pas. */
    public static byte[] anglaisDuServeur() {
        try (InputStream in = org.bukkit.Bukkit.getServer().getClass().getClassLoader()
                .getResourceAsStream("assets/minecraft/lang/en_us.json")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ noms

    /** Les tables de noms d'un fichier de langue du jeu, au format de assets/noms*.yml, après cet en-tête. */
    public static String nomsYaml(byte[] langueJson, String entete) {
        Map<String, Map<String, String>> tables = new LinkedHashMap<>();
        for (String t : List.of("objets", "enchantements", "effets", "creatures", "potions")) {
            tables.put(t, new TreeMap<>());
        }
        JsonObject langue = json(langueJson);
        for (Map.Entry<String, JsonElement> e : langue.entrySet()) {
            if (!e.getValue().isJsonPrimitive()) {
                continue;
            }
            String cle = e.getKey();
            String valeur = e.getValue().getAsString();
            String[] morceaux = cle.split("\\.", -1);
            if (morceaux.length == 3 && morceaux[1].equals("minecraft")) {
                switch (morceaux[0]) {
                    case "block" -> tables.get("objets").putIfAbsent(morceaux[2], valeur);
                    case "item" -> tables.get("objets").put(morceaux[2], valeur);
                    case "enchantment" -> tables.get("enchantements").put(morceaux[2], valeur);
                    case "effect" -> tables.get("effets").put(morceaux[2], valeur);
                    case "entity" -> tables.get("creatures").put(morceaux[2], valeur);
                    default -> {
                    }
                }
            } else {
                for (String genre : List.of("potion", "splash_potion", "lingering_potion", "tipped_arrow")) {
                    if (cle.startsWith("item.minecraft." + genre + ".effect.")) {
                        tables.get("potions").put(genre + "." + cle.substring(cle.lastIndexOf('.') + 1), valeur);
                    }
                }
            }
        }
        StringBuilder sortie = new StringBuilder(entete);
        for (Map.Entry<String, Map<String, String>> t : tables.entrySet()) {
            sortie.append(t.getKey()).append(":\n");
            for (Map.Entry<String, String> e : t.getValue().entrySet()) {
                sortie.append("  ").append(chaine(e.getKey())).append(": ").append(chaine(e.getValue())).append('\n');
            }
        }
        return sortie.toString();
    }

    /** Texte entre guillemets, échappé comme en JSON (lisible tel quel par YAML). */
    public static String chaine(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                case '\b' -> b.append("\\b");
                case '\f' -> b.append("\\f");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    // ------------------------------------------------------------------ dossier

    /** Version du jeu des fichiers de ce dossier, ou null. */
    public static String versionEnPlace(Path dossier) {
        try {
            String v = Files.readString(dossier.resolve(FICHIER_VERSION), StandardCharsets.UTF_8).trim();
            return v.isEmpty() ? null : v;
        } catch (IOException e) {
            return null;
        }
    }

    /** Écrit chaque fichier d'un coup (fichier voisin puis remplacement), la version en dernier. */
    public static void ecrire(Path dossier, Map<String, String> fichiers, String version) throws IOException {
        Files.createDirectories(dossier);
        for (Map.Entry<String, String> f : fichiers.entrySet()) {
            remplacer(dossier.resolve(f.getKey()), f.getValue());
        }
        remplacer(dossier.resolve(FICHIER_VERSION), version + "\n");
    }

    private static void remplacer(Path cible, String contenu) throws IOException {
        Path voisin = cible.resolveSibling(cible.getFileName() + ".tmp");
        Files.writeString(voisin, contenu, StandardCharsets.UTF_8);
        Files.move(voisin, cible, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    // ------------------------------------------------------------------ réseau

    private HttpRequest requete(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(DELAI).header("User-Agent", this.agent).GET().build();
    }

    private byte[] telecharger(String url, String sha1Attendu) throws IOException, InterruptedException {
        HttpResponse<byte[]> r = this.http.send(requete(url), HttpResponse.BodyHandlers.ofByteArray());
        if (r.statusCode() != 200) {
            throw new IOException(url + " : réponse " + r.statusCode());
        }
        if (sha1Attendu != null) {
            verifier(url, sha1().digest(r.body()), sha1Attendu);
        }
        return r.body();
    }

    private static void verifier(String quoi, byte[] empreinte, String attendue) throws IOException {
        if (attendue != null && !HexFormat.of().formatHex(empreinte).equalsIgnoreCase(attendue)) {
            throw new IOException(quoi + " : empreinte SHA-1 différente de celle de Mojang");
        }
    }

    private static MessageDigest sha1() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonObject json(byte[] octets) {
        return JsonParser.parseString(new String(octets, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static String texte(JsonObject o, String cle) {
        JsonElement e = o.get(cle);
        return e == null || e.isJsonNull() ? null : e.getAsString();
    }
}
