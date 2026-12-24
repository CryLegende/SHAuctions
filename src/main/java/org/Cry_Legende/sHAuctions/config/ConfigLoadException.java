package org.Cry_Legende.sHAuctions.config;

import org.bukkit.configuration.InvalidConfigurationException;

/** Fichier de configuration illisible : porte le nom du fichier et l'erreur à montrer à l'expéditeur du reload. */
public class ConfigLoadException extends Exception {

    private final String file;

    public ConfigLoadException(String file, Exception cause) {
        super(summary(cause), cause);
        this.file = file;
    }

    public String getFile() {
        return file;
    }

    /** « ligne 12 : un guillemet ouvert et jamais refermé », sur une ligne et sans le nom du fichier, que {@link #getFile} donne déjà. */
    private static String summary(Exception cause) {
        Throwable clear = cause instanceof InvalidConfigurationException && cause.getCause() != null ? cause.getCause() : cause;
        String text = clear.getMessage() == null ? clear.getClass().getSimpleName() : clear.getMessage();
        return text.replaceAll("\\s+", " ").trim();
    }
}
