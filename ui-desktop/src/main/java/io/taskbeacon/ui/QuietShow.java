package io.taskbeacon.ui;

import com.sun.javafx.stage.WindowHelper;
import com.sun.javafx.tk.quantum.WindowStage;
import javafx.beans.value.ChangeListener;
import javafx.scene.Parent;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shows a stage without asking for the keyboard focus.
 *
 * <p>JavaFX brings every stage to the foreground when it is shown. TaskBeacon needs a few seconds to start, so by then
 * the user is usually in another program: Windows refuses and marks the taskbar button red until it is clicked, or it
 * agrees and the user's typing goes to a pet. JavaFX has no public switch for this, so the one its own popup windows
 * use is turned off just while the stage appears. If a JavaFX update removes it, the stage is shown the normal way.
 */
final class QuietShow {
    private static final Logger log = LoggerFactory.getLogger(QuietShow.class);

    private QuietShow() { }

    /** Shows the stage if it is hidden; returns whether the request for focus could be left out. */
    static boolean show(Stage stage) {
        if (stage.isShowing()) return true;
        boolean[] quiet = {false};
        Parent root = stage.getScene().getRoot();
        // The native window is created inside show(). The first layout comes after that and before it is made visible.
        ChangeListener<Boolean> beforeVisible = (observed, before, needsLayout) -> {
            if (!needsLayout) quiet[0] = setFocusable(stage, false);
        };
        root.requestLayout();
        root.needsLayoutProperty().addListener(beforeVisible);
        try {
            stage.show();
        } finally {
            root.needsLayoutProperty().removeListener(beforeVisible);
            setFocusable(stage, true);   // clicks and menus need it again
        }
        return quiet[0];
    }

    private static boolean setFocusable(Stage stage, boolean focusable) {
        try {
            if (!(WindowHelper.getPeer(stage) instanceof WindowStage peer) || peer.getPlatformWindow() == null) return false;
            peer.getPlatformWindow().setFocusable(focusable);
            return true;
        } catch (RuntimeException | LinkageError error) {
            log.debug("Cannot change whether the window takes focus", error);
            return false;
        }
    }
}
