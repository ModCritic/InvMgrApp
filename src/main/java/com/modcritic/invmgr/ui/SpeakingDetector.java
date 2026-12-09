package com.modcritic.invmgr.ui;

/**
 * Decides, from the microphone's recent loudness, whether the newest reading is a voice. It only
 * changes how {@link ListeningBars} look; when listening stops is decided by the recognizer's own
 * voice detector, which is slower but far better at telling speech from noise.
 *
 * <p>A reading counts as voice when it is {@link #ABOVE_ROOM_DB} louder than the quietest reading
 * of the last 0.8 seconds, which stands for the room's own noise and so follows a noisy room up,
 * and also louder than {@link #QUIETEST_VOICE_DB}, so a silent room's tiny changes do not count.
 */
final class SpeakingDetector {

    static final int ABOVE_ROOM_DB = 12;
    static final int QUIETEST_VOICE_DB = -55;

    /** Readings at or below this mean silence, or a slot not filled yet. */
    private static final int NOTHING_DB = -90;

    private SpeakingDetector() {
    }

    /** Whether the newest of these readings, oldest first, is a voice. */
    static boolean isVoice(int[] levelsDb) {
        if (levelsDb.length == 0) {
            return false;
        }
        int newest = levelsDb[levelsDb.length - 1];
        int room = Integer.MAX_VALUE;
        for (int level : levelsDb) {
            if (level > NOTHING_DB) {
                room = Math.min(room, level);
            }
        }
        return room != Integer.MAX_VALUE && newest >= room + ABOVE_ROOM_DB && newest >= QUIETEST_VOICE_DB;
    }
}
