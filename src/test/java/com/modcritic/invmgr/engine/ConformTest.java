package com.modcritic.invmgr.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.modcritic.invmgr.model.AppState;
import com.modcritic.invmgr.model.Item;
import com.modcritic.invmgr.model.Room;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Conformable items: pressed together side by side by up to the room's tolerance, neither rests
 * on the other, and with Layer Collision on a push presses in that far and no further.
 *
 * <p>Every item here is 24 in (192 px) square and 12 in tall unless it says otherwise. One pixel
 * is 1/8 in, so the tolerances are 1, 2 and 4 px.
 */
class ConformTest {

    // ------------------------------------------------------------ stacking

    @Test
    @DisplayName("with the tolerance at Not, items a pixel into each other still stack, as always")
    void notAtAllChangesNothing() {
        AppState state = room(0, "");
        Item a = item(state, "a", 1, 96, 96);
        Item b = item(state, "b", 2, 96 + 192 - 1, 96);

        Stacking.recomputeAllBaseHeights(state);

        assertEquals(0, a.baseHeight_in);
        assertEquals(12, b.baseHeight_in, "the later one rests on the earlier");
    }

    @Test
    @DisplayName("a row of items each a little into the next stays on the floor")
    void aWallStaysLevel() {
        AppState state = room(0.25, "");
        // Each 1 or 2 px into the one before: within 1/4 in.
        Item a = item(state, "a", 1, 96, 96);
        Item b = item(state, "b", 2, 96 + 192 - 2, 97);
        Item c = item(state, "c", 3, 96 + 2 * 192 - 3, 95);

        Stacking.recomputeAllBaseHeights(state);

        assertEquals(0, a.baseHeight_in);
        assertEquals(0, b.baseHeight_in, "pressed against a, not on it");
        assertEquals(0, c.baseHeight_in, "pressed against b, not on it");
    }

    @Test
    @DisplayName("an overlap one pixel wider than the tolerance stacks; one exactly as wide does not")
    void theToleranceIsTheBoundary() {
        for (double tolerance : new double[] {0.125, 0.25, 0.5}) {
            int px = (int) (tolerance * 8);
            AppState state = room(tolerance, "");
            item(state, "a", 1, 96, 96);
            Item within = item(state, "within", 2, 96 + 192 - px, 96);
            Item beyond = item(state, "beyond", 3, 96, 96 + 192 - px - 1);

            Stacking.recomputeAllBaseHeights(state);

            assertEquals(0, within.baseHeight_in, px + " px into it, at " + tolerance + " in");
            assertEquals(12, beyond.baseHeight_in, (px + 1) + " px into it, at " + tolerance + " in");
        }
    }

    @Test
    @DisplayName("an item put squarely on another still rests on it with the tolerance on")
    void aRealStackStillStacks() {
        AppState state = room(0.5, "");
        Item a = item(state, "a", 1, 96, 96);
        Item b = item(state, "b", 2, 100, 98);

        Stacking.recomputeAllBaseHeights(state);

        assertEquals(0, a.baseHeight_in);
        assertEquals(12, b.baseHeight_in);
    }

    @Test
    @DisplayName("a pair gives when either item's ID matches, capitals or not, and not when neither does")
    void eitherItemMatches() {
        AppState state = room(0.25, "soft");
        Item bag = item(state, "bag", 1, 96, 96);
        bag.customId = "SOFT-07";
        Item crate = item(state, "crate", 2, 96 + 192 - 2, 96);
        crate.customId = "CR-1";
        Item other = item(state, "other", 3, 96, 600);
        other.customId = "CR-2";
        Item another = item(state, "another", 4, 96 + 192 - 2, 600);
        another.customId = "";

        Stacking.recomputeAllBaseHeights(state);

        assertEquals(0, crate.baseHeight_in, "the bag gives, so the crate stays beside it");
        assertEquals(12, another.baseHeight_in, "neither gives, so it stacks as always");
    }

    @Test
    @DisplayName("a blank ID box and a lone ~ both mean every item")
    void blankAndTildeMeanEveryItem() {
        for (String filter : new String[] {"", "~", "  ~ "}) {
            AppState state = room(0.25, filter);
            item(state, "a", 1, 96, 96);
            Item b = item(state, "b", 2, 96 + 192 - 2, 96);

            Stacking.recomputeAllBaseHeights(state);

            assertEquals(0, b.baseHeight_in, "filter \"" + filter + "\"");
        }
    }

    @Test
    @DisplayName("settling uses the same rule, so the next restack keeps what it settled")
    void settleAndRecomputeAgree() {
        AppState state = room(0.25, "");
        state.layerCollision = true;
        Item a = item(state, "a", 2, 96, 96);
        Item b = item(state, "b", 1, 96 + 192 - 2, 96);
        b.baseHeight_in = 30;                      // parked in the air with Layer Collision on

        state.layerCollision = false;
        Stacking.settleAllBaseHeights(state);
        assertEquals(0, b.baseHeight_in, "settles to the floor beside a, not onto it");
        Stacking.recomputeAllBaseHeights(state);
        assertEquals(0, a.baseHeight_in);
        assertEquals(0, b.baseHeight_in, "and a restack keeps it there");
    }

    @Test
    @DisplayName("settling a pressed pair leaves its drag order alone, whichever way it runs")
    void aPressedPairKeepsItsDragOrder() {
        AppState state = room(0.25, "");
        Item a = item(state, "a", 2, 96, 96);
        Item b = item(state, "b", 1, 96 + 192 - 2, 96);
        state.dragOrderCounter = 2;

        Stacking.settleAllBaseHeights(state);

        assertEquals(2, a.dragOrder, "neither holds the other up, so the order says nothing wrong");
        assertEquals(1, b.dragOrder);
    }

    // ------------------------------------------------------------ Layer Collision

    @Test
    @DisplayName("with Layer Collision on, a push presses in exactly as far as the tolerance")
    void aPushPressesInToTheTolerance() {
        AppState state = room(0.25, "");
        state.layerCollision = true;
        item(state, "wall", 1, 1000, 1000);
        Item mover = item(state, "mover", 2, 600, 1000);

        Collision.Point p = Collision.clampItem(state, mover, 900, 1000);

        assertEquals(1000 - 192 + 2, p.x(), "2 px, 1/4 in, into the wall");
    }

    @Test
    @DisplayName("a push presses in when either of the two items is conformable")
    void aPushPressesWhenEitherGives() {
        for (boolean wallIsSoft : new boolean[] {true, false}) {
            AppState state = room(0.25, "soft");
            state.layerCollision = true;
            Item wall = item(state, "wall", 1, 1000, 1000);
            Item mover = item(state, "mover", 2, 600, 1000);
            (wallIsSoft ? wall : mover).customId = "Soft-3";

            Collision.Point p = Collision.clampItem(state, mover, 900, 1000);

            assertEquals(1000 - 192 + 2, p.x(), wallIsSoft ? "into a soft wall" : "a soft item pushed");
        }
    }

    @Test
    @DisplayName("an item that does not give still stops at the edge")
    void aRigidPairStopsAtTheEdge() {
        AppState state = room(0.25, "soft");
        state.layerCollision = true;
        item(state, "wall", 1, 1000, 1000);
        Item mover = item(state, "mover", 2, 600, 1000);

        Collision.Point p = Collision.clampItem(state, mover, 900, 1000);

        assertEquals(1000 - 192, p.x());
    }

    @Test
    @DisplayName("an item pressed in goes no further however hard it is pushed")
    void aPressedItemGoesNoFurther() {
        AppState state = room(0.25, "");
        state.layerCollision = true;
        item(state, "wall", 1, 1000, 1000);
        Item mover = item(state, "mover", 2, 1000 - 192 + 2, 1000);

        Collision.Point p = Collision.clampItem(state, mover, 950, 1000);

        assertEquals(1000 - 192 + 2, p.x());
    }

    @Test
    @DisplayName("an item rubbing a neighbor's side by no more than the tolerance slides past it")
    void aPressedItemSlidesAlong() {
        AppState state = room(0.25, "");
        state.layerCollision = true;
        item(state, "wall", 1, 1000, 1000);
        // South of the wall and clear of it, but 2 px into its width.
        Item mover = item(state, "mover", 2, 1000 - 192 + 2, 1400);

        Collision.Point p = Collision.clampItem(state, mover, 1000 - 192 + 2, 1000);

        assertEquals(1000, p.y(), "north alongside the wall, rubbing it 2 px deep, not stopped by it");
    }

    @Test
    @DisplayName("an item pressed against a neighbor still collides with everything else")
    void aPressedItemStillCollides() {
        AppState state = room(0.25, "");
        state.layerCollision = true;
        item(state, "wall", 1, 1000, 1000);
        item(state, "far", 3, 300, 1000);
        Item mover = item(state, "mover", 2, 1000 - 192 + 2, 1000);

        Collision.Point p = Collision.clampItem(state, mover, 0, 1000);

        assertEquals(300 + 192 - 2, p.x(),
                "pulled west, it presses into the far item and stops; it does not pass through");
    }

    // ------------------------------------------------------------ fading

    @Test
    @DisplayName("a neighbor only pressed against the selection does not fade over it")
    void aPressedNeighborDoesNotFade() {
        AppState state = room(0.25, "");
        Item selected = item(state, "selected", 1, 96, 96);
        Item neighbor = item(state, "neighbor", 2, 96 + 192 - 2, 96);
        Item onTop = item(state, "onTop", 3, 120, 120);
        onTop.baseHeight_in = 12;

        assertFalse(Layers.shouldDim(state, neighbor, selected));
        assertTrue(Layers.shouldDim(state, onTop, selected), "one really on top still fades");
        assertTrue(Layers.shouldDim(neighbor, selected),
                "the room-blind rule still sees them overlap, as the original does");
    }

    @Test
    @DisplayName("a neighbor pressed against the selection does not fade when either of the two is conformable")
    void fadingGivesWhenEitherIsConformable() {
        for (boolean selectedIsSoft : new boolean[] {true, false}) {
            AppState state = room(0.25, "soft");
            Item selected = item(state, "selected", 1, 96, 96);
            Item neighbor = item(state, "neighbor", 2, 96 + 192 - 2, 96);
            (selectedIsSoft ? selected : neighbor).customId = "SOFT";

            assertFalse(Layers.shouldDim(state, neighbor, selected),
                    selectedIsSoft ? "the selection is soft" : "the neighbor is soft");
        }
    }

    // ------------------------------------------------------------ helpers

    private static AppState room(double tolerance_in, String idFilter) {
        AppState state = new AppState();
        state.room = new Room(30, 30, 8);
        state.conformTolerance_in = tolerance_in;
        state.conformIdFilter = idFilter;
        return state;
    }

    private static Item item(AppState state, String id, double dragOrder, double x_px, double y_px) {
        Item item = new Item();
        item.id = id;
        item.dragOrder = dragOrder;
        item.serial = dragOrder;
        item.w_in = 24;
        item.l_in = 24;
        item.h_in = 12;
        item.x_px = x_px;
        item.y_px = y_px;
        item.name = "";
        item.customId = "";
        item.color = "hsl(0,55%,42%)";
        state.items.add(item);
        return item;
    }
}
