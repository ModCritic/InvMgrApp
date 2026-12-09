package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.modcritic.invmgr.model.AppState;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.Scene;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;
import org.testfx.util.WaitForAsyncUtils;

/**
 * Voice Command from the triple tap to a filled-in Add Item, with a recognizer the test controls.
 * The phone's own recognizer and microphone are checked on the phone; this is the app's half: when
 * the boxes fill, when listening stops, and what is left on screen.
 */
class VoiceCommandSessionTest extends ApplicationTest {

    /** A recognizer that says whatever the test sets, and counts what it was asked to do. */
    static final class FakeEars implements VoiceCommandSession.Ears {
        int starts;
        int stops;
        int state = AndroidBridge.SPEECH_IDLE;
        String heard = "";
        int quietMs = -1;

        @Override
        public void start() {
            starts++;
            state = AndroidBridge.SPEECH_LISTENING;
            heard = "";
        }

        @Override
        public void stop() {
            stops++;
        }

        @Override
        public int state() {
            return state;
        }

        @Override
        public String heard() {
            return heard;
        }

        @Override
        public int millisSinceVoice() {
            return quietMs;
        }

        @Override
        public MicrophoneLevels levels() {
            return new MicrophoneLevels(levels, 25_000, levels.length, 0);
        }

        int[] levels = {-70, -70, -70, -70};
    }

    private final FakeEars ears = new FakeEars();
    private final List<String> status = new ArrayList<>();
    private AddItemDialog dialog;
    private VoiceCommandSession session;
    /** The session's own frames tick on this clock too, so the test's times must share it. */
    private long now;

    /** Something in the room behind the dialog, holding the focus the way the app's controls do. */
    private javafx.scene.control.Button behind;

    @Override
    public void start(Stage stage) {
        behind = new javafx.scene.control.Button("room");
        Overlays host = new Overlays(new Pane(behind));
        dialog = new AddItemDialog(host, new AppState());
        session = new VoiceCommandSession(dialog, ears, status::add);
        stage.setScene(new Scene(host, 900, 700));
        stage.show();
    }

    private void begin() {
        now = System.nanoTime() / 1_000_000;
        interact(() -> {
            session.start();
            session.tick(now * 1_000_000);
        });
    }

    /**
     * Lets {@code ms} pass and takes one look, on the JavaFX thread. Never behind the real clock,
     * which the session's own frames also tick on between these calls.
     */
    private void after(long ms) {
        now = Math.max(now + ms, System.nanoTime() / 1_000_000);
        long at = now;
        interact(() -> session.tick(at * 1_000_000));
        WaitForAsyncUtils.waitForFxEvents();
    }

    @Test
    void theTripleTapOpensAddItemListening() {
        begin();
        assertTrue(dialog.isShowing());
        assertTrue(dialog.listeningBars().isListening(), "the bars move while listening");
        assertEquals(1, ears.starts);
        assertTrue(session.isActive());
    }

    @Test
    void theBoxesFillOnceFromTheFinalWordsNotWhileListening() {
        begin();
        ears.heard = "Kitchen set. Cookie cutters. Trays. With fifteen length, seventeen height, thirteen.";
        after(100);
        assertEquals("", dialog.nameField().getText(), "nothing fills while still listening");
        assertEquals(0, ears.stops, "still speaking, so still listening");

        ears.state = AndroidBridge.SPEECH_DONE;
        after(100);
        assertEquals("Kitchen set, Cookie cutters, Trays", dialog.nameField().getText());
        assertEquals("15", dialog.widthField().getText());
        assertEquals("17", dialog.lengthField().getText());
        assertEquals("13", dialog.heightField().getText());
    }

    @Test
    void theLinesSpreadOutBlueAtTheFirstVoiceAndStayUntilTheBoxesFill() {
        begin();
        after(16);
        assertFalse(dialog.listeningBars().isSpeaking(), "quiet room: three gray lines");
        assertEquals(3, dialog.listeningBars().barsShowing());

        ears.levels = new int[] {-70, -70, -70, -30};
        for (int frame = 0; frame < 8; frame++) {
            after(16);
        }
        assertTrue(dialog.listeningBars().isSpeaking());
        assertEquals(ListeningBars.BARS, dialog.listeningBars().barsShowing(), "spread out to all of them");

        ears.levels = new int[] {-70, -70, -70, -70};
        after(2000);
        assertTrue(dialog.listeningBars().isSpeaking(), "a pause between words stays blue");
        assertEquals(ListeningBars.BARS, dialog.listeningBars().barsShowing());

        ears.heard = "toolbox 15 17 13";
        ears.state = AndroidBridge.SPEECH_DONE;
        after(16);
        assertEquals("15", dialog.widthField().getText());
        assertFalse(dialog.listeningBars().isListening(), "they go when the boxes fill");
    }

    @Test
    void listeningStopsAfterASecondOfQuietFollowingTheSentence() {
        begin();
        ears.heard = "toolbox 15 17 13";
        ears.quietMs = 999;
        after(100);
        assertEquals(0, ears.stops, "999 ms of quiet is not yet a second");

        ears.quietMs = 1000;
        after(100);
        assertEquals(1, ears.stops);
        after(100);
        assertEquals(1, ears.stops, "stop is asked for once");
    }

    @Test
    void aPresetSaidFillsItsSizes() {
        com.modcritic.invmgr.model.Preset large = new com.modcritic.invmgr.model.Preset("Lg", 18, 18, 16);
        large.keywords.add("large");
        session.setPresets(() -> VoiceCommandSession.spoken(java.util.Arrays.asList(null, large), false));
        begin();
        ears.heard = "Books and computer stuff.\nPreset large, Id..\nBen.";
        ears.quietMs = 1000;
        after(100);
        assertEquals(1, ears.stops, "a preset is a whole sentence");
        ears.state = AndroidBridge.SPEECH_DONE;
        after(100);
        assertEquals("Books and computer stuff", dialog.nameField().getText());
        assertEquals("18", dialog.widthField().getText());
        assertEquals("16", dialog.heightField().getText());
        assertEquals("Ben", dialog.idField().getText());
    }

    @Test
    void presetsAreSpokenInTheUnitsOnScreen() {
        com.modcritic.invmgr.model.Preset large = new com.modcritic.invmgr.model.Preset("Lg", 10, 20, 1);
        List<com.modcritic.invmgr.engine.VoiceCommand.Shortcut> metric =
                VoiceCommandSession.spoken(java.util.Arrays.asList(large, null), true);
        assertEquals(1, metric.size(), "empty slots are left out");
        assertEquals(25.4, metric.get(0).width(), 1e-9);
        assertEquals(50.8, metric.get(0).length(), 1e-9);
        assertEquals(2.54, metric.get(0).height(), 1e-9);
        assertEquals(10, VoiceCommandSession.spoken(List.of(large), false).get(0).width(), 1e-9);
    }

    @Test
    void tenSecondsOfQuietAfterALastAndEndsTheSentence() {
        begin();
        ears.heard = "Books and computer stuff,\nAnd encyclopedias,\nOther books,\nCoats,\nAnd,";
        ears.quietMs = 9_999;
        after(100);
        assertEquals(0, ears.stops, "a pause to think, as long as the user's own of 7 s and more");
        ears.quietMs = 10_000;
        after(100);
        assertEquals(1, ears.stops);
        ears.state = AndroidBridge.SPEECH_DONE;
        after(100);
        assertEquals("Books and computer stuff, And encyclopedias, Other books, Coats", dialog.nameField().getText(),
                "the name stops before the \"and\"");
    }

    @Test
    void anyOtherPauseKeepsTheWholeFortyFiveSeconds() {
        begin();
        ears.heard = "Books and computer stuff,\nAnd encyclopedias,\nOther books,\nCoats";
        ears.quietMs = 30_000;
        after(100);
        assertEquals(0, ears.stops, "the 45 s are for remembering the rest");
    }

    @Test
    void quietBeforeTheSentenceIsCompleteDoesNotStop() {
        begin();
        ears.heard = "toolbox 15 17";
        ears.quietMs = 5000;
        after(100);
        assertEquals(0, ears.stops, "two numbers are not a sentence yet");
    }

    @Test
    void speakingAfterIdKeepsItListening() {
        begin();
        ears.heard = "toolbox 15 17 13 ID garage";
        ears.quietMs = -1;
        after(2000);
        assertEquals(0, ears.stops);
    }

    @Test
    void theDialogStaysOpenWithTheFinalWordsWhenListeningEnds() {
        begin();
        ears.heard = "toolbox 15 17 13 ID garage shelf two";
        ears.state = AndroidBridge.SPEECH_DONE;
        after(100);
        assertTrue(dialog.isShowing(), "the person checks it and presses Confirm");
        assertFalse(dialog.listeningBars().isListening(), "the bars stop");
        assertFalse(session.isActive());
        assertEquals("toolbox", dialog.nameField().getText());
        assertEquals("garage shelf two", dialog.idField().getText());
        assertTrue(status.isEmpty(), status.toString());
    }

    @Test
    void aSentenceThatEndsUnfinishedLeavesItsWordsInTheName() {
        begin();
        ears.heard = "toolbox fifteen";
        ears.state = AndroidBridge.SPEECH_DONE;
        after(100);
        assertEquals("toolbox fifteen", dialog.nameField().getText(), "there to fix, not lost");
    }

    @Test
    void endStopsAtOnceAndPutsTheWordsBeforeItInTheName() {
        begin();
        ears.heard = "Books, coats. End.";
        after(100);
        assertEquals(1, ears.stops, "no wait for a quiet second");
        ears.state = AndroidBridge.SPEECH_DONE;
        after(100);
        assertEquals("Books, coats", dialog.nameField().getText(), "without the word end");
    }

    @Test
    void listeningHasALimit() {
        begin();
        ears.heard = "toolbox";
        after(VoiceCommandSession.LONGEST_MS - 200);
        assertEquals(0, ears.stops);
        after(300);
        assertEquals(1, ears.stops);
    }

    @Test
    void aRefusedMicrophoneIsSaidInTheStatusBar() {
        begin();
        ears.state = AndroidBridge.SPEECH_NO_PERMISSION;
        after(100);
        assertFalse(session.isActive());
        assertFalse(dialog.listeningBars().isListening());
        assertEquals(1, status.size());
        assertTrue(status.get(0).contains("microphone"), status.toString());
    }

    /**
     * Escape, which is what the phone's Back key sends, closes the dialog and stops listening.
     * Found on the phone on 2026-11-10: with nothing in the dialog holding the focus, Back did
     * nothing and the microphone ran on to its 30-second limit.
     */
    @Test
    void escapeWhileListeningClosesTheDialogAndStopsListening() {
        interact(behind::requestFocus);
        begin();
        WaitForAsyncUtils.waitForFxEvents();
        type(javafx.scene.input.KeyCode.ESCAPE);
        WaitForAsyncUtils.waitForFxEvents();
        assertFalse(dialog.isShowing(), "Escape closed the dialog");
        assertEquals(1, ears.stops, "and stopped the microphone");
        assertFalse(session.isActive());
    }

    @Test
    void cancelingTheDialogStopsListening() {
        begin();
        ears.heard = "toolbox 15";
        interact(dialog::hide);
        assertEquals(1, ears.stops);
        assertFalse(session.isActive());
    }
}
