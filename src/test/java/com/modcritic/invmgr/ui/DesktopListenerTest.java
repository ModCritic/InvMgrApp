package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * The desktop's listening threads, with a stand-in microphone and recognizer: every sample
 * recorded reaches the recognizer, the words arrive while listening and the final ones at the end,
 * and each way of failing gives its own state.
 */
class DesktopListenerTest {

    /**
     * A recognizer that keeps what it was handed and answers with fixed words. Its {@code open}
     * takes {@code openMillis}, as loading the real model does.
     */
    private static final class FakeRecognizer implements DesktopListener.Recognizer {
        volatile int openAnswer;
        volatile int openMillis;
        volatile int firstSample = Integer.MIN_VALUE;
        final AtomicInteger samples = new AtomicInteger();
        final List<Integer> rates = new ArrayList<>();
        volatile float voiceEnd = -2;
        /** When set, the voice ends at the latest sound given, wherever that is. */
        volatile boolean voiceEndsAtLatestSound;
        /** How long reading the words takes, as on a slow phone. */
        volatile int textMillis;
        volatile boolean finished;

        @Override
        public int open() {
            try {
                Thread.sleep(openMillis);
            } catch (InterruptedException e) {
                return -1;
            }
            return openAnswer;
        }

        @Override
        public int start() {
            return 0;
        }

        @Override
        public synchronized int audio(short[] pcm, int count, int rate) {
            if (firstSample == Integer.MIN_VALUE) {
                firstSample = pcm[0];
            }
            samples.addAndGet(count);
            rates.add(rate);
            return 0;
        }

        @Override
        public String text() {
            try {
                Thread.sleep(textMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "kitchen set";
        }

        @Override
        public float voiceEnd() {
            return voiceEndsAtLatestSound ? samples.get() / 16000f : voiceEnd;
        }

        @Override
        public String finish() {
            finished = true;
            return "kitchen set\n15 17 13";
        }
    }

    /**
     * A microphone giving {@code value} in every sample, in real time, until it stops after
     * {@code stopAfterReads} reads, or goes quiet (gives nothing) after {@code quietAfterReads}.
     */
    private static final class FakeMicrophone implements DesktopListener.Microphone {
        final short value;
        final int stopAfterReads;
        final int quietAfterReads;
        final AtomicInteger delivered = new AtomicInteger();
        volatile boolean closed;
        private int reads;

        FakeMicrophone(short value, int stopAfterReads) {
            this(value, stopAfterReads, Integer.MAX_VALUE);
        }

        FakeMicrophone(short value, int stopAfterReads, int quietAfterReads) {
            this.value = value;
            this.stopAfterReads = stopAfterReads;
            this.quietAfterReads = quietAfterReads;
        }

        @Override
        public int rate() {
            return 16000;
        }

        @Override
        public int read(short[] into) {
            if (++reads > stopAfterReads) {
                return -1;
            }
            try {
                Thread.sleep(DesktopListener.READING_MS);
            } catch (InterruptedException e) {
                return -1;
            }
            if (reads > quietAfterReads) {
                return 0;
            }
            Arrays.fill(into, value);
            delivered.addAndGet(into.length);
            return into.length;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /**
     * A microphone in a room where someone started speaking at {@code since}, on
     * {@link System#nanoTime}'s clock: it hears only what is said after it opens. Each sample holds
     * its own place in the speech, counted from {@code since}, so the first sample a recognizer gets
     * says how much of the start it missed.
     */
    private static final class LiveMicrophone implements DesktopListener.Microphone {
        private int next;

        LiveMicrophone(long since) {
            next = (int) ((System.nanoTime() - since) * 16_000 / 1_000_000_000L);
        }

        @Override
        public int rate() {
            return 16000;
        }

        @Override
        public int read(short[] into) {
            try {
                Thread.sleep(DesktopListener.READING_MS);
            } catch (InterruptedException e) {
                return -1;
            }
            for (int i = 0; i < into.length; i++) {
                into[i] = (short) Math.min(Short.MAX_VALUE, next++);
            }
            return into.length;
        }

        @Override
        public void close() {
        }
    }

    private static void waitFor(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("waited 5 s for " + what);
            }
            Thread.sleep(5);
        }
    }

    @Test
    void everySampleRecordedReachesTheRecognizerAndTheFinalWordsArriveAtTheEnd() throws Exception {
        FakeRecognizer recognizer = new FakeRecognizer();
        FakeMicrophone microphone = new FakeMicrophone((short) 1000, Integer.MAX_VALUE);
        DesktopListener ears = new DesktopListener(recognizer, device -> microphone, () -> "");
        ears.start();
        assertEquals(AndroidBridge.SPEECH_LISTENING, ears.state());
        waitFor(() -> ears.heard().equals("kitchen set"), "the words so far");
        ears.stop();
        waitFor(() -> !ears.isRunning(), "listening to end");
        assertEquals(AndroidBridge.SPEECH_DONE, ears.state());
        assertEquals("kitchen set\n15 17 13", ears.heard(), "the final words replace the ones so far");
        assertEquals(microphone.delivered.get(), recognizer.samples.get(),
                "nothing recorded is lost on the way, the last part batch included");
        assertTrue(recognizer.rates.stream().allMatch(rate -> rate == 16000));
        assertTrue(microphone.closed, "the microphone is let go");
    }

    @Test
    void aPartBatchLeftAtTheEndStillReachesTheRecognizer() throws Exception {
        FakeRecognizer recognizer = new FakeRecognizer();
        // Five readings of 400 samples: one whole batch of 1,600 and 400 over.
        FakeMicrophone microphone = new FakeMicrophone((short) 1000, Integer.MAX_VALUE, 5);
        DesktopListener ears = new DesktopListener(recognizer, device -> microphone, () -> "");
        ears.start();
        waitFor(() -> microphone.delivered.get() == 2000, "five readings");
        ears.stop();
        waitFor(() -> !ears.isRunning(), "listening to end");
        assertEquals(2000, recognizer.samples.get(), "the last 400 are handed over at the end");
    }

    @Test
    void whatIsSaidWhileTheModelLoadsStillReachesTheRecognizer() throws Exception {
        FakeRecognizer recognizer = new FakeRecognizer();
        recognizer.openMillis = 300;
        long pressed = System.nanoTime();
        DesktopListener ears = new DesktopListener(recognizer, device -> new LiveMicrophone(pressed), () -> "");
        ears.start();
        waitFor(() -> ears.heard().equals("kitchen set"), "the words so far");
        ears.stop();
        waitFor(() -> !ears.isRunning(), "listening to end");
        // 800 samples are the first 50 ms; loading the model first would lose 300 ms, 4,800 samples.
        assertTrue(recognizer.firstSample >= 0 && recognizer.firstSample < 800,
                "the recognizer hears from the press on, not from when the model was ready: " + recognizer.firstSample);
        assertEquals(AndroidBridge.SPEECH_DONE, ears.state());
    }

    @Test
    void aRecognizerThatWillNotOpenIsUnavailableAndTheMicrophoneIsLetGo() throws Exception {
        FakeRecognizer recognizer = new FakeRecognizer();
        recognizer.openAnswer = -1;
        FakeMicrophone microphone = new FakeMicrophone((short) 0, Integer.MAX_VALUE);
        DesktopListener ears = new DesktopListener(recognizer, device -> microphone, () -> "");
        ears.start();
        waitFor(() -> !ears.isRunning(), "listening to end");
        assertEquals(AndroidBridge.SPEECH_UNAVAILABLE, ears.state());
        assertTrue(microphone.closed, "the microphone opened while the model loaded is closed again");
        assertEquals(0, recognizer.samples.get(), "nothing reaches a recognizer that did not open");
    }

    @Test
    void aMicrophoneThatWillNotOpenFailsAndTheSentenceIsStillEnded() throws Exception {
        FakeRecognizer recognizer = new FakeRecognizer();
        DesktopListener ears = new DesktopListener(recognizer, device -> null, () -> "");
        ears.start();
        waitFor(() -> !ears.isRunning(), "listening to end");
        assertEquals(AndroidBridge.SPEECH_FAILED, ears.state());
        assertTrue(recognizer.finished, "the recognizer's sentence is ended, not left open");
    }

    @Test
    void aMicrophoneThatStopsRecordingFails() throws Exception {
        DesktopListener ears = new DesktopListener(new FakeRecognizer(),
                device -> new FakeMicrophone((short) 0, 4), () -> "");
        ears.start();
        waitFor(() -> !ears.isRunning(), "listening to end");
        assertEquals(AndroidBridge.SPEECH_FAILED, ears.state());
    }

    @Test
    void theInputDeviceChosenInSettingsIsTheOneOpened() throws Exception {
        List<String> asked = new ArrayList<>();
        DesktopListener ears = new DesktopListener(new FakeRecognizer(), device -> {
            asked.add(device);
            return null;
        }, () -> "Microphone (USB Audio Device)");
        ears.start();
        waitFor(() -> !ears.isRunning(), "listening to end");
        assertEquals(List.of("Microphone (USB Audio Device)"), asked);
    }

    @Test
    void theLoudnessReadingsFollowTheSound() throws Exception {
        DesktopListener ears = new DesktopListener(new FakeRecognizer(),
                device -> new FakeMicrophone((short) 16384, Integer.MAX_VALUE), () -> "");
        assertEquals(MicrophoneLevels.NONE, ears.levels(), "no readings before listening");
        ears.start();
        waitFor(() -> ears.levels().readings() >= 3, "three readings");
        MicrophoneLevels levels = ears.levels();
        assertEquals(-6, levels.levelsDb()[DesktopListener.LEVEL_COUNT - 1], "half of full scale is -6 dB");
        assertEquals(DesktopListener.SILENT_DB, levels.levelsDb()[0], "older slots start silent");
        assertEquals(25_000, levels.readingMicros(), "400 samples at 16 kHz are 25 ms");
        assertTrue(levels.soundStartedNanos() <= System.nanoTime());
        ears.stop();
        waitFor(() -> !ears.isRunning(), "listening to end");
    }

    @Test
    void theQuietCountsOnlyUpToTheLatestReadingOfTheWords() throws Exception {
        FakeRecognizer recognizer = new FakeRecognizer();
        recognizer.voiceEnd = 0.0f;
        DesktopListener ears = new DesktopListener(recognizer,
                device -> new FakeMicrophone((short) 100, Integer.MAX_VALUE), () -> "");
        ears.start();
        waitFor(() -> ears.millisSinceVoice() >= 0, "the voice end to be read");
        java.util.Set<Integer> seen = new java.util.TreeSet<>();
        long end = System.nanoTime() + 1_200_000_000L;
        while (System.nanoTime() < end) {
            seen.add(ears.millisSinceVoice());
            Thread.sleep(10);
        }
        ears.stop();
        waitFor(() -> !ears.isRunning(), "listening to end");
        // The words are read every half second, so 1.2 s sees three or four readings. Counted up to
        // the present moment instead, the quiet would take a new value almost every sample.
        assertTrue(seen.size() <= 5, "it moves only when the words are read again: " + seen);
    }

    @Test
    void theQuietCountsOnlyTheSoundASlowReadingCovered() throws Exception {
        FakeRecognizer recognizer = new FakeRecognizer();
        recognizer.textMillis = 700;
        recognizer.voiceEndsAtLatestSound = true;
        DesktopListener ears = new DesktopListener(recognizer,
                device -> new FakeMicrophone((short) 100, Integer.MAX_VALUE), () -> "");
        ears.start();
        waitFor(() -> ears.millisSinceVoice() >= 0, "the voice end to be read");
        int most = 0;
        long end = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < end) {
            most = Math.max(most, ears.millisSinceVoice());
            Thread.sleep(10);
        }
        ears.stop();
        waitFor(() -> !ears.isRunning(), "listening to end");
        // The voice ended at the last sound each reading was given, so there was no quiet in it.
        // Counted to when the reading finished, the 700 ms it took would pass for quiet.
        assertTrue(most < 200, "the quiet is in the sound read, not the time reading took: " + most);
    }

    @Test
    void whenTheVoiceStoppedBecomesHowLongAgo() throws Exception {
        FakeRecognizer recognizer = new FakeRecognizer();
        DesktopListener ears = new DesktopListener(recognizer,
                device -> new FakeMicrophone((short) 100, Integer.MAX_VALUE), () -> "");
        ears.start();
        waitFor(() -> ears.heard().equals("kitchen set"), "the first reading of the words");
        assertEquals(-1, ears.millisSinceVoice(), "nobody has stopped speaking yet");
        recognizer.voiceEnd = 0.0f;
        waitFor(() -> ears.millisSinceVoice() >= 0, "the voice end to be read");
        assertTrue(ears.millisSinceVoice() < 10_000);
        ears.stop();
        waitFor(() -> !ears.isRunning(), "listening to end");
    }

    @Test
    void startingWhileListeningChangesNothing() throws Exception {
        AtomicInteger opened = new AtomicInteger();
        DesktopListener ears = new DesktopListener(new FakeRecognizer(), device -> {
            opened.incrementAndGet();
            return new FakeMicrophone((short) 0, Integer.MAX_VALUE);
        }, () -> "");
        ears.start();
        waitFor(() -> opened.get() == 1, "the microphone to open");
        ears.start();
        Thread.sleep(100);
        assertEquals(1, opened.get(), "one sentence at a time");
        ears.stop();
        waitFor(() -> !ears.isRunning(), "listening to end");
        assertFalse(ears.isRunning());
    }

    @Test
    void decibelsBelowFullScale() {
        short[] full = new short[400];
        Arrays.fill(full, Short.MAX_VALUE);
        assertEquals(0, DesktopListener.decibels(full, 400));
        short[] tenth = new short[400];
        Arrays.fill(tenth, (short) 3277);
        assertEquals(-20, DesktopListener.decibels(tenth, 400));
        assertEquals(DesktopListener.SILENT_DB, DesktopListener.decibels(new short[400], 400));
        short[] faint = new short[400];
        faint[0] = 1;
        assertEquals(DesktopListener.SILENT_DB, DesktopListener.decibels(faint, 400),
                "never below the silent floor");
    }
}
