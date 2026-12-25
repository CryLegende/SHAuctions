package org.Cry_Legende.sHAuctions.manager;

import org.Cry_Legende.sHAuctions.SHAuctions;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.database.impl.MariaOwedDAO;
import org.Cry_Legende.sHAuctions.economy.EconomyProvider;
import org.Cry_Legende.sHAuctions.manager.BlockedListings.Choice;
import org.Cry_Legende.sHAuctions.model.Owed;
import org.Cry_Legende.sHAuctions.model.Owed.Reason;
import org.Cry_Legende.sHAuctions.util.Fils;
import org.Cry_Legende.sHAuctions.util.TimeUtil;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * L'argent que l'HDV doit aux joueurs : le prix d'une vente à son vendeur, une mise à rendre.
 *
 * <p>Il est écrit en base avec ce qui le fait naître, puis versé aussitôt ({@link #pay}). Quand l'économie refuse (joueur qu'elle ne connaît
 * pas, Essentials en panne), il attend et repart tout seul : au démarrage, à la connexion du joueur, à chaque passage de la tâche des
 * échéances, ou par {@code /shauctions release}. Un versement est réservé avant d'être fait : il n'est fait qu'une fois. Coupé au milieu par
 * un arrêt, il est jugé au démarrage d'après l'argent du joueur ; si les comptes ne tombent pas juste, le staff choisit.</p>
 */
public final class OwedMoney {

    /** Ce qu'a donné un essai de versement. BUSY : un autre essai s'en occupe, ou l'a déjà fait. */
    enum Payment { PAID, WAITING, BUSY }

    /** Un versement ordinaire dure un instant : une dette plus jeune que ce délai, en secondes, n'est ni montrée ni réessayée au passage. */
    private static final long INSTANT = 5;
    /** Essentials ouvre le compte d'un nouveau joueur pendant sa connexion : attente avant de le payer, en ticks. */
    private static final long JOIN_DELAY = 40L;
    /** Un joueur connu de l'économie mais refusé (argent au maximum) : le passage régulier ne le réessaie pas avant ce délai, en ms. */
    private static final long REFUSED_DELAY = 3_600_000L;

    private final SHAuctions plugin;
    private final AuctionManager am;
    private final MariaOwedDAO dao;
    private final SharedFlows flows;
    private final Fils fils;
    /** Joueurs dont l'argent attend peut-être : seule leur connexion relit la base. */
    private final Set<UUID> waiting = ConcurrentHashMap.newKeySet();
    /** Dettes déjà signalées. */
    private final Set<String> warned = ConcurrentHashMap.newKeySet();
    /** Dernier refus de l'économie pour chaque dette d'un joueur qu'elle connaît, en ms. */
    private final Map<String, Long> refusedAt = new ConcurrentHashMap<>();

    OwedMoney(SHAuctions plugin, AuctionManager am, MariaOwedDAO dao, SharedFlows flows) {
        this.plugin = plugin;
        this.am = am;
        this.dao = dao;
        this.flows = flows;
        this.fils = plugin.getFils();
    }

    private MessageManager messages() {
        return plugin.getMessageManager();
    }

    private EconomyProvider economy() {
        return plugin.getEconomyProvider();
    }

    private static OfflinePlayer player(Owed due) {
        return Bukkit.getOfflinePlayer(due.player());
    }

    // ------------------------------------------------------------------ versements (fil de flux)

    /** Verse cet argent, déjà écrit en base. Refusé, il y reste et sera réessayé. */
    Payment pay(Owed due) {
        return flows.withToken(token -> {
            Double before = fils.principal(() -> economy().knows(player(due)) ? (Double) economy().balance(player(due)) : null);
            if (before == null) {
                keep(due);
                return Payment.WAITING;
            }
            if (!dao.claim(due.ref(), token, before)) {
                return Payment.BUSY;
            }
            boolean paid;
            try {
                paid = fils.principal(() -> economy().deposit(player(due), due.amount()));
            } catch (RuntimeException e) {
                // versé ou non ? la réservation reste : le démarrage suivant ou le staff le dira
                plugin.getLogger().log(Level.SEVERE, interrupted(due), e);
                return Payment.WAITING;
            }
            if (!paid) {
                dao.giveUp(due.ref(), token);
                refusedAt.put(due.ref(), System.currentTimeMillis());
                keep(due);
                return Payment.WAITING;
            }
            dao.done(due.ref(), token);
            return Payment.PAID;
        });
    }

    private static String interrupted(Owed due) {
        return "Payment of " + AuctionManager.logPrice(due.amount()) + " to " + due.name() + " (auction " + due.auctionId()
            + ") was interrupted: type /shauctions release " + due.auctionId() + " to see what to check.";
    }

    /** Rend un argent retiré pour rien (mise refusée, achat annulé), que la base ne connaît pas. Refusé, il y est écrit et attend. */
    void refund(Player to, double amount, long auctionId, Reason reason, String item) {
        if (fils.principal(() -> economy().deposit(to, amount))) {
            return;
        }
        Owed due = Owed.of(UUID.randomUUID().toString(), auctionId, to.getUniqueId(), to.getName(), amount, reason, item);
        if (dao.add(due)) {
            keep(due);
        } else {
            plugin.getLogger().severe("Critical error: " + AuctionManager.logPrice(amount) + " owed to " + to.getName() + " for auction " + auctionId
                + " could be neither paid nor recorded. Pay by hand.");
        }
    }

    /** L'argent attend : dit une fois dans la console et dans SHLogs. */
    private void keep(Owed due) {
        waiting.add(due.player());
        if (warned.add(due.ref())) {
            fils.principal(() -> {
                plugin.getLogger().warning(due.name() + " attend " + AuctionManager.logPrice(due.amount()) + " SHCoins (annonce " + due.auctionId()
                    + ") : " + state(due, false) + ". Rien n'est perdu, voir /shauctions blocked.");
                journal(plugin.getName(), due, "kept");
            });
        }
    }

    /** Un versement qui a dû attendre est fait : le joueur l'apprend s'il est là, SHLogs le garde. Fil principal. */
    private void late(String author, Owed due) {
        Player online = SharedFlows.local(due.player());
        if (online != null) {
            messages().sendMessage(online, "owed.received." + due.reason().name().toLowerCase(Locale.ROOT), values(due));
        }
        journal(author, due, "paid");
    }

    /**
     * Réessaie ce qui attend, pour ce joueur ou pour tous (null).
     *
     * @return ce qui attend encore
     */
    private List<Owed> retry(UUID only) {
        List<Owed> left = new ArrayList<>();
        try {
            for (Owed due : pending(null, only == null ? INSTANT : 0)) {
                boolean tried = due.token() == null && (only == null
                    ? System.currentTimeMillis() - refusedAt.getOrDefault(due.ref(), 0L) > REFUSED_DELAY : only.equals(due.player()));
                if (tried && pay(due) == Payment.PAID) {
                    fils.principal(() -> late(plugin.getName(), due));
                } else {
                    left.add(due);
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Argent dû aux joueurs illisible, nouvel essai au prochain passage", e);
            return left;
        }
        if (only != null && left.stream().noneMatch(due -> only.equals(due.player()))) {
            waiting.remove(only);
        }
        return left;
    }

    /** Passage régulier de la tâche des échéances. Rend ce qui attend encore. */
    List<Owed> retry() {
        return retry(null);
    }

    /** Un joueur arrive (fil principal). */
    public void joined(Player player) {
        UUID id = player.getUniqueId();
        if (waiting.contains(id)) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> fils.flux(() -> retry(id)), JOIN_DELAY);
        }
    }

    // ------------------------------------------------------------------ démarrage

    /**
     * Au démarrage, avant que quelqu'un ne joue (fil principal) : l'argent d'un joueur dit si un versement coupé par l'arrêt a eu lieu. Le
     * reste de ce qui est dû est versé.
     */
    void weigh() throws SQLException {
        for (Owed due : dao.all()) {
            waiting.add(due.player());
            Boolean paid = due.token() == null ? Boolean.FALSE
                : economy().knows(player(due)) ? received(due.moneyBefore(), due.amount(), economy().balance(player(due))) : null;
            if (paid == null) {
                plugin.getLogger().severe(interrupted(due));
                continue;
            }
            fils.flux(() -> {
                if (paid) {
                    dao.done(due.ref(), due.token());
                    fils.principal(() -> journal(plugin.getName(), due, "cleared"));
                    return;
                }
                if (due.token() != null) {
                    dao.giveUp(due.ref(), due.token());
                }
                if (pay(due) == Payment.PAID) {
                    fils.principal(() -> late(plugin.getName(), due));
                }
            });
        }
    }

    /** Un versement coupé au milieu a-t-il eu lieu ? Null si les comptes ne tombent pas juste. */
    static Boolean received(Double before, double amount, double now) {
        return before == null ? null : BlockedListings.same(now, before + amount) ? Boolean.TRUE : BlockedListings.same(now, before) ? Boolean.FALSE : null;
    }

    // ------------------------------------------------------------------ /shauctions blocked et release

    /** Ce qui attend en ce moment, versements ordinaires mis à part (fil de flux). */
    List<Owed> pending(Long auctionId) throws SQLException {
        return pending(auctionId, INSTANT);
    }

    private List<Owed> pending(Long auctionId, long minAge) throws SQLException {
        Set<String> live = flows.liveTokens();
        long before = System.currentTimeMillis() / 1000L - minAge;
        return (auctionId == null ? dao.all() : dao.ofAuction(auctionId)).stream()
            .filter(due -> due.since() <= before && !(due.token() != null && live.contains(due.token()))).toList();
    }

    /** Pourquoi cet argent attend. Fil principal. */
    private String state(Owed due, boolean interrupted) {
        String state = interrupted ? "interrupted" : !economy().isEconomyReady() ? "absent" : economy().knows(player(due)) ? "refused" : "unknown";
        return messages().getMessage("owed.state." + state, false, Map.of("date", TimeUtil.formatDate(due.tokenSince())));
    }

    Map<String, String> values(Owed due) {
        Map<String, String> values = new HashMap<>();
        values.put("id", String.valueOf(due.auctionId()));
        values.put("player", due.name());
        values.put("price", economy().formatCurrency(due.amount()));
        values.put("item", due.item());
        values.put("why", messages().getMessage("owed.why." + due.reason().name().toLowerCase(Locale.ROOT), false, Map.of("item", due.item())));
        values.put("money", due.moneyBefore() == null ? "?" : economy().formatCurrency(due.moneyBefore()));
        values.put("date", TimeUtil.formatDate(due.token() == null ? due.since() : due.tokenSince()));
        return values;
    }

    /** Sa ligne dans /shauctions blocked. Fil principal. */
    void line(CommandSender sender, Owed due) {
        Map<String, String> values = values(due);
        values.put("state", state(due, due.token() != null));
        BlockedListings.clickable(sender, messages().getMessage("blocked.owed", false, values), "/shauctions release " + due.auctionId());
    }

    /**
     * /shauctions release : verse ce qui attend (fil de flux). Un versement coupé par un arrêt ne se refait pas sans {@code choice} : PAY, il
     * n'a pas eu lieu, ou CLEAR, le joueur a déjà cet argent (versé avant l'arrêt, ou à la main).
     */
    void release(CommandSender sender, Owed due, Choice choice) {
        boolean interrupted = due.token() != null;
        if (choice == Choice.CLEAR) {
            boolean cleared = interrupted || flows.withToken(token -> {
                // -1, l'argent d'aucun joueur : coupé ici, il serait montré au staff et jamais versé tout seul
                if (!dao.claim(due.ref(), token, -1)) {
                    return false;
                }
                dao.done(due.ref(), token);
                return true;
            });
            if (interrupted) {
                dao.done(due.ref(), due.token());
            }
            fils.principal(() -> {
                messages().sendMessage(sender, cleared ? "owed.cleared" : "release.changed", values(due));
                if (cleared) {
                    journal(sender.getName(), due, "cleared");
                }
            });
            return;
        }
        if (interrupted && choice != Choice.PAY) {
            fils.principal(() -> doubt(sender, due));
            return;
        }
        if (interrupted) {
            dao.giveUp(due.ref(), due.token());
        }
        Payment payment = pay(due);
        fils.principal(() -> {
            Map<String, String> values = values(due);
            switch (payment) {
                case PAID -> {
                    messages().sendMessage(sender, "owed.paid", values);
                    late(sender.getName(), due);
                }
                case WAITING -> {
                    values.put("state", state(due, false));
                    messages().sendMessage(sender, "owed.waiting", values);
                }
                case BUSY -> messages().sendMessage(sender, "release.changed", values);
            }
        });
    }

    private void doubt(CommandSender sender, Owed due) {
        Map<String, String> values = values(due);
        for (String key : List.of("cut", "money", "check")) {
            MessageManager.send(sender, messages().getMessage("owed.doubt." + key, false, values));
        }
        for (Choice possible : List.of(Choice.PAY, Choice.CLEAR)) {
            BlockedListings.clickable(sender, messages().getMessage("release.choice." + possible.id(), false, values),
                "/shauctions release " + due.auctionId() + " " + possible.id());
        }
        journal(sender.getName(), due, "doubt");
    }

    /** Une ligne dans SHLogs. Fil principal. */
    private void journal(String author, Owed due, String result) {
        am.writeLog("argent-du", "staff", "%staff% -> argent dû à %player% (annonce %id%, %item%, %price%) : %result%",
            "%staff%", author,
            "%player%", due.name(),
            "%id%", String.valueOf(due.auctionId()),
            "%item%", due.item(),
            "%price%", AuctionManager.logPrice(due.amount()),
            "%result%", messages().getMessage("owed.log." + result, false));
    }
}
