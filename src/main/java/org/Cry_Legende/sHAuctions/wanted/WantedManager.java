package org.Cry_Legende.sHAuctions.wanted;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.ConfigManager;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.dialog.DialogManager;
import org.Cry_Legende.sHAuctions.util.TimeUtil;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.Cry_Legende.sHAuctions.util.Fils;
import java.util.logging.Level;
import java.util.regex.Pattern;

/**
 * Onglet « Recherches » de l'HDV : un joueur publie en texte libre ce qu'il cherche (« je cherche du sable »),
 * les autres le voient et le contactent par /mail, même s'il est hors ligne. Aucun argent ni objet ne bouge.
 *
 * <p>Règles (config.yml › recherches) : longueur min/max, mots interdits, nombre de recherches actives par joueur
 * (permission {@code shauctions.recherches.max.<n>} pour plus), délai entre deux publications, durée de vie.
 * Codes couleur retirés du texte. Chaque publication et suppression est écrite dans la console (modération) ;
 * le staff ({@code shauctions.recherches.admin}) peut supprimer n'importe quelle recherche.</p>
 *
 * <p>Saisie par dialogue natif (même règle que les enchères : client 1.21.6+, {@code dialogues.actif}) ou par
 * {@code /hdv recherche <texte>}. Clés de bouton {@code shauctions:wanted/<jeton>/<ok|cancel>}, jeton à usage unique.</p>
 */
public final class WantedManager {

    public static final String DIALOG_PREFIX = "wanted/";
    public static final String INPUT_TEXT = "wanted_text";

    private static final Pattern COLOR_CODES = Pattern.compile("(?i)[&§](#[0-9a-f]{6}|[0-9a-fk-orx])");
    private static final LegacyComponentSerializer SECTION = LegacyComponentSerializer.legacySection();
    private static final LegacyComponentSerializer AMP = LegacyComponentSerializer.builder().character('&').hexColors().build();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SHAuctions plugin;
    private final WantedStore store;
    private final Map<UUID, Long> lastCreate = new ConcurrentHashMap<>();
    // Publications en cours : plusieurs demandes du même joueur dans le même tick ne passent pas ensemble la limite et le délai
    private final Set<UUID> publishing = ConcurrentHashMap.newKeySet();
    private final Map<UUID, String> dialogTokens = new ConcurrentHashMap<>();

    public WantedManager(SHAuctions plugin) {
        this.plugin = plugin;
        this.store = new WantedStore(plugin);
        plugin.getFils().flux(() -> {
            int purged = store.purgeExpired(now());
            if (purged > 0) {
                plugin.getLogger().info("[Recherches] " + purged + " recherche(s) expirée(s) supprimée(s).");
            }
        });
    }

    private static long now() {
        return System.currentTimeMillis() / 1000L;
    }

    private ConfigManager config() {
        return plugin.getConfigManager();
    }

    private MessageManager messages() {
        return plugin.getMessageManager();
    }

    public boolean isEnabled() {
        return config().getBoolean("recherches.actif", true);
    }

    public List<WantedRequest> listActive() {
        return store.listActive(now());
    }

    public List<WantedRequest> listActive(UUID owner) {
        return store.listActiveByOwner(owner, now());
    }


    public boolean isStaff(Player player) {
        return player.hasPermission("shauctions.recherches.admin");
    }

    /** Recherches actives autorisées : config, ou plus avec shauctions.recherches.max.<n>. */
    public int maxFor(Player player) {
        int max = config().getInt("recherches.max-par-joueur", 3);
        for (int n = max + 1; n <= 20; n++) {
            if (player.hasPermission("shauctions.recherches.max." + n)) {
                max = n;
            }
        }
        return max;
    }

    /** Texte du joueur sans code couleur : retirés jusqu'au dernier, « &&aa » en cache un autre. */
    static String sanitize(String raw) {
        String text = raw == null ? "" : raw;
        String before;
        do {
            before = text;
            text = COLOR_CODES.matcher(text).replaceAll("");
        } while (!text.equals(before));
        return text.replaceAll("\\s+", " ").trim();
    }

    private static boolean allowedChars(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < ' ' || c == '§' || c == 127) {
                return false;
            }
        }
        return true;
    }

    private String bannedWord(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String word : config().getStringList("recherches.mots-interdits")) {
            if (!word.isBlank() && lower.contains(word.toLowerCase(Locale.ROOT))) {
                return word;
            }
        }
        return null;
    }

    private void send(Player player, String key, Map<String, String> placeholders) {
        messages().sendMessage(player, key, placeholders);
    }

    /**
     * Publie une recherche (fil principal) : texte vérifié ici, limite et enregistrement en base hors du fil principal.
     * {@code published} est lancé sur le fil principal une fois la recherche enregistrée (sinon le joueur a reçu la raison).
     */
    public void create(Player player, String raw, Runnable published) {
        if (!isEnabled()) {
            send(player, "recherche_desactivee", Map.of());
            return;
        }
        String text = sanitize(raw);
        int min = config().getInt("recherches.longueur-min", 3);
        int max = Math.min(256, config().getInt("recherches.longueur-max", 80));
        if (text.length() < min) {
            send(player, "recherche_trop_courte", Map.of("min", String.valueOf(min)));
            return;
        }
        if (text.length() > max) {
            send(player, "recherche_trop_longue", Map.of("max", String.valueOf(max)));
            return;
        }
        if (!allowedChars(text)) {
            send(player, "recherche_texte_invalide", Map.of());
            return;
        }
        if (bannedWord(text) != null) {
            send(player, "recherche_mot_interdit", Map.of());
            return;
        }
        UUID uuid = player.getUniqueId();
        if (!publishing.add(uuid)) {
            send(player, "recherche_attendre", Map.of("secondes", "1"));
            return;
        }
        int limit = maxFor(player);
        boolean staff = isStaff(player);
        long cooldown = config().getLong("recherches.delai-secondes", 30);
        long hours = Math.max(1, config().getLong("recherches.duree-heures", 72));
        plugin.getFils().flux(() -> {
            try {
                publish(player, uuid, text, limit, staff ? 0 : cooldown, hours, published);
            } finally {
                publishing.remove(uuid);
            }
        });
    }

    /** Suite de {@link #create}, hors du fil principal, une à la fois par joueur. */
    private void publish(Player player, UUID uuid, String text, int limit, long cooldown, long hours, Runnable published) {
        Fils fils = plugin.getFils();
        long now = now();
        if (store.countActive(uuid, now) >= limit) {
            fils.principal(() -> send(player, "recherche_limite_atteinte", Map.of("max", String.valueOf(limit))));
            return;
        }
        Long last = lastCreate.get(uuid);
        if (last != null && now - last < cooldown) {
            long wait = cooldown - (now - last);
            fils.principal(() -> send(player, "recherche_attendre", Map.of("secondes", String.valueOf(wait))));
            return;
        }
        long id = store.insert(uuid, player.getName(), text, now, now + hours * 3600L);
        if (id >= 0) {
            lastCreate.put(uuid, now);
            plugin.getLogger().info("[Recherches] " + player.getName() + " a publié #" + id + " : " + text);
        }
        fils.principal(() -> {
            if (id < 0) {
                send(player, "recherche_erreur", Map.of());
                return;
            }
            send(player, "recherche_publiee", Map.of("duree", TimeUtil.formatDuration(hours * 3600L)));
            if (published != null && player.isOnline()) {
                published.run();
            }
        });
    }

    /**
     * Supprime une recherche du joueur, ou n'importe laquelle pour le staff (fil principal ; base hors du fil principal).
     * {@code deleted} est lancé sur le fil principal une fois la recherche supprimée.
     */
    public void delete(Player player, WantedRequest request, Runnable deleted) {
        if (!request.isOwnedBy(player.getUniqueId()) && !isStaff(player)) {
            send(player, "recherche_pas_la_votre", Map.of());
            return;
        }
        Fils fils = plugin.getFils();
        fils.flux(() -> {
            boolean done = store.delete(request.id());
            if (done) {
                plugin.getLogger().info("[Recherches] " + player.getName() + " a supprimé #" + request.id()
                    + " (" + request.ownerName() + ") : " + request.text());
            }
            fils.principal(() -> {
                if (!done) {
                    send(player, "recherche_introuvable", Map.of());
                    return;
                }
                send(player, "recherche_supprimee", Map.of());
                if (deleted != null && player.isOnline()) {
                    deleted.run();
                }
            });
        });
    }

    /** Message cliquable pour écrire à l'auteur (/mail fonctionne même hors ligne). */
    public void contact(Player player, WantedRequest request) {
        Map<String, String> ph = new HashMap<>();
        ph.put("auteur", request.ownerName());
        ph.put("texte", request.text());
        String header = messages().getMessage("recherche_contact", ph);
        player.sendMessage(SECTION.deserialize(header));
        String mail = config().getString("recherches.commande-contact", "/mail %auteur% ").replace("%auteur%", request.ownerName());
        Component button = SECTION.deserialize(messages().getMessage("recherche_contact_bouton", false, ph))
            .clickEvent(ClickEvent.suggestCommand(mail))
            .hoverEvent(HoverEvent.showText(SECTION.deserialize(messages().getMessage("recherche_contact_survol", false, ph))));
        player.sendMessage(button);
    }

    // ------------------------------------------------------------------ dialogue de publication

    /** Ouvre le dialogue de publication ; sinon explique la commande (client trop ancien, dialogues coupés). */
    public void openCreateDialog(Player player) {
        DialogManager dialogs = plugin.getDialogManager();
        if (dialogs == null || !dialogs.supports(player)) {
            send(player, "recherche_utiliser_commande", Map.of());
            return;
        }
        try {
            String token = newToken();
            int max = Math.min(256, config().getInt("recherches.longueur-max", 80));
            List<DialogBody> body = new ArrayList<>();
            String title = messages().getRaw("dialogues.recherche.titre", "&8Nouvelle recherche");
            if (!title.isBlank()) {
                body.add(DialogBody.plainMessage(AMP.deserialize(title), 250));
            }
            for (String line : messages().getRawList("dialogues.recherche.corps")) {
                body.add(DialogBody.plainMessage(AMP.deserialize(line.replace("%max%", String.valueOf(max))), 250));
            }
            DialogInput input = DialogInput.text(INPUT_TEXT, AMP.deserialize(messages().getRaw("dialogues.recherche.champ", "&7Je cherche...")))
                .width(250).maxLength(max).initial("").build();
            ActionButton ok = button(messages().getRaw("dialogues.recherche.valider", "&a&lPublier"), token, "ok");
            ActionButton cancel = button(messages().getRaw("dialogues.recherche.annuler", "&c&lAnnuler"), token, "cancel");
            // titre vide : l'icône d'avertissement du client reste seule sur sa ligne, le titre est la première ligne du corps
            DialogBase base = DialogBase.builder(Component.empty())
                .canCloseWithEscape(true)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(body)
                .inputs(List.of(input))
                .build();
            Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(ok, cancel)));
            dialogTokens.put(player.getUniqueId(), token);
            player.closeInventory();
            plugin.getBlindness().show(player, dialog);
        } catch (RuntimeException | LinkageError e) {
            dialogTokens.remove(player.getUniqueId());
            plugin.getLogger().log(Level.WARNING, "Dialogue de recherche impossible pour " + player.getName(), e);
            send(player, "recherche_utiliser_commande", Map.of());
        }
    }

    private static ActionButton button(String label, String token, String action) {
        Key key = Key.key(DialogManager.NAMESPACE, DIALOG_PREFIX + token + "/" + action);
        return ActionButton.builder(AMP.deserialize(label)).width(120).action(DialogAction.customClick(key, null)).build();
    }

    private static String newToken() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        StringBuilder hex = new StringBuilder(32);
        for (byte b : bytes) {
            hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return hex.toString();
    }

    /** Clic d'un bouton du dialogue (valeur {@code wanted/<jeton>/<action>}), éventuellement hors du thread principal. */
    public void onDialogClick(Player player, String value, String text) {
        Runnable task = () -> {
            String[] parts = value.split("/", -1);
            if (parts.length != 3 || !player.isOnline()) {
                return;
            }
            // Usage unique : seul le jeton du dernier dialogue ouvert est accepté, une seule fois
            if (!dialogTokens.remove(player.getUniqueId(), parts[1])) {
                return;
            }
            // le client a refermé le dialogue au clic : la vue est rendue au joueur
            plugin.getBlindness().close(player);
            if ("ok".equals(parts[2])) {
                create(player, text, () -> plugin.getGuiManager().openWantedMenu(player, 1));
            } else {
                send(player, "chat_input_cancelled", Map.of());
            }
        };
        if (plugin.getFils().surPrincipal()) {
            task.run();
        } else {
            plugin.getFils().plusTard(task);
        }
    }

    public void forget(UUID uuid) {
        dialogTokens.remove(uuid);
    }
}
