package com.modcritic.invmgr.ui;

/**
 * The app's door into Android, for the two things only Android can answer.
 *
 * <p>Everything else about running on a phone is handled below this app; JavaFX draws into a
 * surface the host layer gives it, and fingers arrive as ordinary JavaFX touch events. (The host
 * layer is the C code in {@code native/} that starts the Java VM on the phone and hands JavaFX the
 * screen and the touches.) This class is the app's end of what this project calls the bridge, the
 * JNI calls between the app and Android's own Java; the other end is {@code InvMgrActivity}, which
 * the comments below call the Activity.
 *
 * <p>Two questions have no answer inside JavaFX at all, and this class is how they get asked:
 *
 * <ul>
 *   <li><b>How much of the screen belongs to the phone</b>, and how much of it the keyboard is
 *       currently covering. See {@link #systemInsets()} and {@link #keyboardHeight()}.
 *   <li><b>Which keyboard a text field should raise</b>: the dial pad for a number, the full
 *       keyboard for a name. See {@link #setKeyboardType}.
 * </ul>
 *
 * <h2>⚠ The availability check is not the same question {@code Device} asks</h2>
 *
 * <p>{@link Device#isAndroid()} answers "should this look like a phone", and it can be forced true
 * on a desktop with {@code -Dinvmgr.platform=android} so the touch layout can be run and
 * screenshotted here. That override is used constantly.
 *
 * <p>This class must ask a different question: <b>is there really an Android underneath</b>. The
 * methods below reach native code that only exists inside the phone build, so calling one on a
 * forced-android desktop would throw {@link UnsatisfiedLinkError} and break exactly the workflow
 * the override exists for. {@link #isAvailable()} therefore reads what JavaFX reports and ignores
 * the override.
 *
 * <h2>How the native methods are linked</h2>
 *
 * <p>The two {@code native} methods are implemented in {@code native/invmgr_bridge.c} and resolved
 * by the linker when the phone build runs, so <b>this class's name and package are part of the
 * contract</b>. Renaming or moving it breaks the link rather than the compile. Nothing needs
 * registering anywhere for that to work; see the C file's comment for why.
 */
public final class AndroidBridge {

    /** Index into what the host layer reports. Kept beside each other so they cannot drift. */
    private static final int TOP = 0;
    private static final int RIGHT = 1;
    private static final int BOTTOM = 2;
    private static final int LEFT = 3;
    private static final int KEYBOARD = 4;
    private static final int COUNT = 5;

    /**
     * JavaFX's own numbering for keyboard layouts, which the host layer maps to Android's.
     * Only the two this app has a use for are named.
     */
    public static final int KEYBOARD_TEXT = 0;

    /** A number that may have a decimal point: every measurement in this app. */
    public static final int KEYBOARD_DECIMAL = 2;

    private AndroidBridge() {
    }

    /**
     * Is there a real Android host underneath to ask?
     *
     * <p>Deliberately not {@link Device#isAndroid()}. See the class comment: that one can be
     * forced on from the command line, and this one must not be.
     */
    public static boolean isAvailable() {
        return "android".equals(System.getProperty(Device.PLATFORM_PROPERTY));
    }

    /**
     * What the phone has taken of the screen, in design pixels, or null if it cannot say yet.
     *
     * <p>Null is a real answer rather than a failure: Android reports nothing about the window
     * until the host layer's view has been attached to one. The caller falls back to
     * {@link SystemInsets#forAndroid} when that happens.
     *
     * @param density how many real pixels make one design pixel, which JavaFX already knows
     */
    public static SystemInsets systemInsets(double density) {
        return toInsets(read(), density);
    }

    /**
     * The conversion on its own, so it can be tested without a phone.
     *
     * <p>Package-private and taking the raw numbers as an argument for exactly that reason: the
     * public method above cannot run anywhere but a phone, and the arithmetic in it is the part
     * that could be wrong.
     *
     * @param raw     the five numbers the host layer reports, in real pixels, or null
     * @param density how many real pixels make one design pixel
     * @return the four edges in design pixels, or null if there is nothing to convert
     */
    static SystemInsets toInsets(int[] raw, double density) {
        if (raw == null || raw.length != COUNT || density <= 0) {
            return null;
        }
        return new SystemInsets(raw[TOP] / density, raw[RIGHT] / density,
                                raw[BOTTOM] / density, raw[LEFT] / density);
    }

    /**
     * How much of the screen the keyboard is covering right now, in design pixels, or zero.
     *
     * <p>Zero when the keyboard is down, when there is no Android to ask, and when Android has
     * not attached the window yet. All three mean the same thing to the caller: nothing to move
     * out of the way of.
     */
    public static double keyboardHeight(double density) {
        return toKeyboardHeight(read(), density);
    }

    /** The keyboard conversion on its own, testable without a phone. See {@link #toInsets}. */
    static double toKeyboardHeight(int[] raw, double density) {
        if (raw == null || raw.length != COUNT || density <= 0) {
            return 0;
        }
        return raw[KEYBOARD] / density;
    }

    /**
     * Asks for a particular keyboard the next time a field takes focus.
     *
     * <p>Does nothing off the phone, so callers do not have to check first. Takes effect on the
     * next field that raises the keyboard rather than immediately, which is why the app sets it
     * when a field gains focus rather than when the dialog is built.
     *
     * @param type {@link #KEYBOARD_TEXT} or {@link #KEYBOARD_DECIMAL}
     */
    public static void setKeyboardType(int type) {
        if (isAvailable()) {
            nativeSetKeyboardType(type);
        }
    }

    /**
     * The mark a control wears to say which keyboard it wants.
     *
     * <p>Stored in the control's own property map rather than in a list kept somewhere else,
     * so the answer travels with the field and cannot go stale.
     */
    private static final String WANTED_KEYBOARD = "invmgr.keyboard";

    /**
     * Says that this box holds a number, so a phone should raise the keypad for it.
     *
     * <p>Anything not marked is treated as ordinary text, which is the safe default: the worst
     * a wrongly-lettered field costs is an unnecessary keyboard, where a wrongly-numbered one
     * cannot have its name typed at all.
     */
    public static void marksANumberField(javafx.scene.control.TextInputControl field) {
        if (field != null) {
            field.getProperties().put(WANTED_KEYBOARD, KEYBOARD_DECIMAL);
        }
    }

    /**
     * Watches the whole window and asks for the right keyboard whenever focus moves.
     *
     * <p><b>This replaces a per-field version that shipped broken.</b> The first one hung a
     * listener on each field as it was built, from the two places that build fields.
     * The Add dialog's Name box is built by neither (it is a {@code TextArea}, because the
     * original's is a {@code <textarea>}), so it was never wired, and tapping it after a size
     * box left the keypad up with no letters on it. That is exactly the bug the user reported.
     *
     * <p>Watching the window instead means <b>a new field cannot be forgotten</b>: anything that
     * can take focus is covered the moment it exists, and a box that wants the keypad says so
     * with {@link #marksANumberField} rather than by being wired up correctly somewhere else.
     *
     * <p>On focus rather than at build time for the reason that has not changed: the phone has
     * one keyboard setting for the whole window, so it must follow whichever box was last
     * touched.
     */
    public static void followTheFocusedField(javafx.scene.Scene scene) {
        if (scene == null || !isAvailable()) {
            return;
        }
        scene.focusOwnerProperty().addListener((observable, lost, gained) -> {
            if (gained instanceof javafx.scene.control.TextInputControl) {
                Object wanted = gained.getProperties().get(WANTED_KEYBOARD);
                setKeyboardType(wanted instanceof Integer ? (Integer) wanted : KEYBOARD_TEXT);
            }
        });
        watchForTheNextKey(scene);
    }

    /**
     * Watches for the keypad's Next key and steps to the following number box.
     *
     * <p><b>A poll, for the same reason everything else here is one:</b> Android answers a key
     * by calling the Activity, and nothing outside this app can call into it. The Activity
     * counts the presses and this reads the count.
     *
     * <p>It runs only while a number box actually has focus, so it costs nothing at any other
     * moment and cannot be left going: the timer starts when one takes focus and stops when
     * one loses it.
     */
    private static void watchForTheNextKey(javafx.scene.Scene scene) {
        javafx.animation.AnimationTimer watcher = new javafx.animation.AnimationTimer() {
            private int seen = nextFieldRequests();

            @Override
            public void handle(long now) {
                int asked = nextFieldRequests();
                if (asked != seen) {
                    seen = asked;
                    stepToTheNextNumberField(scene);
                }
            }
        };
        scene.focusOwnerProperty().addListener((observable, lost, gained) -> {
            if (isANumberField(gained)) {
                watcher.start();
            } else {
                watcher.stop();
            }
        });
    }

    /** Puts the keyboard back up. Does nothing off the phone. */
    private static void showKeyboard() {
        if (isAvailable()) {
            nativeShowKeyboard();
        }
    }

    /** How many times the keypad's Next key has been pressed, or zero off the phone. */
    private static int nextFieldRequests() {
        return isAvailable() ? nativeNextFieldRequests() : 0;
    }

    /** Is this a box that was marked as holding a number? */
    private static boolean isANumberField(javafx.scene.Node node) {
        return node instanceof javafx.scene.control.TextInputControl
                && node.getProperties().get(WANTED_KEYBOARD) instanceof Integer;
    }

    /**
     * Moves from one number box to the next, for the keypad's Next key.
     *
     * <p><b>⚠ This exists because JavaFX's own Tab order is not the order of the boxes.</b>
     * Measured on the phone: pressing Next in the Add dialog's Width went to Length and then
     * to the <b>ID</b> box, skipping Height, so the keyboard changed to letters half way
     * through entering three numbers and the digits after that went in as letters. Tab
     * traverses everything focusable in scene-graph order, and the dialog's rows are not laid
     * out in the order they are read.
     *
     * <p>So the step is taken over <b>the marked number boxes only</b>, in the order they
     * appear, which is the order somebody filling the dialog in expects. It wraps, so Next on
     * the last box returns to the first rather than escaping into the buttons.
     *
     * <p><b>⚠ And only the boxes inside the same dialog</b> (see {@link #keepsNextInside}). This
     * used to search the whole window, so with the top bar open, Next on the Add dialog's Height
     * wrapped to the room's W box behind the dialog, and whatever was typed next went into the
     * room's width. Found on the phone 2026-10-01.
     *
     * <p>Returns false when the focus is not on a number box at all, leaving Tab to mean what
     * it has always meant everywhere else. Package-private for {@code DialogsTest}.
     */
    static boolean stepToTheNextNumberField(javafx.scene.Scene scene) {
        javafx.scene.Node focused = scene.getFocusOwner();
        if (!isANumberField(focused)) {
            return false;
        }
        java.util.List<javafx.scene.control.TextInputControl> boxes = new java.util.ArrayList<>();
        collectNumberFields(nextFieldScope(focused, scene), boxes);
        int at = boxes.indexOf(focused);
        if (at < 0 || boxes.size() < 2) {
            return false;
        }
        boxes.get((at + 1) % boxes.size()).requestFocus();

        // ⚠ AND SAY THAT THE KEYBOARD IS STILL WANTED, or Next reads as doing nothing at all.
        //
        // Moving focus makes two of JavaFX's own skins act: the box being left asks for the
        // keyboard to go away and the box being entered asks for it back, and the hide lands
        // last. Measured on the phone: the keyboard slides away and the dialog drops back
        // down, which looks exactly like the focus never moved.
        //
        // The host layer now holds a hide for a fifth of a second to see whether a show is
        // behind it, so this is the show that overtakes it; see InvMgrActivity's
        // HIDE_SETTLE_MS. It is still needed, and it is still queued rather than called
        // straight away, so that it lands after both skins have had their turn and inside
        // that window. Safe because it runs only for a key that asks to move on, the keypad's
        // Next here and the Add dialog's Enter in its Name box, and cannot raise a keyboard
        // nobody wanted.
        keepTheKeyboardUp();
        return true;
    }

    /**
     * Asks for the keyboard again after the code has moved the focus between boxes, so it stays
     * up. The reason is the comment at the end of {@link #stepToTheNextNumberField}; this is the
     * show that overtakes the hide. Queued, so it lands after both skins have had their turn.
     * Does nothing off the phone.
     */
    public static void keepTheKeyboardUp() {
        if (isAvailable()) {
            javafx.application.Platform.runLater(AndroidBridge::showKeyboard);
        }
    }

    /**
     * Tells the keyboard that a finger has moved the caret or the selection, so a word it was
     * still composing is over. Called by {@link TouchTextEditing} at the end of every finger
     * gesture in a text box. Does nothing off the phone.
     *
     * <p>A predictive keyboard keeps the word being typed as its own until a space or Enter, and
     * edits it by sending a replacement for the whole word. The app's boxes are drawn by JavaFX,
     * so the keyboard cannot see them and never learns that the caret moved; a replacement sent
     * after a tap elsewhere would be applied at the new caret, rubbing out letters there. The
     * phone side ({@code InvMgrActivity.caretMovedByTouch}) ends the word in the keyboard.
     */
    public static void caretMovedByTouch() {
        if (isAvailable()) {
            nativeCaretMovedByTouch();
        }
    }

    /**
     * The mark on a node whose number boxes the Next key stays among. A dialog puts it on its
     * overlay; see {@link #keepsNextInside}.
     */
    private static final String NEXT_STAYS_INSIDE = "invmgr.nextStaysInside";

    /**
     * Says that the Next key, pressed in a number box somewhere under {@code node}, moves only
     * among the number boxes under {@code node}. Every dialog puts this on its overlay, so Next
     * can never land on a box the dialog is covering.
     */
    public static void keepsNextInside(javafx.scene.Node node) {
        node.getProperties().put(NEXT_STAYS_INSIDE, Boolean.TRUE);
    }

    /** The nearest marked node holding {@code focused}, or the whole window if none is. */
    private static javafx.scene.Node nextFieldScope(javafx.scene.Node focused,
                                                    javafx.scene.Scene scene) {
        for (javafx.scene.Node node = focused; node != null; node = node.getParent()) {
            if (Boolean.TRUE.equals(node.getProperties().get(NEXT_STAYS_INSIDE))) {
                return node;
            }
        }
        return scene.getRoot();
    }

    /** Every visible number box under {@code node}, in the order they are laid out. */
    private static void collectNumberFields(javafx.scene.Node node,
                                            java.util.List<javafx.scene.control.TextInputControl> into) {
        if (node == null || !node.isVisible()) {
            return;
        }
        if (node instanceof javafx.scene.control.TextInputControl
                && node.getProperties().get(WANTED_KEYBOARD) instanceof Integer) {
            into.add((javafx.scene.control.TextInputControl) node);
            return;
        }
        if (node instanceof javafx.scene.Parent) {
            for (javafx.scene.Node child : ((javafx.scene.Parent) node).getChildrenUnmodifiable()) {
                collectNumberFields(child, into);
            }
        }
    }

    // ---------------------------------------------------------------- picking a file
    //
    // JavaFX's FileChooser throws UnsupportedOperationException on a phone, so Save, Load and
    // the item list's Export were all dead. Android's own picker needs no permissions, which
    // is the reason to use it rather than writing somewhere fixed: the only permission this app
    // asks for is the microphone, for Voice Command, and storage is worth not adding to it.

    /** Nothing has been asked for. */
    public static final int FILE_IDLE = 0;
    /** The picker is open and the user has not answered yet. */
    public static final int FILE_PENDING = 1;
    /** It worked. After an open, {@link #takeFileText()} has the contents. */
    public static final int FILE_DONE = 2;
    /** The user backed out. Not an error, and it should say nothing. */
    public static final int FILE_CANCELED = 3;
    /** It failed; {@link #takeFileError()} says why. */
    public static final int FILE_FAILED = 4;

    /**
     * About two seconds at sixty frames a second. Only ever reached when a request failed to
     * reach Android, which should not happen; see {@link #awaitFile}.
     */
    private static final int IDLE_FRAMES_BEFORE_GIVING_UP = 120;

    /** What a room file is, as far as the system picker is concerned. */
    public static final String JSON = "application/json";

    /** What an exported item list is. */
    public static final String PLAIN_TEXT = "text/plain";

    /**
     * Opens the system's "save as" picker and writes {@code content} wherever it is pointed.
     *
     * <p><b>The text is handed over now rather than fetched afterwards</b>, because by the time
     * the user has chosen a place, only the Android side can act; it cannot call back into the
     * app. Watch {@link #fileState()} for the answer.
     */
    public static void saveFile(String suggestedName, String mimeType, String content) {
        if (isAvailable()) {
            nativeRequestSaveFile(suggestedName, mimeType, content);
        }
    }

    /** Opens the system's file picker; the contents arrive through {@link #takeFileText()}. */
    public static void openFile(String mimeType) {
        if (isAvailable()) {
            nativeRequestOpenFile(mimeType);
        }
    }

    /**
     * How far the picker has got: one of the {@code FILE_} constants.
     *
     * <p>Asked once a frame while something is open. There is no being told: Android answers a
     * picker by calling the Activity, and nothing can call into this app from outside.
     */
    public static int fileState() {
        return isAvailable() ? nativeFileState() : FILE_IDLE;
    }

    /**
     * Waits for the picker the caller has just opened, and reports what happened.
     *
     * <p>Starts a timer that asks once a frame and stops itself the moment there is an answer,
     * so nothing is left running. There is only ever one file operation in flight; every one
     * of them starts from a button the user pressed and the picker is modal over the app.
     *
     * <p><b>Backing out of the picker calls neither handler.</b> Canceling is an ordinary
     * thing to do and the app already says nothing when a desktop file dialog is dismissed.
     *
     * @param onDone   given the file's text after an open, or null after a save
     * @param onFailed given a message describing what went wrong
     */
    public static void awaitFile(java.util.function.Consumer<String> onDone,
                                 java.util.function.Consumer<String> onFailed) {
        awaitFile(onDone, onFailed, () -> { });
    }

    /**
     * The same, told when the user backs out of the picker.
     *
     * <p>Added for Reset Room, whose first window asks whether to save first. Backing out of the
     * picker there has to put that window back, and the two-handler version above cannot say it
     * happened. Saving from the top bar still says nothing, through the one above.
     *
     * @param onBackedOut run when the user leaves the picker without choosing anything
     */
    public static void awaitFile(java.util.function.Consumer<String> onDone,
                                 java.util.function.Consumer<String> onFailed,
                                 Runnable onBackedOut) {
        if (!isAvailable()) {
            return;
        }
        new javafx.animation.AnimationTimer() {

            /**
             * Frames spent seeing "idle", which should be none.
             *
             * <p>The request sets the state to pending before it returns, so by the time this
             * timer first runs there is always something in flight. Idle therefore means the
             * request never reached Android at all, and this counter is what stops the timer
             * running for the rest of the session in that case; a timer nothing stops is
             * invisible on screen and costs a phone its battery.
             */
            private int idleFrames;

            @Override
            public void handle(long now) {
                switch (fileState()) {
                    case FILE_PENDING:
                        idleFrames = 0;
                        return;
                    case FILE_DONE:
                        stop();
                        onDone.accept(takeFileText());
                        return;
                    case FILE_FAILED:
                        stop();
                        onFailed.accept(takeFileError());
                        return;
                    case FILE_CANCELED:
                        stop();
                        takeFileText();          // clears the state back to idle
                        onBackedOut.run();
                        return;
                    default:
                        if (++idleFrames > IDLE_FRAMES_BEFORE_GIVING_UP) {
                            stop();
                            onFailed.accept("the file picker did not open");
                        }
                        return;
                }
            }
        }.start();
    }

    /**
     * Opens a web address in the phone's browser (About's Source code link).
     *
     * <p>The Activity hands it to Android as an ACTION_VIEW intent and that is all: the browser
     * makes the connection, and this app needs no network permission and opens no connection of
     * its own.
     * If no browser can take it, the Activity logs that and nothing else happens; see its
     * {@code openLink}.
     */
    public static void openLink(String url) {
        if (isAvailable()) {
            nativeOpenLink(url);
        }
    }

    /**
     * Hands a feedback message to the phone's mail app, addressed and ready to send (the Menu's
     * Feedback entry). The Activity does it; see its {@code composeEmail}. Does nothing off the
     * phone.
     */
    public static void composeEmail(String to, String subject, String body) {
        if (isAvailable()) {
            nativeComposeEmail(to, subject, body);
        }
    }

    /**
     * Hides the phone's status and navigation bars until a swipe brings them back for a moment,
     * or shows them again: the Menu's Hide system bars setting. The Activity does the work; see
     * its {@code setSystemBarsHidden}. Does nothing off the phone.
     */
    public static void setSystemBarsHidden(boolean hidden) {
        if (isAvailable()) {
            nativeSetSystemBarsHidden(hidden);
        }
    }

    /** What was read, handed over once. Null if there is nothing waiting. */
    public static String takeFileText() {
        return isAvailable() ? nativeTakeFileText() : null;
    }

    /** Why it failed, handed over once. Null if there is nothing waiting. */
    public static String takeFileError() {
        return isAvailable() ? nativeTakeFileError() : null;
    }

    // ---------------------------------------------------------------- Voice Command
    //
    // Voice Command fills Add Item from a spoken sentence. The Android side owns the microphone
    // and runs the speech recognizer as it records; this side starts and stops it and asks for
    // the words heard so far, once a frame, the way it asks for the file picker's answer.

    /** The microphone has not been asked for, or the permission was taken back. */
    public static final int MIC_UNKNOWN = 0;
    /** The microphone may be used. */
    public static final int MIC_GRANTED = 1;
    /** The user said no. After two refusals Android stops asking and answers no by itself. */
    public static final int MIC_DENIED = 2;
    /** Android's own permission dialog is on screen. */
    public static final int MIC_ASKING = 3;

    /** Not listening. */
    public static final int SPEECH_IDLE = 0;
    /** Listening; {@link #heardText()} has the words so far. */
    public static final int SPEECH_LISTENING = 1;
    /** The sentence ended and {@link #heardText()} has its final words. */
    public static final int SPEECH_DONE = 2;
    /** The microphone is not allowed. */
    public static final int SPEECH_NO_PERMISSION = 3;
    /** This phone has no recognizer or model, or this is not a phone. */
    public static final int SPEECH_UNAVAILABLE = 4;
    /** The microphone would not record. */
    public static final int SPEECH_FAILED = 5;

    /** Where asking for the microphone has got to: one of the {@code MIC_} constants. */
    public static int microphoneState() {
        return isAvailable() ? nativeMicrophoneState() : MIC_UNKNOWN;
    }

    /**
     * Whether the speech recognizer can run on this phone: its library opens. Asked before the
     * microphone, when Voice Command is switched on. The first call takes a moment while Android
     * loads the library. False off the phone.
     */
    public static boolean recognizerLoads() {
        return isAvailable() && nativeRecognizerLoads() == 1;
    }

    /** Shows Android's own "allow InvMgr to record audio?" dialog, unless already allowed. */
    public static void requestMicrophone() {
        if (isAvailable()) {
            nativeRequestMicrophone();
        }
    }

    /** Starts listening for a sentence; watch {@link #listeningState()}. */
    public static void startListening() {
        if (isAvailable()) {
            nativeStartListening();
        }
    }

    /** Ends the sentence; its final words follow with {@link #SPEECH_DONE}. */
    public static void stopListening() {
        if (isAvailable()) {
            nativeStopListening();
        }
    }

    /** Where listening has got to: one of the {@code SPEECH_} constants. */
    public static int listeningState() {
        return isAvailable() ? nativeListeningState() : SPEECH_UNAVAILABLE;
    }

    /**
     * How long the speaker has been quiet, in milliseconds, or -1 while someone is speaking or
     * before anyone has. As fresh as the recognizer's last reading, which can lag about a second.
     */
    public static int millisSinceVoice() {
        return isAvailable() ? nativeMillisSinceVoice() : -1;
    }

    /** How loud the microphone has been lately, and when. No readings off the phone. */
    public static MicrophoneLevels audioLevels() {
        long asked = System.nanoTime();
        return MicrophoneLevels.fromBridge(isAvailable() ? nativeAudioLevels() : null, asked);
    }

    /** The words heard so far, or the final ones once listening is done; never null. */
    public static String heardText() {
        String text = isAvailable() ? nativeHeardText() : null;
        return text == null ? "" : text;
    }

    /** The raw five numbers, or null when there is nothing to ask or nothing to tell. */
    private static int[] read() {
        if (!isAvailable()) {
            return null;
        }
        int[] raw = nativeInsets();
        return raw != null && raw.length == COUNT ? raw : null;
    }

    private static native int[] nativeInsets();

    private static native void nativeSetKeyboardType(int type);

    private static native void nativeRequestSaveFile(String suggestedName, String mimeType,
                                                     String content);

    private static native void nativeRequestOpenFile(String mimeType);

    private static native void nativeOpenLink(String url);

    private static native void nativeSetSystemBarsHidden(boolean hidden);

    private static native void nativeComposeEmail(String to, String subject, String body);

    private static native int nativeFileState();

    private static native int nativeNextFieldRequests();

    private static native void nativeShowKeyboard();

    private static native void nativeCaretMovedByTouch();

    private static native String nativeTakeFileText();

    private static native String nativeTakeFileError();

    private static native int nativeMicrophoneState();

    private static native int nativeRecognizerLoads();

    private static native void nativeRequestMicrophone();

    private static native void nativeStartListening();

    private static native void nativeStopListening();

    private static native int nativeListeningState();

    private static native String nativeHeardText();

    private static native int nativeMillisSinceVoice();

    private static native int[] nativeAudioLevels();
}
