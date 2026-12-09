package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.modcritic.invmgr.App;
import com.modcritic.invmgr.persist.SettingsFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javafx.event.Event;
import javafx.scene.input.TouchEvent;
import javafx.scene.input.TouchPoint;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testfx.framework.junit5.ApplicationTest;
import org.testfx.util.WaitForAsyncUtils;

/**
 * A desktop finding out it has a touchscreen, through the real app: the Invert look and pan switch
 * stays grayed until a touch arrives, and the settings file remembers it for the next launch.
 *
 * <p>Launched per test, like {@code SettingsAppTest}, because the file has to be in place before the
 * app starts. The touch is built by hand and fired at the window, as {@code ThreeDTouchTest} fires
 * its fingers: this machine has no touchscreen.
 */
class TouchscreenSettingAppTest extends ApplicationTest {

    @TempDir
    Path dataDir;

    private static String restorePlatform;
    private Stage stage;

    @BeforeAll
    static void forceTheDesktopLayout() {
        restorePlatform = System.getProperty(Device.OVERRIDE_PROPERTY);
        System.setProperty(Device.OVERRIDE_PROPERTY, "desktop");
    }

    @AfterAll
    static void putThePlatformBack() {
        if (restorePlatform == null) {
            System.clearProperty(Device.OVERRIDE_PROPERTY);
        } else {
            System.setProperty(Device.OVERRIDE_PROPERTY, restorePlatform);
        }
    }

    @Override
    public void start(Stage ignored) {
        // Deliberately empty: each test launches its own app, after arranging the folder.
    }

    @AfterEach
    void closeTheApp() {
        if (stage != null) {
            onFxThread(() -> {
                stage.close();
                return null;
            });
        }
    }

    private App launchApp() {
        App app = onFxThread(() -> {
            App started = new App();
            started.useAutosaveDirectory(dataDir);
            stage = new Stage();
            started.start(stage);
            stage.setMaximized(false);
            stage.setWidth(1280);
            stage.setHeight(800);
            return started;
        });
        WaitForAsyncUtils.waitForFxEvents();
        return app;
    }

    private Path settingsFile() {
        return dataDir.resolve(SettingsFile.FILE_NAME);
    }

    /** One finger down on the room and up again. */
    private void tapTheScreen() {
        javafx.scene.Node target = stage.getScene().getRoot();
        for (var type : List.of(TouchEvent.TOUCH_PRESSED, TouchEvent.TOUCH_RELEASED)) {
            TouchPoint.State state = type == TouchEvent.TOUCH_PRESSED
                    ? TouchPoint.State.PRESSED : TouchPoint.State.RELEASED;
            TouchPoint point = new TouchPoint(1, state, 640, 400, 640, 400, target, null);
            onFxThread(() -> {
                Event.fireEvent(target, new TouchEvent(type, point, List.of(point), 1,
                        false, false, false, false));
                return null;
            });
        }
        WaitForAsyncUtils.waitForFxEvents();
    }

    @Test
    @DisplayName("grayed out until the first touch, which brings it back and is written down")
    void theFirstTouchIsRemembered() throws IOException {
        App app = launchApp();
        assertFalse(app.settings().touchscreenSeen);
        assertTrue(app.menuWindow().invertLookAndPanToggle().isDisabled(), "no touch yet");

        tapTheScreen();

        assertTrue(app.settings().touchscreenSeen);
        assertFalse(app.menuWindow().invertLookAndPanToggle().isDisabled(), "a touch arrived");
        assertTrue(Files.readString(settingsFile()).contains("touchscreenSeen=true"),
                "and the file beside the autosave says so");
        assertTrue(app.settings().invertLookAndPan, "seeing a touch changes nothing else");
    }

    @Test
    @DisplayName("a computer remembered as having a touchscreen starts with the switch usable")
    void theNextLaunchRemembers() throws IOException {
        Files.writeString(settingsFile(), "touchscreenSeen=true\n");
        App app = launchApp();

        assertFalse(app.menuWindow().invertLookAndPanToggle().isDisabled());
        assertEquals("", app.menuWindow().invertLookAndPanMessage().getText());
    }

    @Test
    @DisplayName("without a touch the switch stays grayed, whatever the mouse does")
    void theMouseIsNotATouch() {
        App app = launchApp();
        clickOn(app.topBar().menuButton());
        clickOn(app.menuWindow().settingsEntry());
        WaitForAsyncUtils.waitForFxEvents();

        assertTrue(app.menuWindow().invertLookAndPanToggle().isDisabled(),
                "clicks are mouse events, never touches");
        assertFalse(app.settings().touchscreenSeen);
    }

    private static <T> T onFxThread(Callable<T> work) {
        try {
            return WaitForAsyncUtils.asyncFx(work).get(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException(e);
        }
    }
}
