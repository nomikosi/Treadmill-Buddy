package com.codex.desktreadmill.actions;

import com.codex.desktreadmill.engine.WorkoutEngine;
import com.codex.desktreadmill.settings.TreadmillSettings;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAwareAction;
import org.jetbrains.annotations.NotNull;

public abstract class AdjustSpeedAction extends DumbAwareAction {
    private final double delta;

    private AdjustSpeedAction(double delta) {
        this.delta = delta;
    }

    public static final class Up extends AdjustSpeedAction {
        public Up() { super(0.1); }
    }

    public static final class Down extends AdjustSpeedAction {
        public Down() { super(-0.1); }
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        var engine = WorkoutEngine.getInstance();
        var session = engine.getSession();
        if (session == null || session.completed) return;
        var units = TreadmillSettings.getInstance().getUnitSystem();
        double adjusted = session.speedKmh + units.speedToKmh(delta);
        engine.setSpeed(Math.clamp(adjusted, units.speedToKmh(0.1), 25));
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        var session = WorkoutEngine.getInstance().getSession();
        event.getPresentation().setEnabled(session != null && !session.completed);
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.EDT;
    }
}
