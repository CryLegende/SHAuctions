package org.Cry_Legende.sHAuctions.util;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Les deux sortes de fils de l'HDV.
 * <ul>
 *   <li><b>Fil principal</b> : inventaires, argent (Vault), messages, menus. Relevé dans {@code onEnable} : sur DivineMC,
 *   {@code Bukkit.isPrimaryThread()} répond vrai aussi sur les fils des mondes.</li>
 *   <li><b>Fils de flux</b> (virtuels) : un achat, une mise, une annulation, un règlement… s'y déroule du début à la fin,
 *   requêtes en base comprises. Chaque étape de jeu repasse sur le fil principal par {@link #principal(Supplier)}, qui
 *   attend son tour au tick suivant : le fil principal n'attend jamais la base.</li>
 * </ul>
 * À l'arrêt, les flux en cours vont au bout : le fil principal sert leurs étapes de jeu jusqu'à ce qu'ils aient fini.
 */
public final class Fils {

    private final Plugin plugin;
    private final Thread principal;
    private final ConcurrentLinkedQueue<Runnable> file = new ConcurrentLinkedQueue<>();
    private final ExecutorService flux = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("SHAuctions-flux-", 0).factory());
    private BukkitTask tache;

    /** À créer dans {@code onEnable}, donc sur le fil principal. */
    public Fils(Plugin plugin) {
        this.plugin = plugin;
        this.principal = Thread.currentThread();
    }

    public void demarrer() {
        tache = Bukkit.getScheduler().runTaskTimer(plugin, this::vider, 1L, 1L);
    }

    public boolean surPrincipal() {
        return Thread.currentThread() == principal;
    }

    /** Lance un flux. Une erreur est écrite dans la console, jamais avalée. */
    public void flux(Runnable travail) {
        try {
            flux.execute(() -> {
                try {
                    travail.run();
                } catch (Throwable t) {
                    plugin.getLogger().log(Level.SEVERE, "Erreur dans un traitement de l'HDV", t);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            plugin.getLogger().warning("HDV en cours d'arrêt : traitement refusé.");
        }
    }

    /**
     * Exécute sur le fil principal et rend le résultat. Depuis un flux, attend le tick suivant ; depuis le fil principal,
     * exécute tout de suite.
     */
    public <T> T principal(Supplier<T> travail) {
        if (surPrincipal()) {
            return travail.get();
        }
        CompletableFuture<T> resultat = new CompletableFuture<>();
        file.add(() -> {
            try {
                resultat.complete(travail.get());
            } catch (Throwable t) {
                resultat.completeExceptionally(t);
            }
        });
        return resultat.join();
    }

    public void principal(Runnable travail) {
        principal(() -> {
            travail.run();
            return null;
        });
    }

    /** Sur le fil principal, au tick suivant, sans attendre. */
    public void plusTard(Runnable travail) {
        file.add(travail);
    }

    private void vider() {
        Runnable travail;
        while ((travail = file.poll()) != null) {
            try {
                travail.run();
            } catch (Throwable t) {
                plugin.getLogger().log(Level.SEVERE, "Erreur dans une étape de l'HDV sur le fil principal", t);
            }
        }
    }

    /** Arrêt (fil principal) : plus de nouveau flux, ceux en cours vont au bout (15 s au plus). */
    public void arreter() {
        flux.shutdown();
        long fin = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        try {
            while (!flux.isTerminated() && System.nanoTime() < fin) {
                vider();
                flux.awaitTermination(10, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        vider();
        if (!flux.isTerminated()) {
            plugin.getLogger().severe("Des traitements de l'HDV n'ont pas fini à l'arrêt (base injoignable ?) : vérifier les ventes en cours dans la console.");
        }
        if (tache != null) {
            tache.cancel();
            tache = null;
        }
    }
}
