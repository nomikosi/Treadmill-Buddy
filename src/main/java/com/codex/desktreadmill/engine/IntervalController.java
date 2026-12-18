package com.codex.desktreadmill.engine;

import com.codex.desktreadmill.model.SessionData;

/** The standard pair comes first, followed by optional walk/rest pairs in minutes. */
public final class IntervalController {
    private IntervalController() {}

    public static boolean valid(String sequence) {
        if (sequence == null || sequence.length() > 512) return false;
        if (sequence.isBlank()) return true;
        for (String pair : sequence.split(",", -1)) {
            String[] parts = pair.split("/", -1);
            if (parts.length != 2) return false;
            for (String part : parts) {
                String value = part.trim();
                if (!value.matches("[0-9]{1,3}")) return false;
                int minutes = Integer.parseInt(value);
                if (minutes < 1 || minutes > 720) return false;
            }
        }
        return true;
    }

    public static int pairs(SessionData s) {
        return s.extraIntervals.isBlank() ? 1 : 2 + (int) s.extraIntervals.chars().filter(c -> c == ',').count();
    }

    public static long duration(SessionData s) {
        return duration(s, s.intervalWalking);
    }

    public static long duration(SessionData s, boolean walking) {
        if (s.intervalIndex == 0) return walking ? s.intervalWalkSeconds : s.intervalBreakSeconds;
        String pair = s.extraIntervals.split(",")[s.intervalIndex - 1];
        return Long.parseLong(pair.split("/")[walking ? 0 : 1].trim()) * 60;
    }

    static boolean advance(SessionData s) {
        s.intervalPhaseSeconds++;
        if (!WorkoutMath.hasIntervalBlocks(s) || s.intervalPhaseSeconds < duration(s)) return false;
        s.intervalWalking = !s.intervalWalking;
        if (s.intervalWalking) s.intervalIndex = (s.intervalIndex + 1) % pairs(s);
        s.intervalPhaseSeconds = 0;
        return true;
    }
}
