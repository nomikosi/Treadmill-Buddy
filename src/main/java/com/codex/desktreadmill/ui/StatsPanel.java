package com.codex.desktreadmill.ui;

import com.codex.desktreadmill.TreadmillBundle;
import com.codex.desktreadmill.engine.SessionStats;
import com.codex.desktreadmill.model.GoalType;
import com.codex.desktreadmill.model.SessionData;
import com.codex.desktreadmill.model.UnitSystem;
import com.codex.desktreadmill.settings.TreadmillSettings;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingConstants;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * The aggregate view under the metric tiles: goal progress bars, the 14-day
 * chart, the activity heatmap, the totals/streak line, and the session status.
 */
public final class StatsPanel extends JPanel {
    private final TreadmillSettings settings;
    private final DailyDistanceChart dailyChart = new DailyDistanceChart();
    private final ActivityHeatmap heatmap = new ActivityHeatmap();
    private final GoalMeter dailyGoal = new GoalMeter();
    private final GoalMeter weeklyGoal = new GoalMeter();
    private final JBLabel calendar = new JBLabel();
    private final JBLabel warning = new JBLabel(TreadmillBundle.message("status.writeFailed"));
    private final javax.swing.Timer monitor = new javax.swing.Timer(1000,
            event -> refreshWarning());
    private final JBLabel statsLabel = new JBLabel();
    private final JBLabel statusLabel = new JBLabel(TreadmillBundle.message("status.ready"));

    public StatsPanel(TreadmillSettings settings) {
        this.settings = settings;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        statsLabel.setHorizontalAlignment(SwingConstants.CENTER);
        statsLabel.setFont(JBUI.Fonts.smallFont());
        statsLabel.setForeground(UIUtil.getContextHelpForeground());
        statusLabel.setHorizontalAlignment(SwingConstants.CENTER);
        dailyChart.setToolTipText(TreadmillBundle.message("panel.chart.tooltip"));
        dailyChart.setAlignmentX(CENTER_ALIGNMENT);
        heatmap.setAlignmentX(CENTER_ALIGNMENT);
        heatmap.setVisible(false);
        statsLabel.setAlignmentX(CENTER_ALIGNMENT);
        statusLabel.setAlignmentX(CENTER_ALIGNMENT);
        add(dailyGoal);
        add(Box.createVerticalStrut(4));
        add(weeklyGoal);
        add(Box.createVerticalStrut(4));
        add(dailyChart);
        add(Box.createVerticalStrut(4));
        add(heatmap);
        add(Box.createVerticalStrut(2));
        add(statsLabel);
        calendar.setHorizontalAlignment(SwingConstants.CENTER);
        calendar.setAlignmentX(CENTER_ALIGNMENT);
        calendar.setFont(JBUI.Fonts.smallFont());
        add(calendar);
        add(statusLabel);
        warning.setAlignmentX(CENTER_ALIGNMENT);
        warning.setForeground(com.intellij.ui.JBColor.RED);
        warning.setVisible(false);
        add(warning);
    }

    private void refreshWarning() {
        warning.setVisible(settings.hasWriteFailure());
    }

    @Override
    public void addNotify() {
        super.addNotify();
        refreshWarning();
        monitor.start();
    }

    @Override
    public void removeNotify() {
        monitor.stop();
        super.removeNotify();
    }

    /** The "Running - session name" line under the stats. */
    public void setStatus(String text) {
        statusLabel.setText(text);
    }

    /** Recomputes everything from an already-sorted full session history. */
    public void update(List<SessionData> sessions, UnitSystem currentUnits) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate todayDate = LocalDate.now(zone);
        long startOfToday = todayDate.atStartOfDay(zone).toInstant().toEpochMilli();
        long startOfWeek = todayDate.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli();
        long tomorrow = todayDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        SessionStats.Totals today = SessionStats.totalsBetween(sessions, startOfToday, tomorrow);
        SessionStats.Totals week = SessionStats.totalsBetween(sessions, startOfWeek, tomorrow);
        SessionStats.Totals allTime = SessionStats.totalsSince(sessions, 0L);
        double[] daily = SessionStats.dailyDistanceKm(sessions, todayDate, zone, 14);
        dailyChart.setData(daily);
        int walkingDays = 0;
        for (double km : daily) {
            if (km > 0) {
                walkingDays++;
            }
        }
        // A single bar reads as a stray box, and today's numbers are already in the stats line.
        dailyChart.setVisible(walkingDays >= 2);

        Map<Long, Double> kmByDay = SessionStats.distanceByEpochDay(sessions, zone);
        heatmap.setData(kmByDay, todayDate, currentUnits.distanceUnit(), currentUnits.distanceFromKm(1.0));
        // Count walking days inside the grid's window, not across all history:
        // a user back from a long break has plenty of old days but an all-empty
        // grid, and hiding it then is exactly right - showing it is not.
        long firstVisible = ActivityHeatmap.firstVisibleDay(todayDate).toEpochDay();
        long visibleWalkingDays = kmByDay.keySet().stream().filter(day -> day >= firstVisible).count();
        heatmap.setVisible(visibleWalkingDays >= 5);

        int streak = SessionStats.streakDays(sessions, todayDate, zone, settings.getStreakRestDaysPerWeek());
        int milestone = SessionStats.nextMilestone(streak);
        boolean reached = streak > 0 && SessionStats.nextMilestone(streak - 1) == streak;
        String streakText = streak > 0 ? SEPARATOR + TreadmillBundle.message(
                reached ? "stats.milestone" : "stats.progress", streak, milestone) : "";
        SessionStats.Totals calendarWeek = SessionStats.totalsBetween(sessions,
                todayDate.with(DayOfWeek.MONDAY).atStartOfDay(zone).toInstant().toEpochMilli(), tomorrow);
        SessionStats.Totals month = SessionStats.totalsBetween(sessions,
                todayDate.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli(), tomorrow);
        calendar.setText(twoLines(summary("stats.calendarWeek", calendarWeek, currentUnits),
                summary("stats.month", month, currentUnits)));
        // Late in the day with no walking yet, a live streak is one quiet
        // evening away from resetting - worth a nudge.
        int riskHour = settings.getStreakRiskHour();
        if (riskHour > 0 && streak >= 2 && today.distanceKm == 0.0 && LocalTime.now().getHour() >= riskHour) {
            streakText += TreadmillBundle.message("panel.streak.atRisk");
        }
        String unit = currentUnits.distanceUnit();
        // Two lines: on one, the totals and streak ran wider than a typical tool
        // window and made the whole panel scroll sideways.
        statsLabel.setText(twoLines(
                TreadmillBundle.message("stats.today", distance(today, currentUnits), unit, kcal(today))
                        + SEPARATOR + TreadmillBundle.message("stats.week", distance(week, currentUnits), unit, kcal(week)),
                TreadmillBundle.message("stats.allTime", distance(allTime, currentUnits), unit, kcal(allTime))
                        + streakText));

        applyGoalProgress(dailyGoal, TreadmillBundle.message("panel.goal.daily"),
                settings.getDailyGoalType(), settings.getDailyGoalValue(), today, currentUnits);
        GoalType weeklyType = settings.getWeeklyGoalType();
        if (weeklyType == GoalType.NONE || settings.getWeeklyGoalValue() <= 0) {
            weeklyGoal.setVisible(false);
        } else {
            SessionStats.Totals thisWeek = calendarWeek;
            // "(Mon-Sun)" because the stats line's "7 days" is a rolling window;
            // labeling the difference beats leaving readers to guess.
            applyGoalProgress(weeklyGoal, TreadmillBundle.message("panel.goal.weekly"),
                    weeklyType, settings.getWeeklyGoalValue(), thisWeek, currentUnits);
        }

        SessionStats.Records records = SessionStats.records(sessions, zone);
        StringBuilder tooltip = new StringBuilder(
                TreadmillBundle.message("stats.tooltip.today", today.steps, today.sessionCount)
                        + " | " + TreadmillBundle.message("stats.tooltip.week", week.steps, week.sessionCount)
                        + " | " + TreadmillBundle.message("stats.tooltip.allTime", allTime.steps, allTime.sessionCount));
        if (records.longestSessionSeconds > 0) {
            tooltip.append(" | ").append(TreadmillBundle.message("stats.tooltip.records",
                    TimeFormatter.displayTime(records.longestSessionSeconds).getTimeText(),
                    String.format("%.1f", currentUnits.distanceFromKm(records.bestDayDistanceKm)), unit,
                    records.bestDaySteps));
        }
        statsLabel.setToolTipText(tooltip.toString());
    }

    private static final String SEPARATOR = "   |   ";

    /** Centered label text that breaks only between the two lines, never inside one. */
    static String twoLines(String first, String second) {
        return "<html><center>" + nonBreaking(first) + "<br>" + nonBreaking(second) + "</center></html>";
    }

    private static String nonBreaking(String text) {
        return StringUtil.escapeXmlEntities(text).replace(" ", "&nbsp;");
    }

    private static String summary(String key, SessionStats.Totals totals, UnitSystem units) {
        return TreadmillBundle.message(key, distance(totals, units), units.distanceUnit(),
                totals.steps, totals.elapsedSeconds / 60, kcal(totals));
    }

    private static String distance(SessionStats.Totals totals, UnitSystem units) {
        return String.format("%.1f", units.distanceFromKm(totals.distanceKm));
    }

    private static String kcal(SessionStats.Totals totals) {
        return String.format("%.0f", totals.calories);
    }

    private static void applyGoalProgress(
            GoalMeter meter, String label, GoalType goalType, double target,
            SessionStats.Totals totals, UnitSystem currentUnits
    ) {
        if (goalType == GoalType.NONE || target <= 0) {
            meter.setVisible(false);
            return;
        }
        double progress = SessionStats.goalProgress(goalType, totals);
        int percent = (int) Math.max(0, Math.min(100, Math.round(progress / target * 100)));
        meter.display(label + ": "
                + goalType.formatValue(progress, currentUnits)
                + " / " + goalType.formatValue(target, currentUnits)
                + " (" + percent + "%)", percent);
    }

    /**
     * A goal's text over a plain bar. Painted inside the bar, the text turned dim
     * wherever it ran past the filled part - most of it early in the day.
     */
    static final class GoalMeter extends JPanel {
        private final JBLabel label = new JBLabel();
        private final JProgressBar bar = new JProgressBar(0, 100);

        GoalMeter() {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setOpaque(false);
            setAlignmentX(CENTER_ALIGNMENT);
            label.setFont(JBUI.Fonts.smallFont());
            label.setAlignmentX(CENTER_ALIGNMENT);
            label.setLabelFor(bar);
            bar.setAlignmentX(CENTER_ALIGNMENT);
            add(label);
            add(Box.createVerticalStrut(2));
            add(bar);
            setVisible(false);
        }

        void display(String text, int percent) {
            label.setText(text);
            bar.setValue(percent);
            setVisible(true);
        }

        String text() {
            return label.getText();
        }

        JProgressBar bar() {
            return bar;
        }
    }
}
