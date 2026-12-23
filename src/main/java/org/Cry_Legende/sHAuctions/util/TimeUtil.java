package org.Cry_Legende.sHAuctions.util;

import org.Cry_Legende.sHAuctions.SHAuctions;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.UnaryOperator;

public class TimeUtil {

    /**
     * Formate une durée en secondes en une chaîne lisible (ex: "2j 3h 15m 30s").
     * S'adapte pour n'afficher que les unités pertinentes.
     *
     * @param totalSeconds La durée totale en secondes.
     * @return Une chaîne formatée de la durée.
     */
    public static String formatDuration(long totalSeconds) {
        SHAuctions plugin = SHAuctions.getInstance();
        if (plugin == null || plugin.getConfigManager() == null) {
            return formatDuration(totalSeconds, "j", "h", "m", "s");
        }
        return formatDuration(totalSeconds,
            plugin.getConfigManager().getString("time_remaining_format.days", "j"),
            plugin.getConfigManager().getString("time_remaining_format.hours", "h"),
            plugin.getConfigManager().getString("time_remaining_format.minutes", "m"),
            plugin.getConfigManager().getString("time_remaining_format.seconds", "s"));
    }

    /** « 2j 3h 15m 30s », les unités nulles omises (« 1h 5m »), « 0s » pour zéro, « N/A » pour une durée négative. */
    public static String formatDuration(long totalSeconds, String daySuffix, String hourSuffix, String minuteSuffix, String secondSuffix) {
        if (totalSeconds < 0) {
            return "N/A";
        }
        long days = totalSeconds / 86400;
        long hours = totalSeconds % 86400 / 3600;
        long minutes = totalSeconds % 3600 / 60;
        long seconds = totalSeconds % 60;
        StringBuilder sb = new StringBuilder();
        if (days > 0) {
            sb.append(days).append(daySuffix);
        }
        if (hours > 0) {
            sb.append(sb.isEmpty() ? "" : " ").append(hours).append(hourSuffix);
        }
        if (minutes > 0) {
            sb.append(sb.isEmpty() ? "" : " ").append(minutes).append(minuteSuffix);
        }
        if (seconds > 0 || sb.isEmpty()) {
            sb.append(sb.isEmpty() ? "" : " ").append(seconds).append(secondSuffix);
        }
        return sb.toString();
    }

    /** Durée en toutes lettres (« 2 minutes », « 1 heure 30 minutes »), mots de messages.yml. */
    public static String words(long seconds) {
        return words(seconds, TimeUtil::word);
    }

    /** Âge d'un instant (secondes Unix) : « à l'instant », « il y a 2 h », textes de messages.yml. */
    public static String ago(long unixSeconds) {
        return ago(unixSeconds, System.currentTimeMillis() / 1000L, TimeUtil::word);
    }

    private static String word(String key) {
        return SHAuctions.getInstance().getMessageManager().getRaw(key, "");
    }

    /** Deux unités au plus ; à partir d'une minute, une minute commencée compte. */
    static String words(long seconds, UnaryOperator<String> texts) {
        long s = Math.max(0, seconds);
        if (s < 60) {
            return unit(s, "seconde", texts);
        }
        long minutes = (s + 59) / 60;
        long days = minutes / 1440;
        long hours = minutes % 1440 / 60;
        long rest = minutes % 60;
        if (days > 0) {
            return unit(days, "jour", texts) + (hours > 0 ? " " + unit(hours, "heure", texts) : "");
        }
        if (hours > 0) {
            return unit(hours, "heure", texts) + (rest > 0 ? " " + unit(rest, "minute", texts) : "");
        }
        return unit(minutes, "minute", texts);
    }

    private static String unit(long n, String unit, UnaryOperator<String> texts) {
        return n + " " + texts.apply("duree-mots." + unit + (n > 1 ? "s" : ""));
    }

    static String ago(long unixSeconds, long now, UnaryOperator<String> texts) {
        long minutes = Math.max(0, now - unixSeconds) / 60;
        long hours = minutes / 60;
        long days = hours / 24;
        long n = days >= 60 ? days / 30 : days > 0 ? days : hours > 0 ? hours : minutes;
        String unit = minutes == 0 ? "instant" : days >= 60 ? "mois" : days > 1 ? "jours" : days == 1 ? "jour" : hours > 0 ? "heures" : "minutes";
        return texts.apply("il-y-a." + unit).replace("%n%", String.valueOf(n));
    }

    // Formateur de date de config.yml (date_format), refait seulement quand le motif change ; sûr entre fils
    private record DateFormat(String pattern, DateTimeFormatter formatter) {
    }

    private static volatile DateFormat dateFormat;

    private static DateTimeFormatter dateFormatter() {
        SHAuctions plugin = SHAuctions.getInstance();
        String pattern = plugin == null ? "dd/MM/yyyy HH:mm:ss" : plugin.getConfigManager().getString("date_format", "dd/MM/yyyy HH:mm:ss");
        DateFormat current = dateFormat;
        if (current != null && current.pattern().equals(pattern)) {
            return current.formatter();
        }
        DateTimeFormatter formatter;
        try {
            formatter = DateTimeFormatter.ofPattern(pattern).withZone(ZoneId.systemDefault());
        } catch (IllegalArgumentException e) {
            if (plugin != null) {
                plugin.getLogger().warning("Invalid date_format pattern in config.yml: " + e.getMessage());
            }
            formatter = DateTimeFormatter.ofPattern("dd/MM/yy HH:mm").withZone(ZoneId.systemDefault());
        }
        dateFormat = new DateFormat(pattern, formatter);
        return formatter;
    }

    /**
     * Formate un timestamp Unix (en secondes) en une chaîne de date/heure lisible
     * en utilisant le format défini dans config.yml.
     *
     * @param unixTimestampSecondes Le timestamp Unix en secondes.
     * @return Une chaîne de date/heure formatée, ou une chaîne d'erreur si le format est invalide.
     */
    public static String formatDate(long unixTimestampSecondes) {
        if (unixTimestampSecondes <= 0) {
            SHAuctions plugin = SHAuctions.getInstance();
            return plugin == null ? "-" : plugin.getMessageManager().getMessage("date-invalide", false);
        }
        return dateFormatter().format(Instant.ofEpochSecond(unixTimestampSecondes));
    }

    /**
     * Convertit une chaîne de durée (ex: "1h30m", "2d", "10s") en secondes.
     * Supporte j/d (jours), h (heures), m (minutes), s (secondes).
     *
     * @param durationString La chaîne de durée.
     * @return La durée en secondes, ou -1 si la chaîne est invalide.
     */
    public static long parseDurationToSeconds(String durationString) {
        if (durationString == null || durationString.trim().isEmpty()) {
            return -1;
        }

        long totalSeconds = 0;
        String currentNumber = "";
        durationString = durationString.toLowerCase().trim();

        for (char c : durationString.toCharArray()) {
            if (Character.isDigit(c)) {
                currentNumber += c;
            } else {
                if (currentNumber.isEmpty() && (c == 'j' || c == 'd' || c == 'h' || c == 'm' || c == 's')) {
                    // Permet "h" ou "m" sans chiffre avant (implique 1) si currentNumber est vide
                    // Mais pour être plus strict, on pourrait exiger un chiffre.
                    // Pour l'instant, soyons plus flexible : s'il y a une unité sans chiffre, on ignore cette partie.
                    // Si on veut que 'h' signifie '1h', il faut ajouter '1' à currentNumber.
                    // Pour l'instant, on ignore si pas de nombre.
                    if (currentNumber.isEmpty()) { // Si toujours vide, c'est une unité sans nombre.
                        // On pourrait retourner -1 ici pour indiquer une erreur de format.
                        // Ou juste ignorer cette unité.
                        continue;
                    }
                }
                if (currentNumber.isEmpty()) continue; // Si pas de nombre avant l'unité, on l'ignore.


                long value;
                try {
                    value = Long.parseLong(currentNumber);
                } catch (NumberFormatException e) {
                    return -1; // Nombre invalide
                }

                switch (c) {
                    case 'j': // jour
                    case 'd': // day
                        totalSeconds += value * 24 * 60 * 60;
                        break;
                    case 'h': // heure
                        totalSeconds += value * 60 * 60;
                        break;
                    case 'm': // minute
                        totalSeconds += value * 60;
                        break;
                    case 's': // seconde
                        totalSeconds += value;
                        break;
                    default:
                        // Caractère inconnu après un nombre, peut être une erreur de format
                        // ou la fin de la chaîne si le dernier segment est juste un nombre (ex: "10" -> 10 secondes par défaut?)
                        // Pour l'instant, si c'est un caractère inconnu, c'est une erreur.
                        return -1;
                }
                currentNumber = ""; // Réinitialiser pour le prochain segment
            }
        }

        // S'il reste un nombre à la fin sans unité (ex: /hdv sell <prix> 10 -> 10 heures par défaut?)
        // Ou si la chaîne entière n'est qu'un nombre
        if (!currentNumber.isEmpty()) {
            try {
                long value = Long.parseLong(currentNumber);
                // Décider d'une unité par défaut si aucune n'est spécifiée.
                // Par exemple, si c'est juste "30", est-ce 30 secondes ou 30 heures ?
                // Le configManager pourrait avoir une "default_duration_unit_if_unspecified"
                // Pour l'instant, si c'est juste un nombre, on peut le considérer comme des secondes.
                // Ou, pour la commande /hdv sell, on pourrait dire que l'unité par défaut est l'heure.
                // La commande sell devra gérer cette interprétation.
                // Cette fonction parse, elle ne décide pas de l'unité par défaut si absente.
                // Si on veut que "10" soit 10 secondes, on ajouterait:
                // totalSeconds += value;
                // Mais c'est ambigu. Pour l'instant, un nombre seul sans unité à la fin est une erreur de format.
                return -1; // Un nombre seul à la fin sans unité est considéré comme mal formaté ici.
                // La commande appelante devra s'en charger.
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        if (totalSeconds == 0 && !durationString.matches("0[jdms]?")) { // Si le total est 0 mais que la chaîne n'était pas "0" ou "0s" etc.
            return -1; // Eviter "abc" -> 0s
        }


        return totalSeconds;
    }

    /**
     * Parse une durée saisie par un joueur de façon souple, partagée par /hdv sell et /hdv bid
     * (cohérence des deux commandes) :
     * <ul>
     *     <li>Format avec unités (ex: "1h30m", "2j", "45s") via {@link #parseDurationToSeconds(String)}.</li>
     *     <li>Nombre nu (ex: "12") interprété comme des HEURES.</li>
     * </ul>
     *
     * @param input La chaîne saisie.
     * @return La durée en secondes, ou -1 si le format est invalide.
     */
    public static long parseDurationFlexible(String input) {
        long parsed = parseDurationToSeconds(input);
        if (parsed != -1) {
            return parsed;
        }
        // Repli : un nombre nu est interprété comme des heures.
        try {
            long hours = Long.parseLong(input.trim());
            return hours > 0 ? hours * 3600L : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}