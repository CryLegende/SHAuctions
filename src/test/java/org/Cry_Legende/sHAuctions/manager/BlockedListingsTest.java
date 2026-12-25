package org.Cry_Legende.sHAuctions.manager;

import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.Claim;
import org.Cry_Legende.sHAuctions.manager.BlockedListings.Choice;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Achat à 500 ou versement de 500 coupé au milieu : l'argent retrouvé au démarrage dit s'il a eu lieu, sinon c'est au staff de choisir. */
class BlockedListingsTest {

    private static Choice verdict(Double before, double now) {
        return BlockedListings.verdict(new Claim("jeton", "BUY", UUID.randomUUID(), 0, before), 500, now);
    }

    @Test
    void lArgentDeLAcheteurDitSIlAPaye() {
        assertEquals(Choice.RELIST, verdict(2000.5, 2000.5), "rien n'a bougé");
        assertEquals(Choice.SOLD, verdict(2000.5, 1500.5), "payé");
        assertNull(verdict(2000.5, 1512.5), "il a touché autre chose");
        assertNull(verdict(2000.5, 1000.5), "deux achats coupés en même temps");
        assertNull(verdict(null, 0), "argent d'avant inconnu");
    }

    @Test
    void lArgentDuJoueurDitSIlAEtePaye() {
        assertEquals(Boolean.TRUE, OwedMoney.received(100.0, 500, 600));
        assertEquals(Boolean.FALSE, OwedMoney.received(100.0, 500, 100));
        assertNull(OwedMoney.received(100.0, 500, 640));
        assertNull(OwedMoney.received(null, 500, 600));
    }

    @Test
    void lesSuitesSeTapentParLeurNom() {
        assertEquals(Choice.RELIST, Choice.of("Relist"));
        assertEquals(Choice.CLEAR, Choice.of("clear"));
        assertNull(Choice.of("vendu"));
    }
}
