package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;

/**
 * The listening lines move every frame at an even pace, however the microphone's readings arrive.
 * The readings here arrive the way the phone sends them: one per 25 ms of sound, each a little
 * late by a varying amount, with the moment the sound began estimated a little early by a varying
 * amount on each frame.
 */
class ListeningBarsTest extends ApplicationTest {

    private static final long FRAME_NANOS = 16_666_667;
    private static final long READING_NANOS = 25_000_000;
    private static final long SOUND_START = 5_000_000_000L;
    /** Room noise for the first 20 readings, then a voice rising 1 dB per reading from -55 dB. */
    private static final int ROOM_READINGS = 20;

    private ListeningBars bars;

    @Override
    public void start(Stage stage) {
        bars = new ListeningBars();
        stage.setScene(new Scene(new StackPane(bars), 300, 100));
        stage.show();
    }

    private static int level(long reading) {
        return reading < ROOM_READINGS ? -70 : (int) Math.min(-15, -55 + (reading - ROOM_READINGS));
    }

    /** Up to 20 ms late, varying from reading to reading. */
    private static long lateness(long reading) {
        return (reading * 7919 % 21) * 1_000_000;
    }

    /** The readings that have arrived by {@code now}, as the phone would report them then. */
    private static MicrophoneLevels heardBy(long now, long stalledAfter, int frame) {
        long count = 0;
        while (count < stalledAfter
                && SOUND_START + (count + 1) * READING_NANOS + lateness(count) <= now) {
            count++;
        }
        int[] levels = new int[32];
        for (int i = 0; i < levels.length; i++) {
            long reading = count - levels.length + i;
            levels[i] = reading < 0 ? -90 : level(reading);
        }
        // Each frame's estimate of the start is early by 0 to 8 ms, as the bridge's are.
        long early = (frame * 5 % 9) * 1_000_000L;
        return new MicrophoneLevels(levels, 25_000, count, SOUND_START - early);
    }

    /** Plays frames from {@code firstFrame}; returns the middle line's height after each. */
    private List<Double> play(int firstFrame, int frames, long stalledAfter, List<Boolean> waited) {
        return play(firstFrame, frames, stalledAfter, waited, f -> SOUND_START + f * FRAME_NANOS);
    }

    /** The same, with each frame starting when {@code startOf} says. */
    private List<Double> play(int firstFrame, int frames, long stalledAfter, List<Boolean> waited,
                              java.util.function.IntToLongFunction startOf) {
        List<Double> heights = new ArrayList<>();
        interact(() -> {
            for (int f = firstFrame; f < firstFrame + frames; f++) {
                long now = startOf.applyAsLong(f);
                bars.update(heardBy(now, stalledAfter, f), now);
                heights.add(bars.middleShare());
                waited.add(bars.lastWaited());
            }
        });
        return heights;
    }

    @Test
    void theMiddleLineClimbsARisingVoiceByTheSameAmountEveryFrame() {
        interact(() -> bars.setListening(true));
        List<Boolean> waited = new ArrayList<>();
        // 1 dB per 25 ms over the 45 dB the lines span is this much height per frame.
        double perFrame = (1.0 / 45) * FRAME_NANOS / READING_NANOS;
        List<Double> heights = play(0, 150, Long.MAX_VALUE, waited);
        assertTrue(bars.isSpeaking());
        // The middle line shows the sound 75 ms after it was heard: frames whose moment is inside
        // the rise, past the first few frames the start estimate needs to settle.
        int checked = 0;
        for (int f = 50; f < 95; f++) {
            double step = heights.get(f) - heights.get(f - 1);
            assertTrue(Math.abs(step - perFrame) <= perFrame * 0.25,
                    "frame " + f + " moved " + step + ", not about " + perFrame + ": " + heights);
            assertFalse(waited.get(f), "frame " + f + " waited for a reading");
            checked++;
        }
        assertEquals(45, checked);
    }

    /**
     * JavaFX starts frames unevenly while the screen shows them evenly: here every fourth frame
     * starts 14 ms late and the next one on time. Drawing each frame at its own start would move the
     * line almost twice as far on the late frame and hardly at all on the next.
     */
    @Test
    void theMiddleLineMovesEvenlyWhenFramesStartUnevenly() {
        interact(() -> bars.setListening(true));
        List<Boolean> waited = new ArrayList<>();
        double perFrame = (1.0 / 45) * FRAME_NANOS / READING_NANOS;
        List<Double> heights = play(0, 150, Long.MAX_VALUE, waited,
                f -> SOUND_START + f * FRAME_NANOS + (f % 4 == 3 ? 14_000_000 : 0));
        for (int f = 55; f < 95; f++) {
            double step = heights.get(f) - heights.get(f - 1);
            assertTrue(Math.abs(step - perFrame) <= perFrame * 0.25,
                    "frame " + f + " moved " + step + ", not about " + perFrame + ": " + heights);
        }
        assertTrue(bars.lastStepNanos() > 0);
    }

    /** After frames stop for a while, the moment drawn jumps to the frame's own start at once. */
    @Test
    void afterAStallTheDrawnMomentCatchesUpAtOnce() {
        interact(() -> bars.setListening(true));
        List<Boolean> waited = new ArrayList<>();
        play(0, 60, Long.MAX_VALUE, waited);
        // 300 ms with no frames at all, then frames again.
        play(78, 3, Long.MAX_VALUE, waited);
        double step = bars.lastStepNanos();
        assertEquals(FRAME_NANOS, step, FRAME_NANOS * 0.25, "one frame on after catching up, was " + step);
    }

    /** At 50 frames a second the frame period follows, and the moment drawn stays with the frames. */
    @Test
    void theDrawnMomentKeepsUpWhenFramesAreNotSixtyASecond() {
        interact(() -> bars.setListening(true));
        List<Boolean> waited = new ArrayList<>();
        long fiftieth = 20_000_000;
        play(0, 200, Long.MAX_VALUE, waited, f -> SOUND_START + f * fiftieth);
        assertEquals(fiftieth, bars.framePeriodNanos(), 1_000_000);
        assertEquals(SOUND_START + 199 * fiftieth, bars.lastDrawnNanos(), 2_000_000);
    }

    @Test
    void aStalledMicrophoneHoldsTheNewestReadingAndSaysSo() {
        interact(() -> bars.setListening(true));
        List<Boolean> waited = new ArrayList<>();
        List<Double> heights = play(0, 130, 60, waited);
        // Reading 60 is heard by 1.5 s and arrives a little later; from about 1.6 s the middle
        // line wants sound that never came, so it holds still and says it waited.
        assertTrue(waited.get(129), "the last frame waited");
        assertEquals(heights.get(128), heights.get(129), 1e-12, "and held still");
        assertFalse(waited.get(80), "a frame inside the readings did not wait");
    }

    @Test
    void theBridgesFormIsReadAsThreeNumbersThenTheReadings() {
        MicrophoneLevels read = MicrophoneLevels.fromBridge(new int[] {25_000, 7, 175_000, -70, -60, -50}, 1_000_000_000L);
        assertEquals(25_000, read.readingMicros());
        assertEquals(7, read.readings());
        assertEquals(1_000_000_000L - 175_000_000L, read.soundStartedNanos());
        assertArrayEquals(new int[] {-70, -60, -50}, read.levelsDb());
        assertSame(MicrophoneLevels.NONE, MicrophoneLevels.fromBridge(null, 0));
        assertSame(MicrophoneLevels.NONE, MicrophoneLevels.fromBridge(new int[] {0, 1, 2, -60}, 0));
        assertSame(MicrophoneLevels.NONE, MicrophoneLevels.fromBridge(Arrays.copyOf(new int[] {25_000}, 2), 0));
    }
}
