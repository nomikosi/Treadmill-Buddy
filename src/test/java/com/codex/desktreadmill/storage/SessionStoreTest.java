package com.codex.desktreadmill.storage;

import com.codex.desktreadmill.model.SessionData;
import com.codex.desktreadmill.model.SpeedSegment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionStoreTest {
    @TempDir
    Path tempDir;

    private SessionData session(String id, String name) {
        SessionData session = new SessionData();
        session.id = id;
        session.name = name;
        session.elapsedSeconds = 60L;
        session.distanceKm = 1.5;
        session.createdMillis = 1_000_000L;
        session.segments.add(new SpeedSegment(3.0, 60L));
        return session;
    }

    @Test
    void savedSessionsSurviveANewStoreInstance() {
        Path file = tempDir.resolve("sessions.json");
        SessionStore store = new SessionStore(file);
        store.saveSession(session("a", "Morning walk"));

        SessionStore reopened = new SessionStore(file);
        SessionData read = reopened.findSession("a");
        assertNotNull(read);
        assertEquals("Morning walk", read.name);
        assertEquals(1.5, read.distanceKm, 0.0001);
        assertEquals(1, read.segments.size());
        assertEquals(60L, read.segments.get(0).seconds);
    }

    @Test
    void deleteRemovesSessionFromDisk() {
        Path file = tempDir.resolve("sessions.json");
        SessionStore store = new SessionStore(file);
        store.saveSession(session("a", "One"));
        store.saveSession(session("b", "Two"));
        store.deleteSession("a");

        SessionStore reopened = new SessionStore(file);
        assertNull(reopened.findSession("a"));
        assertNotNull(reopened.findSession("b"));
    }

    @Test
    void saveWithExistingIdReplacesInsteadOfDuplicating() {
        SessionStore store = new SessionStore(tempDir.resolve("sessions.json"));
        store.saveSession(session("a", "Before"));
        store.saveSession(session("a", "After"));
        assertEquals(1, store.getSessions().size());
        assertEquals("After", store.findSession("a").name);
    }

    @Test
    void migrateAddsOnlyUnknownSessions() {
        SessionStore store = new SessionStore(tempDir.resolve("sessions.json"));
        store.saveSession(session("a", "Existing"));
        store.migrate(List.of(session("a", "Legacy duplicate"), session("b", "Legacy new")));
        assertEquals(2, store.getSessions().size());
        assertEquals("Existing", store.findSession("a").name);
        assertEquals("Legacy new", store.findSession("b").name);
    }

    @Test
    void sessionsWrittenByAnotherStoreAreMergedOnWrite() {
        Path file = tempDir.resolve("sessions.json");
        SessionStore first = new SessionStore(file);
        first.saveSession(session("a", "From first IDE"));

        // Simulates a second IDE that loaded earlier and now saves its own session.
        SessionStore second = new SessionStore(file);
        second.getSessions();
        first.saveSession(session("b", "Also from first"));
        second.saveSession(session("c", "From second IDE"));

        SessionStore reopened = new SessionStore(file);
        assertEquals(3, reopened.getSessions().size());
    }

    @Test
    void reloadPicksUpSessionsWrittenByAnotherStore() {
        Path file = tempDir.resolve("sessions.json");
        SessionStore first = new SessionStore(file);
        first.saveSession(session("a", "Mine"));

        SessionStore second = new SessionStore(file);
        second.getSessions();
        first.saveSession(session("b", "Written elsewhere"));

        assertNull(second.findSession("b"));
        second.reload();
        assertNotNull(second.findSession("b"));
    }

    @Test
    void reloadDoesNotResurrectLocallyDeletedSessions() {
        Path file = tempDir.resolve("sessions.json");
        SessionStore store = new SessionStore(file);
        store.saveSession(session("a", "Doomed"));
        store.deleteSession("a");
        store.reload();
        assertNull(store.findSession("a"));
    }

    @Test
    void migrateReportsFailureWhenTheStoreIsUnwritable() throws IOException {
        // The store path's parent is a regular file, so createDirectories fails
        // and nothing can ever reach disk.
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "not a directory");
        SessionStore store = new SessionStore(blocker.resolve("sessions.json"));

        assertFalse(store.migrate(List.of(session("a", "Legacy"))),
                "a migration that never reached disk must say so - the caller keeps the XML copy");
        // The sessions are still usable in memory for this run.
        assertNotNull(store.findSession("a"));
    }

    @Test
    void migrateWithNothingToAddSucceeds() {
        SessionStore store = new SessionStore(tempDir.resolve("sessions.json"));
        assertTrue(store.migrate(List.of()), "an empty migration has nothing to lose");
    }

    @Test
    void writeFailureCallbackFiresWhenSavesCannotReachDisk() throws IOException {
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "not a directory");
        SessionStore store = new SessionStore(blocker.resolve("sessions.json"));
        List<SessionStore.WriteFailure> failures = new ArrayList<>();
        store.onWriteFailure(failures::add);

        store.saveSession(session("a", "Doomed walk"));
        assertEquals(List.of(SessionStore.WriteFailure.IO_ERROR), failures,
                "a save that stayed in memory only must be reported at once");
    }

    @Test
    void batchSaveWritesAllSessionsAndReplacesById() {
        Path file = tempDir.resolve("sessions.json");
        SessionStore store = new SessionStore(file);
        store.saveSession(session("a", "Before"));
        store.saveSessions(List.of(session("a", "After"), session("b", "New"), session("c", "Also new")));

        SessionStore reopened = new SessionStore(file);
        assertEquals(3, reopened.getSessions().size());
        assertEquals("After", reopened.findSession("a").name);
        assertNotNull(reopened.findSession("c"));
    }

    @Test
    void writeStillMergesOtherIdesSessionsWhenTheFileChangedOnDisk() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        SessionStore store = new SessionStore(file);
        store.saveSession(session("a", "Mine"));

        // Another IDE writes; make sure the timestamp actually differs even on
        // coarse filesystem clocks.
        SessionStore other = new SessionStore(file);
        other.saveSession(session("b", "Theirs"));
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(
                Files.getLastModifiedTime(file).toMillis() + 5_000));

        // The next write must notice the change and keep "b".
        store.saveSession(session("c", "Mine too"));
        SessionStore reopened = new SessionStore(file);
        assertEquals(3, reopened.getSessions().size());
        assertNotNull(reopened.findSession("b"), "the other IDE's session must survive our write");
    }

    @Test
    void anUnparseableFileIsMovedAsideNotOverwritten() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        Files.writeString(file, "this is not json{{{");
        SessionStore store = new SessionStore(file);
        assertTrue(store.getSessions().isEmpty());
        assertTrue(store.saveSession(session("a", "Fresh")));

        assertEquals(1, new SessionStore(file).getSessions().size());
        try (var siblings = Files.list(tempDir)) {
            assertTrue(siblings.anyMatch(path -> path.getFileName().toString().startsWith("sessions.json.corrupt-")),
                    "the unreadable history must be kept for the user to recover, not overwritten");
        }
    }

    @Test
    void aFileThatTurnsUnreadableDoesNotEmptyTheHistoryInMemory() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        SessionStore store = new SessionStore(file);
        store.saveSession(walked("a", 60L));
        store.saveSession(walked("b", 60L));

        Files.writeString(file, "{{{ truncated by a crash");
        touchLater(file);

        assertTrue(store.reload(), "the file changed, so the reload does look at it");
        assertEquals(2, store.getSessions().size(), "an unreadable file must not read as 'everything was deleted'");
        assertTrue(store.saveSession(walked("c", 60L)));
        assertEquals(3, new SessionStore(file).getSessions().size());
    }

    @Test
    void aDeleteInAnotherIdeIsPickedUpOnReload() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        SessionStore first = new SessionStore(file);
        first.saveSession(walked("a", 60L));
        first.saveSession(walked("b", 60L));
        SessionStore second = new SessionStore(file);
        second.getSessions();

        first.deleteSession("b");
        touchLater(file);

        assertTrue(second.reload());
        assertNull(second.findSession("b"), "a session deleted elsewhere must not linger here");
        assertNotNull(second.findSession("a"));
    }

    @Test
    void writeDoesNotResurrectASessionDeletedInAnotherIde() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        SessionStore first = new SessionStore(file);
        first.saveSession(walked("a", 60L));
        first.saveSession(walked("b", 60L));
        SessionStore second = new SessionStore(file);
        second.getSessions();

        first.deleteSession("b");
        touchLater(file);

        // This store still holds "b" from its last read; writing that copy
        // back used to undo the other IDE's delete.
        second.saveSession(walked("c", 60L));
        SessionStore reopened = new SessionStore(file);
        assertNull(reopened.findSession("b"));
        assertNotNull(reopened.findSession("a"));
        assertNotNull(reopened.findSession("c"));
    }

    @Test
    void duplicateIdsInTheFileCollapseToTheLastOne() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        Files.writeString(file, "[{\"id\":\"a\",\"name\":\"first\",\"elapsedSeconds\":60},"
                + "{\"id\":\"a\",\"name\":\"second\",\"elapsedSeconds\":120}]");
        SessionStore store = new SessionStore(file);
        assertEquals(1, store.getSessions().size());
        assertEquals("second", store.findSession("a").name);
    }

    @Test
    void nonFiniteNumbersNeverReachTheFile() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        SessionStore store = new SessionStore(file);
        SessionData poisoned = walked("a", 60L);
        poisoned.speedKmh = Double.NaN;
        poisoned.distanceKm = Double.POSITIVE_INFINITY;

        // Gson refuses NaN and infinity; unsanitized, every later write would fail.
        assertTrue(store.saveSession(poisoned));
        SessionData read = new SessionStore(file).findSession("a");
        assertEquals(3.0, read.speedKmh, 0.0);
        assertEquals(0.0, read.distanceKm, 0.0);
    }

    @Test
    void aSecondMigrationAttemptStillReportsFailureUntilTheWriteSucceeds() throws IOException {
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "not a directory");
        SessionStore store = new SessionStore(blocker.resolve("sessions.json"));
        List<SessionData> legacy = List.of(session("a", "Legacy"));

        assertFalse(store.migrate(legacy));
        // The sessions sit in memory from the first attempt; that is not the
        // same as being on disk, and reporting success here would let the
        // caller drop the only durable copy.
        assertFalse(store.migrate(legacy));
    }

    @Test
    void concurrentWritersFromTwoStoresLoseNothing() throws Exception {
        Path file = tempDir.resolve("sessions.json");
        SessionStore first = new SessionStore(file);
        SessionStore second = new SessionStore(file);
        int perWriter = 15;
        Thread a = new Thread(() -> {
            for (int i = 0; i < perWriter; i++) {
                first.saveSession(walked("a" + i, 60L));
            }
        });
        Thread b = new Thread(() -> {
            for (int i = 0; i < perWriter; i++) {
                second.saveSession(walked("b" + i, 60L));
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
        // Contention now returns a pending write instead of waiting or writing
        // unlocked. Production retries in the background; flush deterministically here.
        assertTrue(first.flushPendingWrites());
        assertTrue(second.flushPendingWrites());

        assertEquals(2 * perWriter, new SessionStore(file).getSessions().size(),
                "each write merges the other writer's sessions under the lock");
    }

    /** Pushes the file's timestamp forward so a change registers even on coarse filesystem clocks. */
    private static void touchLater(Path file) throws IOException {
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(
                Files.getLastModifiedTime(file).toMillis() + 5_000));
    }

    private static SessionData walked(String id, long elapsedSeconds) {
        SessionData session = new SessionData();
        session.id = id;
        session.name = "Walk " + id;
        session.elapsedSeconds = elapsedSeconds;
        session.createdMillis = 1_000_000L;
        return session;
    }

    @Test
    void reloadRefreshesASessionAnotherStoreExtended() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        SessionStore first = new SessionStore(file);
        first.saveSession(walked("a", 60L));
        SessionStore second = new SessionStore(file);
        second.getSessions();

        // The walk is resumed and extended in the other IDE.
        first.saveSession(walked("a", 600L));
        touchLater(file);

        assertTrue(second.reload(), "a changed file must be reported");
        assertEquals(600L, second.findSession("a").elapsedSeconds,
                "the focus refresh must show the extended walk, not the stale copy");
    }

    @Test
    void reloadReportsNothingWhenTheFileDidNotChange() {
        SessionStore store = new SessionStore(tempDir.resolve("sessions.json"));
        store.saveSession(walked("a", 60L));
        assertFalse(store.reload(), "an unchanged file must not trigger a re-render");
    }

    @Test
    void writeKeepsTheNewerCopyOfASessionItDidNotTouch() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        SessionStore first = new SessionStore(file);
        first.saveSession(walked("a", 60L));
        SessionStore second = new SessionStore(file);
        second.getSessions();

        first.saveSession(walked("a", 600L));
        touchLater(file);

        // Saving something else here used to write the stale 60-second copy
        // of "a" back over the other IDE's 600 seconds.
        second.saveSession(walked("b", 30L));
        assertEquals(600L, new SessionStore(file).findSession("a").elapsedSeconds);
    }

    @Test
    void theSessionBeingSavedWinsOverTheDiskCopy() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        SessionStore first = new SessionStore(file);
        first.saveSession(walked("a", 60L));
        SessionStore second = new SessionStore(file);
        second.getSessions();

        first.saveSession(walked("a", 600L));
        touchLater(file);

        // This store is actively saving "a": its copy is the in-flight one.
        second.saveSession(walked("a", 120L));
        assertEquals(120L, new SessionStore(file).findSession("a").elapsedSeconds);
    }

    @Test
    void aLeftoverTempFileFromAnotherProcessIsLeftAlone() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        Path foreignTemp = tempDir.resolve("sessions.json.tmp");
        Files.writeString(foreignTemp, "another IDE is still writing this");

        SessionStore store = new SessionStore(file);
        store.saveSession(walked("a", 60L));

        assertEquals("another IDE is still writing this", Files.readString(foreignTemp),
                "each writer must stage in its own temp file");
        assertEquals(1, new SessionStore(file).getSessions().size());
    }

    @Test
    void nullFieldsInTheFileAreRepairedOnRead() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        Files.writeString(file, "[{\"id\":\"a\",\"name\":null,\"modeId\":null,\"segments\":[null],\"elapsedSeconds\":60}]");

        SessionData read = new SessionStore(file).findSession("a");
        assertNotNull(read);
        assertEquals("", read.name, "a null name would take down CSV export and the list renderer");
        assertEquals("MARATHON", read.modeId);
        assertTrue(read.segments.isEmpty());
    }

    @Test
    void emptyOrNullHistoryPreservesMemoryAndIsQuarantined() throws IOException {
        for (String invalid : List.of("", "   ", "null")) {
            Path dir = Files.createTempDirectory(tempDir, "truncated");
            Path file = dir.resolve("sessions.json");
            try (SessionStore store = new SessionStore(file)) {
                assertTrue(store.saveSession(session("a", "One")));
                Files.writeString(file, invalid);
                assertTrue(store.reload());
                assertNotNull(store.findSession("a"));
                assertTrue(store.saveSession(session("b", "Two")));
                try (var files = Files.list(dir)) {
                    Path aside = files.filter(path -> path.getFileName().toString().startsWith("sessions.json.corrupt-"))
                            .findFirst().orElseThrow();
                    assertEquals(invalid, Files.readString(aside));
                }
                assertEquals(2, new SessionStore(file).getSessions().size());
                Files.writeString(file, "[]");
                assertTrue(store.reload());
                assertTrue(store.getSessions().isEmpty());
            }
        }
    }

    @Test
    void backupsArePreviousVersionsWithBoundedRetention() throws IOException {
        Path file = tempDir.resolve("sessions.json");
        try (SessionStore store = new SessionStore(file)) {
            store.setBackupCount(2);
            for (int i = 0; i < 5; i++) assertTrue(store.saveSession(session("a", "v" + i)));
            try (var paths = Files.list(store.backupDirectory())) {
                assertEquals(List.of("v2", "v3"), paths.map(path -> new SessionStore(path).findSession("a").name)
                        .sorted().toList());
            }
            store.setBackupCount(0);
            assertTrue(store.saveSession(session("a", "last")));
            try (var paths = Files.list(store.backupDirectory())) {
                assertEquals(2, paths.count());
            }
        }
    }

    @Test
    void asyncDeleteAndRestoreAreVisibleBeforeWriterRuns() throws Exception {
        var executor = new java.util.concurrent.ScheduledThreadPoolExecutor(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        executor.submit(() -> { release.await(); return null; });
        try (SessionStore store = new SessionStore(tempDir.resolve("sessions.json"), executor)) {
            var save = store.saveSessionsLater(List.of(session("a", "walk"), session("b", "walk")));
            assertNotNull(store.findSession("a"));
            var delete = store.deleteSessionsLater(List.of("a"));
            assertNull(store.findSession("a"));
            assertFalse(delete.isDone());
            release.countDown();
            assertTrue(delete.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(save.join());
            assertEquals(1, new SessionStore(tempDir.resolve("sessions.json")).getSessions().size());
        } finally {
            release.countDown();
        }
    }

    @Test
    void importDoesNotReplaceNewerProgressSavedAfterPreview() {
        Path file = tempDir.resolve("sessions.json");
        try (SessionStore preview = new SessionStore(file); SessionStore other = new SessionStore(file)) {
            assertTrue(preview.getSessions().isEmpty());
            assertTrue(other.saveSession(session("a", "newer")));
            assertTrue(preview.importMissing(List.of(session("a", "older"), session("b", "missing"))).join());
            assertEquals("newer", preview.findSession("a").name);
            assertEquals("missing", preview.findSession("b").name);
            other.reload();
            assertEquals("newer", other.findSession("a").name);
        }
    }
}
