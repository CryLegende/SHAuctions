package org.Cry_Legende.sHAuctions.recherche;

import org.bukkit.configuration.ConfigurationSection;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Recherche d'objets tolérante aux fautes, réglée par recherche.yml.
 * <p>
 * Le texte tapé et les noms d'un objet (français, anglais, identifiant, nom donné par un plugin, description) sont
 * ramenés à des mots simples : minuscules, sans accents, sans les petits mots (« de », « la », « the »), au singulier.
 * Chaque mot tapé doit trouver un mot d'un nom : le même, son début (« diam »), un morceau (« stone » dans
 * « cobblestone »), ou un mot proche à une ou deux fautes près (distance de Damerau-Levenshtein : lettre en trop, en
 * moins, changée, ou deux lettres inversées ; une faute sur la première lettre compte double). Deux mots tapés collés
 * ou séparés par erreur se retrouvent aussi (« cobble stone », « pommedoree »), et les synonymes remplacent les mots
 * des joueurs par le nom de l'objet (« notch »).
 * <p>
 * Classement, du meilleur au moins bon : tous les mots trouvés, le moins de fautes, des mots entiers plutôt que des
 * débuts ou des morceaux, un nom sans mot en plus (« terre » : Terre avant Terre cuite), le nom principal avant les
 * autres, le nom qui commence par le premier mot tapé, puis l'ordre donné par l'appelant. Si aucun objet n'a tous les
 * mots, ceux qui en ont le plus sont proposés.
 * <p>
 * Le vocabulaire d'un serveur (quelques milliers de mots) se parcourt plus vite qu'il ne s'indexe : chaque mot tapé
 * n'est comparé qu'une fois à chaque mot rencontré pendant une recherche (mémoire par recherche), la comparaison
 * s'arrête dès que les fautes dépassent le maximum, et les noms déjà découpés sont gardés.
 */
public final class RechercheFloue {

    /** Mots d'un nom : un nom long (description) ne compte pas plus de 64 mots pour « sans mot en plus ». */
    private static final int MOTS_SUIVIS = 64;
    private static final int CACHE_MAX = 50_000;
    /** Code d'un mot trouvé : fautes × 10 + genre (0 entier, 1 début, 2 morceau). */
    private static final int GENRE_ENTIER = 0;
    private static final int GENRE_DEBUT = 1;
    private static final int GENRE_MORCEAU = 2;
    private static final int AUCUN = -1;
    private static final String[] VIDE = new String[0];

    private final int uneFaute;
    private final int deuxFautes;
    private final int debutDe;
    private final int morceauDe;
    private final Set<String> motsIgnores;
    /** Mots du synonyme (forme simple, séparés d'une espace) → mots de chacun de ses noms. */
    private final Map<String, List<String[]>> synonymes;
    private final int synonymeMots;
    private final Map<String, String[]> decoupes = new ConcurrentHashMap<>();

    public RechercheFloue(int uneFaute, int deuxFautes, int debutDe, int morceauDe, Collection<String> motsIgnores,
                          Map<String, ? extends Collection<String>> synonymes) {
        this.uneFaute = Math.max(1, uneFaute);
        this.deuxFautes = Math.max(this.uneFaute, deuxFautes);
        this.debutDe = Math.max(1, debutDe);
        this.morceauDe = Math.max(1, morceauDe);
        Set<String> ignores = new HashSet<>();
        for (String mot : motsIgnores) {
            for (String m : plier(mot).split(" ")) {
                if (!m.isEmpty()) {
                    ignores.add(m);
                }
            }
        }
        this.motsIgnores = Set.copyOf(ignores);
        Map<String, List<String[]>> syn = new HashMap<>();
        int plusLong = 0;
        for (Map.Entry<String, ? extends Collection<String>> e : synonymes.entrySet()) {
            String[] cle = mots(e.getKey());
            if (cle.length == 0) {
                continue;
            }
            List<String[]> noms = new ArrayList<>();
            for (String nom : e.getValue()) {
                String[] m = mots(nom);
                if (m.length > 0) {
                    noms.add(m);
                }
            }
            if (!noms.isEmpty()) {
                syn.computeIfAbsent(String.join(" ", cle), k -> new ArrayList<>()).addAll(noms);
                plusLong = Math.max(plusLong, cle.length);
            }
        }
        Map<String, List<String[]>> figes = new HashMap<>();
        syn.forEach((k, v) -> figes.put(k, List.copyOf(v)));
        this.synonymes = Map.copyOf(figes);
        this.synonymeMots = plusLong;
    }

    /** Réglages de recherche.yml (une valeur absente prend celle du fichier du jar, puis celle-ci). */
    public static RechercheFloue lire(ConfigurationSection c) {
        Map<String, List<String>> synonymes = new LinkedHashMap<>();
        ConfigurationSection s = c.getConfigurationSection("synonymes");
        if (s != null) {
            for (String cle : s.getKeys(false)) {
                List<String> noms = s.isList(cle) ? s.getStringList(cle) : List.of(String.valueOf(s.getString(cle, "")));
                synonymes.put(cle, noms);
            }
        }
        return new RechercheFloue(c.getInt("fautes.une-faute", 4), c.getInt("fautes.deux-fautes", 8),
                c.getInt("debut-de-mot", 2), c.getInt("morceau-de-mot", 3), c.getStringList("mots-ignores"), synonymes);
    }

    // ------------------------------------------------------------------ textes

    /** Minuscules, sans accents, tout ce qui n'est ni lettre ni chiffre devient une espace, espaces simples. */
    public static String plier(String texte) {
        if (texte == null || texte.isEmpty()) {
            return "";
        }
        boolean ascii = true;
        for (int i = 0; i < texte.length(); i++) {
            if (texte.charAt(i) >= 128) {
                ascii = false;
                break;
            }
        }
        String t = ascii ? texte : Normalizer.normalize(texte, Normalizer.Form.NFD);
        StringBuilder sortie = new StringBuilder(t.length());
        boolean espace = true;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + 32);
            }
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sortie.append(c);
                espace = false;
                continue;
            }
            if (c >= 128) {
                int type = Character.getType(c);
                if (type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK) {
                    continue;
                }
                String lie = switch (c) {
                    case 'œ', 'Œ' -> "oe";
                    case 'æ', 'Æ' -> "ae";
                    case 'ß' -> "ss";
                    default -> Character.isLetterOrDigit(c) ? String.valueOf(c).toLowerCase(Locale.ROOT) : null;
                };
                if (lie != null) {
                    sortie.append(lie);
                    espace = false;
                    continue;
                }
            }
            if (!espace) {
                sortie.append(' ');
                espace = true;
            }
        }
        int fin = sortie.length();
        if (fin > 0 && sortie.charAt(fin - 1) == ' ') {
            sortie.setLength(fin - 1);
        }
        return sortie.toString();
    }

    /** Mots simples d'un texte : pliés, sans les mots ignorés (sauf s'il ne reste qu'eux), au singulier. */
    public String[] mots(String texte) {
        String plie = plier(texte);
        if (plie.isEmpty()) {
            return VIDE;
        }
        String[] bruts = plie.split(" ");
        List<String> gardes = new ArrayList<>(bruts.length);
        for (String m : bruts) {
            if (!this.motsIgnores.contains(m)) {
                gardes.add(singulier(m));
            }
        }
        if (gardes.isEmpty()) {
            for (String m : bruts) {
                gardes.add(singulier(m));
            }
        }
        return gardes.toArray(VIDE);
    }

    /** Le « s » final d'un mot de 4 lettres ou plus (pas « ss ») : « diamants », « pommes », « berries ». */
    static String singulier(String mot) {
        int n = mot.length();
        if (n >= 4 && mot.charAt(n - 1) == 's' && mot.charAt(n - 2) != 's') {
            return mot.substring(0, n - 1);
        }
        return mot;
    }

    private String[] decouper(String texte) {
        if (texte == null || texte.isEmpty()) {
            return VIDE;
        }
        String[] deja = this.decoupes.get(texte);
        if (deja != null) {
            return deja;
        }
        String[] m = mots(texte);
        if (this.decoupes.size() >= CACHE_MAX) {
            this.decoupes.clear();
        }
        this.decoupes.put(texte, m);
        return m;
    }

    // ------------------------------------------------------------------ documents

    /** Un nom d'objet découpé en mots. poids 0 : nom principal ; 1 : autre nom ; 2 : description (sans faute permise). */
    public record Champ(String[] mots, String[] colles, int poids, boolean description) {
    }

    /** Tout ce qu'on sait du nom d'un objet. Immuable : se garde d'une recherche à l'autre. */
    public record Document(Champ[] champs) {

        public static final Document VIDE_DOC = new Document(new Champ[0]);

        /** Ce document puis les champs de l'autre. */
        public Document avec(Document autre) {
            if (autre == null || autre.champs.length == 0) {
                return this;
            }
            Champ[] tous = Arrays.copyOf(this.champs, this.champs.length + autre.champs.length);
            System.arraycopy(autre.champs, 0, tous, this.champs.length, autre.champs.length);
            return new Document(tous);
        }

        /** Le même, ses noms principaux devenus des noms secondaires (l'objet porte un autre nom). */
        public Document secondaire() {
            Champ[] c = new Champ[this.champs.length];
            for (int i = 0; i < c.length; i++) {
                Champ x = this.champs[i];
                c[i] = x.poids() == 0 ? new Champ(x.mots(), x.colles(), 1, x.description()) : x;
            }
            return new Document(c);
        }
    }

    /**
     * Document d'un objet : son nom principal (celui qu'on lui voit), ses autres noms (anglais, identifiant, enchantement…)
     * et ses lignes de description. Les noms identiques ne sont gardés qu'une fois.
     */
    public Document document(String principal, Collection<String> autres, Collection<String> descriptions) {
        List<Champ> champs = new ArrayList<>();
        Set<String> vus = new HashSet<>();
        ajouter(champs, vus, principal, 0, false);
        if (autres != null) {
            for (String nom : autres) {
                ajouter(champs, vus, nom, 1, false);
            }
        }
        if (descriptions != null) {
            for (String ligne : descriptions) {
                ajouter(champs, vus, ligne, 2, true);
            }
        }
        return new Document(champs.toArray(new Champ[0]));
    }

    private void ajouter(List<Champ> champs, Set<String> vus, String texte, int poids, boolean description) {
        String[] m = decouper(texte);
        if (m.length == 0 || !vus.add(String.join(" ", m))) {
            return;
        }
        String[] colles = VIDE;
        if (!description && m.length >= 2) {
            colles = new String[m.length - 1];
            for (int i = 0; i + 1 < m.length; i++) {
                colles[i] = m[i] + m[i + 1];
            }
        }
        champs.add(new Champ(m, colles, poids, description));
    }

    // ------------------------------------------------------------------ requête

    /**
     * Un mot tapé, avec ce qu'il a donné contre chaque mot déjà rencontré pendant cette recherche. Un mot venu d'un
     * synonyme ne trouve que lui-même (le nom voulu par le staff, pas ce qui lui ressemble).
     */
    private static final class Mot {
        final String texte;
        final int fautesMax;
        final boolean entier;
        final HashMap<String, Integer> memoire = new HashMap<>();

        Mot(String texte, int fautesMax, boolean entier) {
            this.texte = texte;
            this.fautesMax = fautesMax;
            this.entier = entier;
        }
    }

    private record Variante(Mot[] mots, int penalite) {
    }

    /** Un texte tapé, prêt à être comparé (une requête sert à une seule recherche, sur un seul fil). */
    public static final class Requete {
        private final List<Variante> variantes;

        private Requete(List<Variante> variantes) {
            this.variantes = variantes;
        }

        public boolean vide() {
            return this.variantes.isEmpty();
        }
    }

    public Requete preparer(String texte) {
        String[] base = mots(texte);
        if (base.length == 0) {
            return new Requete(List.of());
        }
        Map<String, Mot> parTexte = new HashMap<>();
        Map<String, Variante> variantes = new LinkedHashMap<>();
        ajouterVariante(variantes, parTexte, base, 0, -1, -1);
        // synonymes : chaque suite de mots tapés qui en est un est remplacée par chacun de ses noms
        for (int debut = 0; debut < base.length; debut++) {
            for (int fin = Math.min(base.length, debut + this.synonymeMots); fin > debut; fin--) {
                List<String[]> noms = this.synonymes.get(String.join(" ", Arrays.copyOfRange(base, debut, fin)));
                if (noms == null) {
                    continue;
                }
                for (String[] nom : noms) {
                    List<String> m = new ArrayList<>(Arrays.asList(base).subList(0, debut));
                    m.addAll(Arrays.asList(nom));
                    m.addAll(Arrays.asList(base).subList(fin, base.length));
                    ajouterVariante(variantes, parTexte, m.toArray(VIDE), 0, debut, debut + nom.length);
                }
            }
        }
        // deux mots tapés séparés par erreur (« cobble stone ») : une faute
        for (int i = 0; i + 1 < base.length; i++) {
            List<String> m = new ArrayList<>(Arrays.asList(base).subList(0, i));
            m.add(base[i] + base[i + 1]);
            m.addAll(Arrays.asList(base).subList(i + 2, base.length));
            ajouterVariante(variantes, parTexte, m.toArray(VIDE), 1, -1, -1);
        }
        return new Requete(List.copyOf(variantes.values()));
    }

    /** Les mots de debutEntiers (compris) à finEntiers (exclu) viennent d'un synonyme : mots entiers seulement. */
    private void ajouterVariante(Map<String, Variante> variantes, Map<String, Mot> parTexte, String[] mots, int penalite,
                                 int debutEntiers, int finEntiers) {
        StringBuilder cle = new StringBuilder();
        Mot[] m = new Mot[mots.length];
        for (int i = 0; i < mots.length; i++) {
            boolean entier = i >= debutEntiers && i < finEntiers;
            String t = mots[i];
            m[i] = parTexte.computeIfAbsent((entier ? "=" : "") + t, k -> new Mot(t, entier ? 0 : fautesPermises(t.length()), entier));
            cle.append(entier ? "=" : "").append(t).append(' ');
        }
        variantes.putIfAbsent(cle.toString(), new Variante(m, penalite));
    }

    private int fautesPermises(int lettres) {
        return lettres >= this.deuxFautes ? 2 : lettres >= this.uneFaute ? 1 : 0;
    }

    // ------------------------------------------------------------------ comparaison

    /**
     * Ce qu'un objet vaut pour une recherche (plus petit = meilleur). manquants : mots tapés introuvables ; enPlus : mots
     * en plus dans le nom qui a tous les mots tapés et les trouve le mieux (99 si aucun nom n'a tous les mots) ; ordre :
     * place, dans ce nom, du mot trouvé pour le premier mot tapé ; ecartNom : fautes et débuts de mots dans ce nom.
     */
    public record Score(int manquants, int fautes, int genres, int enPlus, int poids, int ordre, int ecartNom)
            implements Comparable<Score> {

        @Override
        public int compareTo(Score o) {
            int c = Integer.compare(this.manquants, o.manquants);
            if (c == 0) c = Integer.compare(this.fautes, o.fautes);
            if (c == 0) c = Integer.compare(this.genres, o.genres);
            if (c == 0) c = Integer.compare(this.enPlus, o.enPlus);
            if (c == 0) c = Integer.compare(this.poids, o.poids);
            if (c == 0) c = Integer.compare(this.ordre, o.ordre);
            return c;
        }

        /** Un nom de l'objet est exactement le texte tapé (aux accents, majuscules et petits mots près). */
        public boolean exact() {
            return this.manquants == 0 && this.fautes == 0 && this.genres == 0 && this.enPlus == 0 && this.ecartNom == 0;
        }
    }

    /** null : l'objet n'a aucun des mots tapés. */
    public Score evaluer(Requete requete, Document document) {
        Score meilleur = null;
        for (Variante v : requete.variantes) {
            Score s = evaluer(v, document);
            if (s != null && (meilleur == null || s.compareTo(meilleur) < 0)) {
                meilleur = s;
            }
        }
        return meilleur;
    }

    private Score evaluer(Variante v, Document d) {
        int n = v.mots.length;
        int[] meilleurs = new int[n];
        Arrays.fill(meilleurs, Integer.MAX_VALUE);
        int enPlus = 99;
        int ordre = 9;
        int ecartNom = Integer.MAX_VALUE;
        int[] places = new int[n];
        for (Champ champ : d.champs()) {
            boolean tous = true;
            long utilises = 0;
            int ecart = 0;
            for (int t = 0; t < n; t++) {
                Mot mot = v.mots[t];
                int code = AUCUN;
                int place = -1;
                boolean colle = false;
                String[] mots = champ.mots();
                for (int w = 0; w < mots.length; w++) {
                    int c = comparer(mot, mots[w], champ.description());
                    if (c != AUCUN && (code == AUCUN || c < code)) {
                        code = c;
                        place = w;
                        colle = false;
                    }
                }
                String[] colles = champ.colles();
                for (int w = 0; w < colles.length; w++) {
                    int c = comparer(mot, colles[w], false);
                    if (c != AUCUN) {
                        // deux mots du nom collés par le joueur : une faute de plus
                        c += 10;
                        if (code == AUCUN || c < code) {
                            code = c;
                            place = w;
                            colle = true;
                        }
                    }
                }
                if (code == AUCUN) {
                    tous = false;
                    continue;
                }
                ecart += code;
                int combine = code * 10 + champ.poids();
                if (combine < meilleurs[t]) {
                    meilleurs[t] = combine;
                }
                places[t] = place;
                if (place < MOTS_SUIVIS) {
                    utilises |= 1L << place;
                }
                if (colle && place + 1 < MOTS_SUIVIS) {
                    utilises |= 1L << (place + 1);
                }
            }
            if (tous && !champ.description()) {
                // le nom qui trouve le mieux tous les mots tapés : « terre » est dans Terre cuite, pas dans Terracotta
                int reste = Math.max(0, Math.min(champ.mots().length, MOTS_SUIVIS) - Long.bitCount(utilises));
                if (ecart < ecartNom || (ecart == ecartNom && (reste < enPlus || (reste == enPlus && places[0] < ordre)))) {
                    ecartNom = ecart;
                    enPlus = reste;
                    ordre = Math.min(9, places[0]);
                }
            }
        }
        int manquants = 0;
        int fautes = v.penalite;
        int genres = 0;
        int poids = 0;
        for (int m : meilleurs) {
            if (m == Integer.MAX_VALUE) {
                manquants++;
                continue;
            }
            fautes += m / 100;
            genres += (m / 10) % 10;
            poids += m % 10;
        }
        if (manquants == n) {
            return null;
        }
        return new Score(manquants, fautes, genres, enPlus, poids, ordre, ecartNom == Integer.MAX_VALUE ? 99 : ecartNom);
    }

    /** Code fautes × 10 + genre, ou AUCUN ; une description ne prend que des mots sans faute. */
    private int comparer(Mot mot, String cible, boolean description) {
        Integer deja = mot.memoire.get(cible);
        int code;
        if (deja != null) {
            code = deja;
        } else {
            code = calculer(mot, cible);
            mot.memoire.put(cible, code);
        }
        if (description && code >= 10) {
            return AUCUN;
        }
        return code;
    }

    private int calculer(Mot mot, String cible) {
        String q = mot.texte;
        if (cible.equals(q)) {
            return GENRE_ENTIER;
        }
        if (mot.entier) {
            return AUCUN;
        }
        if (q.length() >= this.debutDe && cible.startsWith(q)) {
            return GENRE_DEBUT;
        }
        if (q.length() >= this.morceauDe && cible.contains(q)) {
            return GENRE_MORCEAU;
        }
        int k = mot.fautesMax;
        if (k == 0 || cible.length() < q.length() - k) {
            return AUCUN;
        }
        // une faute sur la première lettre compte double
        int premiere = q.charAt(0) == cible.charAt(0) ? 0 : 1;
        if (premiere >= k) {
            return AUCUN;
        }
        int[] d = distances(q, cible, k - premiere);
        int entier = d[0] == Integer.MAX_VALUE ? Integer.MAX_VALUE : d[0] + premiere;
        int debut = d[1] == Integer.MAX_VALUE ? Integer.MAX_VALUE : d[1] + premiere;
        int codeEntier = entier <= k ? entier * 10 + GENRE_ENTIER : Integer.MAX_VALUE;
        int codeDebut = debut <= k && cible.length() > q.length() - k ? debut * 10 + GENRE_DEBUT : Integer.MAX_VALUE;
        int code = Math.min(codeEntier, codeDebut);
        return code == Integer.MAX_VALUE ? AUCUN : code;
    }

    /**
     * Distance de Damerau-Levenshtein (alignement optimal) bornée entre q et cible : [0] avec la cible entière, [1] avec
     * le meilleur début de la cible. MAX_VALUE au-delà de max (le calcul s'arrête dès qu'une ligne dépasse max).
     */
    static int[] distances(String q, String cible, int max) {
        int m = q.length();
        int n = Math.min(cible.length(), m + max);
        int[] avant = new int[n + 1];
        int[] ligne = new int[n + 1];
        int[] suivante = new int[n + 1];
        for (int j = 0; j <= n; j++) {
            ligne[j] = j;
        }
        for (int i = 1; i <= m; i++) {
            suivante[0] = i;
            int plusPetit = suivante[0];
            char qi = q.charAt(i - 1);
            for (int j = 1; j <= n; j++) {
                char cj = cible.charAt(j - 1);
                int cout = qi == cj ? 0 : 1;
                int v = Math.min(Math.min(ligne[j] + 1, suivante[j - 1] + 1), ligne[j - 1] + cout);
                if (i > 1 && j > 1 && qi == cible.charAt(j - 2) && q.charAt(i - 2) == cj) {
                    v = Math.min(v, avant[j - 2] + 1);
                }
                suivante[j] = v;
                plusPetit = Math.min(plusPetit, v);
            }
            if (plusPetit > max) {
                return new int[]{Integer.MAX_VALUE, Integer.MAX_VALUE};
            }
            int[] t = avant;
            avant = ligne;
            ligne = suivante;
            suivante = t;
        }
        int debut = Integer.MAX_VALUE;
        for (int j = Math.max(0, m - max); j <= n; j++) {
            debut = Math.min(debut, ligne[j]);
        }
        int entier = cible.length() <= m + max ? ligne[n] : Integer.MAX_VALUE;
        return new int[]{entier <= max ? entier : Integer.MAX_VALUE, debut <= max ? debut : Integer.MAX_VALUE};
    }

    // ------------------------------------------------------------------ classement

    /** trouves : du meilleur au moins bon ; exact : le seul objet dont un nom est exactement le texte tapé, sinon null. */
    public record Resultat<X>(List<X> trouves, X exact) {
    }

    private record Note<X>(X objet, Score score, int rang) {
    }

    /**
     * Les objets qui répondent au texte, du meilleur au moins bon (à score égal, dans l'ordre de la liste donnée). Si aucun
     * n'a tous les mots tapés, ceux qui en ont le plus. maximum : au plus ce nombre d'objets (0 ou moins : tous).
     */
    public <X> Resultat<X> classer(String texte, List<X> objets, Function<X, Document> documents, int maximum) {
        Requete r = preparer(texte);
        if (r.vide()) {
            return new Resultat<>(List.of(), null);
        }
        List<Note<X>> notes = new ArrayList<>();
        int moinsDeManquants = Integer.MAX_VALUE;
        for (int i = 0; i < objets.size(); i++) {
            X objet = objets.get(i);
            Document d = documents.apply(objet);
            if (d == null) {
                continue;
            }
            Score s = evaluer(r, d);
            if (s == null || s.manquants() > moinsDeManquants) {
                continue;
            }
            moinsDeManquants = Math.min(moinsDeManquants, s.manquants());
            notes.add(new Note<>(objet, s, i));
        }
        int seuil = moinsDeManquants;
        List<Note<X>> gardees = new ArrayList<>(notes.size());
        for (Note<X> n : notes) {
            if (n.score().manquants() == seuil) {
                gardees.add(n);
            }
        }
        gardees.sort((a, b) -> {
            int c = a.score().compareTo(b.score());
            return c != 0 ? c : Integer.compare(a.rang(), b.rang());
        });
        X exact = null;
        int exacts = 0;
        for (Note<X> n : gardees) {
            if (n.score().exact()) {
                exacts++;
                exact = n.objet();
            }
        }
        int limite = maximum <= 0 ? gardees.size() : Math.min(maximum, gardees.size());
        List<X> trouves = new ArrayList<>(limite);
        for (int i = 0; i < limite; i++) {
            trouves.add(gardees.get(i).objet());
        }
        return new Resultat<>(List.copyOf(trouves), exacts == 1 ? exact : null);
    }
}
