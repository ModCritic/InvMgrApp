package com.modcritic.invmgr.ui;

/**
 * How loud the microphone has been lately, and when: what Voice Command's listening lines draw.
 *
 * <p>The timing is the point. Readings arrive from the phone's microphone thread a few at a time,
 * so drawing the newest ones as they land makes the lines jump whenever a batch comes in and hold
 * still between batches. Knowing when each reading's sound was heard lets {@link ListeningBars}
 * place every reading on a timeline and draw the lines at the exact moment each frame shows.
 *
 * @param levelsDb the latest readings, oldest first, in decibels below full scale; the last one is
 *        reading number {@code readings - 1}
 * @param readingMicros how much sound one reading covers, in microseconds
 * @param readings how many readings this sentence has had so far
 * @param soundStartedNanos when this sentence's sound began, on {@link System#nanoTime}'s clock
 */
public record MicrophoneLevels(int[] levelsDb, int readingMicros, long readings, long soundStartedNanos) {

    /** No readings at all: off the phone, or before listening starts. */
    public static final MicrophoneLevels NONE = new MicrophoneLevels(new int[0], 25_000, 0, 0);

    /**
     * Reads the form the phone's side sends across the bridge: how many microseconds one reading
     * covers, how many readings there have been, how many microseconds have passed since the sound
     * began, and then the readings, oldest first.
     *
     * @param raw what the bridge returned, or null
     * @param askedAtNanos {@link System#nanoTime} just before the bridge was asked. The phone counted
     *        its microseconds a moment later, so the start worked out from this is a little early,
     *        never late; {@link ListeningBars} keeps the latest of these estimates
     */
    static MicrophoneLevels fromBridge(int[] raw, long askedAtNanos) {
        if (raw == null || raw.length < 3 || raw[0] <= 0) {
            return NONE;
        }
        int[] levels = java.util.Arrays.copyOfRange(raw, 3, raw.length);
        return new MicrophoneLevels(levels, raw[0], raw[1], askedAtNanos - raw[2] * 1000L);
    }
}
