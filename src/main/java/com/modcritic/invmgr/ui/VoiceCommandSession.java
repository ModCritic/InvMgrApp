package com.modcritic.invmgr.ui;

import com.modcritic.invmgr.Verbose;
import com.modcritic.invmgr.engine.VoiceCommand;
import com.modcritic.invmgr.model.Preset;
import com.modcritic.invmgr.model.Units;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.animation.AnimationTimer;

/**
 * Voice Command from the triple tap to a filled-in Add Item: opens the dialog with its listening
 * lines, starts the recognizer, stops listening by the rule below, and then fills the boxes once,
 * from the final words. The dialog stays open, so the person checks it and presses Confirm.
 *
 * <p><b>Once, at the end, on purpose.</b> Filling the boxes from the words so far meant numbers
 * appeared and then changed while the person was still talking, because the recognizer revises its
 * guesses as more of the sentence arrives; that was the first thing the user noticed on the phone.
 *
 * <p><b>When listening stops:</b> once a name and three numbers have been heard and the speaker
 * has then been quiet for a second. That covers "ID" too, since words after "ID" keep the speaker
 * from being quiet. The quiet is measured from the sound, by the recognizer's voice detector, and
 * not from the words: the words arrive a second or more apart while someone is still talking.
 * Listening also stops after {@link #LONGEST_MS}, and when the dialog is closed.
 *
 * <p>It stops at once on "end" said before three numbers, and after {@link #AND_AS_END_MS} of quiet
 * when the last word heard is "and", which the recognizer sometimes writes for "end"; the words
 * before it go into the Name box either way. Any other pause leaves the whole of
 * {@link #LONGEST_MS} for remembering the rest of the sentence, which is what that limit is for.
 *
 * <p>A longer wait after the numbers, 2.5 seconds to leave room for a breath before "ID", was
 * tried on 2026-11-10 and dropped by the user: an ID missed that way is quick to type, and a
 * second keeps every sentence quick.
 *
 * <p>Asked once a frame, the way the file picker's answer is: Android's side cannot call into the
 * app, so the app asks.
 */
public final class VoiceCommandSession {

    /**
     * The recognizer, as seen from here: the phone's, through {@link AndroidBridge}, a desktop's,
     * {@link DesktopListener}, or a stand-in a test controls. The states are AndroidBridge's
     * {@code SPEECH_} constants.
     */
    public interface Ears {

        void start();

        void stop();

        int state();

        String heard();

        int millisSinceVoice();

        /** The microphone's recent loudness, and when it was heard. */
        MicrophoneLevels levels();

        /** The phone's microphone and recognizer. */
        Ears PHONE = new Ears() {
            @Override
            public void start() {
                AndroidBridge.startListening();
            }

            @Override
            public void stop() {
                AndroidBridge.stopListening();
            }

            @Override
            public int state() {
                return AndroidBridge.listeningState();
            }

            @Override
            public String heard() {
                return AndroidBridge.heardText();
            }

            @Override
            public int millisSinceVoice() {
                return AndroidBridge.millisSinceVoice();
            }

            @Override
            public MicrophoneLevels levels() {
                return AndroidBridge.audioLevels();
            }
        };
    }

    /** How long the speaker must be quiet after a name and three numbers. The user's rule. */
    static final long QUIET_MS = 1000;

    /**
     * The longest a sentence is listened to, so a forgotten dialog does not record forever. The
     * user's choice, 45 s since 2026-11-21 (30 s before). The privacy policy states it, in
     * {@code AppInfo.privacyPolicy}, and a test holds the two together.
     */
    static final long LONGEST_MS = 45_000;

    /**
     * How long a quiet after a last word "and" has to last before it counts as "end". The user's
     * rule, 2026-11-21: in their own recording they said "coats, and," and paused about 7 seconds
     * before going on, so a shorter wait would have cut that sentence off. A real "end" written as
     * "and" costs this wait, or another "end" said more clearly ends it sooner.
     */
    static final long AND_AS_END_MS = 10_000;

    private final AddItemDialog dialog;
    private final Ears ears;
    private final Consumer<String> status;
    private final AnimationTimer frames = new AnimationTimer() {
        @Override
        public void handle(long nanos) {
            long before = System.nanoTime();
            tick(nanos);
            ListeningBars bars = dialog.listeningBars();
            if (active && Verbose.on(Verbose.Topic.LISTENING) && bars.isSpeaking()) {
                meter.frame(nanos, bars.lastMotion(), bars.lastLively(), bars.lastWaited(),
                        bars.lastStepNanos(), bars.framePeriodNanos(), System.nanoTime() - before);
            }
        }
    };
    /** Measures the listening lines' frames when the verbose topic "listening" is on. */
    private final ListeningMeter meter = new ListeningMeter();

    private boolean active;
    /** Whether stop has been asked for, so it is asked once. */
    private boolean stopping;
    private long startedMs = -1;
    /**
     * The words last read and what they said. The words change twice a second at most, so
     * reading them again on every frame in between would only repeat the same answer.
     */
    private String lastHeard;
    private Optional<VoiceCommand.Reading> lastReading = Optional.empty();
    /** The name, when "end" was said before three numbers; see {@link VoiceCommand#ended}. */
    private Optional<String> lastEnded = Optional.empty();
    /** The name, when the last word heard is "and"; see {@link VoiceCommand#endedOnAnd}. */
    private Optional<String> lastEndedOnAnd = Optional.empty();
    /** The room's presets as the reader takes them, asked for whenever new words arrive. */
    private Supplier<List<VoiceCommand.Shortcut>> presets = List::of;

    /**
     * @param status where a sentence for the status bar goes, when Voice Command cannot listen
     */
    public VoiceCommandSession(AddItemDialog dialog, Ears ears, Consumer<String> status) {
        this.dialog = dialog;
        this.ears = ears;
        this.status = status;
        dialog.setOnClosed(this::closed);
    }

    /** Where the room's presets come from, so "preset" and a preset's name can stand for its sizes. */
    public void setPresets(Supplier<List<VoiceCommand.Shortcut>> presets) {
        this.presets = presets == null ? List::of : presets;
    }

    /**
     * The room's filled preset slots as the reader takes them: each one's name, keywords and sizes,
     * the sizes in centimeters when the app is showing metric, rounded as the size boxes show them,
     * since every spoken number is taken in the units on screen.
     */
    public static List<VoiceCommand.Shortcut> spoken(List<Preset> slots, boolean metric) {
        List<VoiceCommand.Shortcut> spoken = new ArrayList<>();
        for (Preset preset : slots) {
            if (preset != null) {
                spoken.add(new VoiceCommand.Shortcut(preset.name, List.copyOf(preset.keywords),
                        shown(preset.w_in, metric), shown(preset.l_in, metric), shown(preset.h_in, metric)));
            }
        }
        return spoken;
    }

    private static double shown(double inches, boolean metric) {
        return Units.round3(metric ? Units.inToCm(inches) : inches);
    }

    /** Opens Add Item and starts listening. Does nothing while a sentence is already going. */
    public void start() {
        if (active) {
            return;
        }
        active = true;
        stopping = false;
        startedMs = -1;
        lastHeard = null;
        dialog.showListening();
        ears.start();
        frames.start();
    }

    /** Whether a sentence is being listened to or finished off. */
    public boolean isActive() {
        return active;
    }

    /**
     * One frame's look at the recognizer, for the frame starting at {@code nowNanos} on
     * {@link System#nanoTime}'s clock. Package-private for tests.
     */
    void tick(long nowNanos) {
        if (!active) {
            return;
        }
        long nowMs = nowNanos / 1_000_000;
        if (startedMs < 0) {
            startedMs = nowMs;
        }
        dialog.listeningBars().update(ears.levels(), nowNanos);
        String heard = ears.heard();
        if (!heard.equals(lastHeard)) {
            lastHeard = heard;
            List<VoiceCommand.Shortcut> known = presets.get();
            lastReading = VoiceCommand.read(heard, known);
            lastEnded = VoiceCommand.ended(heard, known);
            lastEndedOnAnd = VoiceCommand.endedOnAnd(heard, known);
        }
        Optional<VoiceCommand.Reading> reading = lastReading;
        switch (ears.state()) {
            case AndroidBridge.SPEECH_LISTENING -> {
                boolean quietAfterSentence = reading.isPresent() && ears.millisSinceVoice() >= QUIET_MS;
                boolean quietAfterAnd = lastEndedOnAnd.isPresent() && ears.millisSinceVoice() >= AND_AS_END_MS;
                // "End" before three numbers stops at once: nothing more is coming.
                if (!stopping && (lastEnded.isPresent() || quietAfterSentence || quietAfterAnd
                        || nowMs - startedMs >= LONGEST_MS)) {
                    stopping = true;
                    ears.stop();
                }
            }
            case AndroidBridge.SPEECH_DONE -> {
                if (lastEnded.isPresent()) {
                    if (!lastEnded.get().isBlank()) {
                        dialog.fillNameFromVoice(lastEnded.get());
                    }
                } else if (reading.isPresent()) {
                    fill(reading.get());
                } else if (lastEndedOnAnd.isPresent()) {
                    if (!lastEndedOnAnd.get().isBlank()) {
                        dialog.fillNameFromVoice(lastEndedOnAnd.get());
                    }
                } else if (!heard.isBlank()) {
                    dialog.fillNameFromVoice(VoiceCommand.asName(heard));
                }
                finish(null);
            }
            case AndroidBridge.SPEECH_NO_PERMISSION ->
                    finish("Voice Command needs the microphone. Allow it in Menu > Settings.");
            case AndroidBridge.SPEECH_UNAVAILABLE ->
                    finish("Voice Command's speech recognizer could not start.");
            case AndroidBridge.SPEECH_FAILED -> finish("The microphone would not record.");
            default -> {
                // Idle: the recognizer has not picked up the start yet. Wait for the next frame.
            }
        }
    }

    private void fill(VoiceCommand.Reading reading) {
        dialog.fillFromVoice(reading.name(), reading.width(), reading.length(), reading.height(),
                reading.id());
    }

    /** Listening is over: the bars stop, and a reason goes to the status bar if there is one. */
    private void finish(String problem) {
        active = false;
        frames.stop();
        meter.finish();
        dialog.endListening();
        if (problem != null) {
            status.accept(problem);
        }
    }

    /** The dialog was closed. Stops listening if it still was, keeping nothing it heard. */
    private void closed() {
        if (active) {
            ears.stop();
            active = false;
            frames.stop();
        }
    }
}
