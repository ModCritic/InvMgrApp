package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.modcritic.invmgr.App;
import com.modcritic.invmgr.model.AppState;
import javafx.animation.Animation;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.geometry.Bounds;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.SkinBase;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;
import org.testfx.util.WaitForAsyncUtils;

/**
 * The pins a finger drags in a text box, {@link TextHandles}, driven through
 * {@link TouchTextEditing} the way Android delivers a finger: as mouse events flagged
 * synthesized.
 *
 * <p>Every check of where a pin stands asks the box's own skin which letter is under the pin's
 * point, rather than repeating the arithmetic that placed it.
 *
 * <p><b>⚠ Every box here also gets a stand-in for the phone's lift.</b> On a touchscreen JavaFX
 * puts the caret where the finger lifted, after {@code TouchTextEditing}'s filter has run; a
 * desktop puts it there on the press. {@code TouchTextEditingTest} explains why the stand-in
 * matters. The pins come up after the lift, so without it a tap here would show the pin at the
 * old caret.
 */
class TextHandlesTest extends ApplicationTest {

    private TextField field;
    private AddItemDialog dialog;
    private SkinnedTextArea twoLines;
    private SkinnedTextArea tall;
    private Button focusSink;
    private Overlays overlays;

    @Override
    public void start(Stage stage) {
        System.setProperty(Device.OVERRIDE_PROPERTY, "android");
        focusSink = new Button("sink");
        field = new TextField("Desk lamp");
        field.setFont(javafx.scene.text.Font.font(Tokens.FONT_FAMILY, 20));
        field.setPrefWidth(400);
        TouchTextEditing.install(field);
        twoLines = new SkinnedTextArea();
        twoLines.setText("Desk lamp\nShelf box");
        twoLines.setPrefRowCount(2);
        twoLines.setPrefWidth(400);
        tall = new SkinnedTextArea();
        tall.setText("one\ntwo\nthree\nfour\nfive\nsix\nseven\neight\nnine\nten\neleven\ntwelve");
        tall.setPrefRowCount(3);
        tall.setPrefWidth(400);
        VBox content = new VBox(30, focusSink, field, twoLines, tall);
        overlays = new Overlays(content);
        // The real Add Item dialog, so the Name box is laid out as in the app.
        dialog = new AddItemDialog(overlays, new AppState());
        for (TextInputControl box : new TextInputControl[] {field, dialog.nameField(), twoLines, tall}) {
            liftsLikeAPhone(box);
        }
        Scene scene = new Scene(overlays, 600, 700);
        scene.getStylesheets().add(App.class.getResource("/com/modcritic/invmgr/ui/canvas.css").toExternalForm());
        stage.setScene(scene);
        stage.show();
        focusSink.requestFocus();
    }

    /** Opens Add Item with "Desk lamp" in its Name box, and returns the box. */
    private NameField nameInTheDialog() {
        interact(dialog::show);
        settle();
        NameField name = dialog.nameField();
        interact(() -> {
            name.setText("Desk lamp");
            name.resizeToFit();
        });
        settle();
        return name;
    }

    @AfterEach
    void putThePlatformBack() {
        System.clearProperty(Device.OVERRIDE_PROPERTY);
    }

    // ----------------------------------------------------------------------- the helpers

    /**
     * The phone's caret placement on a lift; see the class comment. Not after a double tap: JavaFX
     * defers the caret to the lift only for a press with a click count under 2
     * ({@code TextFieldBehavior.mousePressed}), and selects the word on the press otherwise.
     */
    private static void liftsLikeAPhone(TextInputControl box) {
        box.addEventHandler(MouseEvent.MOUSE_RELEASED, event -> {
            if (event.isSynthesized() && event.getClickCount() < 2) {
                box.positionCaret(indexAtLocal(box, event.getX(), event.getY()));
            }
        });
    }

    private static int indexAtLocal(TextInputControl box, double x, double y) {
        return boundaryAt(box, box.localToScene(x, y));
    }

    private static int indexAtScene(TextInputControl box, Point2D scene) {
        return boundaryAt(box, scene);
    }

    /**
     * Which letter boundary of {@code box}'s text a point in the scene is nearest, asked of the
     * box's text nodes themselves ({@link Text#hitTest}): the measure every check here uses, and
     * {@code TouchTextEditingTest}'s too.
     *
     * <p>It deliberately does not go through the skins' {@code getIndex}, which the code under test
     * calls. A multi-line box's {@code getIndex} measures from an inner node rather than the box;
     * the finger code got that wrong from 2026-11-10 to 2026-11-21, and the tests, measuring the
     * same wrong way, agreed with it.
     */
    static int boundaryAt(TextInputControl box, Point2D scene) {
        List<Text> lines = new ArrayList<>();
        for (Node node : box.lookupAll(".text")) {
            if (node instanceof Text text && text.isVisible()) {
                lines.add(text);
            }
        }
        assertFalse(lines.isEmpty(), "the box has no text nodes to ask");
        lines.sort(Comparator.comparingDouble(Node::getLayoutY));
        Text nearest = null;
        int nearestStart = 0;
        double nearestDistance = Double.MAX_VALUE;
        int start = 0;
        for (Text line : lines) {
            Bounds onScreen = line.localToScene(line.getLayoutBounds());
            double distance = Math.max(0, Math.max(onScreen.getMinY() - scene.getY(),
                    scene.getY() - onScreen.getMaxY()));
            if (distance < nearestDistance) {
                nearest = line;
                nearestStart = start;
                nearestDistance = distance;
            }
            start += line.getText().length() + 1;
        }
        return nearestStart + nearest.hitTest(nearest.sceneToLocal(scene)).getInsertionIndex();
    }

    /**
     * Where in the scene a finger lands to put the caret at {@code index} on the line at height
     * {@code lineY} in the box: the middle of the stretch of that line the skin maps to the index.
     */
    private Point2D at(TextInputControl box, int index, double lineY) {
        double first = -1;
        double last = -1;
        for (double x = 0; x < box.getWidth(); x += 0.5) {
            if (indexAtLocal(box, x, lineY) == index) {
                if (first < 0) {
                    first = x;
                }
                last = x;
            }
        }
        assertTrue(first >= 0, "no point on that line maps to index " + index);
        return box.localToScene((first + last) / 2, lineY);
    }

    private Point2D at(TextInputControl box, int index) {
        return at(box, index, firstLineY(box));
    }

    /** A height inside the box's first line of text. */
    private static double firstLineY(TextInputControl box) {
        return box instanceof TextField ? box.getHeight() / 2 : 14;
    }

    private void finger(EventType<MouseEvent> type, Node target, Point2D scene, int clicks,
            boolean synthesized) {
        MouseEvent event = new MouseEvent(type, scene.getX(), scene.getY(), 0, 0,
                MouseButton.PRIMARY, clicks, false, false, false, false,
                type != MouseEvent.MOUSE_RELEASED, false, false, synthesized, false, false, null);
        interact(() -> Event.fireEvent(target, event));
    }

    private void tap(TextInputControl box, int index) {
        finger(MouseEvent.MOUSE_PRESSED, box, at(box, index), 1, true);
        settle();
        finger(MouseEvent.MOUSE_RELEASED, box, at(box, index), 1, true);
        settle();
    }

    private void longPress(TextInputControl box, int index) {
        finger(MouseEvent.MOUSE_PRESSED, box, at(box, index), 1, true);
        WaitForAsyncUtils.sleep((long) TouchTextEditing.LONG_PRESS.toMillis() + 300, TimeUnit.MILLISECONDS);
        settle();
        finger(MouseEvent.MOUSE_RELEASED, box, at(box, index), 1, true);
        settle();
    }

    private void settle() {
        WaitForAsyncUtils.waitForFxEvents();
        WaitForAsyncUtils.waitForFxEvents();
    }

    private void focus(TextInputControl box) {
        interact(box::requestFocus);
        settle();
    }

    private static TextHandles pinsOf(TextInputControl box) {
        TextHandles handles = TextHandles.of(box);
        assertTrue(handles != null, "every box with finger editing has pins");
        return handles;
    }

    /** A pin's point, where it touches the text, in the scene. */
    private static Point2D pointOf(Node pin) {
        return pin.localToScene(0, 0);
    }

    /** Whether a pin is up: in the window's pin layer and visible. */
    private boolean up(Node pin) {
        return pin.getParent() == overlays.handleLayer() && pin.isVisible();
    }

    /**
     * Checks that a pin stands under the letter boundary {@code index} of {@code box}: just
     * above its point is that boundary, and its point is in the lower half of the box, at the
     * bottom of the line rather than in the middle of the text or below the box.
     */
    private void assertPinAt(TextInputControl box, Node pin, int index, String what) {
        assertTrue(up(pin), what + ": the pin must be up");
        Point2D point = pointOf(pin);
        assertEquals(index, indexAtScene(box, point.subtract(0, 3)),
                what + ": the letter boundary just above the pin's point " + point + " in '"
                        + box.getText() + "', caret " + box.getCaretPosition() + ", box at "
                        + box.localToScene(box.getLayoutBounds()));
        Bounds boxOnScreen = box.localToScene(box.getLayoutBounds());
        assertTrue(point.getY() <= boxOnScreen.getMaxY() && point.getY() >= boxOnScreen.getMinY() + 12,
                what + ": the pin's point must be at the bottom of the line, inside the box; it is at "
                        + point.getY() + " in a box from " + boxOnScreen.getMinY() + " to "
                        + boxOnScreen.getMaxY());
    }

    /** Presses a pin with the finger {@code below} units under its point and {@code aside} beside it. */
    private Point2D grab(Node pin, double aside, double below) {
        Point2D finger = pointOf(pin).add(aside, below);
        finger(MouseEvent.MOUSE_PRESSED, pin, finger, 1, true);
        return finger;
    }

    // ----------------------------------------------------------------------- the caret's pin

    @Test
    @DisplayName("a tap puts the caret's pin under the caret, in a one-line box and in the Name box")
    void aTapPutsThePinUnderTheCaret() {
        focus(field);
        tap(field, 2);
        assertEquals(2, field.getCaretPosition());
        assertPinAt(field, pinsOf(field).caretPin(), 2, "one-line box");
        assertFalse(up(pinsOf(field).startPin()) || up(pinsOf(field).endPin()),
                "no selection, so no pins on its ends");

        NameField name = nameInTheDialog();
        assertFalse(up(pinsOf(field).caretPin()), "the box that lost focus took its pin down");
        focus(name);
        tap(name, 7);
        assertPinAt(name, pinsOf(name).caretPin(), 7, "Name box");
    }

    @Test
    @DisplayName("an empty box shows no pin")
    void anEmptyBoxShowsNoPin() {
        interact(() -> field.clear());
        focus(field);
        finger(MouseEvent.MOUSE_PRESSED, field, field.localToScene(20, field.getHeight() / 2), 1, true);
        finger(MouseEvent.MOUSE_RELEASED, field, field.localToScene(20, field.getHeight() / 2), 1, true);
        settle();
        assertFalse(up(pinsOf(field).caretPin()), "Android shows no caret pin in an empty box");
    }

    @Test
    @DisplayName("a mouse never brings a pin up, and takes one down")
    void aMouseBringsNoPin() {
        focus(field);
        Point2D spot = at(field, 2);
        finger(MouseEvent.MOUSE_PRESSED, field, spot, 1, false);
        finger(MouseEvent.MOUSE_RELEASED, field, spot, 1, false);
        settle();
        assertFalse(up(pinsOf(field).caretPin()), "a mouse click must not bring up a pin");

        tap(field, 2);
        assertTrue(up(pinsOf(field).caretPin()));
        finger(MouseEvent.MOUSE_PRESSED, field, spot, 1, false);
        settle();
        assertFalse(up(pinsOf(field).caretPin()), "a mouse press takes the finger's pin down");
    }

    @Test
    @DisplayName("typing takes the caret's pin down")
    void typingTakesThePinDown() {
        focus(field);
        tap(field, 4);
        assertTrue(up(pinsOf(field).caretPin()));
        interact(() -> field.insertText(4, "x"));
        settle();
        assertFalse(up(pinsOf(field).caretPin()), "a change to the text takes the pin down at once");
    }

    @Test
    @DisplayName("the caret's pin goes 4 seconds after the finger lifts")
    void theCaretPinGoesAfterFourSeconds() {
        focus(field);
        tap(field, 4);
        TextHandles pins = pinsOf(field);
        assertEquals(Animation.Status.RUNNING, pins.caretLife().getStatus(), "the countdown starts at the lift");
        assertEquals(4000, pins.caretLife().getDuration().toMillis(), 0.5, "Android's 4 seconds");
        interact(() -> pins.caretLife().getOnFinished().handle(null));
        settle();
        assertFalse(up(pins.caretPin()), "the end of the countdown takes the pin down");
    }

    @Test
    @DisplayName("dragging the caret's pin moves the caret with the finger kept under the line")
    void draggingTheCaretPinMovesTheCaret() {
        focus(field);
        tap(field, 9);
        Node pin = pinsOf(field).caretPin();
        // The finger takes the pin well below its point and off to one side, as a thumb would;
        // more than a letter's width, so a drag that forgot the grip would land a letter off.
        Point2D finger = grab(pin, 15, 28);
        assertEquals(Animation.Status.STOPPED, pinsOf(field).caretLife().getStatus(),
                "a held pin does not count down");
        double letter = at(field, 6).getX() - at(field, 5).getX();
        assertTrue(letter > 8 && letter < 15, "the test needs letters narrower than the grip's offset: " + letter);
        finger(MouseEvent.MOUSE_DRAGGED, pin, finger.add(-4 * letter, 0), 1, true);
        assertEquals(5, field.getCaretPosition(), "four letters left of the end");
        assertPinAt(field, pin, 5, "the pin follows the caret");
        finger(MouseEvent.MOUSE_DRAGGED, pin, finger.add(-7 * letter, 0), 1, true);
        assertEquals(2, field.getCaretPosition());
        assertEquals("", field.getSelectedText(), "the caret's pin never selects");
        finger(MouseEvent.MOUSE_RELEASED, pin, finger.add(-7 * letter, 0), 1, true);
        settle();
        assertEquals(2, field.getCaretPosition());
        assertTrue(up(pin), "the pin stays after the lift");
        assertEquals(Animation.Status.RUNNING, pinsOf(field).caretLife().getStatus(),
                "and counts down again from the lift");
    }

    @Test
    @DisplayName("a finger sliding the caret along the text brings the pin up under it as it goes")
    void slidingTheCaretShowsThePin() {
        focus(field);
        interact(() -> field.positionCaret(9));
        finger(MouseEvent.MOUSE_PRESSED, field, at(field, 9), 1, true);
        finger(MouseEvent.MOUSE_DRAGGED, field, at(field, 4), 1, true);
        assertEquals(4, field.getCaretPosition());
        assertPinAt(field, pinsOf(field).caretPin(), 4, "while the finger is still moving");
        assertEquals(Animation.Status.STOPPED, pinsOf(field).caretLife().getStatus(),
                "no countdown while the finger is down");
        finger(MouseEvent.MOUSE_RELEASED, field, at(field, 4), 1, true);
        settle();
        assertPinAt(field, pinsOf(field).caretPin(), 4, "after the lift");
        assertEquals(Animation.Status.RUNNING, pinsOf(field).caretLife().getStatus());
    }

    @Test
    @DisplayName("a finger held under the pin moves the caret on the pin's line, not the one under the finger")
    void theFingerUnderTheLineReadsThePinsLine() {
        focus(twoLines);
        tap(twoLines, 4);
        Node pin = pinsOf(twoLines).caretPin();
        assertPinAt(twoLines, pin, 4, "first line");
        double letter = at(twoLines, 3).getX() - at(twoLines, 2).getX();
        // Far enough below the point that the finger itself is over the second line.
        Point2D finger = grab(pin, 0, 20);
        assertTrue(indexAtScene(twoLines, finger) > 9, "the finger must be over the second line for this test");
        finger(MouseEvent.MOUSE_DRAGGED, pin, finger.add(-2 * letter, 0), 1, true);
        assertEquals(2, twoLines.getCaretPosition(),
                "the caret must stay on the pin's line, two letters left, not jump under the finger");
        finger(MouseEvent.MOUSE_RELEASED, pin, finger.add(-2 * letter, 0), 1, true);
        settle();
    }

    // ----------------------------------------------------------------------- a selection's pins

    @Test
    @DisplayName("a long press brings up a pin on each end of the word it selects")
    void aLongPressBringsUpBothEnds() {
        focus(field);
        finger(MouseEvent.MOUSE_PRESSED, field, at(field, 7), 1, true);
        WaitForAsyncUtils.sleep((long) TouchTextEditing.LONG_PRESS.toMillis() + 300, TimeUnit.MILLISECONDS);
        settle();
        TextHandles pins = pinsOf(field);
        assertTrue(up(pins.startPin()) && up(pins.endPin()),
                "the pins come up as the word is selected, with the finger still down");
        finger(MouseEvent.MOUSE_RELEASED, field, at(field, 7), 1, true);
        settle();
        assertEquals("lamp", field.getSelectedText());
        assertPinAt(field, pins.startPin(), 5, "the first end");
        assertPinAt(field, pins.endPin(), 9, "the last end");
        assertFalse(up(pins.caretPin()), "a selection has no caret pin");
    }

    @Test
    @DisplayName("a double tap brings up the pins on the word it selects")
    void aDoubleTapBringsUpBothEnds() {
        focus(field);
        finger(MouseEvent.MOUSE_PRESSED, field, at(field, 1), 2, true);
        finger(MouseEvent.MOUSE_RELEASED, field, at(field, 1), 2, true);
        settle();
        assertEquals("Desk", field.getSelectedText().trim());
        assertTrue(up(pinsOf(field).startPin()) && up(pinsOf(field).endPin()));
    }

    @Test
    @DisplayName("dragging a selection's pin moves that end a letter at a time")
    void draggingAnEndMovesIt() {
        focus(field);
        longPress(field, 7);
        TextHandles pins = pinsOf(field);
        double letter = at(field, 6).getX() - at(field, 5).getX();

        Point2D finger = grab(pins.endPin(), 15, 20);
        finger(MouseEvent.MOUSE_DRAGGED, pins.endPin(), finger.add(-letter, 0), 1, true);
        assertEquals("lam", field.getSelectedText(), "one letter back");
        finger(MouseEvent.MOUSE_DRAGGED, pins.endPin(), finger.add(-2 * letter, 0), 1, true);
        assertEquals("la", field.getSelectedText(), "and another, a letter at a time");
        finger(MouseEvent.MOUSE_RELEASED, pins.endPin(), finger.add(-2 * letter, 0), 1, true);
        settle();
        assertPinAt(field, pins.endPin(), 7, "the last end's pin after the lift");

        finger = grab(pins.startPin(), -15, 20);
        finger(MouseEvent.MOUSE_DRAGGED, pins.startPin(), finger.add(-3 * letter, 0), 1, true);
        assertEquals("sk la", field.getSelectedText(), "the first end moves the same way");
        finger(MouseEvent.MOUSE_RELEASED, pins.startPin(), finger.add(-3 * letter, 0), 1, true);
        settle();
        assertPinAt(field, pins.startPin(), 2, "the first end's pin after the lift");
    }

    @Test
    @DisplayName("the two ends never pass each other, so a letter stays selected")
    void theEndsNeverPass() {
        focus(field);
        longPress(field, 7);
        TextHandles pins = pinsOf(field);
        Point2D finger = grab(pins.startPin(), -6, 20);
        finger(MouseEvent.MOUSE_DRAGGED, pins.startPin(), finger.add(300, 0), 1, true);
        assertEquals("p", field.getSelectedText(), "the first end stops one letter short of the last");
        finger(MouseEvent.MOUSE_RELEASED, pins.startPin(), finger.add(300, 0), 1, true);
        settle();

        finger = grab(pins.endPin(), 6, 20);
        finger(MouseEvent.MOUSE_DRAGGED, pins.endPin(), finger.add(-300, 0), 1, true);
        assertEquals("p", field.getSelectedText(), "and the last end one letter short of the first");
        finger(MouseEvent.MOUSE_RELEASED, pins.endPin(), finger.add(-300, 0), 1, true);
        settle();
    }

    @Test
    @DisplayName("a selection that goes away takes its pins, and one made some other way takes the caret's")
    void pinsFollowTheSelectionComingAndGoing() {
        focus(field);
        longPress(field, 7);
        TextHandles pins = pinsOf(field);
        interact(() -> field.positionCaret(3));
        settle();
        assertFalse(up(pins.startPin()) || up(pins.endPin()), "no selection, no pins on its ends");
        assertFalse(up(pins.caretPin()), "and Android brings no caret pin up for it either");

        tap(field, 2);
        assertTrue(up(pins.caretPin()));
        interact(field::selectAll);
        settle();
        assertFalse(up(pins.caretPin()), "text selected without a finger takes the caret's pin down");
        assertFalse(up(pins.startPin()), "and brings no pins of its own, as Android's select-all on focus");
    }

    @Test
    @DisplayName("focus leaving the box takes every pin down")
    void focusLeavingTakesThePinsDown() {
        focus(field);
        longPress(field, 7);
        assertTrue(up(pinsOf(field).endPin()));
        interact(focusSink::requestFocus);
        settle();
        TextHandles pins = pinsOf(field);
        assertFalse(up(pins.startPin()) || up(pins.endPin()) || up(pins.caretPin()));
    }

    // ----------------------------------------------------------------------- where pins draw

    @Test
    @DisplayName("pins draw above the dialogs, hanging below the Name box")
    void pinsDrawAboveDialogs() {
        NameField name = nameInTheDialog();
        Node dialogOverlay = overlays.getChildren().get(1);
        assertTrue(dialogOverlay != overlays.handleLayer()
                && overlays.getChildren().indexOf(dialogOverlay) < overlays.getChildren().indexOf(overlays.handleLayer()),
                "a dialog must go below the pin layer, or its own boxes' pins would be behind it");
        focus(name);
        tap(name, 4);
        Node pin = pinsOf(name).caretPin();
        assertSame(overlays.handleLayer(), pin.getParent(), "the pin is in the window's pin layer");
        Bounds pinOnScreen = pin.localToScene(pin.getBoundsInLocal());
        Bounds nameOnScreen = name.localToScene(name.getLayoutBounds());
        assertTrue(pinOnScreen.getMaxY() > nameOnScreen.getMaxY() + 15,
                "the pin hangs below the Name box, where the box's own scroll pane would cut it off");
    }

    @Test
    @DisplayName("a pin whose spot has scrolled out of the box's view hides until it comes back")
    void aPinScrolledOutOfSightHides() {
        focus(tall);
        tap(tall, 2);
        Node pin = pinsOf(tall).caretPin();
        assertTrue(up(pin), "the first line is in view");
        interact(() -> tall.setScrollTop(1000));
        settle();
        assertFalse(pin.isVisible(), "the first line has scrolled out of the box's view");
        interact(() -> tall.setScrollTop(0));
        settle();
        assertTrue(pin.isVisible(), "and back in");
        assertPinAt(tall, pin, 2, "after scrolling back");
    }

    @Test
    @DisplayName("JavaFX's own touchscreen handles are made invisible and deaf at a finger's press")
    void javaFxsOwnHandlesAreHidden() {
        // A desktop has no touchscreen, so JavaFX builds no handles here; stand one in where it
        // builds them, among the skin's own nodes.
        Region theirs = new StackPane();
        theirs.getStyleClass().setAll("caret-handle");
        theirs.setManaged(false);
        interact(() -> ((SkinBase<?>) field.getSkin()).getChildren().add(theirs));
        focus(field);
        tap(field, 2);
        assertEquals(0, theirs.getOpacity(), "JavaFX's handle must not show beside the pin");
        assertTrue(theirs.isMouseTransparent(), "nor take presses meant for the text");
    }
}
