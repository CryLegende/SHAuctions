package org.Cry_Legende.sHAuctions.manager;

import org.Cry_Legende.sHAuctions.database.impl.MariaAuctionDAO.Claim;
import org.Cry_Legende.sHAuctions.manager.BlockedListings.Choice;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Achat à 500 coupé au milieu : l'argent retrouvé au démarrage dit s'il a été payé, sinon c'est au staff de choisir. */
class BlockedListingsTest {

    private static final Claim CLAIM = new Claim("jeton", "BUY", UUID.randomUUID(), 0, 2000.5, 100.0);

    private static Choice verdict(double buyerNow, double sellerNow) {
        return BlockedListings.verdict(CLAIM, 500, false, buyerNow, sellerNow);
    }

    @Test
    void lArgentDitSiLAchatAEtePaye() {
        assertEquals(Choice.RELIST, verdict(2000.5, 100), "rien n'a bougé");
        assertEquals(Choice.SOLD, verdict(1500.5, 600), "payé, vendeur payé");
        assertEquals(Choice.PAY, verdict(1500.5, 100), "payé, vendeur pas encore payé");
    }

    @Test
    void desComptesQuiNeTombentPasJusteNeDecidentRien() {
        assertNull(verdict(2000.5, 600), "vendeur payé, acheteur non débité");
        assertNull(verdict(1512.5, 600), "l'acheteur a touché autre chose");
        assertNull(verdict(1500.5, 640), "le vendeur aussi");
        assertNull(verdict(1000.5, 1100), "deux achats coupés en même temps");
        assertNull(BlockedListings.verdict(new Claim("jeton", "BUY", CLAIM.buyer(), 0, null, null), 500, false, 0, 0), "argent d'avant inconnu");
    }

    @Test
    void uneVenteDuServeurNEstPayeeAPersonne() {
        assertEquals(Choice.RELIST, BlockedListings.verdict(CLAIM, 500, true, 2000.5, 0));
        assertEquals(Choice.SOLD, BlockedListings.verdict(CLAIM, 500, true, 1500.5, 0));
        assertNull(BlockedListings.verdict(CLAIM, 500, true, 1700, 0));
    }

    @Test
    void lesSuitesSeTapentParLeurNom() {
        assertEquals(Choice.RELIST, Choice.of("Relist"));
        assertNull(Choice.of("vendu"));
    }
}
