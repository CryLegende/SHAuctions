package org.Cry_Legende.sHAuctions.util;

import org.bukkit.inventory.ItemStack;
import org.bukkit.util.io.BukkitObjectInputStream;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Objets de l'HDV en base : {@link ItemStack#serializeAsBytes()} en Base64 (format de Paper, avec sa version de
 * données : un objet enregistré aujourd'hui est mis à jour tout seul par les versions suivantes du jeu).
 * <p>
 * L'ancien format (flux d'objets Java de Bukkit, Base64 commençant par {@code rO0}) n'est plus jamais écrit. Il est lu
 * pour convertir les objets déjà enregistrés ({@link #convertLegacy(String)}), et le reste lisible au cas où un objet
 * n'aurait pas pu l'être.
 */
public final class SerializationUtil {

    /** Début en Base64 d'un flux d'objets Java (octets AC ED 00 05). */
    private static final String LEGACY_PREFIX = "rO0";

    private static Logger logger;

    private SerializationUtil() {
    }

    public static void init(Logger pluginLogger) {
        logger = pluginLogger;
    }

    /** L'objet au format actuel, ou null s'il est vide ou illisible. */
    public static String serializeItemStack(ItemStack itemStack) {
        if (itemStack == null || itemStack.getType().isAir()) {
            return null;
        }
        try {
            return Base64.getEncoder().encodeToString(itemStack.serializeAsBytes());
        } catch (RuntimeException e) {
            log("Objet non enregistrable : " + itemStack.getType(), e);
            return null;
        }
    }

    /** L'objet enregistré (format actuel ou ancien), ou null s'il est illisible. */
    public static ItemStack deserializeItemStack(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return null;
        }
        if (isLegacy(encoded)) {
            return readLegacy(encoded);
        }
        try {
            return ItemStack.deserializeBytes(Base64.getDecoder().decode(encoded));
        } catch (RuntimeException e) {
            log("Objet enregistré illisible", e);
            return null;
        }
    }

    /** Vrai pour un objet encore à l'ancien format. */
    public static boolean isLegacy(String encoded) {
        return encoded != null && encoded.startsWith(LEGACY_PREFIX);
    }

    /**
     * Convertit un objet de l'ancien format au format actuel, vérifié : le nouvel enregistrement relu doit donner exactement
     * le même objet (matière, quantité et toutes ses données).
     *
     * @return l'objet au format actuel, ou null si l'ancien est illisible ou si la relecture diffère (l'ancien est alors gardé)
     */
    public static String convertLegacy(String encoded) {
        ItemStack old = readLegacy(encoded);
        if (old == null) {
            return null;
        }
        String converted = serializeItemStack(old);
        if (converted == null) {
            return null;
        }
        ItemStack back;
        try {
            back = ItemStack.deserializeBytes(Base64.getDecoder().decode(converted));
        } catch (RuntimeException e) {
            return null;
        }
        return old.equals(back) ? converted : null;
    }

    @SuppressWarnings("deprecation") // lecture des objets enregistrés avant le format actuel
    private static ItemStack readLegacy(String encoded) {
        try (BukkitObjectInputStream in = new BukkitObjectInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(encoded)))) {
            return (ItemStack) in.readObject();
        } catch (IOException | ClassNotFoundException | RuntimeException e) {
            log("Objet à l'ancien format illisible", e);
            return null;
        }
    }

    /** Une ligne d'avertissement ; la pile complète seulement au niveau FINE. */
    private static void log(String message, Throwable e) {
        if (logger != null) {
            logger.warning(message + " (" + e + ")");
            logger.log(Level.FINE, message, e);
        }
    }
}
