package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
import javafx.scene.control.skin.ComboBoxListViewSkin;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;

/**
 * A finger picks a dropdown row even when it slides a little, and a real drag still picks nothing.
 *
 * <p>The finger is made by hand, as in {@link DragCancelsTapTest}: mouse events carrying the
 * {@code synthesized} flag, which is how the phone marks the mouse copy of a touch. They are fired
 * at a row of the dropdown's open list. The phone case is checked on the S9 itself.
 */
class SteadyTapCellsTest extends ApplicationTest {

    private static final List<String> CHOICES = List.of("Not", "Within 1/8\"", "Within 1/4\"", "Within 1/2\"");

    private ComboBox<String> box;

    @Override
    public void start(Stage stage) {
        box = new ComboBox<>();
        box.getItems().setAll(CHOICES);
        box.setValue(CHOICES.get(0));
        SteadyTapCells.install(box);
        stage.setScene(new Scene(new VBox(box), 300, 300));
        stage.show();
    }

    /** The open list's row showing item `index`. */
    private ListCell<?> row(int index) {
        interact(box::show);
        Node list = ((ComboBoxListViewSkin<?>) box.getSkin()).getPopupContent();
        ListCell<?> found = list.lookupAll(".list-cell").stream()
                .map(node -> (ListCell<?>) node)
                .filter(cell -> cell.getIndex() == index && !cell.isEmpty())
                .findFirst().orElse(null);
        assertNotNull(found, "no row for item " + index + " in the open list");
        return found;
    }

    /** One mouse event at (x, y) inside the row, from a finger or from a mouse. */
    private void event(ListCell<?> row, EventType<MouseEvent> type, double x, double y, boolean finger) {
        Bounds box = row.localToScene(row.getLayoutBounds());
        MouseEvent event = new MouseEvent(type, box.getMinX() + x, box.getMinY() + y, 0, 0,
                MouseButton.PRIMARY, 1, false, false, false, false,
                type != MouseEvent.MOUSE_RELEASED, false, false, finger, false, false, null);
        interact(() -> Event.fireEvent(row, event));
    }

    @Test
    @DisplayName("a finger that slides less than the slop picks the row it touched")
    void aWobblyTapPicks() {
        ListCell<?> row = row(3);
        event(row, MouseEvent.MOUSE_PRESSED, 20, 6, true);
        event(row, MouseEvent.MOUSE_DRAGGED, 22, 6 + Tokens.TAP_SLOP - 2, true);
        event(row, MouseEvent.MOUSE_RELEASED, 22, 6 + Tokens.TAP_SLOP - 2, true);
        assertEquals(CHOICES.get(3), box.getValue());
    }

    @Test
    @DisplayName("a finger that drags past the slop picks nothing, as a scroll should")
    void aDragPicksNothing() {
        ListCell<?> row = row(2);
        event(row, MouseEvent.MOUSE_PRESSED, 20, 2, true);
        event(row, MouseEvent.MOUSE_DRAGGED, 20, 2 + Tokens.TAP_SLOP + 4, true);
        event(row, MouseEvent.MOUSE_RELEASED, 20, 2 + Tokens.TAP_SLOP + 4, true);
        assertEquals(CHOICES.get(0), box.getValue());
    }

    @Test
    @DisplayName("a mouse click still picks the row, as it always did")
    void aMouseClickPicks() {
        ListCell<?> row = row(1);
        event(row, MouseEvent.MOUSE_PRESSED, 20, 6, false);
        event(row, MouseEvent.MOUSE_RELEASED, 20, 6, false);
        assertEquals(CHOICES.get(1), box.getValue());
    }
}
