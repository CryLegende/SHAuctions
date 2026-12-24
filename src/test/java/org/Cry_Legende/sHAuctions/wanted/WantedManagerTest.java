package org.Cry_Legende.sHAuctions.wanted;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WantedManagerTest {

    /** Un code couleur caché dans un autre ne ressort pas une fois celui-ci retiré. */
    @Test
    void aucunCodeCouleurNeResteDansUneRecherche() {
        assertEquals("sable rouge", WantedManager.sanitize("  &csable   &lrouge "));
        assertEquals("sable", WantedManager.sanitize("&&aasable"));
        assertEquals("sable", WantedManager.sanitize("&&#ff0000csable"));
        assertEquals("sable", WantedManager.sanitize("§§llsable"));
        assertEquals("sable & co", WantedManager.sanitize("sable & co"));
        assertEquals("", WantedManager.sanitize(null));
    }
}
