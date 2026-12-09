package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** When a microphone reading counts as a voice: loud enough above the room, and above silence. */
class SpeakingDetectorTest {

    @Test
    void aQuietRoomIsNotAVoice() {
        assertFalse(SpeakingDetector.isVoice(new int[] {-62, -60, -61, -59}));
        assertFalse(SpeakingDetector.isVoice(new int[] {-90, -90, -90, -90}), "silence is not speech");
        assertFalse(SpeakingDetector.isVoice(new int[] {}), "no readings yet");
    }

    @Test
    void aVoiceIsTwelveDecibelsAboveTheRoom() {
        assertFalse(SpeakingDetector.isVoice(new int[] {-50, -50, -50, -39}), "11 dB above is not enough");
        assertTrue(SpeakingDetector.isVoice(new int[] {-50, -50, -50, -38}), "12 dB above is a voice");
    }

    @Test
    void aNoisyRoomNeedsALouderVoice() {
        assertFalse(SpeakingDetector.isVoice(new int[] {-30, -29, -31, -25}), "noise moving about its own level");
        assertTrue(SpeakingDetector.isVoice(new int[] {-30, -29, -31, -16}));
    }

    @Test
    void aSilentRoomsTinyChangesAreNotAVoice() {
        assertFalse(SpeakingDetector.isVoice(new int[] {-85, -85, -85, -60}), "below -55 dB never counts");
    }
}
