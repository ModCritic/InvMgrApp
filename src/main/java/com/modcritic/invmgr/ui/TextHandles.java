package com.modcritic.invmgr.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import javafx.animation.PauseTransition;
import javafx.geometry.Bounds;
import javafx.geometry.Point2D;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.IndexRange;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Path;
import javafx.scene.shape.PathElement;
import javafx.scene.shape.Polygon;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Text;
import javafx.util.Duration;

/**
 * The pins under a text box's caret and at the two ends of its selection, which a finger drags to
 * move them, the way Android's own text boxes and Chromium-based apps work. Every text box with
 * {@link TouchTextEditing} has a set, and only a finger ever brings them up.
 *
 * <p><b>What they do.</b>
 * <ul>
 *   <li>A tap that puts the caret in a box with text brings up a teardrop under the caret. It goes
 *       4 seconds after the finger lifts, and at once when the text changes or the box loses
 *       focus. Sliding the caret with a finger on the text shows it too.
 *   <li>Dragging the teardrop moves the caret. The finger keeps the grip it took, and the text is
 *       read just above the pin's point, so the finger stays under the line and the letters it
 *       moves between stay in sight.
 *   <li>Selecting with a finger (a long press, a double tap, a drag) brings up a pin at each end
 *       of the selection. Dragging one moves that end a letter at a time; the two never pass each
 *       other, so at least one letter stays selected.
 *   <li>A pin whose spot has scrolled out of the box's view hides until it scrolls back.
 * </ul>
 *
 * <p><b>The shapes and sizes are Android's</b>, read in its source on 2026-11-21: a teardrop 20
 * units wide and 24 tall pointing up at the caret (a circle drawn out to a point), circles 22
 * units across with one square corner on the selection's ends, and a grab area 40 units tall, the
 * least Android gives its handles. In the phone layout one unit is one Android dp.
 *
 * <p><b>Why the app draws its own.</b> JavaFX builds handles of its own on a touchscreen, but
 * they are about a millimeter across, a multi-line box puts them inside its own scroll pane (which
 * cuts them off when the box is exactly as tall as its text, as the Name box always is), and the
 * first selection handle is drawn upside down above the line. This class hides those and draws
 * its pins in the window's {@link Overlays} stack instead, above every dialog, where nothing cuts
 * them off. A box outside an {@code Overlays} gets no pins.
 *
 * <p><b>Where the caret is</b> comes from the box's text nodes themselves
 * ({@link Text#caretShape}). The skins' own {@code getCharacterBounds} leaves out a multi-line
 * box's padding: 8 units sideways and 6 down in the Name box, measured 2026-11-21.
 *
 * <p><b>Keeping up.</b> While any pin is up, the class runs after every layout pass of the window
 * ({@link Scene#addPostLayoutPulseListener}) and moves the pins if their spots moved, so they stay
 * on their letters when a box scrolls or a dialog shifts. When nothing on screen changes, JavaFX
 * runs no layout pass, so this costs nothing while the pins sit still.
 */
final class TextHandles {

    /** How long the caret's pin stays after the finger lifts: Android's own 4 seconds. */
    static final Duration CARET_PIN_LIFE = Duration.seconds(4);

    /** How tall the area is that a finger can grab a pin by: Android's least for its handles. */
    static final double GRAB_HEIGHT = 40;

    /**
     * How far above a dragged pin's point the text is read: half the line, but no more than this.
     * The point itself is the bottom of the line, where the line below begins. Chromium's rule.
     */
    static final double READ_ABOVE = 8;

    /** How far a caret may sit past the edge of the part of its box on screen and still count. */
    private static final double EDGE_SLACK = 1.5;

    private static final String KEY = "invmgr.textHandles";

    /** Which of the three a pin is. */
    enum Kind {
        /** The teardrop under the caret. */
        CARET,
        /** The selection's first end. */
        START,
        /** The selection's last end. */
        END
    }

    private final TextInputControl box;
    private final Pin caretPin = new Pin(Kind.CARET);
    private final Pin startPin = new Pin(Kind.START);
    private final Pin endPin = new Pin(Kind.END);
    private final PauseTransition caretLife = new PauseTransition(CARET_PIN_LIFE);
    private final Runnable afterLayout = this::place;

    private boolean caretShown;
    private boolean selectionShown;
    /** The layer the pins are in while any is up, or null. */
    private Pane layer;
    /** The scene whose layout passes {@link #place} runs after, or null. */
    private Scene following;

    /** The pin a finger holds, or null. */
    private Pin held;
    /** Where the finger took hold, measured from the held pin's point. */
    private double gripX;
    private double gripY;
    /** The end of the selection that stays put while the other end's pin is dragged. */
    private int fixedEnd;

    private TextHandles(TextInputControl box) {
        this.box = box;
        caretLife.setOnFinished(event -> {
            caretShown = false;
            refresh();
        });
        box.textProperty().addListener((observable, before, after) -> hide());
        box.focusedProperty().addListener((observable, before, focused) -> {
            if (!focused) {
                hide();
            }
        });
        box.sceneProperty().addListener((observable, before, after) -> hide());
        box.disabledProperty().addListener((observable, before, disabled) -> {
            if (disabled) {
                hide();
            }
        });
        box.editableProperty().addListener((observable, before, editable) -> {
            if (!editable) {
                hide();
            }
        });
        box.selectionProperty().addListener((observable, before, after) -> selectionChanged());
        box.skinProperty().addListener((observable, before, after) -> hideJavaFxHandles());
        hideJavaFxHandles();
    }

    /** Gives {@code box} its pins; {@link TouchTextEditing} calls this for every box it is given. */
    static TextHandles install(TextInputControl box) {
        TextHandles handles = new TextHandles(box);
        box.getProperties().put(KEY, handles);
        return handles;
    }

    /** The pins {@code box} was given, or null. */
    static TextHandles of(TextInputControl box) {
        return box.getProperties().get(KEY) instanceof TextHandles handles ? handles : null;
    }

    /**
     * Brings up the caret's pin, if the box has focus and text and nothing is selected; otherwise
     * takes every pin down. With {@code timed}, the pin goes again after {@link #CARET_PIN_LIFE};
     * without, it stays, which is for while a finger is sliding the caret.
     */
    void showCaret(boolean timed) {
        if (!editable() || box.getLength() == 0 || box.getSelection().getLength() > 0) {
            hide();
            return;
        }
        selectionShown = false;
        caretShown = true;
        if (timed) {
            caretLife.playFromStart();
        } else {
            caretLife.stop();
        }
        refresh();
    }

    /** Brings up the pins at the selection's ends, or takes every pin down if nothing is selected. */
    void showSelection() {
        if (!editable() || box.getSelection().getLength() == 0) {
            hide();
            return;
        }
        caretShown = false;
        caretLife.stop();
        selectionShown = true;
        refresh();
    }

    /** Takes every pin down. */
    void hide() {
        caretShown = false;
        selectionShown = false;
        held = null;
        caretLife.stop();
        refresh();
    }

    /**
     * Makes JavaFX's own touchscreen handles invisible and deaf to presses, so only the pins
     * here show. They exist only on a touchscreen, inside the box's skin, so this runs whenever
     * the skin changes and again at every finger press, in case a part of the skin was built late.
     */
    void hideJavaFxHandles() {
        if (box.getSkin() == null) {
            return;
        }
        for (String styleClass : List.of(".caret-handle", ".selection-handle")) {
            for (Node handle : box.lookupAll(styleClass)) {
                handle.setOpacity(0);
                handle.setMouseTransparent(true);
            }
        }
    }

    /** The caret's pin, for the tests. */
    Node caretPin() {
        return caretPin;
    }

    /** The pin on the selection's first end, for the tests. */
    Node startPin() {
        return startPin;
    }

    /** The pin on the selection's last end, for the tests. */
    Node endPin() {
        return endPin;
    }

    /** The timer that takes the caret's pin down, for the tests. */
    PauseTransition caretLife() {
        return caretLife;
    }

    private boolean editable() {
        return box.isFocused() && box.isEditable() && !box.isDisabled() && box.getScene() != null;
    }

    private void selectionChanged() {
        if (held == null) {
            int length = box.getSelection().getLength();
            if (caretShown && length > 0) {
                caretShown = false;      // something selected text; the caret's pin has no place
            }
            if (selectionShown && length == 0) {
                selectionShown = false;  // the selection is gone, and Android shows no caret pin then
            }
        }
        refresh();
    }

    private void refresh() {
        if (!caretShown && !selectionShown) {
            detach();
            return;
        }
        if (attach()) {
            place();
        }
    }

    /** Puts the pins in their layer and starts following the window's layout passes. */
    private boolean attach() {
        if (layer == null) {
            Overlays host = hostOf(box);
            if (host == null) {
                return false;
            }
            hideJavaFxHandles();
            layer = host.handleLayer();
            layer.getChildren().addAll(caretPin, startPin, endPin);
        }
        Scene scene = box.getScene();
        if (following != scene) {
            if (following != null) {
                following.removePostLayoutPulseListener(afterLayout);
            }
            following = scene;
            if (scene != null) {
                scene.addPostLayoutPulseListener(afterLayout);
            }
        }
        return true;
    }

    private void detach() {
        if (layer != null) {
            layer.getChildren().removeAll(caretPin, startPin, endPin);
            layer = null;
        }
        if (following != null) {
            following.removePostLayoutPulseListener(afterLayout);
            following = null;
        }
    }

    private static Overlays hostOf(Node node) {
        for (Parent parent = node.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof Overlays overlays) {
                return overlays;
            }
        }
        return null;
    }

    /** Moves each pin to its spot, and shows it only while that spot is in sight. */
    private void place() {
        if (layer == null) {
            return;
        }
        IndexRange selection = box.getSelection();
        put(caretPin, caretShown ? box.getCaretPosition() : -1);
        put(startPin, selectionShown ? selection.getStart() : -1);
        put(endPin, selectionShown ? selection.getEnd() : -1);
    }

    private void put(Pin pin, int index) {
        Caret caret = index < 0 ? null : caretAt(index);
        // A pin a finger holds stays up even where its spot is out of sight, as on Android.
        boolean show = caret != null && (pin == held || inSight(caret));
        if (show) {
            Point2D point = layer.sceneToLocal(caret.x(), caret.bottom());
            if (pin.getLayoutX() != point.getX()) {
                pin.setLayoutX(point.getX());
            }
            if (pin.getLayoutY() != point.getY()) {
                pin.setLayoutY(point.getY());
            }
        }
        if (pin.isVisible() != show) {
            pin.setVisible(show);
        }
    }

    /** A caret's line on screen, in scene coordinates: its middle, top and bottom. */
    private record Caret(Text line, double x, double top, double bottom) {
    }

    /**
     * Where a caret at {@code index} would be drawn, or null if the box has no text nodes to ask,
     * or they are part way through catching up with a change.
     *
     * <p>A one-line box has one text node; a multi-line box has one per paragraph, top to bottom,
     * and a newline between each two in the box's text.
     */
    private Caret caretAt(int index) {
        List<Text> lines = new ArrayList<>();
        int total = -1;
        for (Node node : box.lookupAll(".text")) {
            // The placeholder is a text node too, and visible only while the box is empty.
            if (node instanceof Text text && text.isVisible()) {
                lines.add(text);
                total += text.getText().length() + 1;
            }
        }
        if (lines.isEmpty() || total != box.getLength()) {
            return null;
        }
        lines.sort(Comparator.comparingDouble(Node::getLayoutY));
        int start = 0;
        for (Text line : lines) {
            int length = line.getText().length();
            if (index <= start + length) {
                PathElement[] shape = line.caretShape(index - start, true);
                if (shape == null || shape.length == 0) {
                    return null;
                }
                Bounds bounds = line.localToScene(new Path(shape).getLayoutBounds());
                return new Caret(line, bounds.getCenterX(), bounds.getMinY(), bounds.getMaxY());
            }
            start += length + 1;
        }
        return null;
    }

    /**
     * Whether the middle of the caret's line is on screen: every node above the text is visible,
     * and none that cuts off its contents (a scroll pane's view, a one-line box's text area) has
     * cut this spot away.
     */
    private static boolean inSight(Caret caret) {
        double y = (caret.top() + caret.bottom()) / 2;
        for (Node node = caret.line(); node != null; node = node.getParent()) {
            if (!node.isVisible()) {
                return false;
            }
            Node clip = node.getClip();
            if (clip != null) {
                Bounds shown = node.localToScene(clip.getBoundsInParent());
                if (caret.x() < shown.getMinX() - EDGE_SLACK || caret.x() > shown.getMaxX() + EDGE_SLACK
                        || y < shown.getMinY() || y > shown.getMaxY()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Where in the text a point in the scene falls, or -1 if the box has no skin to ask yet. */
    private int indexAt(double sceneX, double sceneY) {
        Point2D local = box.sceneToLocal(sceneX, sceneY);
        return TouchTextEditing.indexAt(box, local.getX(), local.getY());
    }

    private int indexOf(Pin pin) {
        IndexRange selection = box.getSelection();
        return switch (pin.kind) {
            case CARET -> box.getCaretPosition();
            case START -> selection.getStart();
            case END -> selection.getEnd();
        };
    }

    /** One pin: its shape, and the larger, invisible area around it that a finger can grab. */
    private final class Pin extends Group {

        private final Kind kind;

        Pin(Kind kind) {
            this.kind = kind;
            Color color = Tokens.TEXT_HANDLE;
            Rectangle grab;
            switch (kind) {
                case CARET -> {
                    // A 20-unit circle, and above it a square standing on one corner whose top
                    // corner is the pin's point: together, Android's teardrop, 20 by 24.
                    double r = 10;
                    double side = r / Math.sqrt(2);
                    Circle round = new Circle(0, r * Math.sqrt(2), r, color);
                    Polygon point = new Polygon(0, 0, side, side, 0, 2 * side, -side, side);
                    point.setFill(color);
                    grab = new Rectangle(-20, 0, 40, GRAB_HEIGHT);
                    getChildren().addAll(grab, round, point);
                }
                case START, END -> {
                    // A 22-unit circle with the quarter nearest the selection made square, its
                    // corner on the pin's point. The first end's circle hangs to the left of the
                    // point, the last end's to the right, both outside the selection.
                    double r = 11;
                    boolean left = kind == Kind.START;
                    Circle round = new Circle(left ? -r : r, r, r, color);
                    Rectangle corner = new Rectangle(left ? -r : 0, 0, r, r);
                    corner.setFill(color);
                    // 44 wide, Android's, mostly over the circle.
                    grab = new Rectangle(left ? -33 : -11, 0, 44, GRAB_HEIGHT);
                    getChildren().addAll(grab, round, corner);
                }
                default -> throw new IllegalStateException(kind.toString());
            }
            // Transparent but filled, so the whole area takes presses.
            grab.setFill(Color.TRANSPARENT);
            setManaged(false);
            setVisible(false);
            addEventHandler(MouseEvent.MOUSE_PRESSED, this::pressed);
            addEventHandler(MouseEvent.MOUSE_DRAGGED, this::dragged);
            addEventHandler(MouseEvent.MOUSE_RELEASED, this::released);
            // The phone also turns a moving finger into scroll events, aimed at whatever is under
            // it; a pin is not something to scroll, and nothing behind it should scroll either.
            addEventHandler(ScrollEvent.ANY, ScrollEvent::consume);
        }

        private void pressed(MouseEvent event) {
            event.consume();
            if (event.getButton() != MouseButton.PRIMARY) {
                return;
            }
            Caret caret = caretAt(indexOf(this));
            if (caret == null) {
                return;
            }
            held = this;
            gripX = event.getSceneX() - caret.x();
            gripY = event.getSceneY() - caret.bottom();
            caretLife.stop();
            IndexRange selection = box.getSelection();
            if (kind == Kind.START) {
                fixedEnd = selection.getEnd();
            } else if (kind == Kind.END) {
                fixedEnd = selection.getStart();
            }
        }

        private void dragged(MouseEvent event) {
            event.consume();
            if (held != this) {
                return;
            }
            Caret now = caretAt(indexOf(this));
            if (now == null) {
                return;
            }
            double pointX = event.getSceneX() - gripX;
            double pointY = event.getSceneY() - gripY;
            double readAbove = Math.min((now.bottom() - now.top()) / 2, READ_ABOVE);
            int index = indexAt(pointX, pointY - readAbove);
            if (index < 0) {
                return;
            }
            index = Math.max(0, Math.min(index, box.getLength()));
            switch (kind) {
                case CARET -> {
                    if (index != box.getCaretPosition() || box.getSelection().getLength() > 0) {
                        box.positionCaret(index);
                    }
                }
                case START -> box.selectRange(fixedEnd, Math.min(index, fixedEnd - 1));
                case END -> box.selectRange(fixedEnd, Math.max(index, fixedEnd + 1));
                default -> { }
            }
        }

        private void released(MouseEvent event) {
            event.consume();
            if (held != this) {
                return;
            }
            held = null;
            if (kind == Kind.CARET) {
                caretLife.playFromStart();
            }
            refresh();
            AndroidBridge.caretMovedByTouch();
        }
    }
}
