package org.Cry_Legende.sHAuctions.historique;

import org.Cry_Legende.sHAuctions.database.SharedDatabase;
import org.Cry_Legende.sHAuctions.database.impl.MariaSoldItemDAO;
import org.Cry_Legende.sHAuctions.model.SoldItem;
import org.Cry_Legende.socle.noms.RechercheFloue;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** La recherche dans l'historique, sur une vraie table de ventes et avec le recherche.yml livré dans le jar. */
class HistoriqueVentesTest {

    private static final Logger LOG = Logger.getLogger("HistoriqueVentesTest");
    private static final RechercheFloue MOTEUR = RechercheFloue.lire(YamlConfiguration.loadConfiguration(
        new InputStreamReader(HistoriqueVentesTest.class.getResourceAsStream("/recherche.yml"), StandardCharsets.UTF_8)));
    private static final UUID LUNA = UUID.randomUUID();
    private static final UUID KARL = UUID.randomUUID();
    private static final UUID MIA = UUID.randomUUID();

    private SharedDatabase db;
    private MariaSoldItemDAO dao;
    private HistoriqueVentes historique;

    @BeforeEach
    void setUp() throws Exception {
        db = new SharedDatabase(LOG, "jdbc:h2:mem:histo" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", null, null, 5000, () -> true);
        db.createTables();
        dao = new MariaSoldItemDAO(db, LOG, (path, def) -> def);
        // sans serveur, un objet ne se lit pas : la vente se cherche par le nom gardé avec elle
        historique = new HistoriqueVentes(dao, () -> MOTEUR, objet -> null, objet -> null, LOG);
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    private long vendre(UUID vendeur, String nomVendeur, UUID acheteur, String nomAcheteur, String objet, long date) throws Exception {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement("INSERT INTO shauctions_sold_items (seller_uuid, seller_name, buyer_uuid, buyer_name, "
                 + "item_name, item_serialized, price, sold_timestamp, type) VALUES (?,?,?,?,?,?,?,?,'SALE')", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, vendeur.toString());
            ps.setString(2, nomVendeur);
            ps.setString(3, acheteur.toString());
            ps.setString(4, nomAcheteur);
            ps.setString(5, objet);
            ps.setString(6, "");
            ps.setDouble(7, 1000);
            ps.setLong(8, date);
            ps.executeUpdate();
            try (ResultSet cles = ps.getGeneratedKeys()) {
                cles.next();
                return cles.getLong(1);
            }
        }
    }

    @Test
    void souplesseDuTexte() throws Exception {
        long totem = vendre(LUNA, "Luna", KARL, "Karl_42", "§eTotem d'immortalité", 100);
        long ailes = vendre(LUNA, "Luna", KARL, "Karl_42", "Élytres", 200);
        long pomme = vendre(LUNA, "Luna", KARL, "Karl_42", "Pomme dorée enchantée", 300);
        long diamant = vendre(LUNA, "Luna", KARL, "Karl_42", "Bloc de diamant", 400);
        for (String texte : List.of("totem", "TOTEM", "totm", "totems", "immortalité totem", "tot", "immortalite")) {
            assertEquals(List.of(totem), historique.rechercher(texte, null, true), texte);
        }
        for (String texte : List.of("elytre", "élytres", "Elytres", "elitre")) {
            assertEquals(List.of(ailes), historique.rechercher(texte, null, true), texte);
        }
        assertEquals(List.of(pomme), historique.rechercher("notch", null, true));
        assertEquals(List.of(pomme), historique.rechercher("gapple", null, true));
        assertEquals(List.of(diamant), historique.rechercher("diamant bloc", null, true));
        assertTrue(historique.rechercher("zzzzzz", null, true).isEmpty());
    }

    @Test
    void pseudosEtPortee() throws Exception {
        long vente = vendre(LUNA, "Luna", KARL, "Karl_42", "Totem", 100);
        long achat = vendre(KARL, "Karl_42", LUNA, "Luna", "Diamant", 200);
        long autre = vendre(MIA, "Mia", KARL, "Karl_42", "Totem", 300);
        // l'historique de Luna : ses ventes et ses achats, jamais ceux des autres
        assertEquals(List.of(vente), historique.rechercher("totem", LUNA, true));
        assertEquals(List.of(achat, vente), historique.rechercher("karl", LUNA, true));
        assertTrue(historique.rechercher("mia", LUNA, true).isEmpty());
        // son propre pseudo est sur toutes ses lignes : il ne dit rien
        assertTrue(historique.rechercher("luna", LUNA, true).isEmpty());
        // l'historique global : les deux pseudos comptent
        assertEquals(List.of(achat, vente), historique.rechercher("luna", null, true));
        assertEquals(List.of(autre, vente), historique.rechercher("totem", null, true));
        assertEquals(List.of(vente, autre), historique.rechercher("totem", null, false));
        assertEquals(List.of(autre), historique.rechercher("totem mia", null, true));
    }

    @Test
    void ventesNouvellesLuesAuPassageSuivant() throws Exception {
        long premiere = vendre(LUNA, "Luna", KARL, "Karl_42", "Totem", 100);
        assertEquals(List.of(premiere), historique.rechercher("totem", LUNA, true));
        long seconde = vendre(LUNA, "Luna", MIA, "Mia", "Totem", 200);
        assertEquals(List.of(seconde, premiere), historique.rechercher("totem", LUNA, true));
        historique.oublier();
        assertEquals(List.of(seconde, premiere), historique.rechercher("totem", LUNA, true));
    }

    @Test
    void lePageLitLesVentesDansLOrdreDemande() throws Exception {
        long a = vendre(LUNA, "Luna", KARL, "Karl_42", "Totem", 100);
        long b = vendre(LUNA, "Luna", KARL, "Karl_42", "Diamant", 200);
        assertEquals(List.of(b, a), dao.getSalesByIds(List.of(b, 9999L, a)).stream().map(SoldItem::getId).toList());
        assertTrue(dao.getSalesByIds(List.of()).isEmpty());
        assertEquals(List.of(b), dao.getSalesAfter(a, 10).stream().map(SoldItem::getId).toList());
        assertEquals(List.of(a), dao.getSalesAfter(0, 1).stream().map(SoldItem::getId).toList());
    }
}
