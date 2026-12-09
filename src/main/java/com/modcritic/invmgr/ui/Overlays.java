package com.modcritic.invmgr.ui;

import javafx.scene.Node;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;

/**
 * The window's stack of layers: the app itself, then anything that floats above it.
 *
 * <p><b>Why the app needs this at all.</b> Dialogs, tooltips and the drag ghost have to draw
 * over everything, including the top bar and the item list, and they have to be able to overlap
 * each other in a fixed order. In the original that is what CSS {@code z-index} does; JavaFX has
 * no such property, and simply draws children in the order they are listed. So the order is
 * managed here, in one place, rather than being an accident of who was added last.
 *
 * <p>The order, from the design system's z-index ladder:
 *
 * <pre>
 *   drag ghost  &gt;  tooltip  &gt;  text box pins  &gt;  dialogs  &gt;  the app
 * </pre>
 *
 * <p>The text box pins are the app's own addition, the caret and selection handles a finger
 * drags ({@link TextHandles}). They sit over the dialogs because most text boxes are in one.
 *
 * <p>The ghost sitting above the tooltip is deliberate: you can be dragging a planned item
 * while a tooltip is still on screen, and the thing under your finger should be on top.
 *
 * <p><b>A tooltip never stays over a dialog, though</b> (the user's decision, 2026-10-01): opening
 * a dialog calls {@link #setOnDialogShown}'s action, and App hides the tooltip with it. On a phone
 * a tapped box's tooltip stays up for seconds, and a long name scrolls, so it was still sliding
 * across the Menu after the Menu opened. The tooltip keeps its place above dialogs in the order
 * all the same, because the order also decides what a tooltip shown later would cover, and none
 * can be shown while a dialog is up: the dialog's overlay takes every touch and the mouse.
 */
public final class Overlays extends StackPane {

    /**
     * Where {@link TextHandles} puts the pins a finger drags in a text box. Above dialogs, so a
     * dialog's edge or a box's own scroll pane never cuts a pin off, and below the tooltip.
     */
    private final Pane handleLayer = new Pane();

    /** Where {@link ItemTooltip} puts itself. Above dialogs, below the ghost. */
    private final Pane tooltipLayer = new Pane();

    /** Where the planned-item drag ghost puts itself. The very top. */
    private final Pane ghostLayer = new Pane();

    /** Run each time a dialog goes on screen. */
    private Runnable onDialogShown = () -> { };

    public Overlays(Node content) {
        // Both float layers position their contents by hand, so they must not eat clicks
        // meant for the app underneath -- pickOnBounds alone is not enough, because a Pane
        // with a child would still swallow a press that lands on that child.
        tooltipLayer.setMouseTransparent(true);
        tooltipLayer.setPickOnBounds(false);
        ghostLayer.setMouseTransparent(true);
        ghostLayer.setPickOnBounds(false);
        // The pins take presses, so this layer is not mouse-transparent; only its empty space
        // lets presses through.
        handleLayer.setPickOnBounds(false);

        getChildren().addAll(content, handleLayer, tooltipLayer, ghostLayer);
    }

    /**
     * Puts a dialog's overlay on screen, above the app but below the text box pins and the
     * tooltip.
     *
     * <p>Inserting rather than appending is the whole point: appending would put the dialog on
     * top of the tooltip layer, and a tooltip would then be invisible behind a dialog, and so
     * would the pins of the dialog's own text boxes.
     */
    public void showDialog(Node overlay) {
        if (getChildren().contains(overlay)) {
            return;
        }
        getChildren().add(getChildren().indexOf(handleLayer), overlay);
        onDialogShown.run();
    }

    /** What to do whenever a dialog opens. App hides the tooltip with it. */
    public void setOnDialogShown(Runnable action) {
        onDialogShown = action == null ? () -> { } : action;
    }

    public void hideDialog(Node overlay) {
        getChildren().remove(overlay);
    }

    /** Where the text box pins go; see {@link TextHandles}. */
    Pane handleLayer() {
        return handleLayer;
    }

    public Pane tooltipLayer() {
        return tooltipLayer;
    }

    public Pane ghostLayer() {
        return ghostLayer;
    }
}
