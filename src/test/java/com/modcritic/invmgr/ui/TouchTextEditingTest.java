package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import javafx.event.Event;
import javafx.event.EventType;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;
import org.testfx.util.WaitForAsyncUtils;

/**
 * A finger moving the caret and selecting text, through {@link TouchTextEditing}.
 *
 * <p>Each finger event is a mouse event flagged synthesized, fired straight at the box: that is
 * what Android delivers for a touch (a touch event plus a synthesized mouse copy).
 *
 * <p><b>⚠ Every box here also gets a stand-in for the phone's lift.</b> On a touchscreen,
 * JavaFX's text behavior puts the caret where the finger lifted, in its own release handler,
 * after {@code TouchTextEditing}'s filter has run (read out of {@code TextFieldBehavior} in the
 * Android SDK). A desktop places the caret on the press instead and does nothing on the release.
 * Without the stand-in, a desktop run cannot see what the phone does at the lift, and that is how
 * {@code NumberFieldFocusTest} passed for tap-to-select while a tap on the phone never selected
 * anything. The stand-in does what the phone does: on a finger's release, the caret goes to the
 * release point.
 */
class TouchTextEditingTest extends ApplicationTest {

    private TextField field;
    private NameField name;
    private NumberField dialogBox;
    private NumberField roomBox;
    private Button focusSink;
    private VBox root;
    private int scrollsThatGotOut;

    @Override
    public void start(Stage stage) {
        System.setProperty(Device.OVERRIDE_PROPERTY, "android");
        focusSink = new Button("sink");
        field = new TextField("Desk lamp");
        field.setFont(javafx.scene.text.Font.font(Tokens.FONT_FAMILY, 20));
        field.setPrefWidth(400);
        TouchTextEditing.install(field);
        name = new NameField(TouchType.dialogFont());
        name.setText("Desk lamp");
        dialogBox = NumberField.dialogField();
        dialogBox.setValue(12);
        roomBox = new NumberField(1, 100);
        roomBox.setValue(12);
        for (TextInputControl box : List.of(field, name, dialogBox.textField(), roomBox.textField())) {
            liftsLikeAPhone(box);
        }
        root = new VBox(10, focusSink, field, name, dialogBox, roomBox);
        root.addEventHandler(ScrollEvent.SCROLL, event -> scrollsThatGotOut++);
        stage.setScene(new Scene(root, 600, 400));
        stage.show();
        // The Name box sized itself when it joined the scene, before the scene had a height, so
        // its height cap came out as zero; the app adds it to a window that already has a size.
        name.resizeToFit();
        focusSink.requestFocus();
    }

    @AfterEach
    void putThePlatformBack() {
        System.clearProperty(Device.OVERRIDE_PROPERTY);
    }

    /** The stand-in described in the class comment: the phone's caret placement on a lift. */
    private static void liftsLikeAPhone(TextInputControl box) {
        box.addEventHandler(MouseEvent.MOUSE_RELEASED, event -> {
            if (event.isSynthesized()) {
                box.positionCaret(indexAt(box, event.getX(), event.getY()));
            }
        });
    }

    /**
     * Which letter boundary a point measured from the box's corner is nearest, asked of the box's
     * text nodes; see {@link TextHandlesTest#boundaryAt} for why not of its skin.
     */
    private static int indexAt(TextInputControl box, double x, double y) {
        return TextHandlesTest.boundaryAt(box, box.localToScene(x, y));
    }

    /**
     * Where in the scene a finger lands to put the caret at {@code index}: the middle of the
     * stretch of the box that the skin itself maps to that index, so the test never relies on a
     * guess at the font's width.
     */
    private Point2D at(TextInputControl box, int index) {
        double y = box.getHeight() / 2;
        double first = -1;
        double last = -1;
        for (double x = 0; x < box.getWidth(); x += 0.5) {
            if (indexAt(box, x, y) == index) {
                if (first < 0) {
                    first = x;
                }
                last = x;
            }
        }
        assertTrue(first >= 0, "no point in the box maps to index " + index);
        return box.localToScene((first + last) / 2, y);
    }

    private void finger(EventType<MouseEvent> type, TextInputControl box, Point2D scene, int clicks) {
        MouseEvent event = new MouseEvent(type, scene.getX(), scene.getY(), 0, 0,
                MouseButton.PRIMARY, clicks, false, false, false, false,
                type != MouseEvent.MOUSE_RELEASED, false, false, true, false, false, null);
        interact(() -> Event.fireEvent(box, event));
    }

    private void press(TextInputControl box, int index) {
        finger(MouseEvent.MOUSE_PRESSED, box, at(box, index), 1);
    }

    private void dragTo(TextInputControl box, int index) {
        finger(MouseEvent.MOUSE_DRAGGED, box, at(box, index), 1);
    }

    private void release(TextInputControl box, int index) {
        finger(MouseEvent.MOUSE_RELEASED, box, at(box, index), 1);
        settle();
    }

    private void tap(TextInputControl box, int index) {
        press(box, index);
        settle();
        release(box, index);
    }

    /** Holds the finger still for longer than a long press. */
    private void hold() {
        WaitForAsyncUtils.sleep((long) TouchTextEditing.LONG_PRESS.toMillis() + 300,
                java.util.concurrent.TimeUnit.MILLISECONDS);
        settle();
    }

    /** Lets the queued work run; twice, because some of it is queued by queued work. */
    private void settle() {
        WaitForAsyncUtils.waitForFxEvents();
        WaitForAsyncUtils.waitForFxEvents();
    }

    private void focus(TextInputControl box) {
        interact(box::requestFocus);
        settle();
    }

    @Test
    @DisplayName("a dragging finger takes the caret with it, letter by letter, and selects nothing")
    void aDragMovesTheCaretWithTheFinger() {
        focus(field);
        interact(() -> field.positionCaret(9));
        press(field, 9);
        dragTo(field, 6);
        assertEquals(6, field.getCaretPosition(), "the caret must follow the finger while it moves");
        dragTo(field, 2);
        assertEquals(2, field.getCaretPosition());
        assertEquals("", field.getSelectedText(), "sliding the caret must not select");
        release(field, 2);
        assertEquals(2, field.getCaretPosition());
        assertEquals("", field.getSelectedText());
    }

    @Test
    @DisplayName("holding a finger still on a word selects the word, and the lift keeps it")
    void aLongPressSelectsTheWordUnderTheFinger() {
        focus(field);
        press(field, 7);
        hold();
        assertEquals("lamp", field.getSelectedText(), "a long press must select the word under it");
        release(field, 7);
        assertEquals("lamp", field.getSelectedText(),
                "the phone's caret placement at the lift must not undo the selection");
    }

    @Test
    @DisplayName("dragging on after a long press stretches the selection from that word")
    void dragAfterALongPressStretchesTheSelection() {
        focus(field);
        press(field, 7);
        hold();
        dragTo(field, 2);
        assertEquals("sk lamp", field.getSelectedText(),
                "dragging left of the word keeps the whole word and reaches the finger");
        dragTo(field, 6);
        assertEquals("lamp", field.getSelectedText(), "back inside the word, the word stays selected");
        release(field, 6);
        assertEquals("lamp", field.getSelectedText());
    }

    @Test
    @DisplayName("a finger that moves before the long press is up slides the caret instead")
    void movingBeforeTheLongPressCancelsIt() {
        focus(field);
        press(field, 7);
        dragTo(field, 2);
        hold();
        assertEquals("", field.getSelectedText(), "a moving finger must never turn into a long press");
        release(field, 2);
        assertEquals(2, field.getCaretPosition());
    }

    @Test
    @DisplayName("a double tap selects the word, and dragging on stretches it")
    void aDoubleTapThenDragStretchesTheWord() {
        focus(field);
        finger(MouseEvent.MOUSE_PRESSED, field, at(field, 1), 2);
        settle();
        assertEquals("Desk", field.getSelectedText().trim(), "JavaFX's double tap selects the word");
        finger(MouseEvent.MOUSE_DRAGGED, field, at(field, 7), 2);
        assertEquals(0, Math.min(field.getAnchor(), field.getCaretPosition()));
        assertEquals(7, Math.max(field.getAnchor(), field.getCaretPosition()),
                "the drag must stretch the selection to the finger");
        release(field, 7);
        assertEquals("Desk la", field.getSelectedText());
    }

    @Test
    @DisplayName("pressing on one end of a selection and dragging moves that end")
    void aSelectionsEndFollowsTheFinger() {
        focus(field);
        interact(() -> field.selectRange(5, 9));
        press(field, 9);
        dragTo(field, 7);
        assertEquals("la", field.getSelectedText(), "the end pressed on moves; the other stays");
        release(field, 7);
        assertEquals("la", field.getSelectedText());
        interact(() -> field.selectRange(5, 9));
        press(field, 5);
        dragTo(field, 2);
        assertEquals("sk lamp", field.getSelectedText(), "the start works the same way");
        release(field, 2);
    }

    @Test
    @DisplayName("a tap on the end of a selection still just puts the caret there")
    void aTapOnASelectionsEndCollapsesIt() {
        focus(field);
        interact(() -> field.selectRange(5, 9));
        tap(field, 9);
        assertEquals("", field.getSelectedText());
        assertEquals(9, field.getCaretPosition());
    }

    @Test
    @DisplayName("while a finger edits, its scroll events stay in the box; otherwise they get out")
    void scrollEventsFromAnEditingFingerStayInTheBox() {
        focus(field);
        press(field, 9);
        dragTo(field, 4);
        interact(() -> Event.fireEvent(field, new ScrollEvent(ScrollEvent.SCROLL, 0, 0, 0, 0,
                false, false, false, false, true, false, 5, 0, 5, 0, ScrollEvent.HorizontalTextScrollUnits.NONE,
                0, ScrollEvent.VerticalTextScrollUnits.NONE, 0, 1, null)));
        assertEquals(0, scrollsThatGotOut, "the phone's scroll copy of an editing drag must go nowhere");
        release(field, 4);
        interact(() -> Event.fireEvent(field, new ScrollEvent(ScrollEvent.SCROLL, 0, 0, 0, 0,
                false, false, false, false, false, false, 0, -40, 0, -40, ScrollEvent.HorizontalTextScrollUnits.NONE,
                0, ScrollEvent.VerticalTextScrollUnits.NONE, 0, 0, null)));
        assertEquals(1, scrollsThatGotOut, "with no finger editing, a scroll passes as it always did");
    }

    @Test
    @DisplayName("in the Name box, a sideways drag moves the caret instead of panning the box")
    void theNameBoxCaretFollowsASidewaysDrag() {
        focus(name);
        interact(() -> name.positionCaret(9));
        // The box is sized to its text, so the very end is too near its border to aim at; the
        // drag starts one letter in.
        press(name, 8);
        dragTo(name, 3);
        assertEquals(3, name.getCaretPosition(), "the Name box's scroll pane must not take the drag");
        release(name, 3);
        assertEquals(3, name.getCaretPosition());
    }

    @Test
    @DisplayName("a finger on a multi-line box's empty part edits; its scroll pane never gets the drag")
    void theScrollPaneInsideAMultiLineBoxNeverSeesAnEditingDrag() {
        // A finger on the text itself is handled by the text area's content node, which consumes
        // the drag before the scroll pane around it could see it (traced 2026-11-10). A finger on
        // the part of the box with no text under it, below the last line of the Feedback box for
        // one, lands on that scroll pane's viewport instead, which on a phone pans under any
        // finger drag. So the drag here is aimed at the viewport, and the test asks whether it
        // reached it rather than whether anything moved: a desktop pans only a pannable pane.
        Node viewport = name.lookup(".viewport");
        int[] reached = {0};
        interact(() -> viewport.addEventHandler(MouseEvent.MOUSE_DRAGGED, event -> reached[0]++));
        focus(name);
        Point2D from = at(name, 8);
        Point2D to = at(name, 3);
        for (EventType<MouseEvent> type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_DRAGGED)) {
            Point2D point = type == MouseEvent.MOUSE_PRESSED ? from : to;
            MouseEvent event = new MouseEvent(type, point.getX(), point.getY(), 0, 0,
                    MouseButton.PRIMARY, 1, false, false, false, false, true, false, false,
                    true, false, false, null);
            interact(() -> Event.fireEvent(viewport, event));
        }
        assertEquals(0, reached[0], "an editing drag must stop at the box, before its scroll pane");
        assertEquals(3, name.getCaretPosition());
        release(name, 3);
    }

    @Test
    @DisplayName("in the Name box, a long press selects a word")
    void theNameBoxSelectsAWordOnALongPress() {
        focus(name);
        press(name, 1);
        hold();
        release(name, 1);
        assertEquals("Desk", name.getSelectedText());
    }

    @Test
    @DisplayName("a tap that focuses a dialog number box selects it, after the phone's lift")
    void aFocusingTapSelectsADialogNumberBox() {
        tap(dialogBox.textField(), 1);
        assertEquals("12", dialogBox.textField().getSelectedText(),
                "the lift puts the caret in after the focus selected everything; the number must "
                        + "end up selected, or the keypad appends to it");
        tap(dialogBox.textField(), 1);
        assertEquals("", dialogBox.textField().getSelectedText(),
                "a second tap, on the box that already has focus, puts the caret between digits");
        assertEquals(1, dialogBox.textField().getCaretPosition());
    }

    @Test
    @DisplayName("a tap that focuses a room box leaves the caret where it landed")
    void aFocusingTapLeavesARoomBoxAlone() {
        tap(roomBox.textField(), 1);
        assertEquals("", roomBox.textField().getSelectedText());
        assertEquals(1, roomBox.textField().getCaretPosition());
    }

    @Test
    @DisplayName("a desktop mouse still selects by dragging, untouched")
    void aMouseDragIsLeftToJavaFx() {
        focus(field);
        for (EventType<MouseEvent> type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_DRAGGED)) {
            Point2D point = at(field, type == MouseEvent.MOUSE_PRESSED ? 0 : 4);
            MouseEvent mouse = new MouseEvent(type, point.getX(), point.getY(), 0, 0,
                    MouseButton.PRIMARY, 1, false, false, false, false, true, false, false,
                    false, false, false, null);
            interact(() -> Event.fireEvent(field, mouse));
        }
        assertEquals("Desk", field.getSelectedText());
    }

    @Test
    @DisplayName("a desktop mouse held still on a word selects nothing; only a finger long-presses")
    void aHeldMouseButtonIsNotALongPress() {
        focus(field);
        // Focus given from code selects everything, and a desktop press inside a selection waits
        // for the release; start from a plain caret instead.
        interact(() -> field.positionCaret(0));
        Point2D point = at(field, 7);
        MouseEvent mouse = new MouseEvent(MouseEvent.MOUSE_PRESSED, point.getX(), point.getY(), 0, 0,
                MouseButton.PRIMARY, 1, false, false, false, false, true, false, false,
                false, false, false, null);
        interact(() -> Event.fireEvent(field, mouse));
        hold();
        assertEquals("", field.getSelectedText());
    }

    @Test
    @DisplayName("only an up-and-down drag in a multi-line box is a scroll; everything else edits")
    void onlyAnUpAndDownDragInAMultiLineBoxScrolls() {
        assertTrue(TouchTextEditing.scrollsInstead(name, 3, 20), "up and down in the Name box scrolls");
        assertEquals(false, TouchTextEditing.scrollsInstead(name, 20, 3), "sideways in it edits");
        assertEquals(false, TouchTextEditing.scrollsInstead(field, 3, 20),
                "a one-line box has nothing to scroll, so any drag edits");
        // What the scroll pane then does with the drag needs a touchscreen: on a desktop it pans
        // only when pannable, and the Feedback box's scrolling is checked on the phone.
    }

    @Test
    @DisplayName("the word around an index: inside, at its end, on a gap, with an apostrophe")
    void theWordAroundAnIndex() {
        assertArrayEquals(new int[] {5, 9}, TouchTextEditing.wordAround("Desk lamp", 7));
        assertArrayEquals(new int[] {5, 9}, TouchTextEditing.wordAround("Desk lamp", 9));
        assertArrayEquals(new int[] {0, 4}, TouchTextEditing.wordAround("Desk lamp", 4));
        assertArrayEquals(new int[] {0, 4}, TouchTextEditing.wordAround("Desk lamp", 0));
        assertArrayEquals(new int[] {2, 2}, TouchTextEditing.wordAround("a  b", 2));
        assertArrayEquals(new int[] {0, 7}, TouchTextEditing.wordAround("Ahmed's box", 3));
        assertArrayEquals(new int[] {0, 0}, TouchTextEditing.wordAround("", 0));
    }

    @Test
    @DisplayName("every source file that builds a one-line text box gives it finger editing")
    void everyTextBoxInstallsFingerEditing() throws IOException {
        Path main = Path.of("src/main/java");
        List<String> missing = new ArrayList<>();
        try (Stream<Path> files = Files.walk(main)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                boolean buildsOne = source.contains("new TextField(") || source.contains("new PasswordField(");
                if (buildsOne && !source.contains("TouchTextEditing.install(")) {
                    missing.add(main.relativize(file).toString());
                }
            }
        }
        assertEquals(List.of(), missing,
                "a text box without TouchTextEditing is back to JavaFX's touch handling: the caret "
                        + "only moves on the lift, and a drag never selects");
        assertTrue(Files.readString(main.resolve("com/modcritic/invmgr/ui/SkinnedTextArea.java"))
                        .contains("TouchTextEditing.install(this)"),
                "every multi-line box is a SkinnedTextArea, so that is where they get it");
    }
}
