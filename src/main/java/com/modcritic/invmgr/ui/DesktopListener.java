package com.modcritic.invmgr.ui;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Voice Command's ears on a desktop: records from a microphone and hands the sound to the speech
 * recognizer, for {@link VoiceCommandSession}, which asks it once a frame how listening is going.
 *
 * <p>Two threads per sentence, as on the phone. The microphone thread reads {@link #READING_MS} of
 * sound at a time, measures how loud each piece was for the listening lines, and passes the sound
 * on; the recognizer's thread feeds it to the recognizer and every {@link #WORDS_EVERY_MS} reads
 * back the words so far. They are apart because reading the words back can take a while, and the
 * lines would freeze for that long if the microphone waited on it.
 *
 * <p>The microphone and the recognizer come in through two small interfaces, so a test can stand
 * in for both: {@link DesktopVoice} and {@link DesktopMicrophone} are the real ones.
 */
public final class DesktopListener implements VoiceCommandSession.Ears {

    /** The speech recognizer, as the listening threads use it. */
    interface Recognizer {

        /** Gets ready to listen, the first time only: 0 when ready. */
        int open();

        /** Begins a sentence: 0 when it can start. */
        int start();

        /** Hands over {@code count} samples recorded at {@code rate} samples a second. */
        int audio(short[] pcm, int count, int rate);

        /** The words so far, one line per stretch of speech, or null. */
        String text();

        /**
         * When the voice last stopped, in seconds from the start of the sentence's sound, as of the
         * last {@link #text}: -2 before anyone spoke, -1 while someone is speaking.
         */
        float voiceEnd();

        /** Ends the sentence and gives its final words, or null. */
        String finish();
    }

    /** A recording in progress, 16-bit mono. */
    interface Microphone {

        /** Samples a second. */
        int rate();

        /** Waits for {@code into.length} samples and returns how many came, or -1 when it stopped. */
        int read(short[] into);

        void close();
    }

    /** About how much sound one loudness reading covers, as on the phone. */
    static final int READING_MS = 25;
    /** How many readings are kept for the listening lines: the last 0.8 s of sound. */
    static final int LEVEL_COUNT = 32;
    /** The level given to silence, in decibels below full scale. */
    static final int SILENT_DB = -90;
    /** How often the words heard so far are read back, in milliseconds. */
    static final long WORDS_EVERY_MS = 500;
    /** The recognizer is handed a tenth of a second at a time, as on the phone. */
    static final int BATCHES_PER_SECOND = 10;

    private static final long NO_VOICE_END = Long.MIN_VALUE;
    private static final short[] END_OF_SOUND = new short[0];

    private final Recognizer recognizer;
    private final Function<String, Microphone> microphones;
    private final Supplier<String> device;

    /* Written by the listening threads, read by the app's once a frame. */
    private volatile int state = AndroidBridge.SPEECH_IDLE;
    private volatile String text = "";
    private volatile boolean stopRequested;
    private volatile Thread listener;
    private volatile long voiceEndedNanos = NO_VOICE_END;
    /**
     * The moment of the last sound the recognizer had been given when the words, and with them
     * {@link #voiceEndedNanos}, were last read from it.
     */
    private volatile long voiceCheckedNanos;

    private final Object levelLock = new Object();
    private final int[] levels = new int[LEVEL_COUNT];
    private long readings;
    private long readingNanos = READING_MS * 1_000_000L;
    /**
     * When this sentence's sound began, on {@link System#nanoTime}'s clock: the earliest moment any
     * reading implies, from when it arrived less the sound it and those before it cover. A reading
     * arrives after its sound and never before, so the earliest is the truest.
     */
    private long soundStartedNanos = Long.MAX_VALUE;

    /**
     * @param microphones opens the input device of the name given (blank for the system's
     *        default), or returns null when it will not open
     * @param device the input device chosen in Settings, asked at the start of each sentence
     */
    DesktopListener(Recognizer recognizer, Function<String, Microphone> microphones, Supplier<String> device) {
        this.recognizer = recognizer;
        this.microphones = microphones;
        this.device = device;
    }

    /**
     * This computer's ears: the recognizer the jar carries, and the input device {@code device}
     * names, or, when the app was started with {@code -Dinvmgr.voiceFeed=<file>}, that recording
     * played in place of the microphone (see {@link DesktopMicrophone#feed}).
     */
    public static VoiceCommandSession.Ears forThisComputer(Supplier<String> device) {
        String feed = System.getProperty("invmgr.voiceFeed");
        Function<String, Microphone> microphones = feed == null
                ? DesktopMicrophone::open : name -> DesktopMicrophone.feed(Path.of(feed));
        return new DesktopListener(new DesktopVoice(), microphones, device);
    }

    /**
     * Whether Voice Command can listen on this computer: this copy of the app carries the speech
     * recognizer for its system. A Mac, or a build made without the recognizer, cannot.
     */
    public static boolean canListenHere() {
        return DesktopVoice.isAvailable();
    }

    /**
     * Finds out whether this computer has any input device Voice Command could record from, on a
     * thread of its own, since asking can take half a minute (see {@link DesktopMicrophone#lookUp}).
     * The answer arrives on that thread, or as a failure if the sound system threw.
     */
    public static CompletableFuture<Boolean> findMicrophone() {
        return DesktopMicrophone.lookUp().thenApply(inputs -> !inputs.isEmpty());
    }

    /**
     * Starts looking up this computer's microphones now, on a thread of its own, so they are kept
     * by the time Voice Command first listens and it records at once (see
     * {@link DesktopMicrophone#open}), and the Settings dropdown is ready. The app calls it at
     * every launch on a desktop.
     */
    public static void lookAhead() {
        DesktopMicrophone.lookUp();
    }

    @Override
    public void start() {
        if (listener != null) {
            return;
        }
        stopRequested = false;
        text = "";
        voiceEndedNanos = NO_VOICE_END;
        voiceCheckedNanos = 0;
        synchronized (levelLock) {
            Arrays.fill(levels, SILENT_DB);
            readings = 0;
            soundStartedNanos = Long.MAX_VALUE;
        }
        state = AndroidBridge.SPEECH_LISTENING;
        Thread thread = new Thread(this::listen, "InvMgr Voice Command");
        thread.setDaemon(true);
        listener = thread;
        thread.start();
    }

    @Override
    public void stop() {
        stopRequested = true;
    }

    @Override
    public int state() {
        return state;
    }

    @Override
    public String heard() {
        return text;
    }

    /**
     * How long the speaker had been quiet in the sound the recognizer had been given when it was
     * last asked, not up to now: in between, they may have started talking again without anyone
     * knowing yet, and counting that time as quiet stopped a sentence just as "ID" was being said
     * (a phone recording, 2026-11-21). Not up to when the reading finished either, since reading
     * the words takes time and that sound was not in it: on a Galaxy S9 a reading takes about
     * 0.6 s, and counted to its end, 0.33 s of quiet passed for 1.03 s. So a stop always rests on
     * sound that itself held the quiet. The two times are read in the opposite order to how they
     * are written, so a reading caught halfway through coming in can only make the quiet look
     * shorter.
     */
    @Override
    public int millisSinceVoice() {
        long checked = voiceCheckedNanos;
        long ended = voiceEndedNanos;
        return ended == NO_VOICE_END
                ? -1 : (int) Math.max(0, Math.min(Integer.MAX_VALUE, (checked - ended) / 1_000_000));
    }

    @Override
    public MicrophoneLevels levels() {
        synchronized (levelLock) {
            if (readings == 0) {
                return MicrophoneLevels.NONE;
            }
            return new MicrophoneLevels(levels.clone(), (int) (readingNanos / 1000), readings, soundStartedNanos);
        }
    }

    /** Whether a sentence's threads are still running; for tests. */
    boolean isRunning() {
        return listener != null;
    }

    /**
     * The microphone thread, which also finishes the sentence. It opens the microphone first and
     * leaves loading the speech model to the recognizer's thread, so what is said while the model
     * loads waits in the queue rather than being lost: the first load after a launch took 6.5 s in
     * a test VM (measured 2026-11-14), and the listening lines are already up by then.
     */
    private void listen() {
        Microphone microphone = null;
        Thread recognizing = null;
        BlockingQueue<short[]> sound = new LinkedBlockingQueue<>();
        long pressed = System.nanoTime();
        try {
            microphone = microphones.apply(device.get());
            if (microphone == null) {
                state = AndroidBridge.SPEECH_FAILED;
                return;
            }
            long recording = System.nanoTime() - pressed;
            int rate = microphone.rate();
            int pieceLength = Math.max(1, rate * READING_MS / 1000);
            synchronized (levelLock) {
                readingNanos = pieceLength * 1_000_000_000L / rate;
            }
            recognizing = new Thread(() -> recognize(sound, rate, pressed, recording), "InvMgr Voice Command recognizer");
            recognizing.setDaemon(true);
            recognizing.start();
            while (!stopRequested) {
                short[] piece = new short[pieceLength];
                int read = microphone.read(piece);
                if (read < 0) {
                    System.err.println("InvMgr: Voice Command's microphone stopped recording");
                    state = AndroidBridge.SPEECH_FAILED;
                    break;
                }
                if (read == 0) {
                    continue;
                }
                addLevel(piece, read);
                sound.add(read == pieceLength ? piece : Arrays.copyOf(piece, read));
            }
        } finally {
            if (microphone != null) {
                microphone.close();
            }
            if (recognizing != null) {
                sound.add(END_OF_SOUND);
                joinUninterruptibly(recognizing);
            }
            String last = recognizer.finish();
            if (last != null) {
                text = last;
            }
            if (state == AndroidBridge.SPEECH_LISTENING) {
                state = AndroidBridge.SPEECH_DONE;
            }
            listener = null;
        }
    }

    /** Adds the loudness of the first {@code count} samples as one reading. */
    private void addLevel(short[] samples, int count) {
        int db = decibels(samples, count);
        long now = System.nanoTime();
        synchronized (levelLock) {
            System.arraycopy(levels, 1, levels, 0, LEVEL_COUNT - 1);
            levels[LEVEL_COUNT - 1] = db;
            readings++;
            soundStartedNanos = Math.min(soundStartedNanos, now - readings * readingNanos);
        }
    }

    /**
     * How loud {@code count} samples are, in decibels below full scale: 0 is the loudest a
     * recording can be, and a quiet room sits around -60. Never below {@link #SILENT_DB}.
     */
    static int decibels(short[] samples, int count) {
        double sum = 0;
        for (int i = 0; i < count; i++) {
            sum += (double) samples[i] * samples[i];
        }
        double rms = count > 0 ? Math.sqrt(sum / count) : 0;
        return rms <= 0 ? SILENT_DB : (int) Math.max(SILENT_DB, Math.round(20 * Math.log10(rms / 32768)));
    }

    /**
     * The recognizer's thread: loads the speech model the first time, then feeds it the sound in
     * tenths of a second, and every {@link #WORDS_EVERY_MS} reads back the words so far and when the
     * voice last stopped. Ends at {@link #END_OF_SOUND}, having fed everything before it. A model
     * that will not load ends the sentence as unavailable.
     *
     * @param pressed when listening started, on {@link System#nanoTime}'s clock
     * @param recording how long after that the microphone was recording, in nanoseconds
     */
    private void recognize(BlockingQueue<short[]> sound, int rate, long pressed, long recording) {
        if (recognizer.open() != 0 || recognizer.start() != 0) {
            state = AndroidBridge.SPEECH_UNAVAILABLE;
            stopRequested = true;
            return;
        }
        // One line a sentence, for anyone wondering why the first words were slow to appear.
        System.out.println("InvMgr: Voice Command recording " + recording / 1_000_000
                + " ms after the press, the speech model ready after " + (System.nanoTime() - pressed) / 1_000_000 + " ms");
        short[] batch = new short[Math.max(1, rate / BATCHES_PER_SECOND)];
        int filled = 0;
        long fed = 0;
        long nextWords = System.nanoTime() + WORDS_EVERY_MS * 1_000_000L;
        while (true) {
            short[] piece = takeUninterruptibly(sound);
            if (piece == END_OF_SOUND) {
                break;
            }
            int from = 0;
            while (from < piece.length) {
                int count = Math.min(piece.length - from, batch.length - filled);
                System.arraycopy(piece, from, batch, filled, count);
                filled += count;
                from += count;
                if (filled == batch.length) {
                    recognizer.audio(batch, filled, rate);
                    fed += filled;
                    filled = 0;
                }
            }
            if (System.nanoTime() >= nextWords) {
                long heardUpTo = fed;
                String words = recognizer.text();
                if (words != null) {
                    text = words;
                }
                float ended = recognizer.voiceEnd();
                long started;
                synchronized (levelLock) {
                    started = soundStartedNanos;
                }
                // Both on the sound's own clock: the recognizer counts its voice end from the
                // first sound it was given, and the words cover what it had been given so far.
                voiceEndedNanos = ended < 0 ? NO_VOICE_END : started + (long) (ended * 1e9);
                voiceCheckedNanos = started + heardUpTo * 1_000_000_000L / rate;
                nextWords = System.nanoTime() + WORDS_EVERY_MS * 1_000_000L;
            }
        }
        if (filled > 0) {
            recognizer.audio(batch, filled, rate);
        }
    }

    private static short[] takeUninterruptibly(BlockingQueue<short[]> queue) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return queue.take();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void joinUninterruptibly(Thread thread) {
        boolean interrupted = false;
        while (thread.isAlive()) {
            try {
                thread.join();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
