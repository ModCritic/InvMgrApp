package com.modcritic.invmgr.ui;

import java.util.function.BooleanSupplier;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.skin.TextAreaSkin;
import javafx.scene.control.skin.TextFieldSkin;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.util.Duration;

/**
 * How a finger moves the caret and selects text in a text box. Every text box in the app has
 * this; a desktop mouse is untouched.
 *
 * <p><b>What a finger can do with it.</b>
 * <ul>
 *   <li>Tap: the caret goes where the finger lifted.
 *   <li>Drag: the caret follows the finger, so it can be slid between two letters.
 *   <li>Hold still for half a second: the word under the finger is selected, and dragging on
 *       from there stretches the selection a letter at a time.
 *   <li>Double tap: the word is selected, and dragging on stretches it the same way.
 *   <li>Press on either end of a selection and drag: that end moves.
 * </ul>
 *
 * <p>Each gesture ends by bringing up {@link TextHandles}' pins: a teardrop under the caret after
 * a tap or a slide, and one on each end of a selection. Dragging those is the other way to move
 * the caret and the ends.
 *
 * <p><b>Why JavaFX's own touch handling is not enough.</b> Read out of its {@code
 * TextFieldBehavior} and skins, and seen on a Galaxy S9 on 2026-11-10. When a touchscreen is
 * present, a press in a text box only notes that a click is coming, a drag does nothing, and the
 * caret jumps to where the finger lifted; the caret never follows the finger and a drag never
 * selects. Selecting is left to small drag handles that JavaFX draws under the text, about a
 * millimeter across on that phone, which {@link TextHandles} hides and replaces. A multi-line box
 * is worse: its scroll pane takes every finger drag for itself.
 *
 * <p><b>How it fits around JavaFX.</b> Presses and releases go on to JavaFX as before, so focus,
 * the keyboard and the double tap's word selection stay JavaFX's. Only drags are taken over, and
 * only while they are editing, which also stops a multi-line box's scroll pane from panning
 * under the finger. The finished caret or selection is set again just after the release, because
 * on a phone JavaFX places the caret at the lift point after everything here has run.
 *
 * <p>In a multi-line box, a drag that starts out more up-and-down than sideways is left alone, so
 * a box with more text than it can show (the Menu's Feedback box) still scrolls under the finger.
 *
 * <p>The events watched are the mouse copies JavaFX makes of every touch on Android, which it
 * flags {@link MouseEvent#isSynthesized()}; a desktop mouse never sets that flag.
 */
public final class TouchTextEditing {

    /**
     * How long a finger must stay still before it selects the word under it. The test phone's
     * own setting ({@code settings get secure long_press_timeout}, read 2026-11-10).
     */
    static final Duration LONG_PRESS = Duration.millis(500);

    /** What the finger currently down is doing. */
    private enum Mode {
        /** No finger down, or a desktop mouse. */
        NONE,
        /** A scroll of a multi-line box, which its scroll pane does. */
        SCROLL,
        /** Down and not yet moved past the tap slop. */
        TAP,
        /** Moving, with the caret following it. */
        CARET,
        /** Stretching a selection that started from one word. */
        WORD,
        /** Moving one end of a selection that was already there. */
        END
    }

    private final TextInputControl box;
    private final BooleanSupplier selectsAllOnFocusingTap;
    private final PauseTransition longPress = new PauseTransition(LONG_PRESS);
    private final TextHandles handles;

    private Mode mode = Mode.NONE;
    private double pressX;
    private double pressY;
    private int pressIndex;
    private boolean focusedAtPress;
    private boolean moved;
    /** The word a WORD gesture started from: the selection never shrinks inside it. */
    private int wordStart;
    private int wordEnd;
    /** The end of the selection that stays put while an END gesture moves the other one. */
    private int fixedEnd;

    private TouchTextEditing(TextInputControl box, BooleanSupplier selectsAllOnFocusingTap) {
        this.box = box;
        this.selectsAllOnFocusingTap = selectsAllOnFocusingTap;
        this.handles = TextHandles.install(box);
        longPress.setOnFinished(event -> selectWordAtPress());
        box.addEventFilter(MouseEvent.MOUSE_PRESSED, this::pressed);
        box.addEventFilter(MouseEvent.MOUSE_DRAGGED, this::dragged);
        box.addEventFilter(MouseEvent.MOUSE_RELEASED, this::released);
        // The phone turns a moving finger into scroll events as well (they carry no synthesized
        // flag); while a finger is editing here, they must not scroll anything.
        box.addEventFilter(ScrollEvent.SCROLL, event -> {
            if (editing()) {
                event.consume();
            }
        });
    }

    /** Gives {@code box} finger editing. */
    public static void install(TextInputControl box) {
        install(box, () -> false);
    }

    /**
     * Gives {@code box} finger editing, and makes a tap that gives the box focus select its whole
     * contents whenever {@code selectsAllOnFocusingTap} says so, so typing replaces them.
     */
    public static void install(TextInputControl box, BooleanSupplier selectsAllOnFocusingTap) {
        new TouchTextEditing(box, selectsAllOnFocusingTap);
    }

    private boolean editing() {
        return mode == Mode.CARET || mode == Mode.WORD || mode == Mode.END;
    }

    private void pressed(MouseEvent event) {
        longPress.stop();
        mode = Mode.NONE;
        if (!event.isSynthesized()) {
            handles.hide();      // a mouse: the pins are for a finger only
            return;
        }
        if (event.getButton() != MouseButton.PRIMARY) {
            return;
        }
        handles.hideJavaFxHandles();
        pressX = event.getX();
        pressY = event.getY();
        pressIndex = indexAt(event);
        focusedAtPress = box.isFocused();
        moved = false;
        if (event.getClickCount() >= 2) {
            // JavaFX selects the word (or, on a third tap, everything) when this press reaches
            // it; a drag from here stretches whatever it selected.
            mode = Mode.WORD;
            wordStart = -1;
            return;
        }
        int anchor = box.getAnchor();
        int caret = box.getCaretPosition();
        if (focusedAtPress && anchor != caret && pressIndex >= 0) {
            if (Math.abs(pressIndex - caret) <= 1) {
                mode = Mode.END;
                fixedEnd = anchor;
                return;
            }
            if (Math.abs(pressIndex - anchor) <= 1) {
                mode = Mode.END;
                fixedEnd = caret;
                return;
            }
        }
        mode = Mode.TAP;
        longPress.playFromStart();
    }

    private void dragged(MouseEvent event) {
        if (!event.isSynthesized() || mode == Mode.NONE || mode == Mode.SCROLL) {
            return;
        }
        if (!moved) {
            double dx = event.getX() - pressX;
            double dy = event.getY() - pressY;
            if (Math.hypot(dx, dy) <= Tokens.TAP_SLOP) {
                // Still a tap, and nothing under the finger should start moving yet.
                event.consume();
                return;
            }
            moved = true;
            longPress.stop();
            if (mode == Mode.TAP) {
                if (scrollsInstead(box, dx, dy)) {
                    mode = Mode.SCROLL;   // the box's own scroll pane has it
                    return;
                }
                mode = Mode.CARET;
            }
            if (mode == Mode.WORD && wordStart < 0) {
                wordStart = Math.min(box.getAnchor(), box.getCaretPosition());
                wordEnd = Math.max(box.getAnchor(), box.getCaretPosition());
            }
        }
        int index = indexAt(event);
        if (index >= 0) {
            follow(index);
        }
        if (mode == Mode.CARET) {
            handles.showCaret(false);    // up under the moving caret, and staying while it moves
        } else {
            handles.showSelection();
        }
        event.consume();
    }

    /**
     * Whether a finger that has just moved by ({@code dx}, {@code dy}) from where it went down is
     * scrolling {@code box} rather than editing it: only in a multi-line box, and only when the
     * move is more up-and-down than sideways.
     */
    static boolean scrollsInstead(TextInputControl box, double dx, double dy) {
        return box instanceof TextArea && Math.abs(dy) > Math.abs(dx);
    }

    /** Puts the caret, or the moving end of the selection, at {@code index}. */
    private void follow(int index) {
        switch (mode) {
            case CARET -> box.positionCaret(index);
            case END -> box.selectRange(fixedEnd, index);
            case WORD -> {
                if (index < wordStart) {
                    box.selectRange(wordEnd, index);
                } else if (index > wordEnd) {
                    box.selectRange(wordStart, index);
                } else {
                    box.selectRange(wordStart, wordEnd);
                }
            }
            default -> { }
        }
    }

    private void released(MouseEvent event) {
        longPress.stop();
        Mode finished = mode;
        mode = Mode.NONE;
        if (!event.isSynthesized() || finished == Mode.NONE || finished == Mode.SCROLL) {
            return;
        }
        if (!moved && (finished == Mode.TAP || finished == Mode.END)) {
            // A tap, which JavaFX turns into a caret at the lift point, even on a selection's end.
            // Both of these run after that, so the pin goes under the caret's final place.
            if (!focusedAtPress && selectsAllOnFocusingTap.getAsBoolean()) {
                Platform.runLater(box::selectAll);
            } else {
                Platform.runLater(() -> handles.showCaret(true));
            }
        } else if (finished == Mode.WORD && wordStart < 0) {
            // A double tap that never moved: JavaFX's selection is left alone, and gets its pins.
            Platform.runLater(handles::showSelection);
        } else {
            // On a phone JavaFX puts the caret at the lift point once this filter is done, which
            // would undo the selection or move the caret off where the finger left it.
            int anchor = box.getAnchor();
            int caret = box.getCaretPosition();
            Platform.runLater(() -> {
                box.selectRange(anchor, caret);
                if (anchor == caret) {
                    handles.showCaret(true);
                } else {
                    handles.showSelection();
                }
            });
        }
        AndroidBridge.caretMovedByTouch();
    }

    /** The long press: the word under the finger is selected, if the finger is on one. */
    private void selectWordAtPress() {
        if (mode != Mode.TAP || pressIndex < 0) {     // a finger that moved is not in TAP
            return;
        }
        int[] word = wordAround(box.getText(), pressIndex);
        if (word[0] == word[1]) {
            return;
        }
        box.selectRange(word[0], word[1]);
        wordStart = word[0];
        wordEnd = word[1];
        mode = Mode.WORD;
        handles.showSelection();
        AndroidBridge.caretMovedByTouch();
    }

    /**
     * The start and end of the word at {@code index} in {@code text}, or the same number twice
     * when there is no word there. A word is letters, digits, apostrophes and underscores; an
     * index just after a word counts as on it, so a press at the end of "lamp" finds "lamp".
     */
    static int[] wordAround(String text, int index) {
        if (text == null || text.isEmpty()) {
            return new int[] {0, 0};
        }
        int at = Math.max(0, Math.min(index, text.length()));
        if ((at == text.length() || !inWord(text.charAt(at))) && at > 0 && inWord(text.charAt(at - 1))) {
            at--;
        }
        if (at >= text.length() || !inWord(text.charAt(at))) {
            return new int[] {index, index};
        }
        int start = at;
        while (start > 0 && inWord(text.charAt(start - 1))) {
            start--;
        }
        int end = at;
        while (end < text.length() && inWord(text.charAt(end))) {
            end++;
        }
        return new int[] {start, end};
    }

    private static boolean inWord(char c) {
        return Character.isLetterOrDigit(c) || c == '\'' || c == '_';
    }

    /** Where in the text a finger event lands, or -1 if the box has no skin to ask yet. */
    private int indexAt(MouseEvent event) {
        return indexAt(box, event.getX(), event.getY());
    }

    /**
     * Which letter boundary of {@code box}'s text the point ({@code x}, {@code y}) is nearest, the
     * point measured from the box's own top left corner; -1 if the box has no skin to ask yet.
     *
     * <p><b>⚠ A multi-line box's skin measures from somewhere else.</b> {@code TextAreaSkin.getIndex}
     * expects a point measured from its content node, the part inside the box's own scroll pane,
     * because that is the node JavaFX's own mouse handling reads its events from (read in the
     * skin's source, 2026-11-21). Handed a point measured from the box, it answers for a spot
     * shifted by the box's padding, about a letter to the right in the Name box, and in a scrolled
     * box by the whole distance scrolled too. So the point is moved into that node's measure first.
     * A one-line box's skin measures from the box itself.
     */
    static int indexAt(TextInputControl box, double x, double y) {
        if (box.getSkin() instanceof TextFieldSkin skin) {
            return skin.getIndex(x, y).getInsertionIndex();
        }
        if (box.getSkin() instanceof TextAreaSkin skin) {
            Node content = contentOf(box);
            if (content == null) {
                return -1;
            }
            Point2D inContent = content.sceneToLocal(box.localToScene(x, y));
            return skin.getIndex(inContent.getX(), inContent.getY()).getInsertionIndex();
        }
        return -1;
    }

    /** A multi-line box's content node: what its scroll pane scrolls. Null before it has one. */
    private static Node contentOf(TextInputControl box) {
        for (Node child : box.getChildrenUnmodifiable()) {
            if (child instanceof ScrollPane pane) {
                return pane.getContent();
            }
        }
        return null;
    }
}
