package org.Cry_Legende.sHAuctions.util;

import org.Cry_Legende.sHAuctions.SHAuctions;

import java.text.DecimalFormat;
import java.util.Locale;
import java.util.logging.Level;

public class PriceFormatterUtil {

    // Un format par fil (DecimalFormat n'est pas sûr entre fils), refait quand formatting.price_format change
    private static final ThreadLocal<Formatter> FORMATTER = new ThreadLocal<>();

    private record Formatter(String pattern, DecimalFormat format) {
    }

    private static DecimalFormat formatter() {
        String pattern = "#,##0.00";
        SHAuctions plugin = SHAuctions.getInstance();
        if (plugin != null && plugin.getConfigManager() != null) {
            pattern = plugin.getConfigManager().getString("formatting.price_format", "#,##0.00");
        }
        Formatter current = FORMATTER.get();
        if (current != null && current.pattern().equals(pattern)) {
            return current.format();
        }
        DecimalFormat format = new DecimalFormat("0", frenchSymbols());
        try {
            format.applyPattern(pattern);
        } catch (IllegalArgumentException e) {
            if (plugin != null) {
                plugin.getLogger().log(Level.WARNING, "Invalid price_format pattern in config.yml: '" + pattern + "'. Using default #,##0.00.", e);
            }
            format.applyPattern("#,##0.00");
        }
        FORMATTER.set(new Formatter(pattern, format));
        return format;
    }

    /** Espace insécable entre les milliers, virgule avant les décimales. */
    private static java.text.DecimalFormatSymbols frenchSymbols() {
        java.text.DecimalFormatSymbols symbols = java.text.DecimalFormatSymbols.getInstance(Locale.ROOT);
        symbols.setGroupingSeparator('\u00A0');
        symbols.setDecimalSeparator(',');
        return symbols;
    }

    /** Nombre écrit à la française, deux décimales au plus : « 12 500,5 » (espace insécable entre les milliers). */
    public static String french(double value) {
        DecimalFormat format = new DecimalFormat("#,##0.##", frenchSymbols());
        format.setRoundingMode(java.math.RoundingMode.HALF_UP);
        return format.format(value);
    }

    public static String formatPrice(double price) {
        String base = formatter().format(price);
        // Pour les gros prix, ajouter une forme abrégée entre parenthèses (ex : « 1 000 000 000 (1 Md) »).
        SHAuctions plugin = SHAuctions.getInstance();
        if (plugin != null && plugin.getConfigManager() != null) {
            boolean enabled = plugin.getConfigManager().getBoolean("formatting.abbreviate_large_prices", true);
            double threshold = plugin.getConfigManager().getDouble("formatting.abbreviate_threshold", 1_000_000d);
            if (enabled && Math.abs(price) >= threshold) {
                return base + " (" + abbreviate(price) + ")";
            }
        }
        return base;
    }

    public static String abbreviate(double amount) {
        double abs = Math.abs(amount);
        String suffix;
        double value;
        if (abs >= 1_000_000_000d) {
            value = amount / 1_000_000_000d;
            suffix = "Md";
        } else if (abs >= 1_000_000d) {
            value = amount / 1_000_000d;
            suffix = "M";
        } else if (abs >= 1_000d) {
            value = amount / 1_000d;
            suffix = "k";
        } else {
            return String.valueOf((long) amount);
        }
        String num = String.format(Locale.US, "%.2f", value);
        if (num.contains(".")) {
            num = num.replaceAll("0+$", "").replaceAll("\\.$", "").replace('.', ',');
        }
        return num + " " + suffix;
    }

    /**
     * Formate un prix et ajoute le symbole de la monnaie.
     * Préférer EconomyProvider.formatCurrency() si l'économie est active.
     *
     * @param price Le prix.
     * @return Le prix formaté avec le symbole.
     */
    public static String formatPriceWithSymbol(double price) {
        String formattedPrice = formatPrice(price);
        String symbol = "$"; // Symbole par défaut
        if (SHAuctions.getInstance() != null && SHAuctions.getInstance().getConfigManager() != null) {
            symbol = SHAuctions.getInstance().getConfigManager().getString("economy.currency_symbol", "$");
        }
        // Gérer le placement du symbole (pourrait être configurable)
        // Exemple simple: après avec un espace
        return formattedPrice + " " + symbol;
    }
}
