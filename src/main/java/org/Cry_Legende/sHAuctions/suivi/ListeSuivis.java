package org.Cry_Legende.sHAuctions.suivi;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Qui suit quelle enchère, et qui a déjà été prévenu de sa fin. Utilisable de tout fil. */
final class ListeSuivis {

    /** Ce qu'a fait un clic. */
    enum Bascule { SUIVIE, PLUS_SUIVIE, MAXIMUM }

    /** Enchère → ceux qui la suivent, vrai une fois prévenus. */
    private final Map<Long, Map<UUID, Boolean>> suivies = new HashMap<>();

    /** Suit cette enchère, ou ne la suit plus ; refusé au-delà de « maximum » enchères suivies. */
    synchronized Bascule basculer(UUID joueur, long enchere, int maximum) {
        if (suit(joueur, enchere)) {
            retirer(joueur, enchere);
            return Bascule.PLUS_SUIVIE;
        }
        if (nombre(joueur) >= maximum) {
            return Bascule.MAXIMUM;
        }
        ajouter(joueur, enchere);
        return Bascule.SUIVIE;
    }

    synchronized void ajouter(UUID joueur, long enchere) {
        suivies.computeIfAbsent(enchere, k -> new HashMap<>()).put(joueur, false);
    }

    private void retirer(UUID joueur, long enchere) {
        Map<UUID, Boolean> siens = suivies.get(enchere);
        siens.remove(joueur);
        if (siens.isEmpty()) {
            suivies.remove(enchere);
        }
    }

    /** Vrai s'il attend encore le message de fin de cette enchère. */
    synchronized boolean suit(UUID joueur, long enchere) {
        return Boolean.FALSE.equals(suivies.getOrDefault(enchere, Map.of()).get(joueur));
    }

    /** Nombre d'enchères dont il attend le message de fin. */
    synchronized int nombre(UUID joueur) {
        int n = 0;
        for (Map<UUID, Boolean> siens : suivies.values()) {
            n += Boolean.FALSE.equals(siens.get(joueur)) ? 1 : 0;
        }
        return n;
    }

    /** Les enchères que quelqu'un suit. */
    synchronized List<Long> encheres() {
        return suivies.isEmpty() ? List.of() : new ArrayList<>(suivies.keySet());
    }

    /** Ceux qui suivent cette enchère et n'ont pas encore été prévenus. */
    synchronized Set<UUID> aPrevenir(long enchere) {
        Set<UUID> joueurs = new HashSet<>();
        suivies.getOrDefault(enchere, Map.of()).forEach((joueur, prevenu) -> {
            if (!prevenu) {
                joueurs.add(joueur);
            }
        });
        return joueurs;
    }

    synchronized void prevenu(UUID joueur, long enchere) {
        Map<UUID, Boolean> siens = suivies.get(enchere);
        if (siens != null) {
            siens.replace(joueur, true);
        }
    }

    synchronized void oublier(long enchere) {
        suivies.remove(enchere);
    }
}
