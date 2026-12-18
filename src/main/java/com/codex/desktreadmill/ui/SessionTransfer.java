package com.codex.desktreadmill.ui;

import com.codex.desktreadmill.TreadmillBundle;
import com.codex.desktreadmill.TreadmillNotifications;
import com.codex.desktreadmill.model.SessionData;
import com.codex.desktreadmill.settings.TreadmillSettings;
import com.codex.desktreadmill.transfer.SessionCsvCodec;
import com.codex.desktreadmill.transfer.SessionImport;
import com.codex.desktreadmill.transfer.SessionJsonCodec;
import com.codex.desktreadmill.transfer.SessionTcxCodec;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileWrapper;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.Nullable;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * The file dialogs and notifications around session import and export: CSV
 * and JSON both ways, and TCX out (per session) so a walk can be imported into
 * Garmin Connect, Strava, and similar fitness services. The formats and the
 * import matching live in the {@code transfer} package.
 */
public final class SessionTransfer {
    private SessionTransfer() {
    }

    public static void exportCsv(@Nullable Project project, TreadmillSettings settings) {
        List<SessionData> sessions = settings.getSessions();
        if (notifyIfEmpty(project, sessions)) {
            return;
        }
        VirtualFileWrapper wrapper = pickSaveFile(project, TreadmillBundle.message("transfer.export.title"),
                TreadmillBundle.message("transfer.export.csv.description"), "csv", "treadmill-sessions.csv");
        if (wrapper == null) {
            return;
        }
        writeFile(project, wrapper, () -> SessionCsvCodec.buildCsv(sessions), sessions.size());
    }

    public static void exportJson(@Nullable Project project, TreadmillSettings settings) {
        List<SessionData> sessions = settings.getSessions();
        if (notifyIfEmpty(project, sessions)) {
            return;
        }
        VirtualFileWrapper wrapper = pickSaveFile(project, TreadmillBundle.message("transfer.export.title"),
                TreadmillBundle.message("transfer.export.json.description"), "json", "treadmill-sessions.json");
        if (wrapper == null) {
            return;
        }
        writeFile(project, wrapper, () -> SessionJsonCodec.buildJson(sessions), sessions.size());
    }

    public static void exportTcx(@Nullable Project project, @Nullable SessionData session) {
        if (session == null || session.elapsedSeconds == 0 || session.createdMillis <= 0) {
            Messages.showInfoMessage(project,
                    TreadmillBundle.message("transfer.export.tcx.noSelection"),
                    TreadmillBundle.message("transfer.export.tcx.dialogTitle"));
            return;
        }
        VirtualFileWrapper wrapper = pickSaveFile(project, TreadmillBundle.message("transfer.export.tcx.title"),
                TreadmillBundle.message("transfer.export.tcx.description"),
                "tcx", safeFileName(session.name) + ".tcx");
        if (wrapper == null) {
            return;
        }
        writeFile(project, wrapper, () -> SessionTcxCodec.buildTcx(session), 1);
    }

    public static void chooseImport(Project project, TreadmillSettings settings, String format, Runnable refresh) {
        VirtualFile file = FileChooser.chooseFile(
                FileChooserDescriptorFactory.createSingleFileDescriptor(format)
                        .withTitle(TreadmillBundle.message("transfer.import.title"))
                        .withDescription(TreadmillBundle.message("transfer.import." + format + ".description")),
                project, null);
        if (file != null) preview(project, settings, file.toNioPath(), format, refresh);
    }

    private record Backup(Path path, String label) {
        static Backup describe(Path path) {
            var date = java.time.Instant.ofEpochMilli(path.toFile().lastModified()).atZone(java.time.ZoneId.systemDefault());
            String timestamp = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").format(date);
            return new Backup(path, timestamp + "  (" + Math.ceilDiv(path.toFile().length(), 1024L) + " KB)");
        }
    }

    public static void restoreBackup(Project project, TreadmillSettings settings, Runnable refresh) {
        Path directory = settings.backupDirectory();
        CompletableFuture.supplyAsync(() -> {
            if (!Files.isDirectory(directory)) return List.<Backup>of();
            try (var files = Files.list(directory)) {
                return files.filter(p -> p.getFileName().toString().endsWith(".json"))
                        .sorted(java.util.Comparator.reverseOrder()).map(Backup::describe).toList();
            } catch (IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }, AppExecutorUtil.getAppExecutorService()).whenCompleteAsync((paths, error) -> {
            if (project.isDisposed()) return;
            String title = TreadmillBundle.message("sessions.restore.text");
            if (error != null) {
                Messages.showErrorDialog(project, error.getMessage(), title);
            } else if (paths.isEmpty()) {
                Messages.showInfoMessage(project, TreadmillBundle.message("restore.none"), title);
            } else {
                String[] choices = paths.stream().map(Backup::label).toArray(String[]::new);
                ComboBox<String> versions = new ComboBox<>(choices, com.intellij.util.ui.JBUI.scale(330));
                DialogWrapper chooser = new DialogWrapper(project) {
                    {
                        setTitle(title);
                        init();
                    }

                    @Override
                    protected javax.swing.JComponent createCenterPanel() {
                        return com.intellij.util.ui.FormBuilder.createFormBuilder()
                                .addComponent(new javax.swing.JLabel(TreadmillBundle.message("restore.prompt")))
                                .addComponent(versions).getPanel();
                    }
                };
                if (chooser.showAndGet()) preview(project, settings, paths.get(versions.getSelectedIndex()).path(), "json", refresh);
            }
        }, SwingUtilities::invokeLater);
    }

    private record Preview(List<SessionData> rows, int duplicates, int skipped, String problem) {}

    private static void preview(Project project, TreadmillSettings settings, Path path, String format, Runnable refresh) {
        var profile = settings.getProfile().copy();
        CompletableFuture.supplyAsync(() -> {
            try {
                var parsed = format.equals("csv")
                        ? SessionCsvCodec.read(SessionCsvCodec.decode(Files.readAllBytes(path)))
                        : SessionJsonCodec.readBackup(Files.readString(path));
                var rows = SessionImport.selectNewSessions(parsed.sessions(), settings.getSessions());
                rows.forEach(row -> SessionImport.rehydrateAfterImport(row, profile));
                return new Preview(rows, parsed.sessions().size() - rows.size(), parsed.skippedRows(), parsed.firstProblem());
            } catch (IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }, AppExecutorUtil.getAppExecutorService()).whenCompleteAsync((preview, error) -> {
            if (project.isDisposed()) return;
            if (error != null) {
                Throwable cause = error.getCause() == null ? error : error.getCause();
                String message = cause instanceof SessionCsvCodec.NotAnExportException
                        ? TreadmillBundle.message("transfer.import.csv.notExport")
                        : TreadmillBundle.message("transfer.import." + format + ".error", cause.getMessage());
                Messages.showErrorDialog(project, message, TreadmillBundle.message("transfer.import.errorTitle"));
                return;
            }
            String title = TreadmillBundle.message("transfer.import.title");
            String summary = TreadmillBundle.message("transfer.preview", preview.rows.size(),
                    preview.duplicates, preview.skipped);
            if (preview.problem != null) summary += "\n" + preview.problem;
            if (preview.rows.isEmpty()) {
                Messages.showInfoMessage(project, summary, title);
                return;
            }
            for (SessionData row : preview.rows.stream().limit(5).toList()) {
                summary += "\n  " + row.name.replaceAll("[\\r\\n]", " ").substring(0, Math.min(60, row.name.length()));
            }
            if (Messages.showOkCancelDialog(project, summary, title, TreadmillBundle.message("transfer.confirm"),
                    Messages.getCancelButton(), Messages.getQuestionIcon()) != Messages.OK) return;
            // Another window may have imported or recorded a walk during the preview.
            var rows = SessionImport.selectNewSessions(preview.rows, settings.getSessions());
            settings.importMissing(rows).thenAcceptAsync(saved -> {
                if (project.isDisposed()) return;
                refresh.run();
                String message = TreadmillBundle.message(saved ? "notification.import.done" : "notification.import.failed",
                        rows.size());
                if (preview.skipped > 0) {
                    message += " " + TreadmillBundle.message("notification.import.skipped", preview.skipped,
                            StringUtil.escapeXmlEntities(String.valueOf(preview.problem)));
                }
                TreadmillNotifications.info(project, TreadmillBundle.message("notification.title"), message);
            }, SwingUtilities::invokeLater);
        }, SwingUtilities::invokeLater);
    }

    private static boolean notifyIfEmpty(@Nullable Project project, List<SessionData> sessions) {
        if (!sessions.isEmpty()) {
            return false;
        }
        TreadmillNotifications.info(project,
                TreadmillBundle.message("notification.title"),
                TreadmillBundle.message("notification.export.none"));
        return true;
    }

    private static @Nullable VirtualFileWrapper pickSaveFile(
            @Nullable Project project, String title, String description, String extension, String defaultName) {
        FileSaverDescriptor descriptor = createSaveDescriptor(title, description);
        descriptor.withExtensionFilter(extension);
        return FileChooserFactory.getInstance()
                .createSaveFileDialog(descriptor, project)
                .save((VirtualFile) null, defaultName);
    }

    private static void writeFile(@Nullable Project project, VirtualFileWrapper wrapper,
                                  Supplier<String> content, int count) {
        Path destination = wrapper.getFile().toPath();
        CompletableFuture.runAsync(() -> {
            try {
                Files.writeString(destination, content.get());
            } catch (IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }, AppExecutorUtil.getAppExecutorService()).whenCompleteAsync((unused, error) -> {
            if (project != null && project.isDisposed()) return;
            if (error == null) {
                TreadmillNotifications.info(project, TreadmillBundle.message("notification.title"),
                        TreadmillBundle.message("notification.export.done", count, destination.getFileName()));
            } else {
                Messages.showErrorDialog(project, TreadmillBundle.message("transfer.write.error", error.getMessage()),
                        TreadmillBundle.message("notification.title"));
            }
        }, SwingUtilities::invokeLater);
    }

    /**
     * 2024.3 ships only the varargs FileSaverDescriptor constructor, which 2025.1+
     * deprecates in favor of the two-arg one that 2024.3 lacks. A direct call to
     * either breaks one side (deprecation warning vs. NoSuchMethodError), so pick
     * the constructor reflectively at runtime.
     */
    private static FileSaverDescriptor createSaveDescriptor(String title, String description) {
        try {
            try {
                return FileSaverDescriptor.class
                        .getConstructor(String.class, String.class)
                        .newInstance(title, description);
            } catch (NoSuchMethodException onlyVarargsAvailable) {
                return FileSaverDescriptor.class
                        .getConstructor(String.class, String.class, String[].class)
                        .newInstance(title, description, new String[0]);
            }
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("No usable FileSaverDescriptor constructor", exception);
        }
    }

    private static String safeFileName(String name) {
        String safe = name.replaceAll("[^\\w\\-. ]", "_").trim();
        return safe.isBlank() ? "treadmill-session" : safe;
    }
}
