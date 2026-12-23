package org.Cry_Legende.sHAuctions.suivi;

import org.Cry_Legende.sHAuctions.suivi.ListeSuivis.Bascule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListeSuivisTest {

    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();

    @Test
    void suivrePuisNePlusSuivre() {
        ListeSuivis liste = new ListeSuivis();
        assertEquals(Bascule.SUIVIE, liste.basculer(A, 1, 10));
        assertTrue(liste.suit(A, 1));
        assertFalse(liste.suit(B, 1));
        assertEquals(List.of(1L), liste.encheres());
        assertEquals(Bascule.PLUS_SUIVIE, liste.basculer(A, 1, 10));
        assertFalse(liste.suit(A, 1));
        assertTrue(liste.encheres().isEmpty());
    }

    @Test
    void pasPlusDuMaximum() {
        ListeSuivis liste = new ListeSuivis();
        for (long enchere = 1; enchere <= 10; enchere++) {
            assertEquals(Bascule.SUIVIE, liste.basculer(A, enchere, 10));
        }
        assertEquals(Bascule.MAXIMUM, liste.basculer(A, 11, 10));
        assertFalse(liste.suit(A, 11));
        assertEquals(Bascule.SUIVIE, liste.basculer(B, 11, 10), "le maximum est par joueur");
        // une enchère finie, ou dont le message est parti, rend sa place
        liste.oublier(1);
        assertEquals(Bascule.SUIVIE, liste.basculer(A, 11, 10));
        liste.prevenu(A, 2);
        assertEquals(Bascule.SUIVIE, liste.basculer(A, 12, 10));
    }

    @Test
    void unSeulMessageParJoueur() {
        ListeSuivis liste = new ListeSuivis();
        liste.ajouter(A, 1);
        liste.ajouter(B, 1);
        assertEquals(Set.of(A, B), liste.aPrevenir(1));
        liste.prevenu(A, 1);
        assertEquals(Set.of(B), liste.aPrevenir(1));
        assertFalse(liste.suit(A, 1), "plus rien à attendre une fois prévenu");
        assertEquals(List.of(1L), liste.encheres(), "gardée jusqu'à sa fin");
        assertTrue(liste.aPrevenir(2).isEmpty());
    }
}
