package com.modcritic.invmgr.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A saved box size, shown as a small slot the user can tap to fill in the Add Item dialog.
 *
 * <p>The name is capped at 2 characters because the slot is 28 pixels wide; it holds
 * "SM", not "Small". Dimensions are inches, like {@link Item}'s.
 *
 * <p>An empty slot is represented by {@code null} in the preset list rather than by an
 * empty {@code Preset}, matching the save format, where a slot is literally {@code null}.
 * Slot position is meaningful: the list order is the display order.
 */
public final class Preset {

    public static final int MAX_NAME_LENGTH = 2;

    /** Maximum number of slots read from a file. Extra slots are dropped. */
    public static final int MAX_SLOTS = 50;

    /** How many slots a fresh app (or a file with none) starts with. */
    public static final int DEFAULT_SLOT_COUNT = 3;

    public String name;
    public double w_in;
    public double l_in;
    public double h_in;

    /** Most keywords one preset keeps; more are dropped. */
    public static final int MAX_KEYWORDS = 5;

    /** Longest keyword kept, in characters; a longer one is cut short. */
    public static final int MAX_KEYWORD_LENGTH = 30;

    /**
     * Other words Voice Command takes as this preset's name, such as "large" for "Lg", so a
     * spoken sentence can say "preset large" for the preset's three sizes. Empty for none. Saved
     * in the room file with the preset, only when there are any.
     */
    public final List<String> keywords = new ArrayList<>();

    public Preset(String name, double w_in, double l_in, double h_in) {
        this.name = name;
        this.w_in = w_in;
        this.l_in = l_in;
        this.h_in = h_in;
    }

    /**
     * Keywords from what was typed: split at commas, then kept as {@link #keywordsFrom(List)}
     * keeps them. Null reads as none.
     */
    public static List<String> keywordsFrom(String typed) {
        return typed == null ? new ArrayList<>() : keywordsFrom(List.of(typed.split(",", -1)));
    }

    /**
     * The keywords worth keeping out of {@code words}, as read from a room file or typed: spaces at
     * either end trimmed, anything that is not text, blanks and repeats dropped (repeats ignoring
     * capitals), each cut to {@link #MAX_KEYWORD_LENGTH}, and no more than {@link #MAX_KEYWORDS}.
     */
    public static List<String> keywordsFrom(List<?> words) {
        List<String> kept = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (Object part : words) {
            if (!(part instanceof String text)) {
                continue;
            }
            String word = text.strip();
            if (word.length() > MAX_KEYWORD_LENGTH) {
                word = word.substring(0, MAX_KEYWORD_LENGTH).strip();
            }
            String folded = word.toLowerCase(Locale.ROOT);
            if (word.isEmpty() || seen.contains(folded)) {
                continue;
            }
            if (kept.size() == MAX_KEYWORDS) {
                break;
            }
            seen.add(folded);
            kept.add(word);
        }
        return kept;
    }
}
