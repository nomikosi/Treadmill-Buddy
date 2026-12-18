package com.codex.desktreadmill.ui;

import com.codex.desktreadmill.TreadmillBundle;
import com.codex.desktreadmill.TreadmillNotifications;
import com.codex.desktreadmill.engine.WorkoutEngine;
import com.codex.desktreadmill.engine.HistoryCleanup;
import com.codex.desktreadmill.model.SessionData;
import com.codex.desktreadmill.model.SessionMode;
import com.codex.desktreadmill.model.UnitSystem;
import com.codex.desktreadmill.settings.TreadmillSettings;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.actionSystem.ToggleAction;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.InputValidatorEx;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.DoubleClickListener;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.ToolbarDecorator;
import com.intellij.ui.components.JBList;
import com.intellij.ui.speedSearch.SpeedSearchSupply;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.KeyStroke;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The saved-session list with its toolbar: load, delete (single and
 * older-than-N-days bulk), import (CSV/JSON), and export (CSV/JSON/TCX).
 */
public final class SavedSessionsPanel {
    /** Durable cross-IDE history can grow into the hundreds; keep the list scannable. */
    private static final int RECENT_SESSIONS_LIMIT = 25;
    private static final DateTimeFormatter SESSION_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final Project project;
    private final TreadmillSettings settings;
    private final WorkoutEngine engine;
    private final Consumer<SessionData> onLoadSession;
    private final Supplier<UnitSystem> units;
    private final CollectionListModel<SessionData> sessionsModel = new CollectionListModel<>();
    private final JBList<SessionData> sessionsList = new JBList<>(sessionsModel);
    private final JComponent component;

    private boolean showAllSessions;

    public SavedSessionsPanel(
            Project project,
            TreadmillSettings settings,
            WorkoutEngine engine,
            Consumer<SessionData> onLoadSession,
            Supplier<UnitSystem> units,
            Disposable parentDisposable
    ) {
        this.project = project;
        this.settings = settings;
        this.engine = engine;
        this.onLoadSession = onLoadSession;
        this.units = units;
        component = build(parentDisposable);
    }

    public JComponent getComponent() {
        return component;
    }

    /** Re-renders the list from an already-sorted (newest first) session list. */
    public void refresh(List<SessionData> sessions) {
        SessionData selected = sessionsList.getSelectedValue();
        String selectedId = selected == null ? null : selected.id;
        List<SessionData> shown = showAllSessions || sessions.size() <= RECENT_SESSIONS_LIMIT
                ? sessions
                : sessions.subList(0, RECENT_SESSIONS_LIMIT);
        sessionsModel.replaceAll(shown);
        sessionsList.setToolTipText(shown.size() < sessions.size()
                ? TreadmillBundle.message("sessions.tooltip.trimmed", shown.size(), sessions.size())
                : TreadmillBundle.message("sessions.tooltip"));
        if (selectedId != null) {
            for (int i = 0; i < shown.size(); i++) {
                if (selectedId.equals(shown.get(i).id)) {
                    sessionsList.setSelectedIndex(i);
                    break;
                }
            }
        }
    }

    private JComponent build(Disposable parentDisposable) {
        sessionsList.setCellRenderer(new ColoredListCellRenderer<>() {
            @Override
            protected void customizeCellRenderer(
                    @NotNull JList<? extends SessionData> list,
                    SessionData value,
                    int index,
                    boolean selected,
                    boolean hasFocus
            ) {
                append(value.name);
                append("  " + describeSession(value), SimpleTextAttributes.GRAYED_ATTRIBUTES);
            }
        });
        sessionsList.getEmptyText().setText(TreadmillBundle.message("sessions.empty"));
        sessionsList.setVisibleRowCount(5);
        // A modest preferred width: the longest row used to set it, which made the
        // whole tool window scroll sideways. Rows still span the list's actual
        // width, and JBList shows a clipped row in full on hover.
        sessionsList.setFixedCellWidth(JBUI.scale(160));
        sessionsList.setToolTipText(TreadmillBundle.message("sessions.tooltip"));
        new DoubleClickListener() {
            @Override
            protected boolean onDoubleClick(@NotNull MouseEvent event) {
                loadSelectedSession();
                return true;
            }
        }.installOn(sessionsList);
        sessionsList.getInputMap(JComponent.WHEN_FOCUSED)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "loadSelectedSession");
        sessionsList.getActionMap().put("loadSelectedSession", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                loadSelectedSession();
            }
        });

        // The trash can deletes the highlighted session (undoable); the bulk
        // older-than cleanup lives behind the history icon so the two aren't
        // confused. Dropping the default minus button also dropped the Delete
        // key that ToolbarDecorator had bound to it, so rebind that here -
        // keymap-aware, and scoped to the panel so it doesn't outlive the list.
        DumbAwareAction deleteAction = transferAction("sessions.delete", "sessions.delete.description",
                AllIcons.Actions.GC, this::deleteSelectedSession, this::canDelete);
        deleteAction.registerCustomShortcutSet(CommonShortcuts.getDelete(), sessionsList, parentDisposable);

        return ToolbarDecorator.createDecorator(sessionsList)
                .disableAddAction()
                .disableUpDownActions()
                .disableRemoveAction()
                .addExtraAction(deleteAction)
                .addExtraAction(transferAction("sessions.export.csv.text", "sessions.export.csv.description",
                        AllIcons.ToolbarDecorator.Export, () -> SessionTransfer.exportCsv(project, settings)))
                .addExtraAction(transferAction("sessions.export.json.text", "sessions.export.json.description",
                        AllIcons.FileTypes.Json, () -> SessionTransfer.exportJson(project, settings)))
                .addExtraAction(transferAction("sessions.export.tcx.text", "sessions.export.tcx.description",
                        AllIcons.Actions.Upload, () -> SessionTransfer.exportTcx(project, sessionsList.getSelectedValue()),
                        this::hasSelection))
                .addExtraAction(transferAction("sessions.import.csv.text", "sessions.import.csv.description",
                        AllIcons.ToolbarDecorator.Import, () -> SessionTransfer.chooseImport(
                                project, settings, "csv", engine::notifySessionsChanged)))
                .addExtraAction(transferAction("sessions.import.json.text", "sessions.import.json.description",
                        AllIcons.Actions.Download, () -> SessionTransfer.chooseImport(
                                project, settings, "json", engine::notifySessionsChanged)))
                .addExtraAction(transferAction("sessions.restore.text", "sessions.restore.description",
                        AllIcons.Actions.Undo, () -> SessionTransfer.restoreBackup(
                                project, settings, engine::notifySessionsChanged)))
                .addExtraAction(transferAction("sessions.deleteOld.text", "sessions.deleteOld.description",
                        AllIcons.Vcs.History, this::deleteOldSessions))
                .addExtraAction(new ShowAllSessionsAction())
                .createPanel();
    }

    private boolean hasSelection() {
        return sessionsList.getSelectedValue() != null;
    }

    /**
     * Same guard the platform's own delete hook uses: while a speed-search
     * popup is open, Delete belongs to the search field, not to the list.
     */
    private boolean canDelete() {
        SpeedSearchSupply speedSearch = SpeedSearchSupply.getSupply(sessionsList);
        return (speedSearch == null || !speedSearch.isPopupActive()) && hasSelection();
    }

    private static DumbAwareAction transferAction(
            String textKey, String descriptionKey, Icon icon, Runnable action) {
        return transferAction(textKey, descriptionKey, icon, action, null);
    }

    /**
     * @param enabled when given, greys the button out unless it holds - custom
     *                toolbar actions are always enabled otherwise, so a click
     *                with nothing selected would silently do nothing.
     */
    private static DumbAwareAction transferAction(
            String textKey, String descriptionKey, Icon icon, Runnable action, @Nullable BooleanSupplier enabled) {
        return new DumbAwareAction(TreadmillBundle.message(textKey), TreadmillBundle.message(descriptionKey), icon) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
                action.run();
            }

            @Override
            public void update(@NotNull AnActionEvent event) {
                if (enabled != null) {
                    event.getPresentation().setEnabled(enabled.getAsBoolean());
                }
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                // update() reads the list selection, which is Swing state.
                return ActionUpdateThread.EDT;
            }
        };
    }

    private void loadSelectedSession() {
        SessionData session = sessionsList.getSelectedValue();
        if (session != null) {
            onLoadSession.accept(session);
        }
    }

    private void deleteSelectedSession() {
        SessionData session = sessionsList.getSelectedValue();
        if (session == null) {
            return;
        }
        WorkoutEngine.Deletion deletion = engine.deleteSessions(List.of(session.id));
        deletion.result().thenAcceptAsync(saved -> TreadmillNotifications.withUndo(
                project,
                TreadmillBundle.message(saved ? "notification.session.deleted"
                        : "notification.session.deleteFailed", StringUtil.escapeXmlEntities(session.name)),
                () -> engine.undoDeletion(deletion)), javax.swing.SwingUtilities::invokeLater);
    }

    private void deleteOldSessions() {
        String input = Messages.showInputDialog(project,
                TreadmillBundle.message("sessions.deleteOld.prompt"),
                TreadmillBundle.message("sessions.deleteOld.title"), null, "365", DAYS_VALIDATOR);
        if (input == null) {
            return;
        }
        int days = (int) NumericInput.parseWholeNumber(input);
        long cutoffMillis = LocalDate.now().minusDays(days).atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        engine.reloadSessions();
        SessionData current = engine.getSession();
        List<String> oldIds = HistoryCleanup.candidates(settings.getSessions(),
                current == null ? null : current.id, cutoffMillis);
        if (oldIds.isEmpty()) {
            showNothingToDelete(days);
            return;
        }
        int answer = Messages.showYesNoDialog(project,
                TreadmillBundle.message("sessions.deleteOld.confirm", oldIds.size(), days),
                TreadmillBundle.message("sessions.deleteOld.title"), Messages.getWarningIcon());
        if (answer != Messages.YES) {
            return;
        }
        // Another IDE or a nested event loop may have resumed a candidate while
        // the confirmation was open. Recheck age and protect the current clock.
        engine.reloadSessions();
        current = engine.getSession();
        List<String> stillOld = HistoryCleanup.candidates(settings.getSessions(),
                current == null ? null : current.id, cutoffMillis);
        oldIds = oldIds.stream().filter(stillOld::contains).toList();
        if (oldIds.isEmpty()) {
            showNothingToDelete(days);
            return;
        }
        int count = oldIds.size();
        WorkoutEngine.Deletion deletion = engine.deleteSessions(oldIds);
        deletion.result().thenAcceptAsync(saved -> TreadmillNotifications.withUndo(project,
                TreadmillBundle.message(saved ? "notification.sessions.deletedOld"
                        : "notification.sessions.deleteFailed", count, days),
                () -> engine.undoDeletion(deletion)), javax.swing.SwingUtilities::invokeLater);
    }

    private void showNothingToDelete(int days) {
        Messages.showInfoMessage(project,
                TreadmillBundle.message("sessions.deleteOld.none", days),
                TreadmillBundle.message("sessions.deleteOld.title"));
    }

    /** A whole number of days; the dialog explains a bad value instead of the action silently doing nothing. */
    static final InputValidatorEx DAYS_VALIDATOR = new InputValidatorEx() {
        @Override
        public boolean checkInput(@Nullable String inputString) {
            return getErrorText(inputString) == null;
        }

        @Override
        public boolean canClose(@Nullable String inputString) {
            return checkInput(inputString);
        }

        @Override
        public @Nullable String getErrorText(@Nullable String inputString) {
            long days = inputString == null ? -1 : NumericInput.parseWholeNumber(inputString);
            return days >= 1 && days <= 100_000 ? null : TreadmillBundle.message("sessions.deleteOld.invalid");
        }
    };

    private String describeSession(SessionData session) {
        UnitSystem currentUnits = units.get();
        StringBuilder text = new StringBuilder(SessionMode.fromId(session.modeId).getLabel());
        if (session.elapsedSeconds > 0) {
            TimeFormatter.DisplayTime time = TimeFormatter.displayTime(session.elapsedSeconds);
            text.append(" · ");
            if (!time.getDayPrefix().isBlank()) {
                text.append(time.getDayPrefix()).append(' ');
            }
            text.append(time.getTimeText());
            text.append(" · ").append(TreadmillBundle.message("sessions.describe.metrics",
                    String.format("%.2f", currentUnits.distanceFromKm(session.distanceKm)),
                    currentUnits.distanceUnit(),
                    String.format("%.0f", session.calories)));
        }
        if (session.createdMillis > 0) {
            text.append(" · ").append(
                    LocalDateTime.ofInstant(Instant.ofEpochMilli(session.createdMillis), ZoneId.systemDefault())
                            .format(SESSION_DATE_FORMAT));
        }
        return text.toString();
    }

    private final class ShowAllSessionsAction extends ToggleAction implements DumbAware {
        ShowAllSessionsAction() {
            super(TreadmillBundle.message("sessions.showAll.text"),
                    TreadmillBundle.message("sessions.showAll.description", RECENT_SESSIONS_LIMIT),
                    AllIcons.Actions.Show);
        }

        @Override
        public boolean isSelected(@NotNull AnActionEvent event) {
            return showAllSessions;
        }

        @Override
        public void setSelected(@NotNull AnActionEvent event, boolean selected) {
            showAllSessions = selected;
            engine.notifySessionsChanged();
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }
    }
}
