package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.modcritic.invmgr.model.AppState;
import com.modcritic.invmgr.model.Item;
import com.modcritic.invmgr.model.Room;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;

/**
 * The triple tap that starts Voice Command: three taps on bare surface within 700 ms (empty floor,
 * a bar's background and labels, or the item list's empty space), never one that starts on a box,
 * a button or a list row, none across a drag, and none across a press anywhere else.
 */
class TripleTapTest extends ApplicationTest {

    private RoomCanvasView canvas;
    private Item box;
    private int tripleTaps;

    @Override
    public void start(Stage stage) {
        AppState state = new AppState();
        state.room = new Room(20, 16, 8);
        box = new Item();
        box.id = "item-id-triple-tap";
        box.serial = 1;
        box.w_in = 24;
        box.l_in = 24;
        box.h_in = 24;
        box.name = "box";
        box.customId = "";
        box.color = "hsl(200,55%,42%)";
        state.items.add(box);
        canvas = new RoomCanvasView(state);
        canvas.setOnTripleTap(() -> tripleTaps++);
        barLabel = new Label("W:");
        barButton = new Button("Undo");
        handDrawnButton = new VBox();
        handDrawnButton.setPrefSize(18, 18);
        handDrawnButton.setOnMousePressed(event -> event.consume());
        presetsStrip = new ScrollPane(new HBox(new Label("1"), new Label("2")));
        presetsStrip.setPrefSize(80, 30);
        bar = new HBox(8, barLabel, barButton, handDrawnButton, presetsStrip);
        bar.setPrefHeight(40);
        drawer = new Button("a row in a drawer");
        list = new ItemListPanel(state, new DragGhost(new Pane()));
        list.setPrefHeight(200);
        VBox column = new VBox(bar, drawer, list, canvas);
        VBox.setVgrow(canvas, javafx.scene.layout.Priority.ALWAYS);
        Scene scene = new Scene(column, 900, 900);
        canvas.tripleTap().countBareTapsOn(bar);
        list.countTripleTaps(canvas.tripleTap());
        canvas.tripleTap().interruptOnOtherPresses(scene);
        stage.setScene(scene);
        stage.show();
    }

    private HBox bar;
    private Label barLabel;
    private Button barButton;
    private VBox handDrawnButton;
    private Button drawer;
    private ScrollPane presetsStrip;
    private ItemListPanel list;

    /** {@code style} inside {@code parent}, which must have one. */
    private static Node part(Node parent, String style) {
        Node found = parent.lookup(style);
        assertNotNull(found, "no " + style + " in " + parent);
        return found;
    }

    /** A press and a release from a finger on {@code node}, {@code moved} points apart. */
    private void fingerTap(Node node, double moved, boolean finger) {
        interact(() -> {
            Event.fireEvent(node, new MouseEvent(MouseEvent.MOUSE_PRESSED, 10, 10, 10, 10,
                    MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, finger,
                    false, false, null));
            Event.fireEvent(node, new MouseEvent(MouseEvent.MOUSE_RELEASED, 10 + moved, 10, 10, 10,
                    MouseButton.PRIMARY, 1, false, false, false, false, false, false, false, finger,
                    false, false, null));
        });
    }

    private void tapBar(Node node) {
        fingerTap(node, 0, true);
    }

    /** A click as JavaFX delivers it for a finger's tap: pressed, then clicked, on {@code node}. */
    private static void tap(Node node, javafx.event.EventType<MouseEvent> type) {
        Event.fireEvent(node, new MouseEvent(type, 10, 10, 10, 10, MouseButton.PRIMARY, 1,
                false, false, false, false, true, false, false, true, false, false, null));
    }

    private void tapFloor() {
        Node floor = canvas.getContent();
        interact(() -> {
            tap(floor, MouseEvent.MOUSE_PRESSED);
            tap(floor, MouseEvent.MOUSE_CLICKED);
        });
    }

    @Test
    void threeQuickTapsOnTheFloorAreATripleTap() {
        tapFloor();
        tapFloor();
        assertEquals(0, tripleTaps, "two are not enough");
        tapFloor();
        assertEquals(1, tripleTaps);
        tapFloor();
        tapFloor();
        assertEquals(1, tripleTaps, "a fourth and fifth start counting again");
    }

    @Test
    void theThreeTapsMustFallWithin700Milliseconds() {
        interact(() -> {
            canvas.countFloorTap(0);
            canvas.countFloorTap(350);
            canvas.countFloorTap(700);
        });
        assertEquals(1, tripleTaps, "the third at exactly 700 ms still counts");

        interact(() -> {
            canvas.countFloorTap(10_000);
            canvas.countFloorTap(10_400);
            canvas.countFloorTap(10_701);
        });
        assertEquals(1, tripleTaps, "a third 701 ms after the first starts a new count");

        interact(() -> {
            canvas.countFloorTap(10_900);
            canvas.countFloorTap(11_000);
        });
        assertEquals(2, tripleTaps, "and that new count can finish");
    }

    @Test
    void threeTapsOnABarsBareBackgroundAreATripleTap() {
        tapBar(bar);
        tapBar(bar);
        assertEquals(0, tripleTaps);
        tapBar(bar);
        assertEquals(1, tripleTaps, "the bar's own background is bare surface");
    }

    @Test
    void aLabelOnABarIsBareSurfaceToo() {
        tapBar(barLabel);
        tapBar(barLabel);
        tapBar(barLabel);
        assertEquals(1, tripleTaps, "a label is not a button");
    }

    @Test
    void floorAndBarTapsCountTogether() {
        tapFloor();
        tapBar(bar);
        tapFloor();
        assertEquals(1, tripleTaps, "any three bare taps make a triple tap, wherever each lands");
    }

    @Test
    void aButtonOnABarNeitherCountsNorLetsACountFinish() {
        tapBar(barButton);
        tapBar(barButton);
        tapBar(barButton);
        assertEquals(0, tripleTaps, "taps on a button are for the button");
        tapBar(bar);
        tapBar(bar);
        tapBar(barButton);
        tapBar(bar);
        assertEquals(0, tripleTaps, "a button pressed between taps starts the count over");
    }

    @Test
    void aHandDrawnButtonOnABarIsNotBare() {
        tapBar(handDrawnButton);
        tapBar(handDrawnButton);
        tapBar(handDrawnButton);
        assertEquals(0, tripleTaps, "a node with its own press handler is a button, however it is drawn");
    }

    @Test
    void aFingerThatMovesOnABarIsNotATap() {
        fingerTap(bar, Tokens.TAP_SLOP + 5, true);
        fingerTap(bar, Tokens.TAP_SLOP + 5, true);
        fingerTap(bar, Tokens.TAP_SLOP + 5, true);
        assertEquals(0, tripleTaps);
    }

    @Test
    void aMouseClickOnABarDoesNotCount() {
        fingerTap(bar, 0, false);
        fingerTap(bar, 0, false);
        fingerTap(bar, 0, false);
        assertEquals(0, tripleTaps, "only a finger's taps count on the bars");
    }

    @Test
    void aPressAnywhereElseStartsTheCountOver() {
        tapBar(bar);
        tapFloor();
        interact(() -> tap(drawer, MouseEvent.MOUSE_PRESSED));
        tapBar(bar);
        assertEquals(0, tripleTaps, "a press in a drawer between taps starts the count over");
    }

    @Test
    void aTapOnABoxBreaksTheCount() {
        tapFloor();
        tapFloor();
        interact(() -> tap(canvas.itemRect(box.id), MouseEvent.MOUSE_PRESSED));
        tapFloor();
        assertEquals(0, tripleTaps, "a press on a box between taps starts the count over");
    }

    @Test
    void threeTapsBelowTheListsLastRowAreATripleTap() {
        assertNotNull(list.rowFor(box.id), "the list shows its one row, with space below it");
        Node belowTheRows = part(list, ".viewport");
        tapBar(belowTheRows);
        tapBar(belowTheRows);
        tapBar(belowTheRows);
        assertEquals(1, tripleTaps, "the list's empty space is bare surface");
    }

    @Test
    void aListRowIsNotBareAndBreaksTheCount() {
        Node row = list.rowFor(box.id);
        tapBar(row);
        tapBar(row);
        tapBar(row);
        assertEquals(0, tripleTaps, "a row selects its item");
        Node belowTheRows = part(list, ".viewport");
        tapBar(belowTheRows);
        tapBar(row);
        tapBar(belowTheRows);
        tapBar(belowTheRows);
        assertEquals(0, tripleTaps, "a row pressed between taps starts the count over");
    }

    @Test
    void anEmptyListsMessageIsBareSurface() {
        AppState empty = new AppState();
        empty.room = new Room(20, 16, 8);
        interact(() -> list.setState(empty));
        Node message = list.lookupAll(".label").stream()
                .filter(node -> "No items yet.".equals(((Label) node).getText()))
                .findFirst().orElseThrow();
        tapBar(message);
        tapBar(message);
        tapBar(message);
        assertEquals(1, tripleTaps, "a list with nothing in it is all empty space");
    }

    @Test
    void theListsScrollBarIsNotBare() {
        Node scrollBar = part(list, ".scroll-bar");
        tapBar(scrollBar);
        tapBar(scrollBar);
        tapBar(scrollBar);
        assertEquals(0, tripleTaps, "the scroll bar is a control, though it sits beside the viewport");
    }

    @Test
    void aScrollPaneThatIsNotAListStaysAControl() {
        Node strip = part(presetsStrip, ".viewport");
        tapBar(strip);
        tapBar(strip);
        tapBar(strip);
        assertEquals(0, tripleTaps, "only the lists handed over count their empty space");
    }
}
