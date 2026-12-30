package io.taskbeacon.ui;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class QuietShowTest {
    /** Fails if a JavaFX update moves the internal switch, which would bring the red taskbar button back. */
    @Test void leavesOutTheFocusRequestEveryTimeTheStageIsShown() throws Exception {
        try { Platform.startup(() -> { }); } catch (IllegalStateException alreadyStarted) { }
        Platform.setImplicitExit(false);
        CompletableFuture<Boolean> quiet = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                Stage stage = new Stage(StageStyle.TRANSPARENT);
                stage.setScene(new Scene(new StackPane(), 20, 20, Color.TRANSPARENT));
                boolean first = QuietShow.show(stage);
                assertTrue(stage.isShowing());
                stage.hide();
                boolean again = QuietShow.show(stage);
                assertTrue(stage.isShowing());
                stage.close();
                quiet.complete(first && again);
            } catch (Throwable error) {
                quiet.completeExceptionally(error);
            }
        });
        assertTrue(quiet.get(20, TimeUnit.SECONDS));
    }
}
