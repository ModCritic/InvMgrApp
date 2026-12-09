package com.modcritic.invmgr.ui;

import com.modcritic.invmgr.Verbose;
import java.util.Locale;

/**
 * Measures how smoothly Voice Command's listening lines move, for the verbose topic
 * {@code listening}. Only frames while the lines are blue count, because before that the three gray
 * lines are moved by JavaFX's own animations rather than by each frame's redraw.
 *
 * <p>Once a second it prints how many frames there were, how many had something to show (a line
 * above the shortest; lines resting at the bottom in a pause are still, not choppy), in how many of
 * those the lines moved, in how many the middle line had to wait for a reading that had not arrived
 * ({@link ListeningBars#lastWaited}), in how many of those with something to show the moment drawn
 * moved on unevenly (more than a quarter of a frame away from one frame period), how many were missed (a gap longer than {@link #MISSED_GAP_MS}, which at 60 frames a second means at
 * least one frame never came), the longest gap, and the longest that Voice Command's own work in a
 * frame took (reading the microphone's levels and the words so far, and redrawing the lines); when
 * listening ends it prints
 * the same over the whole sentence. <b>Lines that hold still for several frames and then jump are
 * what looks choppy</b>, even when every frame arrives on time, so "moved" matters as much as
 * "missed".
 */
final class ListeningMeter {

    /** A gap between two frames longer than this means one was missed at 60 a second. */
    static final double MISSED_GAP_MS = 20;
    private static final long SECOND_NANOS = 1_000_000_000L;
    /** A change in the lines smaller than this, in shares of full height, is not movement. */
    private static final double STILL = 1e-4;

    /** One stretch of frames: a second, or the whole sentence. */
    private static final class Tally {
        int frames;
        int lively;
        int moved;
        int waited;
        int uneven;
        int missed;
        double longestGapMs;
        double longestWorkMs;

        void add(double gapMs, double motion, boolean hadSomethingToShow, boolean wasWaiting,
                 boolean stepWasUneven, double workMs) {
            frames++;
            if (hadSomethingToShow) {
                lively++;
                if (motion > STILL) {
                    moved++;
                }
                if (stepWasUneven) {
                    uneven++;
                }
            }
            if (wasWaiting) {
                waited++;
            }
            if (gapMs > MISSED_GAP_MS) {
                missed++;
            }
            longestGapMs = Math.max(longestGapMs, gapMs);
            longestWorkMs = Math.max(longestWorkMs, workMs);
        }

        String line(String what) {
            return String.format(Locale.ROOT,
                    "%s frames=%d lively=%d moved=%d waited=%d uneven=%d missed=%d longestGap=%.1f longestWork=%.2f",
                    what, frames, lively, moved, waited, uneven, missed, longestGapMs, longestWorkMs);
        }
    }

    private Tally second = new Tally();
    private Tally sentence = new Tally();
    private long previousNanos = -1;
    private long secondStartNanos = -1;

    /**
     * One frame.
     *
     * @param pulseNanos when the frame started, on JavaFX's pulse clock
     * @param motion how much the lines changed this frame, from {@link ListeningBars#lastMotion}
     * @param lively whether any line had something to show, from {@link ListeningBars#lastLively}
     * @param waited whether the middle line waited for a reading, from {@link ListeningBars#lastWaited}
     * @param stepNanos how far the moment drawn moved on, from {@link ListeningBars#lastStepNanos}
     * @param periodNanos how long a frame lasts, from {@link ListeningBars#framePeriodNanos}
     * @param workNanos how long Voice Command's work in this frame took
     */
    void frame(long pulseNanos, double motion, boolean lively, boolean waited, double stepNanos,
               double periodNanos, long workNanos) {
        if (previousNanos >= 0) {
            double gapMs = (pulseNanos - previousNanos) / 1e6;
            boolean uneven = Math.abs(stepNanos - periodNanos) > periodNanos / 4;
            second.add(gapMs, motion, lively, waited, uneven, workNanos / 1e6);
            sentence.add(gapMs, motion, lively, waited, uneven, workNanos / 1e6);
        } else {
            secondStartNanos = pulseNanos;
        }
        previousNanos = pulseNanos;
        if (pulseNanos - secondStartNanos >= SECOND_NANOS) {
            Tally done = second;
            Verbose.log(Verbose.Topic.LISTENING, () -> done.line("second"));
            second = new Tally();
            secondStartNanos = pulseNanos;
        }
    }

    /** Listening ended: prints the whole sentence's numbers, and starts over for the next one. */
    void finish() {
        if (sentence.frames > 0) {
            Tally done = sentence;
            Verbose.log(Verbose.Topic.LISTENING, () -> done.line("sentence"));
        }
        second = new Tally();
        sentence = new Tally();
        previousNanos = -1;
    }
}
