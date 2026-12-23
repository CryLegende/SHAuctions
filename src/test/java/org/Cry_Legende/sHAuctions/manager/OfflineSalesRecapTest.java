package org.Cry_Legende.sHAuctions.manager;

import org.Cry_Legende.sHAuctions.database.dao.SoldItemDAO;
import org.Cry_Legende.sHAuctions.database.dao.SoldItemDAO.OfflineSales;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Récapitulatif des ventes hors connexion : gardé jusqu'au départ, noté comme annoncé seulement une fois montré. */
class OfflineSalesRecapTest {

    private final UUID seller = UUID.randomUUID();
    /** Ventes pas encore annoncées en base, null s'il n'y en a pas. */
    private OfflineSales unsold = new OfflineSales(3, 1500, "Pierre", 42);
    private boolean databaseUp = true;
    private final List<Long> marked = new ArrayList<>();

    private final SoldItemDAO dao = (SoldItemDAO) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{SoldItemDAO.class},
        (proxy, method, args) -> switch (method.getName()) {
            case "getOfflineSales" -> unsold;
            case "markOfflineSalesNotified" -> {
                if (databaseUp) {
                    marked.add((Long) args[1]);
                    unsold = null;
                }
                yield databaseUp;
            }
            default -> throw new UnsupportedOperationException(method.getName());
        });
    private final OfflineSalesRecap recap = new OfflineSalesRecap(dao, Runnable::run, s -> s.count() + " objets");

    @Test
    void theLineIsReadOnceAndKeptUntilTheSellerLeaves() {
        assertEquals("", recap.line(seller), "rien avant la lecture");
        assertTrue(recap.load(seller));
        assertEquals("3 objets", recap.line(seller));
        assertEquals("3 objets", recap.line(seller));
        assertEquals(List.of(42L), marked, "notées une seule fois");
        recap.forget(seller);
        assertEquals("", recap.line(seller));
        assertFalse(recap.load(seller), "déjà annoncées : plus rien à la connexion suivante");
        assertEquals("", recap.line(seller));
    }

    @Test
    void salesNeverShownComeBackAtTheNextLogin() {
        assertTrue(recap.load(seller));
        recap.forget(seller);
        assertEquals(List.of(), marked);
        assertTrue(recap.load(seller));
        assertEquals("3 objets", recap.line(seller));
    }

    @Test
    void theChatMessageAndTheLineDoNotCancelEachOther() {
        recap.load(seller);
        assertEquals("3 objets", recap.line(seller));
        assertEquals(3, recap.announce(seller).count(), "le message part même si le placeholder a déjà été lu");
        assertEquals(List.of(42L), marked);
        assertEquals("3 objets", recap.line(seller));
    }

    @Test
    void salesTheDatabaseCouldNotMarkAreNotAnnounced() {
        recap.load(seller);
        databaseUp = false;
        assertNull(recap.announce(seller));
        assertNull(recap.announce(UUID.randomUUID()), "aucune vente");
    }
}
