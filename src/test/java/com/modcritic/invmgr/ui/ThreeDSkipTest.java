package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.modcritic.invmgr.App;
import com.modcritic.invmgr.threed.CameraPose;
import com.modcritic.invmgr.threed.Transitions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javafx.animation.AnimationTimer;
import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;
import org.testfx.util.WaitForAsyncUtils;

/**
 * Landing the way in or the way out the moment you touch a control. The original app ignores
 * input during its transitions, so this is a deliberate difference.
 *
 * <p><b>Every case here is written so it cannot pass on a build where the skip does nothing.</b>
 * That is not automatic: "the view is open and the camera is at eye height" is true of an ordinary
 * entry too, just later. So the cases that drive real keys through TestFX wait for a stretch of
 * time that is comfortably shorter than the animation they claim to have cut short: 3220 ms of
 * entry against about 800 ms of waiting. Where the answer would still have depended on how long
 * TestFX took, a case counts frames instead (see {@code onFrames}) or reads the fall's own clock
 * (see {@code FallClock}).
 *
 * <p>The class drives the real 3D button and the real return button, like {@code ThreeDEntryTest},
 * because the whole feature is about what happens between pressing one and arriving.
 */
class ThreeDSkipTest extends ApplicationTest {

    private static final int REFERENCE_WIDTH = 2560;
    private static final int REFERENCE_HEIGHT = 1440;

    /** The whole way in, plus slack. Nothing here should ever need to wait this long. */
    private static final long FULL_ENTRY_MS = (long) (Transitions.BARS_LEAVE_LAYOUT_MS
            + Transitions.OVERLAY_FADE_MS + Transitions.DESCENT_DELAY_MS
            + Transitions.DESCENT_MS) + 1000;

    /**
     * What a skipped entry is allowed. The chrome slide is deliberately NOT collapsed (the user's
     * decision), so it is that, plus the room build, plus a frame or two, plus slack for a slow
     * container. Still less than a third of {@link #FULL_ENTRY_MS}.
     */
    private static final long SKIPPED_ENTRY_MS = (long) Transitions.BARS_LEAVE_LAYOUT_MS + 700;

    private App app;
    private Scene scene;

    /** The whole 2D interface, which the 3D view hides on the frame the camera starts to fall. */
    private javafx.scene.Node flatInterface;

    @Override
    public void start(Stage stage) {
        app = new App();
        app.start(stage);
        stage.setMaximized(false);
        stage.setWidth(REFERENCE_WIDTH);
        stage.setHeight(REFERENCE_HEIGHT);
        stage.setX(0);
        stage.setY(0);
        scene = stage.getScene();
        flatInterface = findFlatInterface();
    }

    private void settle(long millis) {
        long until = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < until) {
            WaitForAsyncUtils.sleep(20, java.util.concurrent.TimeUnit.MILLISECONDS);
            WaitForAsyncUtils.waitForFxEvents();
        }
        WaitForAsyncUtils.waitForFxEvents();
    }

    /** Presses the 3D button, waits, taps a key through TestFX, and gives a skip time to land. */
    private void enterAndSkipAfter(long waitMs, KeyCode key) {
        interact(() -> app.topBar().threeDButtonNode().fire());
        settle(waitMs);
        type(key);
        settle(SKIPPED_ENTRY_MS);
    }

    @Test
    @DisplayName("a request made before the camera has even started is remembered, not dropped")
    void skippingBeforeTheFlightExists() throws InterruptedException {
        // 200 ms in, App is still sliding the chrome away and View3D has not been asked to fade
        // anything yet; there is no flight to interrupt and no fade to stop. The request has
        // to be remembered rather than dropped, which is the `entering` flag's whole job.
        //
        // ASKED DIRECTLY RATHER THAN THROUGH A KEY, and that is not shortcutting. TestFX's
        // type() costs about half a second, measured, so a test that "presses W at 200 ms"
        // actually presses it somewhere past 700; by then openWithDescent has run and set
        // `entering` itself, and the latch in prepare() is never exercised at all. The sweep
        // proved it: deleting that latch left this test green. Which key reaches skipTransition
        // is covered by the cases below; this one is about the 370 ms window where no animation
        // exists yet, and the only way to hit it reliably is to ask on the spot.
        //
        // Both in ONE block, so the skip is asked for in the very same pulse the button was
        // pressed in. A settle(200) between them was tried first and failed: TestFX's own
        // overhead meant "200 ms" arrived past 370, by which time openWithDescent had run and
        // there was an ordinary fade to interrupt after all. This way the moment is exact:
        // prepare() has run, the chrome is sliding, and nothing is animating in here.
        //
        // CHECKED BY FRAMES, NOT BY A STOPWATCH. This used to time the landing, because the two
        // outcomes are 370 ms (the request honored: the chrome slides, then the camera lands) and
        // 990 ms (dropped: the fade and the pause run first), so a bound of 700 ms sat between
        // them. On 2026-11-12 a busy machine took the honored request to 737 ms. What tells the
        // two apart without a clock: an honored request means the fade and the pause are never
        // built, so on the very frame the 3D view first shows, the 2D interface is already hidden
        // behind a solid picture. Dropped, the view shows up transparent, with the 2D interface
        // still there behind it for the whole pause.
        List<Snapshot> seen = new ArrayList<>();
        onFrames(() -> {
                    app.topBar().threeDButtonNode().fire();
                    assertFalse(app.view3d().isAnimating(),
                            "nothing should be animating yet: this test would be pointless if it "
                                    + "were, since there would be something ordinary to interrupt");
                    app.view3d().skipTransition();
                },
                () -> app.view3d().isVisible(),
                List.of(() -> seen.add(snapshot()), () -> seen.add(snapshot())));
        Snapshot appearing = seen.get(0);
        Snapshot nextFrame = seen.get(1);

        assertTrue(appearing.flatHidden(),
                "the 2D interface should be gone the moment the 3D view first shows, because the "
                        + "fade and the pause were never built: the remembered request was "
                        + "dropped somewhere");
        assertEquals(1, appearing.opacity(), 0.001, "and the picture solid from its first frame");

        assertTrue(nextFrame.open(), "should be in the room");
        assertFalse(nextFrame.animating(), "and not still flying, one frame later");
        assertEquals(CameraPose.EYE_HEIGHT_FT, nextFrame.y(), 0.001,
                "standing at eye height, exactly where the descent would have put us");
        assertEquals(0, nextFrame.pitch(), 0.001, "and looking level");
    }

    @Test
    @DisplayName("skipping during the fade cuts the fade short there and then")
    void skippingDuringTheFadeCollapsesItImmediately() {
        // The fade and the pause together are 620 ms in the middle of the way in, and asking to
        // skip inside them must stop both and fall immediately, not merely set a flag and let
        // the pause run out.
        //
        // DRIVEN THROUGH View3D DIRECTLY, and it took two failures to work out that it had to be.
        // The wall-clock version pressed the button and settled 420 ms; a probe showed the app
        // was by then at opacity 1, animating, and 4 ft into the descent; TestFX's own overhead
        // is larger than the entire 990 ms lead-in, so that test was silently a duplicate of
        // "skip during the descent" and could never reach the code it was named after. The sweep
        // is what exposed it: deleting the collapse outright left it green.
        //
        // So the fade and the pause are started here and interrupted in the next pulse, which is
        // the only way to be inside a 620 ms window from a test harness with half-second
        // latency. What App does before this point has its own tests.
        interact(() -> {
            app.view3d().prepare(app.state(), scene);
            app.view3d().openWithDescent(app.state(), scene, () -> { });
            assertEquals(0, app.view3d().getOpacity(), 0.001,
                    "the fade should have just started from nothing: if this is already 1 the "
                            + "window being tested has been missed again");
            assertTrue(app.view3d().camera().y > CameraPose.EYE_HEIGHT_FT + 1,
                    "and the camera should still be overhead, with nothing having fallen yet");
            app.view3d().skipTransition();
        });
        WaitForAsyncUtils.waitForFxEvents();

        assertEquals(1, app.view3d().getOpacity(), 0.001,
                "the picture must be solid the moment the skip is asked for, not when the fade "
                        + "would have finished on its own");

        // And you are already standing in the room, within the single pulse that
        // waitForFxEvents just ran. The first draft asserted "the descent must have started" and
        // failed, because it had started AND finished, which is the actual behavior and a
        // stronger claim: the fade, the pause and the 2230 ms fall all collapse into one frame.
        //
        // Without the collapse this fails, which is the point: the pause would still be sitting
        // there with 570 ms to run and the camera still overhead.
        assertEquals(CameraPose.EYE_HEIGHT_FT, app.view3d().camera().y, 0.001,
                "the camera should already be standing in the room, in one frame");
        assertFalse(app.view3d().isAnimating(), "with nothing left to animate");
    }

    @Test
    @DisplayName("a key pressed during the way in lands it, through the real key handlers")
    void aRealKeyPressSkips() throws InterruptedException {
        // A real keystroke, sent by TestFX through the window system, 450 ms in.
        //
        // The evidence that the key is what landed the way in comes from the fall's own clock
        // (see FallClock). This used to require the whole test to take under 3420 ms, about 2.3 s
        // of which was the room build, the test's own waiting and the keystroke, so a busy enough
        // machine could fail it with the skip working.
        FallClock fall = new FallClock();
        interact(fall::start);
        try {
            enterAndSkipAfter(450, KeyCode.D);
            // Read only once the clock has seen the landing itself. Stopped any earlier, a fall
            // that nobody cut short reads as short: on a busy machine, with the key rule broken on
            // purpose, the clock was once stopped 2154 ms in and the fall landed on its own a frame
            // later.
            fall.awaitLanding();
        } finally {
            interact(fall::stop);
        }

        assertTrue(fall.durationMs() < Transitions.DESCENT_MS,
                "the fall lasted " + fall.durationMs() + " ms by its own clock, the whole "
                        + Transitions.DESCENT_MS + " ms descent: the key did not land it, or "
                        + "arrived after the camera had already landed on its own");
        assertTrue(app.view3d().isOpen());
        assertFalse(app.view3d().isAnimating());
        assertEquals(CameraPose.EYE_HEIGHT_FT, app.view3d().camera().y, 0.001);
        assertEquals(1, app.view3d().getOpacity(), 0.001,
                "the picture must be fully solid, not caught half-faded");
    }

    @Test
    @DisplayName("a key pressed mid-descent lands you in the room")
    void skippingDuringTheDescent() throws InterruptedException {
        // Pressed once the fall's own timer is running and has drawn a frame, so there is a
        // flight to cut short, rather than a fade or a pause.
        //
        // FRAME BY FRAME, like the mouse case and for the same reason. This used to press Space
        // through TestFX 1400 ms in and require the whole thing to take under 3720 ms, but about
        // 3270 ms of that was the test's own waiting: the room build, the 1400 ms, a keystroke
        // that costs about 500 ms, and 1070 ms of settling afterwards. On 2026-11-12 it failed at
        // 3943 ms on a busy machine with the skip working perfectly. The key goes through the
        // scene here, where the 3D view's key filter listens; the other key cases in this class
        // still press real keys through TestFX.
        List<Snapshot> seen = new ArrayList<>();
        onFramesOfTheFall(List.of(
                () -> {
                    // Nothing yet: the fall's first frame is drawn after this step.
                },
                () -> {
                    seen.add(snapshot());
                    sendKey(KeyEvent.KEY_PRESSED, KeyCode.SPACE);
                    seen.add(snapshot());
                },
                () -> {
                    seen.add(snapshot());
                    // Let go before walking starts this frame, or Space held would lift the
                    // camera straight off the floor it just landed on.
                    sendKey(KeyEvent.KEY_RELEASED, KeyCode.SPACE);
                }));
        Snapshot atTheKey = seen.get(0);
        Snapshot afterTheKey = seen.get(1);
        Snapshot nextFrame = seen.get(2);

        assertTrue(atTheKey.animating() && atTheKey.y() > CameraPose.EYE_HEIGHT_FT + 1,
                "the key should arrive with the camera falling from overhead, y = " + atTheKey.y()
                        + ": if it does not, the frames this test counts are no longer the fall's");
        assertTrue(afterTheKey.skipRequested(),
                "a key pressed during the fall should ask to land it");
        assertFalse(nextFrame.animating(),
                "and the fall's next frame should be its last, not one of 2230 ms worth");
        assertEquals(CameraPose.EYE_HEIGHT_FT, nextFrame.y(), 0.001, "standing at eye height");
        assertTrue(nextFrame.open(), "in the room, not back out of it");
    }

    @Test
    @DisplayName("a skipped landing is bit-for-bit the landing you would have got anyway")
    void theSkippedPoseIsIdenticalToTheNaturalOne() {
        // THIS is the test that says there is no second arrival path. The skip does not "finish
        // things off"; it makes the flight's next frame compute a fraction of 1 and lets the
        // ordinary ending run. If that were ever replaced by code that set the pose by hand, the
        // two would drift and this is what would notice.
        interact(() -> app.topBar().threeDButtonNode().fire());
        settle(FULL_ENTRY_MS);
        CameraPose natural = app.view3d().camera().copy();

        interact(() -> app.view3d().returnButton().fire());
        settle((long) Transitions.ASCENT_MS + 800);

        enterAndSkipAfter(300, KeyCode.W);
        CameraPose skipped = app.view3d().camera().copy();

        assertEquals(natural.x, skipped.x, 1e-9);
        assertEquals(natural.y, skipped.y, 1e-9);
        assertEquals(natural.z, skipped.z, 1e-9);
        assertEquals(natural.yaw, skipped.yaw, 1e-9);
        assertEquals(natural.pitch, skipped.pitch, 1e-9);
    }

    @Test
    @DisplayName("the key that skipped also walks: you are moving, not merely standing")
    void theWalkLoopIsLiveTheInstantYouLand() {
        interact(() -> app.topBar().threeDButtonNode().fire());
        settle(300);

        // Held down rather than tapped, so the same press both lands the descent and walks.
        press(KeyCode.W);
        settle(SKIPPED_ENTRY_MS + 300);
        double z = app.view3d().camera().z;
        release(KeyCode.W);
        WaitForAsyncUtils.waitForFxEvents();

        assertTrue(app.view3d().isOpen());
        // The room is 10 ft long, so a landed camera starts at z = 5. Anything meaningfully north
        // of that means the walk loop was running, not merely that the camera arrived.
        assertTrue(z < 4.5, "should have walked north after landing; z = " + z);
    }

    @Test
    @DisplayName("a mouse press lands the way in, but sweeping the pointer across it does not")
    void theMouseSkipsOnlyWhenItMeansIt() throws InterruptedException {
        // The user's own decision: watching the camera fall while the pointer happens to be moving
        // across the window must not cut it short.
        //
        // RUN FRAME BY FRAME, NOT BY THE CLOCK, after two versions that raced the descent and
        // lost. The first swept the pointer twelve times through TestFX, at about 500 ms a move,
        // and the camera landed on its own while the test was still moving the mouse. The second
        // waited 1100 ms and made one move, which left about a second and a half of fall to spare
        // on a quiet machine and none on a busy one: on 2026-11-12 it failed with the camera at
        // y = 6.47, under half a foot from the end of a fall that had simply run out. Neither could
        // tell "movement skipped" from "the animation finished first": on a slow enough machine
        // both end with the camera standing in the room.
        //
        // So every step below runs on a known frame of the fall (see onFramesOfTheFall), and the
        // pointer events are made on the spot and sent through the scene, which is where the 3D
        // view's mouse filters listen, the same way click() reaches them. A TestFX move cannot be
        // timed to a frame.
        List<Snapshot> seen = new ArrayList<>();
        onFramesOfTheFall(List.of(
                () -> {
                    // The fall's first frame, before the fall's own timer has drawn it. The whole
                    // 2230 ms descent is still ahead, and the pointer sweeps corner to corner.
                    seen.add(snapshot());
                    for (int step = 0; step <= 24; step++) {
                        sendPointer(MouseEvent.MOUSE_MOVED, 100 + step * 95, 100 + step * 50);
                    }
                    seen.add(snapshot());
                },
                () -> {
                    // One frame of fall later. A sweep that had asked to land would have made
                    // that frame the last one.
                    seen.add(snapshot());
                    // A press, though, is deliberate.
                    sendPointer(MouseEvent.MOUSE_PRESSED, 1280, 720);
                    sendPointer(MouseEvent.MOUSE_RELEASED, 1280, 720);
                    seen.add(snapshot());
                },
                () -> seen.add(snapshot())));
        Snapshot atTheSweep = seen.get(0);
        Snapshot afterTheSweep = seen.get(1);
        Snapshot frameAfterTheSweep = seen.get(2);
        Snapshot afterThePress = seen.get(3);
        Snapshot frameAfterThePress = seen.get(4);

        assertTrue(atTheSweep.y() > CameraPose.EYE_HEIGHT_FT + 1,
                "the sweep should begin with the camera still overhead, y = " + atTheSweep.y()
                        + ": if it is not, the frame this test counts from is no longer the start "
                        + "of the fall, and nothing below means much");

        assertFalse(afterTheSweep.skipRequested(),
                "bare pointer movement must not even ask to land the descent");
        assertTrue(frameAfterTheSweep.animating(),
                "bare pointer movement must not land the descent");
        // And the direct evidence, which does not depend on a flag: the camera is still up in the
        // air on its way down, rather than standing at eye height.
        assertTrue(frameAfterTheSweep.y() > CameraPose.EYE_HEIGHT_FT + 0.5,
                "the camera should still be descending; y = " + frameAfterTheSweep.y());

        assertTrue(afterThePress.skipRequested(),
                "a mouse press should have asked to land the descent");
        assertFalse(frameAfterThePress.animating(), "a mouse press should have landed it");
        assertEquals(CameraPose.EYE_HEIGHT_FT, frameAfterThePress.y(), 0.001,
                "and on the very next frame, which is how quickly a skip lands");
    }

    /** The state the skip is about, as one frame saw it. */
    private record Snapshot(boolean open, boolean animating, boolean skipRequested,
            boolean flatHidden, double y, double pitch, double opacity) { }

    /** What the 3D view is doing right now. JavaFX thread only. */
    private Snapshot snapshot() {
        View3D view = app.view3d();
        return new Snapshot(view.isOpen(), view.isAnimating(), view.isSkipRequested(),
                !flatInterface.isVisible(), view.camera().y, view.camera().pitch,
                view.getOpacity());
    }

    /**
     * Runs {@code kickOff}, then one step per frame, starting on the first frame on which
     * {@code startOn} holds, and waits for the last step.
     *
     * <p><b>Why each step lands on the frame it is meant for, however slow the machine.</b>
     * JavaFX runs every AnimationTimer once a frame, in the order they were started (read from
     * {@code AbstractPrimaryTimer} in javafx-graphics 21 on 2026-11-12: new timers are appended,
     * a stopped one is removed without reordering the rest). The timer here is started before
     * {@code kickOff} runs, so it is ahead of any flight the transition starts, and in every frame
     * it runs just before that flight does. A flight's first frame always computes a progress of
     * 0, because {@code View3D.fly} measures from that frame's own timestamp, so no flight can
     * land before its second frame. Each step therefore sees exactly one more frame of the flight
     * than the step before, and no step can be overtaken by the clock.
     */
    private void onFrames(Runnable kickOff, BooleanSupplier startOn, List<Runnable> steps)
            throws InterruptedException {
        CountDownLatch finished = new CountDownLatch(1);
        Throwable[] failure = new Throwable[1];
        AnimationTimer stepper = new AnimationTimer() {
            private int next = -1;

            @Override
            public void handle(long now) {
                if (next < 0) {
                    if (!startOn.getAsBoolean()) {
                        return;
                    }
                    next = 0;
                }
                try {
                    steps.get(next++).run();
                } catch (RuntimeException | AssertionError e) {
                    // Thrown here it would only reach JavaFX's own handler, and the test would
                    // wait out its deadline and then blame the wrong thing.
                    failure[0] = e;
                    next = steps.size();
                }
                if (next >= steps.size()) {
                    stop();
                    finished.countDown();
                }
            }
        };
        boolean done;
        try {
            interact(() -> {
                stepper.start();
                kickOff.run();
            });
            // A deadline, not a measurement: every transition here reaches its first frame in
            // about a second.
            done = finished.await(3 * FULL_ENTRY_MS, TimeUnit.MILLISECONDS);
        } finally {
            interact(stepper::stop);
        }
        if (failure[0] != null) {
            throw new AssertionError("a step failed on the JavaFX thread", failure[0]);
        }
        assertTrue(done, "the transition never reached the frame this test starts from, so "
                + "nothing here was tested");
    }

    /**
     * Presses the 3D button and runs one step per frame from the frame the camera begins to fall
     * (see {@link #onFrames}).
     *
     * <p><b>"The camera begins to fall" is read as "the 2D interface is hidden while a transition
     * is running"</b>, because {@code View3D.descend} hides it in the same call that starts the
     * fall, and nothing else in the app hides it. If that ever moves, the first assertion of each
     * test that uses this says so.
     */
    private void onFramesOfTheFall(List<Runnable> steps) throws InterruptedException {
        onFrames(() -> app.topBar().threeDButtonNode().fire(),
                () -> !flatInterface.isVisible() && app.view3d().isAnimating(),
                steps);
    }

    /**
     * Times the fall by its own clock: from the timestamp of the frame it starts on to the
     * timestamp of the frame it lands on. Start it before the 3D button is pressed.
     *
     * <p>{@code View3D.fly} works out the fall's progress from exactly these timestamps, so a fall
     * nobody cut short cannot come out under 2230 ms here, however slow the machine or the test,
     * and anything shorter was cut short. The two ends are exact for the reason given at
     * {@link #onFrames}: this timer runs just before the fall's own in every frame, so the first
     * frame it sees the fall running is the fall's first, and the last is the one it lands on.
     */
    private final class FallClock extends AnimationTimer {
        private final CountDownLatch landed = new CountDownLatch(1);
        private long firstFrame = -1;
        private long lastFrameFalling = -1;

        @Override
        public void handle(long now) {
            boolean falling = !flatInterface.isVisible() && app.view3d().isAnimating();
            if (falling) {
                if (firstFrame < 0) {
                    firstFrame = now;
                }
                lastFrameFalling = now;
            } else if (firstFrame >= 0) {
                stop();
                landed.countDown();
            }
        }

        /** Waits for the frame after the landing, which is when this clock knows the fall ended. */
        void awaitLanding() throws InterruptedException {
            assertTrue(landed.await(3 * FULL_ENTRY_MS, TimeUnit.MILLISECONDS),
                    "the fall never landed");
        }

        double durationMs() {
            return (lastFrameFalling - firstFrame) / 1e6;
        }
    }

    /** Walks up from the top bar to the child of the scene's root that holds all of 2D. */
    private javafx.scene.Node findFlatInterface() {
        javafx.scene.Node node = app.topBar();
        while (node.getParent() != scene.getRoot()) {
            node = node.getParent();
            if (node == null) {
                throw new AssertionError("the top bar is not inside the scene's root");
            }
        }
        return node;
    }

    /** Sends a key event through the scene, the way a real keyboard's arrives. JavaFX thread only. */
    private void sendKey(javafx.event.EventType<KeyEvent> type, KeyCode code) {
        scene.getRoot().fireEvent(new KeyEvent(type, KeyEvent.CHAR_UNDEFINED, "", code,
                false, false, false, false));
    }

    /**
     * Sends a mouse event through the scene, the way a real mouse's would arrive: from a mouse
     * and not a finger, with the left button for a press or release and no button for a move.
     * Only for the JavaFX thread.
     */
    private void sendPointer(javafx.event.EventType<MouseEvent> type, double x, double y) {
        boolean bare = type == MouseEvent.MOUSE_MOVED;
        scene.getRoot().fireEvent(new MouseEvent(type, x, y, x, y,
                bare ? MouseButton.NONE : MouseButton.PRIMARY, bare ? 0 : 1,
                false, false, false, false, !bare, false, false,
                false, false, false, null));
    }

    @Test
    @DisplayName("the way out can be skipped too, and the 2D view comes back correct")
    void skippingTheAscentRestoresEverything() throws InterruptedException {
        // The one that would break if the skip had its own arrival path: leaving 3D restores Fit,
        // the scroll position, and the chrome, and every bit of that lives in App's callback.
        interact(() -> app.canvas().setFitMode(false));
        WaitForAsyncUtils.waitForFxEvents();

        interact(() -> app.topBar().threeDButtonNode().fire());
        settle(FULL_ENTRY_MS);
        assertTrue(app.view3d().isOpen() && !app.view3d().isAnimating(),
                "should be standing in the room before trying to leave it");

        // FRAME BY FRAME, like the cases on the way in. This used to press W through TestFX
        // 300 ms into the climb and time the rest of it against half the 1920 ms. A TestFX
        // keystroke costs about 500 ms by itself, which left about 400 ms to spare on a busy
        // machine; before that, the clock had held 1200 ms of the test's own sleeping and failed
        // at 1965 to 2077 ms. W goes through the scene here, where the 3D view's key filter
        // listens.
        List<Snapshot> seen = new ArrayList<>();
        onFrames(() -> app.view3d().returnButton().fire(),
                () -> app.view3d().isAnimating(),
                List.of(
                        () -> {
                            // Nothing yet: the climb's first frame is drawn after this step.
                        },
                        () -> {
                            seen.add(snapshot());
                            sendKey(KeyEvent.KEY_PRESSED, KeyCode.W);
                            seen.add(snapshot());
                        },
                        () -> {
                            seen.add(snapshot());
                            sendKey(KeyEvent.KEY_RELEASED, KeyCode.W);
                        }));
        Snapshot climbing = seen.get(0);
        Snapshot afterTheKey = seen.get(1);
        Snapshot nextFrame = seen.get(2);
        WaitForAsyncUtils.waitForFxEvents();

        assertTrue(climbing.open() && climbing.animating(),
                "the key should arrive with the camera climbing, or there is nothing to skip");
        assertTrue(afterTheKey.skipRequested(),
                "a key pressed during the climb should ask to land it");
        assertFalse(nextFrame.animating(),
                "and the climb's next frame should be its last, not one of 1920 ms worth");

        assertFalse(app.view3d().isOpen(), "the 3D view should be closed");
        assertFalse(app.view3d().isAnimating());
        assertEquals(1, app.view3d().getOpacity(), 0.001,
                "the view must be left ready to open again, not stuck transparent");
        assertEquals("Back to 2D.", app.statusBar().text(),
                "the arrival callback must have run in full");
        assertFalse(app.canvas().isFitMode(), "Fit must be restored to what it was before");

        for (javafx.scene.Node piece : new javafx.scene.Node[] {
            app.topBar(), app.statusBar(), app.sliderDrawer(), app.listPanel()}) {
            assertTrue(piece.isManaged(), "chrome must be back in the layout");
            assertTrue(piece.isVisible(), "and visible");
        }
    }

    /**
     * Blocks until the view stops animating, polling rather than sleeping a fixed amount, and
     * fails rather than returning quietly if nothing ever lands.
     */
    private void waitForLanding() {
        long deadline = System.currentTimeMillis() + (long) Transitions.ASCENT_MS + 2000;
        while (System.currentTimeMillis() < deadline) {
            WaitForAsyncUtils.waitForFxEvents();
            if (!WaitForAsyncUtils.waitForAsyncFx(5000, () -> app.view3d().isAnimating())) {
                return;
            }
            WaitForAsyncUtils.sleep(10, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        throw new AssertionError("the view never stopped animating");
    }

    @Test
    @DisplayName("the pointer comes back as the climb starts, not when it lands")
    void theExitClimbGivesThePointerBackImmediately() {
        // Parity finding 7, decided by the user 2026-09-11. The original releases the lock as the
        // exit starts (original line 3002); this used to hold it until detach() at the END of the
        // 1920 ms ascent, so the cursor stayed hidden for two seconds and then reappeared in the
        // middle of the window instead of where it was grabbed.
        interact(() -> app.topBar().threeDButtonNode().fire());
        settle(FULL_ENTRY_MS);

        click();
        assertTrue(app.view3d().controls().isCapturing(),
                "the test never captured the pointer, so it cannot see what it is testing");

        interact(() -> app.view3d().returnButton().fire());
        WaitForAsyncUtils.waitForFxEvents();

        // Both halves matter. Without the second, a release that happened because the climb had
        // already finished would pass, which is exactly the behavior this replaced.
        assertFalse(app.view3d().controls().isCapturing(),
                "the pointer must be back the moment the climb starts");
        assertTrue(app.view3d().isAnimating(),
                "and the climb must still be running, or this proves nothing");

        waitForLanding();
    }

    /** A press and release in the middle of the 3D view, which is what toggles the capture. */
    private void click() {
        for (javafx.event.EventType<MouseEvent> type
                : java.util.List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
            interact(() -> sendPointer(type, 400, 300));
            WaitForAsyncUtils.waitForFxEvents();
        }
    }

    @Test
    @DisplayName("a skipped way in does not leave the way out already skipped")
    void aSkipDoesNotLeakIntoTheNextJourney() {
        // The flag is cleared in the flight's arrival branch and NOT in stopFlight, which is the
        // subtle half. If it leaked, the ascent would land on its first frame with nobody asking.
        enterAndSkipAfter(250, KeyCode.W);
        assertTrue(app.view3d().isOpen());

        // The request must not outlive the journey it was made for. Asserted directly, because
        // the sweep showed that deleting the clear in fly()'s arrival changed nothing visible:
        // the clear at the top of closeWithAscent happened to cover the path below, so the two
        // were hiding each other's absence.
        assertFalse(app.view3d().isSkipRequested(),
                "a landed flight must leave no request behind");

        long started = System.currentTimeMillis();
        interact(() -> app.view3d().returnButton().fire());
        settle(400);

        assertTrue(app.view3d().isAnimating(),
                "the ascent should still be running 400 ms in, not already finished");

        settle((long) Transitions.ASCENT_MS + 600);
        assertFalse(app.view3d().isOpen());
        assertTrue(System.currentTimeMillis() - started > Transitions.ASCENT_MS * 0.8,
                "the ascent took its time, as nobody asked to skip it");
    }

    @Test
    @DisplayName("Escape lands the way in first, and a second Escape leaves")
    void escapeLandsThenLeaves() {
        // The original binds no key to leaving 3D. Escape is deliberately not a special case here:
        // it counts as input like any other key, so during the way in it lands you, and
        // leaveThreeD refuses while a transition is running. One rule, no exception, and the
        // second press works almost at once because the first removed the wait.
        interact(() -> app.topBar().threeDButtonNode().fire());
        settle(1400);
        assertTrue(app.view3d().isAnimating(), "the camera should still be falling");

        type(KeyCode.ESCAPE);
        settle(500);

        assertTrue(app.view3d().isOpen(), "the first Escape lands you rather than leaving");
        assertFalse(app.view3d().isAnimating());
        assertEquals(CameraPose.EYE_HEIGHT_FT, app.view3d().camera().y, 0.001);

        type(KeyCode.ESCAPE);
        settle((long) Transitions.ASCENT_MS + 800);

        assertFalse(app.view3d().isOpen(), "the second Escape leaves");
        assertEquals("Back to 2D.", app.statusBar().text());
    }

    @Test
    @DisplayName("the controls hint appears on landing and takes itself away")
    void theControlsHintShowsAndFades() {
        interact(() -> app.topBar().threeDButtonNode().fire());
        settle(FULL_ENTRY_MS);

        javafx.scene.control.Label hint = app.view3d().controlsHintNode();
        assertTrue(hint.isVisible(), "the hint should be up after landing");
        assertTrue(hint.getOpacity() > 0.5, "and faded in");
        assertTrue(hint.getText().contains("WASD") && hint.getText().contains("Esc"),
                "it should actually name the controls: " + hint.getText());
        assertTrue(hint.isMouseTransparent(), "and never swallow a click meant for the room");

        settle((long) (View3D.HINT_HOLD_MS + Transitions.RETURN_BUTTON_FADE_MS + 600));
        assertFalse(hint.isVisible(), "and should have taken itself away again");
    }

    @Test
    @DisplayName("leaving takes the hint with it rather than leaving it over the flat room")
    void theHintGoesWhenYouLeave() {
        interact(() -> app.topBar().threeDButtonNode().fire());
        settle(FULL_ENTRY_MS);
        assertTrue(app.view3d().controlsHintNode().isVisible());

        interact(() -> app.view3d().returnButton().fire());
        WaitForAsyncUtils.waitForFxEvents();

        assertFalse(app.view3d().controlsHintNode().isVisible(),
                "the hint must go the moment the way out starts, not ride the ascent up");
    }

    @Test
    @DisplayName("asking to skip when nothing is happening does nothing at all")
    void skippingOutsideATransitionIsHarmless() {
        interact(() -> app.view3d().skipTransition());
        WaitForAsyncUtils.waitForFxEvents();
        assertFalse(app.view3d().isOpen(), "skipping with no 3D view up must not open one");

        interact(() -> app.topBar().threeDButtonNode().fire());
        settle(FULL_ENTRY_MS);
        CameraPose landed = app.view3d().camera().copy();

        interact(() -> app.view3d().skipTransition());
        settle(200);

        assertEquals(landed.y, app.view3d().camera().y, 0.001,
                "skipping while simply standing in the room must not move anything");
        assertTrue(app.view3d().isOpen());
    }
}
