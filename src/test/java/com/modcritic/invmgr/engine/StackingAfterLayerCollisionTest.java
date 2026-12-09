package com.modcritic.invmgr.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.modcritic.invmgr.model.AppState;
import com.modcritic.invmgr.model.Item;
import com.modcritic.invmgr.model.Room;
import com.modcritic.invmgr.model.UndoEntry;
import com.modcritic.invmgr.model.Units;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * What a stack does when Layer Collision is switched off and the room stacks itself again.
 *
 * <p>Built from a user's report of 2026-11-21. Beside a stack of three equal boxes and a stack of
 * two (a bottom box about one and a half times as tall, and one about as tall on it), all a few
 * pixels out of line, a new box was pushed up against the stacks with Layer Collision on and
 * stayed on the floor. With Layer Collision switched off, stacking a second new box on it lifted
 * both: the first came to rest level with the bottom of the three-stack's top box.
 *
 * <p>Every test walks the app's own steps: {@link Items#add}, a drag made of mouse-move frames
 * through {@link Collision#clampItem}, the release the canvas does in
 * {@code RoomCanvasView.commitDrag}, and the Layer Collision switch as the top bar's handler runs
 * it. So the boxes end up where a user's would, rather than where a test author thinks they would.
 */
class StackingAfterLayerCollisionTest {

    /** Mouse-move frames per drag. Collision is exact at any frame size; this is only realism. */
    private static final int FRAMES = 12;

    /** The same tolerance {@link Collision} uses for "exactly resting on". */
    private static final double HEIGHT_EPSILON = 1e-3;

    // The report's stacks. The three-stack's bottom box is at (480, 480); the two-stack starts
    // 4 px east of it. Every box is 24 in (192 px) square.
    private static final double A_X = 480;
    private static final double A_Y = 480;
    private static final double B_X = 676;
    private static final double B_Y = 480;
    private static final double SIDE_IN = 24;
    private static final double A_HEIGHT_IN = 12;
    private static final double B_BOTTOM_HEIGHT_IN = 18;
    private static final double B_TOP_HEIGHT_IN = 12;

    /** Where a pushed box starts, well south of both stacks, before it is pushed north. */
    private static final double START_Y = 900;

    // ------------------------------------------------------------ the report, exactly

    @Test
    @DisplayName("the report: a box pushed against an offset 3-stack stays on the floor when the next box is added")
    void theReportedCase() {
        Session s = new Session();
        // The middle box hangs 2 px east and 1 px south of the bottom one; the top box sits 1 px
        // west and flush on the south side. The 2-stack's top box hangs 2 px east and south.
        Stacks st = stacks(s, 2, 1, -1, 0, 2, 2);

        s.layerCollisionOn();
        Item pushed = s.pushNorth(18, 18, 10, 500);

        // The setup has to be what the report describes, or the rest proves nothing.
        assertEquals(672, pushed.y_px, "the bottom box's south edge stops the push");
        assertEquals(0, pushed.baseHeight_in, "and Layer Collision keeps it on the floor");
        assertTrue(Rect.of(pushed).overlaps(Rect.of(st.a2)),
                "it sits 1 px under the middle box's overhang, because the middle box starts above"
                        + " its top and so never blocked it");
        assertFalse(Rect.of(pushed).overlaps(Rect.of(st.a3)), "and not under the top box");

        s.layerCollisionOff();
        assertEquals(0, pushed.baseHeight_in, "switching Layer Collision off leaves it on the floor");

        // "Stacking another box on that one": adding it already restacks the room, then the drag.
        Item second = s.add(18, 18, 10);
        assertEquals(0, pushed.baseHeight_in,
                "adding a box elsewhere in the room must not lift the pushed box; it rose to "
                        + pushed.baseHeight_in + " in, the base of the 3-stack's top box ("
                        + st.a3.baseHeight_in + " in)");
        s.drag(second, 500, 672);
        assertEquals(0, pushed.baseHeight_in, "nor must stacking on it");
        assertUnmoved(st);
    }

    @Test
    @DisplayName("a box exactly as tall as the bottom box slips under the overhang too")
    void aBoxAsTallAsTheBottomBox() {
        Session s = new Session();
        Stacks st = stacks(s, 2, 1, -1, 0, 2, 2);

        s.layerCollisionOn();
        // 12 in tall, so its top touches the middle box's base with zero gap, which is a clean
        // stack and never a collision.
        Item pushed = s.pushNorth(18, 18, A_HEIGHT_IN, 500);
        assertTrue(Rect.of(pushed).overlaps(Rect.of(st.a2)), "it is under the overhang");

        s.layerCollisionOff();
        s.add(18, 18, 10);

        assertEquals(0, pushed.baseHeight_in,
                "the pushed box must stay on the floor; it rose to " + pushed.baseHeight_in + " in");
    }

    @Test
    @DisplayName("a box taller than the bottom box is stopped by the overhang itself and stays down")
    void aTallerBoxIsStoppedByTheOverhang() {
        Session s = new Session();
        Stacks st = stacks(s, 2, 1, -1, 0, 2, 2);

        s.layerCollisionOn();
        // 14 in reaches into the middle box's 12-24 in, so the middle box blocks it, 1 px
        // further out than the bottom box would.
        Item pushed = s.pushNorth(18, 18, 14, 500);
        assertEquals(673, pushed.y_px, "the overhang's own edge stops it");
        assertFalse(Rect.of(pushed).overlaps(Rect.of(st.a2)));

        s.layerCollisionOff();
        s.add(18, 18, 10);

        assertEquals(0, pushed.baseHeight_in, "nothing is over it, so it stays on the floor");
    }

    // ------------------------------------------------------------ the 2-stack beside it

    @Test
    @DisplayName("the 2-stack: a box shorter than its 18 in bottom slips under the top box's overhang")
    void theTwoStack() {
        Session s = new Session();
        Stacks st = stacks(s, 2, 1, -1, 0, 2, 2);

        s.layerCollisionOn();
        // 16 in: taller than the 3-stack's bottom box, shorter than this one's.
        Item pushed = s.pushNorth(18, 18, 16, 700);
        assertEquals(672, pushed.y_px);
        assertTrue(Rect.of(pushed).overlaps(Rect.of(st.b2)), "2 px under the top box's overhang");

        s.layerCollisionOff();
        s.add(18, 18, 10);

        assertEquals(0, pushed.baseHeight_in,
                "the pushed box must stay on the floor; it rose to " + pushed.baseHeight_in
                        + " in, the top of the 2-stack");
    }

    @Test
    @DisplayName("a wide box pushed against both stacks at once stays on the floor")
    void bothStacksAtOnce() {
        Session s = new Session();
        Stacks st = stacks(s, 2, 1, -1, 0, 2, 2);

        s.layerCollisionOn();
        Item pushed = s.pushNorth(48, 18, 10, 500);
        assertTrue(Rect.of(pushed).overlaps(Rect.of(st.a2)));
        assertTrue(Rect.of(pushed).overlaps(Rect.of(st.b2)));

        s.layerCollisionOff();
        s.add(18, 18, 10);

        assertEquals(0, pushed.baseHeight_in,
                "the pushed box must stay on the floor; it rose to " + pushed.baseHeight_in + " in");
    }

    @Test
    @DisplayName("a second box dropped on the pushed one, touching the overhang, rests on the overhang")
    void aDropTouchingTheOverhangRestsOnIt() {
        for (double dropY : new double[] {672, 673}) {
            Session s = new Session();
            stacks(s, 2, 1, -1, 0, 2, 2);
            s.layerCollisionOn();
            Item pushed = s.pushNorth(18, 18, 10, 500);
            s.layerCollisionOff();

            Item second = s.add(18, 18, 10);
            s.drag(second, 500, dropY);

            assertEquals(0, pushed.baseHeight_in);
            // At y=672 the second box's footprint is 1 px under the middle box, which fills
            // 12-24 in there, so the box cannot sit at 10 in without passing into it. A drop
            // rests on the highest box under it. One pixel further south it clears the
            // overhang and sits on the pushed box.
            assertEquals(dropY == 672 ? 24 : 10, second.baseHeight_in, "dropped at y=" + dropY);
        }
    }

    @Test
    @DisplayName("with items conformable within 1/8 in, the second item rests on the pushed one, not the overhang")
    void aConformableDropRestsOnThePushedItem() {
        Session s = new Session();
        Stacks st = stacks(s, 2, 1, -1, 0, 2, 2);
        s.layerCollisionOn();
        Item pushed = s.pushNorth(18, 18, 10, 500);
        s.layerCollisionOff();
        s.state.conformTolerance_in = 0.125;

        Item second = s.add(18, 18, 10);
        s.drag(second, 500, 672);

        assertEquals(0, pushed.baseHeight_in);
        assertEquals(10, second.baseHeight_in,
                "1 px under the middle item's overhang is a press, not a place to rest");
        assertUnmoved(st);
    }

    // ------------------------------------------------------------ undo

    @Test
    @DisplayName("undoing a drag made before Layer Collision went off does not bring the lift back")
    void undoAcrossTheSwitch() {
        Session s = new Session();
        Stacks st = stacks(s, 2, 1, -1, 0, 2, 2);
        s.layerCollisionOn();
        Item pushed = s.pushNorth(18, 18, 10, 500);
        assertTrue(Rect.of(pushed).overlaps(Rect.of(st.a2)));
        Item elsewhere = s.add(12, 12, 6);
        s.drag(elsewhere, 1500, 1500);
        s.layerCollisionOff();

        // Brings back the heights and drag orders from before that last drag, which was made
        // with Layer Collision on.
        s.undo.undo(s.state);
        s.add(18, 18, 10);

        assertEquals(0, pushed.baseHeight_in,
                "the pushed box must stay on the floor; it rose to " + pushed.baseHeight_in + " in");
        assertUnmoved(st);
    }

    @Test
    @DisplayName("with Layer Collision off, undo still puts back exactly the heights it saved")
    void ordinaryUndoIsUnchanged() {
        Session s = crowdedRoom(7, false);
        Random random = new Random(70);
        double roomPx = Units.feetToPx(s.state.room.w);
        List<double[]> before = new ArrayList<>();
        for (int d = 0; d < 60; d++) {
            before.add(heights(s.state));
            Item item = s.state.items.get(random.nextInt(s.state.items.size()));
            s.drag(item, random.nextInt((int) roomPx), random.nextInt((int) roomPx));
        }
        for (int d = 59; d >= 0; d--) {
            s.undo.undo(s.state);
            double[] restored = heights(s.state);
            double[] expected = before.get(d);
            for (int i = 0; i < expected.length; i++) {
                assertEquals(expected[i], restored[i], "box " + i + " after undoing drag " + d);
            }
        }
    }

    @Test
    @DisplayName("with Layer Collision on, undo leaves a floating box floating")
    void undoWithCollisionOnStaysFrozen() {
        Session s = new Session();
        Stacks st = stacks(s, 0, 0, 0, 0, 0, 0);
        s.layerCollisionOn();
        // The top box is dragged straight south, clear of its stack, and with its height frozen
        // it floats at 24 in.
        s.drag(st.a3, A_X, 1200);
        assertEquals(1200, st.a3.y_px);
        Item other = s.add(12, 12, 6);
        s.drag(other, 1500, 300);

        s.undo.undo(s.state);

        assertEquals(24, st.a3.baseHeight_in, "heights stay frozen for every cause, undo included");
    }

    // ------------------------------------------------------------ offsets and zero gaps

    @Test
    @DisplayName("lined-up stacks: a box touching the middle box with zero gap is not under it")
    void lineUpStacksAreAZeroGapTouch() {
        Session s = new Session();
        Stacks st = stacks(s, 0, 0, 0, 0, 0, 0);

        s.layerCollisionOn();
        Item pushed = s.pushNorth(18, 18, 10, 500);
        assertEquals(672, pushed.y_px);
        assertFalse(Rect.of(pushed).overlaps(Rect.of(st.a2)), "touching edges do not overlap");

        s.layerCollisionOff();
        Item second = s.add(18, 18, 10);
        s.drag(second, 500, 672);

        assertEquals(0, pushed.baseHeight_in);
        assertEquals(10, second.baseHeight_in, "the second box rests on the first, and only on it");
    }

    @Test
    @DisplayName("the top box offset just right: a box slips under the top box alone")
    void onlyTheTopBoxOverhangs() {
        Session s = new Session();
        // The middle box sits 2 px inside the bottom one on the south side, and the top box
        // hangs 2 px past it.
        Stacks st = stacks(s, 0, -2, 0, 2, 0, 0);

        s.layerCollisionOn();
        Item pushed = s.pushNorth(18, 18, 10, 500);
        assertFalse(Rect.of(pushed).overlaps(Rect.of(st.a2)));
        assertTrue(Rect.of(pushed).overlaps(Rect.of(st.a3)), "under the top box's overhang only");

        s.layerCollisionOff();
        s.add(18, 18, 10);

        assertEquals(0, pushed.baseHeight_in,
                "the pushed box must stay on the floor; it rose to " + pushed.baseHeight_in
                        + " in, the top of the 3-stack");
    }

    @Test
    @DisplayName("a box sized in centimeters, pushed against another, stops exactly at its edge")
    void fractionalPixelSizesStopAtTheEdge() {
        Session s = new Session();
        // 61 cm is 24.015748 in, 192.126 px: not a whole number of pixels, so its south edge
        // falls between two pixels.
        double side = Units.cmDimensionInputToInches(61);
        Item bottom = s.place(side, side, Units.cmDimensionInputToInches(30), A_X, A_Y);

        s.layerCollisionOn();
        Item pushed = s.pushNorth(Units.cmDimensionInputToInches(46),
                Units.cmDimensionInputToInches(46), Units.cmDimensionInputToInches(25), 500);

        // Checked at the end of the push, where only "stopped south of it" is right: a box that
        // got into the other one and out of its far side also ends up not overlapping it.
        assertTrue(pushed.y_px >= Rect.of(bottom).y2(),
                "the pushed box ended at y=" + pushed.y_px + ", north of the other box's south"
                        + " edge at y=" + Rect.of(bottom).y2() + ", so it went into or through it");
        assertEquals(Rect.of(bottom).y2(), pushed.y_px, 1e-9, "and it stopped exactly at that edge");
    }

    // ------------------------------------------------------------ many boxes

    @Test
    @DisplayName("125 boxes, whole-inch sizes: Layer Collision never lets two boxes pass into each other")
    void manyBoxesNeverInterpenetrate() {
        for (long seed = 1; seed <= 5; seed++) {
            Session s = crowdedRoom(seed, false);
            s.layerCollisionOn();
            randomPushes(s, new Random(seed * 31), 200, true);
        }
    }

    @Test
    @DisplayName("125 boxes, centimeter sizes: Layer Collision never lets two boxes pass into each other")
    void manyMetricBoxesNeverInterpenetrate() {
        for (long seed = 1; seed <= 5; seed++) {
            Session s = crowdedRoom(seed, true);
            s.layerCollisionOn();
            randomPushes(s, new Random(seed * 31), 200, true);
        }
    }

    @Test
    @DisplayName("125 boxes stacked with Layer Collision off: settling changes no height")
    void settlingARestackedRoomChangesNothing() {
        for (long seed = 1; seed <= 5; seed++) {
            Session s = crowdedRoom(seed, false);
            randomPushes(s, new Random(seed * 31), 100, false);
            double[] restacked = heights(s.state);
            Stacking.settleAllBaseHeights(s.state);
            double[] settled = heights(s.state);
            for (int i = 0; i < settled.length; i++) {
                assertEquals(restacked[i], settled[i], "seed " + seed + ", box " + i);
            }
        }
    }

    @Test
    @DisplayName("125 boxes: once Layer Collision is off, restacking with nothing moved changes no height")
    void settlingIsWhatTheNextRestackKeeps() {
        int seedsThatMoved = 0;
        StringBuilder first = new StringBuilder();
        for (long seed = 1; seed <= 10; seed++) {
            Session s = crowdedRoom(seed, false);
            s.layerCollisionOn();
            randomPushes(s, new Random(seed * 31), 200, false);
            s.layerCollisionOff();

            double[] settled = heights(s.state);
            Stacking.recomputeAllBaseHeights(s.state);
            double[] restacked = heights(s.state);
            for (int i = 0; i < settled.length; i++) {
                if (settled[i] != restacked[i]) {
                    seedsThatMoved++;
                    if (first.length() == 0) {
                        first.append("seed ").append(seed).append(", box ").append(i)
                                .append(": settled at ").append(settled[i])
                                .append(" in, restacked to ").append(restacked[i]).append(" in");
                    }
                    break;
                }
            }
        }
        assertEquals(0, seedsThatMoved,
                seedsThatMoved + " of 10 rooms changed on a restack with nothing moved; " + first);
    }

    // ------------------------------------------------------------ helpers

    /** One room and its undo history, driven through the same calls the app makes. */
    private static final class Session {
        final AppState state = new AppState();
        final UndoHistory undo = new UndoHistory();

        Session() {
            state.room = new Room(20, 20, 8);
        }

        /** The Add Item dialog's OK. */
        Item add(double w_in, double l_in, double h_in) {
            return Items.add(state, undo, w_in, l_in, h_in, "", "");
        }

        /** Adds a box and drags it to {@code (x, y)}. */
        Item place(double w_in, double l_in, double h_in, double x, double y) {
            Item item = add(w_in, l_in, h_in);
            drag(item, x, y);
            return item;
        }

        /** Adds a box, drags it well south of the stacks at {@code x}, then pushes it north. */
        Item pushNorth(double w_in, double l_in, double h_in, double x) {
            Item item = add(w_in, l_in, h_in);
            drag(item, x, START_Y);
            assertEquals(x, item.x_px, "the box reached its starting column");
            drag(item, x, 0);
            return item;
        }

        /**
         * A mouse drag to {@code (x, y)}: the pointer travels there in even steps, each one a
         * mouse-move frame through {@link Collision#clampItem}, and the release commits.
         */
        void drag(Item item, double x, double y) {
            UndoEntry pending = new UndoEntry.Moved(item.id, item.x_px, item.y_px, item.dragOrder,
                    UndoHistory.snapshotHeights(state));
            double startX = item.x_px;
            double startY = item.y_px;
            for (int frame = 1; frame <= FRAMES; frame++) {
                double t = (double) frame / FRAMES;
                Collision.Point allowed = Collision.clampItem(state, item,
                        startX + (x - startX) * t, startY + (y - startY) * t);
                item.x_px = allowed.x();
                item.y_px = allowed.y();
            }
            commitDrag(item, pending);
        }

        /** The model half of {@code RoomCanvasView.commitDrag}, step for step. */
        private void commitDrag(Item item, UndoEntry pending) {
            undo.push(pending);
            double highest = 0;
            for (Item other : state.items) {
                highest = Math.max(highest, other.dragOrder);
            }
            state.dragOrderCounter = Math.max(state.dragOrderCounter, highest) + 1;
            item.dragOrder = state.dragOrderCounter;
            Stacking.recomputeAllBaseHeights(state);
        }

        void layerCollisionOn() {
            state.layerCollision = true;
        }

        /** What the app runs when the Layer Collision button switches it off. */
        void layerCollisionOff() {
            state.layerCollision = false;
            Stacking.settleAllBaseHeights(state);
        }
    }

    private record Stacks(Item a1, Item a2, Item a3, Item b1, Item b2) {
    }

    /**
     * The report's two stacks, built with Layer Collision off the way a user stacks: add a box,
     * drop it on the pile. Each offset is in pixels from the stack's bottom box.
     */
    private static Stacks stacks(Session s, double a2dx, double a2dy, double a3dx, double a3dy,
            double b2dx, double b2dy) {
        Item a1 = s.place(SIDE_IN, SIDE_IN, A_HEIGHT_IN, A_X, A_Y);
        Item a2 = s.place(SIDE_IN, SIDE_IN, A_HEIGHT_IN, A_X + a2dx, A_Y + a2dy);
        Item a3 = s.place(SIDE_IN, SIDE_IN, A_HEIGHT_IN, A_X + a3dx, A_Y + a3dy);
        Item b1 = s.place(SIDE_IN, SIDE_IN, B_BOTTOM_HEIGHT_IN, B_X, B_Y);
        Item b2 = s.place(SIDE_IN, SIDE_IN, B_TOP_HEIGHT_IN, B_X + b2dx, B_Y + b2dy);
        Stacks st = new Stacks(a1, a2, a3, b1, b2);
        assertUnmoved(st);
        return st;
    }

    private static void assertUnmoved(Stacks st) {
        assertEquals(0, st.a1.baseHeight_in, "3-stack bottom");
        assertEquals(12, st.a2.baseHeight_in, "3-stack middle");
        assertEquals(24, st.a3.baseHeight_in, "3-stack top");
        assertEquals(0, st.b1.baseHeight_in, "2-stack bottom");
        assertEquals(18, st.b2.baseHeight_in, "2-stack top");
    }

    /**
     * A room of 125 boxes in stacks of one to four, each box a few pixels out of line with the one
     * under it, built with Layer Collision off. {@code metric} sizes them in whole centimeters,
     * which are almost never a whole number of pixels; otherwise in whole inches, which always are.
     */
    private static Session crowdedRoom(long seed, boolean metric) {
        Random random = new Random(seed);
        Session s = new Session();
        s.state.room = new Room(40, 40, 10);
        int count = 0;
        while (count < 125) {
            double x = 40 + random.nextInt(3400);
            double y = 40 + random.nextInt(3400);
            int levels = 1 + random.nextInt(4);
            for (int level = 0; level < levels && count < 125; level++, count++) {
                double w = size(random, metric, 10, 30);
                double l = size(random, metric, 10, 30);
                double h = size(random, metric, 6, 20);
                s.place(w, l, h, x + random.nextInt(7) - 3, y + random.nextInt(7) - 3);
            }
        }
        assertEquals(125, s.state.items.size());
        return s;
    }

    private static double size(Random random, boolean metric, int minIn, int maxIn) {
        double inches = minIn + random.nextInt(maxIn - minIn + 1);
        return metric ? Units.cmDimensionInputToInches(Math.round(inches * 2.54)) : inches;
    }

    /**
     * Drags random boxes toward random spots, short and long. With {@code check}, after every
     * frame no two boxes may share space: a footprint overlap with a height overlap that is not a
     * zero-gap touch.
     */
    private static void randomPushes(Session s, Random random, int drags, boolean check) {
        double roomPx = Units.feetToPx(s.state.room.w);
        for (int d = 0; d < drags; d++) {
            Item item = s.state.items.get(random.nextInt(s.state.items.size()));
            double tx = random.nextBoolean()
                    ? item.x_px + random.nextInt(401) - 200 : random.nextInt((int) roomPx);
            double ty = random.nextBoolean()
                    ? item.y_px + random.nextInt(401) - 200 : random.nextInt((int) roomPx);
            UndoEntry pending = new UndoEntry.Moved(item.id, item.x_px, item.y_px, item.dragOrder,
                    UndoHistory.snapshotHeights(s.state));
            double startX = item.x_px;
            double startY = item.y_px;
            for (int frame = 1; frame <= FRAMES; frame++) {
                double t = (double) frame / FRAMES;
                Collision.Point allowed = Collision.clampItem(s.state, item,
                        startX + (tx - startX) * t, startY + (ty - startY) * t);
                item.x_px = allowed.x();
                item.y_px = allowed.y();
                if (check) {
                    assertNoBoxSharesSpaceWith(s.state, item, d, frame);
                }
            }
            s.commitDrag(item, pending);
        }
    }

    private static void assertNoBoxSharesSpaceWith(AppState state, Item moved, int drag, int frame) {
        Rect movedRect = Rect.of(moved);
        double movedTop = moved.baseHeight_in + moved.h_in;
        for (Item other : state.items) {
            if (other == moved) {
                continue;
            }
            double otherTop = other.baseHeight_in + other.h_in;
            boolean heightsShare = other.baseHeight_in < movedTop - HEIGHT_EPSILON
                    && otherTop > moved.baseHeight_in + HEIGHT_EPSILON;
            if (heightsShare && movedRect.overlaps(Rect.of(other))) {
                Rect o = Rect.of(other);
                throw new AssertionError("drag " + drag + ", frame " + frame + ": a box at "
                        + movedRect + " shares space with one at " + o
                        + " (heights " + moved.baseHeight_in + "-" + movedTop + " and "
                        + other.baseHeight_in + "-" + otherTop + " in)");
            }
        }
    }

    private static double[] heights(AppState state) {
        double[] out = new double[state.items.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = state.items.get(i).baseHeight_in;
        }
        return out;
    }
}
