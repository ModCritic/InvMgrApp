package com.modcritic.invmgr.ui;

import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.MouseEvent;
import javafx.util.Callback;

/**
 * Lets a finger pick a row in a dropdown's list even when it slides a little.
 *
 * <p>JavaFX 21 picks a list row a finger touches only when the finger lifts, and drops the pick
 * if any drag arrives in between, even a one-pixel one ({@code CellBehaviorBase}'s
 * {@code mousePressed}, {@code mouseDragged} and {@code mouseReleased}, for a synthesized press).
 * A dropdown then closes all the same ({@code ComboBoxListViewSkin}'s release filter), so the list
 * shut with nothing chosen. A fingertip almost always slides a little between touching and
 * lifting, so on a phone most taps on a row did nothing (found 2026-12-09, on the Conformable items
 * dropdown in Settings).
 *
 * <p>Each row here swallows a finger's drag while it stays within {@link Tokens#TAP_SLOP} of where
 * the finger went down, before the row's own handling sees it, so lifting picks the row. A longer
 * drag gets through, and a list long enough to scroll still scrolls. A mouse's events are left
 * alone: JavaFX picks a row on a mouse press, so a mouse never had the problem.
 */
final class SteadyTapCells {

    private SteadyTapCells() {
    }

    /**
     * Gives the dropdown's rows the tolerance. Its rows are made by its cell factory if it has
     * one, or show each item's text, as a dropdown's rows do by default.
     */
    static <T> void install(ComboBox<T> box) {
        Callback<ListView<T>, ListCell<T>> rows = box.getCellFactory();
        box.setCellFactory(list -> steady(rows != null ? rows.call(list) : new ListCell<T>() {
            @Override
            protected void updateItem(T item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : box.getConverter().toString(item));
            }
        }));
    }

    /** One row that ignores a finger's drag of up to {@link Tokens#TAP_SLOP} from where it went down. */
    static <T> ListCell<T> steady(ListCell<T> row) {
        double[] down = new double[2];
        boolean[] beyond = {false};
        row.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            down[0] = event.getSceneX();
            down[1] = event.getSceneY();
            beyond[0] = false;
        });
        row.addEventFilter(MouseEvent.MOUSE_DRAGGED, event -> {
            if (!event.isSynthesized() || beyond[0]) {
                return;
            }
            if (Math.hypot(event.getSceneX() - down[0], event.getSceneY() - down[1]) <= Tokens.TAP_SLOP) {
                event.consume();
            } else {
                beyond[0] = true;
            }
        });
        return row;
    }
}
