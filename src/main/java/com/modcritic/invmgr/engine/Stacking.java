package com.modcritic.invmgr.engine;

import com.modcritic.invmgr.model.AppState;
import com.modcritic.invmgr.model.Item;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Works out how high off the floor every item sits.
 *
 * <p>There are two passes here, with the <b>same inner loop but different sort orders</b>,
 * and they are <b>not</b> interchangeable. Swapping one for the other produces stacks that
 * look almost right, which is the worst kind of wrong.
 *
 * <ul>
 *   <li>{@link #recomputeAllBaseHeights}, the everyday pass. Sorted by {@code dragOrder}:
 *       "whatever you just moved goes on top", which is what dropping a box on a pile
 *       should feel like.
 *   <li>{@link #settleAllBaseHeights}, the gravity pass, used when Layer Collision is
 *       switched off and after an undo while it is off. Sorted by current height, lowest
 *       first.
 * </ul>
 */
public final class Stacking {

    private Stacking() {
    }

    /**
     * Recomputes every item's base height from scratch, in drag order.
     *
     * <p>Each item is placed on top of the tallest thing its footprint overlaps that was
     * processed before it. Processing in {@code dragOrder} means the most recently moved
     * item lands on top of what was already there.
     *
     * <p><b>Does nothing at all while Layer Collision is on.</b> That is not an
     * optimization; it is the whole meaning of the mode: heights freeze for every cause,
     * including drags, adds, deletes, edits and swaps. Everything falls into place in one
     * pass when the mode is switched off, never continuously while it is on.
     *
     * <p><b>Planned items are skipped entirely.</b> A ghost is not in the room, so it
     * neither holds anything up nor receives a height of its own.
     */
    public static void recomputeAllBaseHeights(AppState state) {
        if (state.layerCollision) {
            return;
        }
        List<Item> sorted = realItemsSortedBy(state, Comparator.comparingDouble(it -> it.dragOrder));
        // Everything starts on the floor, then stacks up.
        //
        // This pass is provably redundant, and is kept deliberately. stackInOrder assigns a
        // height to every item in `sorted`: the first gets 0 because it has nothing before
        // it, and each later one reads only items already assigned in the same pass, so no
        // stale value can ever be observed. A mutation test confirms it; deleting these
        // three lines changes no result in 250 scenarios.
        //
        // It stays because it matches the original line for line, it costs one pass over a
        // list capped at 500, and it states the intent ("everything starts on the floor")
        // that the loop below then relies on. Note the gravity pass does NOT do this, and
        // for it that is not optional; see its own comment.
        for (Item item : sorted) {
            item.baseHeight_in = 0;
        }
        stackInOrder(state, sorted);
    }

    /**
     * Lets everything fall into place, processing the lowest items first, then makes
     * {@code dragOrder} agree with the result.
     *
     * <p>Used when Layer Collision is switched off, and by {@link UndoHistory#undo} while it
     * is off. While that mode was on, an item's position had nothing to do with when it was
     * last dragged, so {@code dragOrder} no longer says anything about who is resting on whom;
     * sorting by it would produce nonsense. Sorting by current height instead means that by
     * the time a higher item settles, whatever it lands on has already found its own true
     * resting height, so a cascade of several stacked items resolves correctly in a single
     * pass.
     *
     * <p><b>Unlike the recompute pass, this does not zero the heights first.</b> It cannot:
     * the current heights are the sort key, so clearing them would destroy the very
     * ordering the pass depends on.
     *
     * <p><b>Fixing up {@code dragOrder} afterwards is what makes the settled heights last.</b>
     * Every later restack is {@link #recomputeAllBaseHeights}, which goes by {@code dragOrder}.
     * With Layer Collision on, a box shorter than a stack's bottom box can be pushed partly
     * under a box higher up that overhangs it, since that box starts above its top and never
     * blocks it. The pushed box was dragged last, so it has the highest {@code dragOrder}; this
     * pass rightly leaves it on the floor, but the next restack would put it on top of the box
     * it is under. See {@link #matchDragOrderToHeights}.
     */
    public static void settleAllBaseHeights(AppState state) {
        List<Item> sorted =
                realItemsSortedBy(state, Comparator.comparingDouble(it -> it.baseHeight_in));
        stackInOrder(state, sorted);
        matchDragOrderToHeights(state, sorted);
    }

    /**
     * Gives the settled boxes drag orders that agree with their heights, changing as little
     * as it can.
     *
     * <p>"Agree" means that wherever two footprints overlap, the lower box has the lower drag
     * order, so the everyday pass, going by drag order, stacks the two the same way up as the
     * gravity pass just did. When that already holds (always, after an undo of something done
     * with Layer Collision off) nothing changes, not even a number.
     *
     * <p>When it doesn't, every real box gets a new number. Each box still comes after every
     * box it rests above, and apart from that the boxes keep their old order, so "the most
     * recently moved goes on top" still decides anything the heights don't. That matters
     * later: widening a box with Edit, or turning it, can make it overlap a neighbor without
     * either being dragged, and then drag order alone picks which ends up on top. The new
     * numbers start above the highest drag order in the room, ghosts included, and the counter
     * ends on the last one, so the next drag still lands on top.
     *
     * @param settled the real boxes in the order {@link #stackInOrder} just stacked them
     */
    private static void matchDragOrderToHeights(AppState state, List<Item> settled) {
        int count = settled.size();
        double tolerance = Conform.tolerancePx(state);
        boolean[] conformable = Conform.conformable(state, settled);
        Rect[] rects = new Rect[count];
        double[] oldOrder = new double[count];
        List<List<Integer>> restingAbove = new ArrayList<>(count);
        int[] restsOn = new int[count];
        for (int i = 0; i < count; i++) {
            rects[i] = Rect.of(settled.get(i));
            oldOrder[i] = settled.get(i).dragOrder;
            restingAbove.add(new ArrayList<>());
        }

        // An overlapping pair was stacked earlier-processed box first, so the later one sits
        // higher. The pair agrees if drag order puts them the same way round.
        boolean agrees = true;
        for (int upper = 0; upper < count; upper++) {
            for (int lower = 0; lower < upper; lower++) {
                if (holdsUp(rects[lower], rects[upper],
                        give(tolerance, conformable, lower, upper))) {
                    restingAbove.get(lower).add(upper);
                    restsOn[upper]++;
                    agrees &= oldOrder[lower] < oldOrder[upper];
                }
            }
        }
        if (agrees) {
            return;
        }

        double next = state.dragOrderCounter;
        for (Item item : state.items) {
            next = Math.max(next, item.dragOrder);
        }
        // Repeatedly take, of the boxes whose supports are all numbered, the one with the
        // lowest old drag order; ties go to the one stacked first.
        PriorityQueue<Integer> ready = new PriorityQueue<>(
                Comparator.comparingDouble((Integer i) -> oldOrder[i]).thenComparingInt(i -> i));
        for (int i = 0; i < count; i++) {
            if (restsOn[i] == 0) {
                ready.add(i);
            }
        }
        while (!ready.isEmpty()) {
            int i = ready.poll();
            next++;
            settled.get(i).dragOrder = next;
            for (int upper : restingAbove.get(i)) {
                if (--restsOn[upper] == 0) {
                    ready.add(upper);
                }
            }
        }
        state.dragOrderCounter = next;
    }

    /**
     * The shared inner loop: each item rests on the tallest already-processed item its
     * footprint overlaps, or on the floor if it overlaps nothing.
     *
     * <p>Two conformable items that only press together side by side (see {@link Conform}) do
     * not count as overlapping, so neither rests on the other.
     */
    private static void stackInOrder(AppState state, List<Item> sorted) {
        double tolerance = Conform.tolerancePx(state);
        boolean[] conformable = Conform.conformable(state, sorted);
        for (int i = 0; i < sorted.size(); i++) {
            Item current = sorted.get(i);
            Rect currentRect = Rect.of(current);
            double maxTop = 0;
            for (int j = 0; j < i; j++) {
                Item earlier = sorted.get(j);
                if (holdsUp(Rect.of(earlier), currentRect, give(tolerance, conformable, i, j))) {
                    maxTop = Math.max(maxTop, earlier.baseHeight_in + earlier.h_in);
                }
            }
            current.baseHeight_in = maxTop;
        }
    }

    /**
     * Whether a lower footprint can hold an upper one up: they overlap by more than the two may
     * press together. With no give, exactly {@link Rect#overlaps}, the original's rule.
     */
    private static boolean holdsUp(Rect lower, Rect upper, double givePx) {
        return Conform.overlapsBeyond(upper, lower, givePx);
    }

    /** How far the items at two places in a pass may press into each other, in pixels. */
    private static double give(double tolerance, boolean[] conformable, int a, int b) {
        return Conform.give(tolerance, conformable[a], conformable[b]);
    }

    /**
     * The real items, sorted, as a new list; the app's own item order is never disturbed,
     * because that order drives the item list panel.
     *
     * <p>The sort is stable, so items with equal keys keep their existing relative order,
     * matching the original.
     */
    private static List<Item> realItemsSortedBy(AppState state, Comparator<Item> order) {
        return state.items.stream().filter(it -> !it.planned).sorted(order).toList();
    }
}
