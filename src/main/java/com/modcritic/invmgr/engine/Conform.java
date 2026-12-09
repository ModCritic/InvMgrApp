package com.modcritic.invmgr.engine;

import com.modcritic.invmgr.model.AppState;
import com.modcritic.invmgr.model.Item;
import com.modcritic.invmgr.model.Units;
import java.util.List;
import java.util.Locale;

/**
 * Conformable items: soft enough that two pressed together side by side give a little, instead
 * of one resting on the other.
 *
 * <p>Real boxes, bags and bins in a row are rarely placed to the pixel, and a footprint that
 * overlaps its neighbor's by a sliver would otherwise put one on top of the other. The room sets
 * how far items may press into each other ({@link AppState#conformTolerance_in}: not at all, or
 * 1/8, 1/4 or 1/2 in) and which items may ({@link AppState#conformIdFilter}: blank for every item,
 * otherwise items whose ID contains it, capitals or not). A pair gives when <em>either</em> item
 * is conformable, the way a soft bag gives against a hard crate.
 *
 * <p>"Pressed together" means the two footprints overlap by a strip no wider than the tolerance,
 * along one side or the other. A wider overlap is a stack as always. With the tolerance at 0,
 * nothing here changes anything: every rule that asks reduces to the plain overlap test.
 */
public final class Conform {

    /**
     * Typed alone in the ID box, the same as leaving it blank: every item. The box shows it as its
     * gray hint.
     */
    public static final String EVERY_ITEM = "~";

    /**
     * How much wider than the tolerance a strip may measure and still count as pressed together,
     * in pixels. A push that presses in stops at exactly the tolerance, and the edges it is worked
     * out from are decimals that can come out a hair over.
     */
    static final double EPSILON_PX = 1e-6;

    private Conform() {
    }

    /** How far items in this room may press into each other, in pixels; 0 when not at all. */
    public static double tolerancePx(AppState state) {
        return state.conformTolerance_in > 0 ? Units.inchesToPx(state.conformTolerance_in) : 0;
    }

    /** Whether the ID box picks this item: every item when it is blank or {@value #EVERY_ITEM}. */
    public static boolean isConformable(AppState state, Item item) {
        String filter = state.conformIdFilter.trim();
        if (filter.isEmpty() || filter.equals(EVERY_ITEM)) {
            return true;
        }
        return item.customId.toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT));
    }

    /**
     * {@link #isConformable} for each item of a list, in its order. Worked out once for a pass
     * over every pair, rather than lowering two IDs' capitals for each of up to 125,000 pairs.
     */
    static boolean[] conformable(AppState state, List<Item> items) {
        boolean[] out = new boolean[items.size()];
        if (tolerancePx(state) > 0) {
            for (int i = 0; i < out.length; i++) {
                out[i] = isConformable(state, items.get(i));
            }
        }
        return out;
    }

    /** How far these two may press into each other, in pixels: the tolerance if either is conformable. */
    public static double givePx(AppState state, Item a, Item b) {
        double tolerance = tolerancePx(state);
        if (tolerance == 0) {
            return 0;
        }
        return give(tolerance, isConformable(state, a), isConformable(state, b));
    }

    /**
     * The give for a pair, from the room's tolerance and whether each of the two is conformable:
     * either one is enough, the way a soft bag gives against a hard crate. The one place that rule
     * is written; stacking, collision and fading all come here.
     */
    static double give(double tolerancePx, boolean aConforms, boolean bConforms) {
        return aConforms || bConforms ? tolerancePx : 0;
    }

    /**
     * Whether two footprints that overlap only press together: the overlap is a strip no wider than
     * {@code givePx} across, or no deeper than it along. False whenever {@code givePx} is 0.
     */
    public static boolean pressedTogether(Rect a, Rect b, double givePx) {
        if (givePx <= 0) {
            return false;
        }
        double across = Math.min(a.x2(), b.x2()) - Math.max(a.x(), b.x());
        double along = Math.min(a.y2(), b.y2()) - Math.max(a.y(), b.y());
        return across <= givePx + EPSILON_PX || along <= givePx + EPSILON_PX;
    }

    /**
     * Whether two footprints overlap by more than a press: the test for one holding the other up,
     * for one blocking the other, and for one fading over the other. With {@code givePx} 0 this is
     * exactly {@link Rect#overlaps}.
     */
    public static boolean overlapsBeyond(Rect a, Rect b, double givePx) {
        return a.overlaps(b) && !pressedTogether(a, b, givePx);
    }
}
