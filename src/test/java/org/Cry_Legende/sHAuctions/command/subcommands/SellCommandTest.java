package org.Cry_Legende.sHAuctions.command.subcommands;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SellCommandTest {

    /** Un prix illisible ou infini n'est jamais un nombre fini : la vérification des limites le refuse. */
    @Test
    void prixEcritParLeJoueur() {
        assertEquals(1500, SellCommand.price("1500"));
        assertEquals(12.5, SellCommand.price("12.5"));
        assertEquals(2_000_000, SellCommand.price("2m"));
        assertEquals(1_500_000, SellCommand.price("1,5M"));
        assertEquals(50_000, SellCommand.price("50k"));
        assertEquals(1_000_000, SellCommand.price("1e6"));
        for (String faux : new String[]{"abc", "", "NaN", "Infinity", "1e400"}) {
            assertFalse(Double.isFinite(SellCommand.price(faux)), faux);
        }
    }
}
