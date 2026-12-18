package com.codex.desktreadmill.transfer;

import com.codex.desktreadmill.model.DailyActivity;
import com.codex.desktreadmill.model.SessionData;
import com.codex.desktreadmill.model.SpeedSegment;
import com.google.gson.JsonSyntaxException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SessionJsonCodecTest {
    @Test
    void backupsPreserveProgressFractionsAndBreakdown() {
        SessionData session = new SessionData();
        session.id = "backup";
        session.name = "Line one\nLine two, with \"quotes\"";
        session.elapsedSeconds = 60;
        session.timerRemainderMillis = 750;
        session.stepRemainder = -0.123456789;
        session.intervalWalking = false;
        session.intervalWalkSeconds = 60;
        session.intervalBreakSeconds = 120;
        session.intervalPhaseSeconds = 12;
        session.segments.add(new SpeedSegment(3.6, 60));
        session.activityDays.add(new DailyActivity(1_800_000_000_000L, 60, 0.06, 90, 2.5));
        SessionData read = SessionJsonCodec.parseJson(SessionJsonCodec.buildJson(List.of(session))).getFirst();
        assertEquals(session.name, read.name);
        assertEquals(750, read.timerRemainderMillis);
        assertEquals(session.stepRemainder, read.stepRemainder);
        assertFalse(read.intervalWalking);
        assertEquals(12, read.intervalPhaseSeconds);
        assertEquals(120, read.intervalBreakSeconds);
        assertEquals(60, read.segments.getFirst().seconds);
        assertEquals(0.06, read.activityDays.getFirst().distanceKm);
    }

    @Test
    void foreignJsonStillFiltersUnidentifiedRowsAndRepairsNulls() {
        var read = SessionJsonCodec.parseJson("[null,{}, {\"id\":\"ok\",\"name\":null,\"segments\":null}]");
        assertEquals(1, read.size());
        assertEquals("", read.getFirst().name);
        assertTrue(read.getFirst().segments.isEmpty());
        assertTrue(SessionJsonCodec.parseJson("null").isEmpty());
        assertThrows(JsonSyntaxException.class, () -> SessionJsonCodec.parseJson("{broken"));
    }

    @Test
    void importedMetricsAndPhasesAreRepaired() {
        var row = SessionJsonCodec.parseJson("""
                [{"id":"bad","elapsedSeconds":-2,"steps":-3,"distanceKm":-1,"calories":-9,
                  "intervalWalking":false,"intervalIndex":-1,"intervalPhaseSeconds":-1,
                  "extraIntervals":"0/60","remainingSeconds":9223372036854775807}]
                """).getFirst();
        org.junit.jupiter.api.Assertions.assertTrue(row.intervalWalking);
        assertEquals(0, row.elapsedSeconds);
        assertEquals(0, row.steps);
        assertEquals(0, row.distanceKm);
        assertEquals(0, row.calories);
        assertEquals(0, row.intervalIndex);
        assertEquals("", row.extraIntervals);
        assertEquals(8640000, row.remainingSeconds);
    }

    @Test
    void extraIntervalPairsRoundTripViaBothFormats() {
        var row = new SessionData();
        row.id = "test";
        row.name = "walk";
        row.modeId = "INTERVAL";
        row.intervalWalkSeconds = row.intervalBreakSeconds = 60;
        row.extraIntervals = "5/3, 10/2";
        row.intervalIndex = 2;
        row.intervalPhaseSeconds = 100;
        var rows = java.util.List.of(row);
        var csv = SessionCsvCodec.read(SessionCsvCodec.buildCsv(rows)).sessions().getFirst();
        var json = SessionJsonCodec.parseJson(SessionJsonCodec.buildJson(rows)).getFirst();
        for (var copy : java.util.List.of(csv, json)) {
            assertEquals(row.extraIntervals, copy.extraIntervals);
            assertEquals(2, copy.intervalIndex);
            assertEquals(100, copy.intervalPhaseSeconds);
        }
    }
}
