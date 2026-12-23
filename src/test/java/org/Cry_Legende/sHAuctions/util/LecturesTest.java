package org.Cry_Legende.sHAuctions.util;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LecturesTest {

    private final UUID joueur = UUID.randomUUID();
    private final List<Throwable> erreurs = new ArrayList<>();

    @Test
    void uneRafaleNeGardeQueLaDerniereDemande() {
        ArrayDeque<Runnable> lances = new ArrayDeque<>();
        List<String> lues = new ArrayList<>();
        Lectures lectures = new Lectures(lances::add, erreurs::add);
        lectures.demander(joueur, () -> {
            lues.add("page 1");
            for (int page = 2; page <= 40; page++) {
                int p = page;
                lectures.demander(joueur, () -> lues.add("page " + p));
            }
        });
        lectures.demander(UUID.randomUUID(), () -> lues.add("un autre joueur"));
        assertEquals(2, lances.size(), "un seul travail par joueur");
        while (!lances.isEmpty()) {
            lances.poll().run();
        }
        assertEquals(List.of("page 1", "page 40", "un autre joueur"), lues);
        lectures.demander(joueur, () -> lues.add("plus tard"));
        assertEquals(1, lances.size(), "une fois finie, une nouvelle lecture repart");
        lances.poll().run();
        assertEquals("plus tard", lues.getLast());
    }

    @Test
    void uneErreurNeBloquePasLeJoueur() {
        List<String> lues = new ArrayList<>();
        Lectures lectures = new Lectures(Runnable::run, erreurs::add);
        lectures.demander(joueur, () -> {
            lectures.demander(joueur, () -> lues.add("suivante"));
            throw new IllegalStateException("base injoignable");
        });
        lectures.demander(joueur, () -> lues.add("encore après"));
        assertEquals(List.of("suivante", "encore après"), lues);
        assertEquals(1, erreurs.size());
    }

    @Test
    void jamaisDeuxALaFoisPourUnJoueur() throws Exception {
        AtomicInteger enCours = new AtomicInteger();
        AtomicInteger plusHaut = new AtomicInteger();
        AtomicInteger faites = new AtomicInteger();
        CountDownLatch derniere = new CountDownLatch(1);
        Lectures lectures = new Lectures(r -> Thread.ofVirtual().start(r), erreurs::add);
        for (int i = 1; i <= 5000; i++) {
            boolean fin = i == 5000;
            lectures.demander(joueur, () -> {
                plusHaut.accumulateAndGet(enCours.incrementAndGet(), Math::max);
                Thread.onSpinWait();
                enCours.decrementAndGet();
                faites.incrementAndGet();
                if (fin) {
                    derniere.countDown();
                }
            });
        }
        assertTrue(derniere.await(10, TimeUnit.SECONDS), "la dernière demande passe toujours");
        assertEquals(1, plusHaut.get());
        assertTrue(faites.get() <= 5000);
    }
}
