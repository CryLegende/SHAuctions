package org.Cry_Legende.sHAuctions.util;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Une seule lecture de menu à la fois par joueur. Une demande faite pendant une lecture passe juste après, et la dernière remplace les
 * précédentes : un joueur qui clique en rafale obtient la page qu'il a demandée en dernier, sans prendre les cœurs du serveur aux autres.
 */
public final class Lectures {

    private static final Runnable RIEN = () -> {
    };

    private final Consumer<Runnable> flux;
    private final Consumer<Throwable> erreur;
    /** Une clé : une lecture tourne pour ce joueur. Sa valeur : celle qui passe ensuite. */
    private final Map<UUID, Runnable> suivantes = new HashMap<>();

    /**
     * @param flux   lance un travail hors du fil principal
     * @param erreur écrit l'erreur d'une lecture, qui n'empêche pas la suivante
     */
    public Lectures(Consumer<Runnable> flux, Consumer<Throwable> erreur) {
        this.flux = flux;
        this.erreur = erreur;
    }

    public void demander(UUID joueur, Runnable lecture) {
        synchronized (suivantes) {
            if (suivantes.replace(joueur, lecture) != null) {
                return;
            }
            suivantes.put(joueur, RIEN);
        }
        flux.accept(() -> tourner(joueur, lecture));
    }

    private void tourner(UUID joueur, Runnable premiere) {
        for (Runnable lecture = premiere; lecture != RIEN; lecture = suivante(joueur)) {
            try {
                lecture.run();
            } catch (Throwable t) {
                erreur.accept(t);
            }
        }
    }

    private Runnable suivante(UUID joueur) {
        synchronized (suivantes) {
            Runnable suite = suivantes.remove(joueur);
            if (suite != RIEN) {
                suivantes.put(joueur, RIEN);
            }
            return suite;
        }
    }
}
