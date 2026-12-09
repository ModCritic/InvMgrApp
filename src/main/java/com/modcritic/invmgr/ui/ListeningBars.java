package com.modcritic.invmgr.ui;

import java.util.ArrayList;
import java.util.List;
import javafx.animation.Animation;
import javafx.animation.Interpolator;
import javafx.animation.ScaleTransition;
import javafx.geometry.Pos;
import javafx.scene.layout.HBox;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

/**
 * The lines above Add Item's title while Voice Command listens.
 *
 * <p><b>While nobody is speaking</b>, three lines rise and fall out of step, in the gray of the
 * dialog's {@code | Presets:} caption: listening, nothing heard. <b>When a voice speaks</b> they turn
 * the Fit toggle's light blue and spread outward to {@link #BARS} lines, about five times as wide, at
 * the same spacing, each as tall as the sound was a moment ago: the newest in the middle, older ones
 * further out on both sides, so the shape of the voice moves outward as it is heard. <b>They stay
 * blue and spread out</b> through every pause after that, short lines in the quiet, until listening
 * ends and the boxes fill, so a pause between words never looks like the app stopped hearing.
 * Square ends, like everything else in the app.
 *
 * <p><b>Smooth because each frame works out its own moment.</b> The microphone's readings arrive a
 * few at a time, so drawing the newest as they land made the lines jump when a batch came in and
 * hold still in between: measured on a Galaxy S9 on 2026-11-10, the lines moved in 56 of 692
 * frames. Instead every reading is placed on a timeline by when its sound was heard
 * ({@link MicrophoneLevels}), and each frame draws the moment {@link #DELAY_MS} before the frame
 * began, with each line further out {@link #STEP_MS} earlier, its height slid between the two
 * readings either side of that moment, and the short delay means the readings it needs have almost
 * always arrived.
 *
 * <p><b>The moment moves on by exactly one frame each frame.</b> JavaFX starts its frames unevenly,
 * anywhere from 10 to 22 ms apart on the S9, while the phone shows them exactly 16.64 ms apart,
 * holding a few in a queue: both read from Android's own frame records on 2026-11-10. A frame drawn
 * at the moment it started would be up to 16 ms off from when it is seen, a small stutter a few
 * times a second. So {@link #drawnMoment} steps the drawn moment on by one frame period each frame
 * and eases it toward the frames' own clock, and jumps straight to that clock after a real stall.
 */
public final class ListeningBars extends HBox {

    /** Lines in the spread-out shape: three, then this many, at the same width and spacing. */
    static final int BARS = 13;
    private static final int MIDDLE = BARS / 2;
    private static final double BAR_WIDTH = 4;
    /** A line at full height. 26.4 is the first 22 made 1.2 times taller (the user, 2026-11-11). */
    private static final double BAR_HEIGHT = 26.4;
    private static final double GAP = 5;
    /** One rise and fall of a quiet line. */
    private static final Duration CYCLE = Duration.millis(450);
    /** The levels drawn from shortest to full height, in decibels below full scale. */
    private static final double LOWEST_DB = -60;
    private static final double LOUDEST_DB = -15;
    /** The shortest a speaking line is drawn, as a share of full height, so none vanishes. */
    private static final double SHORTEST = 0.12;
    /**
     * How long after the sound was heard the middle line shows it, in milliseconds. A line needs
     * the reading after its moment as well as the one before, and that reading is complete 37.5 ms
     * after the moment at the latest, so this leaves it 37.5 ms more to cross from the phone's
     * microphone thread.
     */
    static final double DELAY_MS = 75;
    /** How much earlier each line out from the middle shows the sound, in milliseconds. */
    static final double STEP_MS = 50;
    /** One frame at 60 a second, the first guess at the frame period, in nanoseconds. */
    private static final double SIXTIETH_NANOS = 1e9 / 60;
    /** How much of the gap between the frame period and the latest frame's gap is taken each frame. */
    private static final double PERIOD_EASE = 0.05;
    /** How much of the gap between the drawn moment and the frame's own start is closed each frame. */
    private static final double DRIFT_EASE = 0.1;
    /** A drawn moment this many frame periods away from the frame's start is a stall, and jumps. */
    private static final double STALL_PERIODS = 4;

    private final List<Rectangle> bars = new ArrayList<>();
    private final List<ScaleTransition> quietMotions = new ArrayList<>();
    private boolean listening;
    private boolean speaking;
    /** How many lines either side of the middle are showing, which grows by one a frame. */
    private int spread = 1;
    /** How much the lines changed in the last {@link #update}, for {@link ListeningMeter}. */
    private double lastMotion;
    /** Whether the last update's middle line wanted a reading that had not arrived yet. */
    private boolean lastWaited;
    /** Whether any line in the last update stood above the shortest, so had something to show. */
    private boolean lastLively;
    /**
     * When this sentence's sound began, on the frames' clock: the latest of the estimates each
     * update brings, because each one is a little early and never late.
     */
    private long soundStartedNanos = Long.MIN_VALUE;
    /** The moment the last frame drew, on the frames' clock; NaN before the first. */
    private double drawnNanos = Double.NaN;
    private long previousFrameNanos;
    /** How long a frame lasts, as the frames have been coming. */
    private double framePeriodNanos = SIXTIETH_NANOS;
    /** How far the drawn moment moved on in the last update. */
    private double lastStepNanos;

    public ListeningBars() {
        super(GAP);
        setAlignment(Pos.CENTER);
        setMinHeight(BAR_HEIGHT);
        setMaxHeight(BAR_HEIGHT);
        for (int i = 0; i < BARS; i++) {
            Rectangle bar = new Rectangle(BAR_WIDTH, BAR_HEIGHT, Tokens.TEXT_PRESET_LABEL);
            bars.add(bar);
            getChildren().add(bar);
        }
        for (int d = -1; d <= 1; d++) {
            ScaleTransition motion = new ScaleTransition(CYCLE, bars.get(MIDDLE + d));
            motion.setFromY(0.3);
            motion.setToY(1.0);
            motion.setAutoReverse(true);
            motion.setCycleCount(Animation.INDEFINITE);
            motion.setInterpolator(Interpolator.EASE_BOTH);
            // Each a third of a cycle behind the last, so the three never move together.
            motion.setDelay(CYCLE.multiply((d + 1) / 3.0));
            quietMotions.add(motion);
        }
        setListening(false);
    }

    /** Shows the quiet lines and starts them moving, or hides everything. Hidden takes no room. */
    public void setListening(boolean listening) {
        this.listening = listening;
        setVisible(listening);
        setManaged(listening);
        showQuiet();
        if (!listening) {
            quietMotions.forEach(ScaleTransition::stop);
        }
    }

    /** Whether the lines are showing. */
    public boolean isListening() {
        return listening;
    }

    /** Whether a voice has been heard since listening began, so the lines are blue and spread out. */
    public boolean isSpeaking() {
        return speaking;
    }

    /**
     * How much the last {@link #update} changed the lines: the sum of every line's change in height,
     * as a share of full height, plus one for each line that appeared. Zero when nothing moved.
     */
    double lastMotion() {
        return lastMotion;
    }

    /**
     * Whether the last {@link #update} wanted, for the middle line, a moment of sound whose reading
     * had not arrived yet, and drew the newest it had instead. Often means {@link #DELAY_MS} is too
     * short for the phone.
     */
    boolean lastWaited() {
        return lastWaited;
    }

    /** Whether any line in the last {@link #update} stood above the shortest. Still lines with
     *  nothing to show are not choppy, so {@link ListeningMeter} counts only these frames. */
    boolean lastLively() {
        return lastLively;
    }

    /** How far the drawn moment moved on in the last {@link #update}, in nanoseconds. */
    double lastStepNanos() {
        return lastStepNanos;
    }

    /** How long a frame lasts, as the frames have been coming, in nanoseconds. */
    double framePeriodNanos() {
        return framePeriodNanos;
    }

    /** The moment the last {@link #update} drew, on the frames' clock. For tests. */
    double lastDrawnNanos() {
        return drawnNanos;
    }

    /** How tall the middle line is drawn, as a share of full height. For tests. */
    double middleShare() {
        return bars.get(MIDDLE).getScaleY();
    }

    /** How many lines are showing. */
    int barsShowing() {
        return (int) bars.stream().filter(Rectangle::isVisible).count();
    }

    /**
     * Redraws for the microphone's latest loudness, as it stands at the frame starting at
     * {@code frameNanos}, on {@link System#nanoTime}'s clock. Called every frame while listening.
     */
    public void update(MicrophoneLevels sound, long frameNanos) {
        lastMotion = 0;
        lastWaited = false;
        lastLively = false;
        if (!listening) {
            return;
        }
        if (!speaking) {
            if (!SpeakingDetector.isVoice(sound.levelsDb())) {
                return;
            }
            speaking = true;
            quietMotions.forEach(ScaleTransition::stop);
            bars.forEach(bar -> bar.setFill(Tokens.TOGGLE_FIT_BORDER));
        }
        if (spread < MIDDLE) {
            spread++;
        }
        soundStartedNanos = Math.max(soundStartedNanos, sound.soundStartedNanos());
        double shownMs = (drawnMoment(frameNanos) - soundStartedNanos) / 1e6 - DELAY_MS;
        for (int i = 0; i < BARS; i++) {
            int distance = Math.abs(i - MIDDLE);
            Rectangle bar = bars.get(i);
            boolean shown = distance <= spread;
            if (shown != bar.isVisible()) {
                lastMotion += 1;
            }
            bar.setVisible(shown);
            bar.setManaged(shown);
            double db = levelAt(sound, shownMs - distance * STEP_MS, distance == 0);
            double share = Math.max(SHORTEST, Math.min(1, (db - LOWEST_DB) / (LOUDEST_DB - LOWEST_DB)));
            if (shown) {
                lastMotion += Math.abs(share - bar.getScaleY());
                lastLively |= share > SHORTEST;
            }
            bar.setScaleY(share);
        }
    }

    /**
     * The moment the frame starting at {@code frameNanos} draws: one frame period after the last
     * frame's, eased {@link #DRIFT_EASE} of the way toward {@code frameNanos}, or {@code frameNanos}
     * itself for the first frame and after a stall. The frame period follows the gaps between frames.
     */
    private double drawnMoment(long frameNanos) {
        if (Double.isNaN(drawnNanos)) {
            drawnNanos = frameNanos;
            lastStepNanos = 0;
        } else {
            double gap = Math.max(0, Math.min(frameNanos - previousFrameNanos, STALL_PERIODS * framePeriodNanos));
            framePeriodNanos += (gap - framePeriodNanos) * PERIOD_EASE;
            double before = drawnNanos;
            drawnNanos += framePeriodNanos;
            double behind = frameNanos - drawnNanos;
            if (Math.abs(behind) > STALL_PERIODS * framePeriodNanos) {
                drawnNanos = frameNanos;
            } else {
                drawnNanos += behind * DRIFT_EASE;
            }
            lastStepNanos = drawnNanos - before;
        }
        previousFrameNanos = frameNanos;
        return drawnNanos;
    }

    /**
     * How loud the sound was {@code atMs} after it began: slid between the two readings either side
     * of that moment, each reading standing for the middle of the sound it covers. Before the oldest
     * reading kept, the oldest; after the newest, the newest, which for the middle line
     * ({@code middle}) is noted in {@link #lastWaited}.
     */
    private double levelAt(MicrophoneLevels sound, double atMs, boolean middle) {
        int[] db = sound.levelsDb();
        if (db.length == 0 || sound.readings() <= 0) {
            return LOWEST_DB;
        }
        long newest = sound.readings() - 1;
        long firstInArray = sound.readings() - db.length;
        long oldest = Math.max(0, firstInArray);
        double index = atMs / (sound.readingMicros() / 1000.0) - 0.5;
        if (index > newest) {
            lastWaited |= middle;
            index = newest;
        }
        index = Math.max(index, oldest);
        long below = (long) Math.floor(index);
        long above = Math.min(newest, below + 1);
        double along = index - below;
        return db[(int) (below - firstInArray)] * (1 - along) + db[(int) (above - firstInArray)] * along;
    }

    /** Three gray lines rising and falling: how listening starts, before any voice. */
    private void showQuiet() {
        speaking = false;
        spread = 1;
        soundStartedNanos = Long.MIN_VALUE;
        drawnNanos = Double.NaN;
        framePeriodNanos = SIXTIETH_NANOS;
        lastStepNanos = 0;
        for (int i = 0; i < BARS; i++) {
            Rectangle bar = bars.get(i);
            boolean middleThree = Math.abs(i - MIDDLE) <= 1;
            bar.setVisible(middleThree);
            bar.setManaged(middleThree);
            bar.setFill(Tokens.TEXT_PRESET_LABEL);
            bar.setScaleY(1.0);
        }
        if (listening) {
            quietMotions.forEach(ScaleTransition::playFromStart);
        }
    }
}
