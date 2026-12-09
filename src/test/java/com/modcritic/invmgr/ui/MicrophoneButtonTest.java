package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.modcritic.invmgr.model.AppState;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;
import org.testfx.util.WaitForAsyncUtils;

/**
 * The desktop's Voice Command button beside Menu, and its icon, the first with gradients.
 *
 * <p>The button is checked on its pixels too, while Voice Command is off: grayed out in the gray
 * the Menu draws its entries that do nothing yet in, which a check of the code's numbers alone
 * would pass even if the fade never reached the screen.
 *
 * <p>The icon is checked by its pixels, because what the loader does there cannot be seen by
 * reading it: the two gray rings are radial gradients that a matrix in the file turns and
 * stretches into ellipses. A loader that dropped the matrix would still draw two gray rings, only
 * with the fade in the wrong place, so the test works out from the file's own numbers what SVG
 * paints at points on the outer ring and compares.
 */
class MicrophoneButtonTest extends ApplicationTest {

    private TopBar bar;

    @Override
    public void start(Stage stage) {
        bar = new TopBar(new AppState());
        stage.setScene(new Scene(bar, 1600, 80));
        stage.show();
    }

    @Test
    @DisplayName("the button is always in the bar, last, right after Menu, at Menu's size")
    void alwaysInTheBarBesideMenu() {
        Button microphone = bar.microphoneButton();
        List<Node> children = bar.getChildren();
        assertSame(microphone, children.get(children.size() - 1), "last in the bar");
        assertSame(bar.menuButton(), children.get(children.size() - 2), "right after Menu");
        assertTrue(microphone.isVisible() && microphone.isManaged(), "there even while Voice Command is off");
        assertEquals(bar.menuButton().getWidth(), microphone.getWidth(), 0.01, "Menu's square");
        assertEquals(bar.menuButton().getHeight(), microphone.getHeight(), 0.01, "Menu's square");
        assertTrue(microphone.getBoundsInParent().getMinX() > bar.menuButton().getBoundsInParent().getMaxX(),
                "drawn to the right of Menu");
    }

    @Test
    @DisplayName("while Voice Command is off the button is grayed out, does nothing, and its hint says why")
    void grayedOutWhileOff() {
        Button microphone = bar.microphoneButton();

        // Both looks are pictured before anything is clicked: a pressed button keeps the focus, and
        // its focus ring widens the picture past the border.
        assertEquals(TopBar.MICROPHONE_HINT_OFF, microphone.getTooltip().getText());
        WritableImage off = render(microphone);
        assertEquals(Tokens.MENU_INERT_TEXT.getRed(), brightest(off), 6 / 255.0,
                "its icon's white comes out as the inert entries' #666");
        assertEquals(Tokens.MENU_INERT_BORDER.getRed(), border(off), 2 / 255.0, "its border is the inert #444");

        interact(() -> bar.setMicrophoneOn(true));
        assertEquals(TopBar.MICROPHONE_HINT_ON, microphone.getTooltip().getText());
        WritableImage on = render(microphone);
        assertTrue(brightest(on) > 0.95, "on, its icon is white again: " + brightest(on));
        assertEquals(Tokens.CONTROL_BORDER.getRed(), border(on), 2 / 255.0, "and its border the usual #555");

        AtomicInteger runs = new AtomicInteger();
        interact(() -> {
            bar.setOnMicrophone(runs::incrementAndGet);
            bar.setMicrophoneOn(false);
        });
        assertEquals(TopBar.MICROPHONE_HINT_OFF, microphone.getTooltip().getText(), "and off again");
        clickOn(microphone);
        assertEquals(0, runs.get(), "pressing it while off does nothing");
        interact(() -> bar.setMicrophoneOn(true));
        clickOn(microphone);
        assertEquals(1, runs.get(), "pressing it once on runs what the app gave it");
    }

    @Test
    @DisplayName("the rings fade where the file's gradient transform puts the fade, not on a plain circle")
    void theRingsFollowTheGradientTransform() {
        double scale = 2;
        WritableImage shot = render(Icons.microphone(128 * scale));

        // The microphone's white body, under the clear middle of both gradients.
        assertEquals(1.0, gray(shot, 64, 41, scale), 2 / 255.0, "the body is white");
        // Outside every shape: the black the icon was drawn on.
        assertEquals(0.0, gray(shot, 4, 4, scale), 2 / 255.0, "nothing is drawn in the corner");

        // Points inside the outer ring's left and right halves, a little over halfway through its
        // fade by the file's numbers. Dropping the matrix would paint full gray there (about 0.58);
        // reading it by rows instead of columns would put the ring's fade elsewhere entirely.
        for (double[] point : new double[][] {{27.25, 41.25}, {26.25, 41.25}, {100.75, 41.25}, {101.75, 41.25}}) {
            assertEquals(outerRing(point[0], point[1]), gray(shot, point[0], point[1], scale), 8 / 255.0,
                    "the outer ring at " + point[0] + ", " + point[1]);
        }
    }

    @Test
    @DisplayName("a gradient the loader cannot draw is refused, naming the file")
    void aGradientItCannotDrawIsRefused() {
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> Icons.load("test-linear-gradient.svg", 32));
        assertTrue(thrown.getMessage().contains("test-linear-gradient.svg")
                && thrown.getMessage().contains("linearGradient"), thrown.getMessage());
    }

    /**
     * The gray SVG paints at (x, y) of the 128-unit drawing, on black, where only the outer ring
     * covers it, worked out from {@code btn-mic.svg}'s numbers: radialGradient15's center and
     * radius, its matrix, and its stops (borrowed from linearGradient16), #999999 from clear at
     * 0.86566895 to 0.8 opaque at 1. The file draws that ring twice, the second on top of the
     * first, so the two coverages compound.
     */
    private static double outerRing(double x, double y) {
        // The matrix is (0, -1.2026575, 1.0679977, 0, 20.018494, 118.38114): it takes the
        // gradient's (u, v) to (1.0679977·v + 20.018494, −1.2026575·u + 118.38114). Undone here.
        double u = (118.38114 - y) / 1.2026575;
        double v = (x - 20.018494) / 1.0679977;
        double t = Math.hypot(u - 64.10743, v - 41.281864) / 36.659595;
        double start = 0.86566895;
        double alpha = 0.8 * Math.max(0, Math.min(1, (t - start) / (1 - start)));
        double twice = 1 - (1 - alpha) * (1 - alpha);
        return 0x99 / 255.0 * twice;
    }

    /** The brightest gray anywhere in a picture of the button: its icon's white, or what is left of it. */
    private static double brightest(WritableImage shot) {
        double most = 0;
        for (int y = 0; y < shot.getHeight(); y++) {
            for (int x = 0; x < shot.getWidth(); x++) {
                most = Math.max(most, shot.getPixelReader().getColor(x, y).getRed());
            }
        }
        return most;
    }

    /** The gray of the button's left border, halfway down. */
    private static double border(WritableImage shot) {
        return shot.getPixelReader().getColor(0, (int) (shot.getHeight() / 2)).getRed();
    }

    /** The red channel of the pixel at (x, y) of the drawing, which for these grays is the gray. */
    private static double gray(WritableImage shot, double x, double y, double scale) {
        return shot.getPixelReader().getColor((int) (x * scale), (int) (y * scale)).getRed();
    }

    private WritableImage render(Node icon) {
        WritableImage[] shot = new WritableImage[1];
        interact(() -> {
            SnapshotParameters on = new SnapshotParameters();
            on.setFill(Color.BLACK);
            shot[0] = icon.snapshot(on, null);
        });
        return shot[0];
    }
}
