package org.Cry_Legende.sHAuctions.network;

import com.google.gson.JsonObject;

import java.util.UUID;
import java.util.function.Consumer;

/**
 * Bus d'un serveur seul (sans SHNetwork) : personne à prévenir ailleurs, et ce serveur règle toujours les échéances.
 * Les flux de l'HDV sont ainsi les mêmes, seul ou en réseau.
 */
public final class LocalBus implements NetBus {

    @Override
    public String serverName() {
        return "local";
    }

    @Override
    public String serverOf(UUID uuid) {
        return null;
    }

    @Override
    public void publish(String channel, JsonObject message) {
        // aucun autre serveur
    }

    @Override
    public void listen(String channel, Consumer<JsonObject> handler) {
        // aucun autre serveur
    }

    @Override
    public Leader leader(String task, Runnable onAcquire, Runnable onLose) {
        return new Leader() {
            @Override
            public boolean isLeader() {
                return true;
            }

            @Override
            public void release() {
                // rien à rendre
            }
        };
    }
}
