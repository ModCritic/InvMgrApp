package com.modcritic.invmgr.ui;

import java.util.ArrayList;
import java.util.List;

import javafx.event.EventTarget;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Control;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.MouseEvent;

/**
 * Three quick taps on bare surface: the gesture that starts Voice Command on a phone.
 *
 * <p>Bare surface is empty floor in the room, which {@link RoomCanvasView} judges itself, and any
 * part of a bar handed to {@link #countBareTapsOn} that has no button or other control on it: the
 * bar's own background, the gaps between its buttons, and its labels; plus the empty part of a list
 * handed to {@link #countEmptyPartsOf}. A tap on a box never counts,
 * because a double tap on a box already opens its Edit dialog, and a press on anything that is not
 * bare surface starts the count over, so a button pressed between taps cannot finish one.
 *
 * <p>The taps can be anywhere bare: two on the floor and one on the top bar count.
 */
public final class TripleTap {

    /** All three taps must land within this many milliseconds of the first. */
    static final double WINDOW_MS = 700;

    private Runnable onTripleTap = () -> { };
    private int taps;
    private double firstMs;
    /** Bars whose bare parts count, and areas that judge their own presses. */
    private final List<Node> bareSurfaces = new ArrayList<>();
    private final List<Node> judgedElsewhere = new ArrayList<>();
    /** Lists inside those bars whose empty space counts as bare surface too. */
    private final List<ScrollPane> lists = new ArrayList<>();

    /** What a triple tap does. */
    public void setOnTripleTap(Runnable handler) {
        this.onTripleTap = handler == null ? () -> { } : handler;
    }

    /**
     * Counts one tap on bare surface at {@code nowMs}, and runs the handler on the third within
     * {@link #WINDOW_MS} of the first.
     */
    void tap(double nowMs) {
        if (taps == 0 || nowMs - firstMs > WINDOW_MS) {
            taps = 1;
            firstMs = nowMs;
        } else if (++taps == 3) {
            taps = 0;
            onTripleTap.run();
        }
    }

    /** Starts the count over: a press on something that is not bare surface, or a drag. */
    void interrupt() {
        taps = 0;
    }

    /**
     * Makes a finger's tap on a bare part of {@code bar} count. A tap is a press and a release no
     * more than {@link Tokens#TAP_SLOP} apart, both from a finger (the mouse copies Android makes
     * of a touch, flagged {@link MouseEvent#isSynthesized()}); a desktop mouse never counts here.
     */
    public void countBareTapsOn(Node bar) {
        bareSurfaces.add(bar);
        double[] press = new double[2];
        boolean[] bare = {false};
        bar.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            bare[0] = event.isSynthesized() && isBare(event.getTarget(), bar);
            press[0] = event.getSceneX();
            press[1] = event.getSceneY();
        });
        bar.addEventFilter(MouseEvent.MOUSE_RELEASED, event -> {
            if (bare[0] && Math.hypot(event.getSceneX() - press[0],
                    event.getSceneY() - press[1]) <= Tokens.TAP_SLOP) {
                tap(nowMs());
            }
            bare[0] = false;
        });
    }

    /**
     * Makes the empty space in {@code list}, a scroll pane inside a bar handed to
     * {@link #countBareTapsOn}, count as bare surface: the space below its last row, and its rows'
     * background wherever no row covers it. A row with a press or click handler of its own still
     * does not count. The bar rule alone calls all of a scroll pane a control, and JavaFX's
     * scroll pane skin also puts a press handler on its viewport (the area that shows the content
     * and pans it), so without this nothing in a list is ever bare.
     */
    public void countEmptyPartsOf(ScrollPane list) {
        lists.add(list);
    }

    /** Leaves presses inside {@code area} to {@code area}, which counts and interrupts itself. */
    public void judgedBy(Node area) {
        judgedElsewhere.add(area);
    }

    /**
     * Starts the count over on any press in {@code scene} that is not on bare surface: a button, a
     * text box, a drawer, a dialog. Only watched, never consumed.
     */
    public void interruptOnOtherPresses(Scene scene) {
        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            for (Node area : judgedElsewhere) {
                if (inside(event.getTarget(), area)) {
                    return;
                }
            }
            for (Node bar : bareSurfaces) {
                if (inside(event.getTarget(), bar) && isBare(event.getTarget(), bar)) {
                    return;
                }
            }
            interrupt();
        });
    }

    /**
     * Whether {@code target} is a bare part of {@code bar}: nothing from it up to the bar, or up
     * to the viewport of a list handed to {@link #countEmptyPartsOf}, is a control other than a
     * label, or has a press or click handler of its own. A button, a text box, a scroll pane (the
     * presets strip), a list row, or a button drawn by hand (a number box's stepper) in between
     * means the tap was meant for that.
     */
    boolean isBare(EventTarget target, Node bar) {
        Node node = target instanceof Node n ? n : null;
        while (node != null) {
            if (node == bar || isAListsViewport(node)) {
                return true;
            }
            if ((node instanceof Control && !(node instanceof Label)) || node.getOnMousePressed() != null
                    || node.getOnMouseClicked() != null || node.getOnMouseReleased() != null) {
                return false;
            }
            node = node.getParent();
        }
        return false;
    }

    /** The skin's viewport carries the style class "viewport" and is a child of the scroll pane. */
    private boolean isAListsViewport(Node node) {
        for (ScrollPane list : lists) {
            if (node.getParent() == list && node.getStyleClass().contains("viewport")) {
                return true;
            }
        }
        return false;
    }

    private static boolean inside(EventTarget target, Node area) {
        Node node = target instanceof Node n ? n : null;
        while (node != null) {
            if (node == area) {
                return true;
            }
            node = node.getParent();
        }
        return false;
    }

    private static double nowMs() {
        return System.nanoTime() / 1_000_000.0;
    }
}
