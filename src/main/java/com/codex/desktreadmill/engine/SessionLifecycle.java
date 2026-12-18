package com.codex.desktreadmill.engine;

import com.codex.desktreadmill.model.SessionData;
import com.codex.desktreadmill.model.UserProfile;
import com.codex.desktreadmill.model.SessionMode;

final class SessionLifecycle {
    private SessionLifecycle() {}

    static boolean canRun(SessionData session, UserProfile profile) {
        if (session.completed || session.elapsedSeconds == Long.MAX_VALUE) return false;
        WorkoutInputs inputs = WorkoutInputs.fromSession(session);
        for (WorkoutInputs.Field field : WorkoutInputs.Field.values()) {
            // Historical files can have second-resolution blocks.
            if (field == WorkoutInputs.Field.WALK || field == WorkoutInputs.Field.BREAK) {
                if (inputs.mode() == SessionMode.INTERVAL) {
                    long seconds = field == WorkoutInputs.Field.WALK
                            ? session.intervalWalkSeconds : session.intervalBreakSeconds;
                    if (seconds <= 0 || seconds > 43200) return false;
                }
            } else if (!inputs.valid(field, profile)) return false;
        }
        return true;
    }

    static void resetProgress(SessionData session, UserProfile profile) {
        session.resetProgress();
        WorkoutMath.recalcRemaining(session, profile);
    }
}
