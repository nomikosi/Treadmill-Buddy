package com.codex.desktreadmill.engine;

import com.codex.desktreadmill.model.SessionData;
import com.codex.desktreadmill.settings.TreadmillSettings;

import javax.swing.SwingUtilities;
import java.util.concurrent.CompletableFuture;

/** Stages snapshots immediately and delivers write results to the UI on the EDT. */
final class SessionPersistenceCoordinator {
    private final TreadmillSettings settings;

    SessionPersistenceCoordinator(TreadmillSettings settings) {
        this.settings = settings;
    }

    CompletableFuture<Boolean> save(SessionData session, Runnable refresh) {
        var write = settings.saveSessionLater(session);
        if (write.isDone()) {
            refresh.run();
        } else {
            write.whenComplete((ok, error) -> SwingUtilities.invokeLater(refresh));
        }
        return write;
    }
}
