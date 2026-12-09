package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.modcritic.invmgr.model.AppState;
import com.modcritic.invmgr.model.Preset;
import java.util.List;
import javafx.scene.Scene;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;
import org.testfx.util.WaitForAsyncUtils;

/** The preset dialog's voice keywords, and opening a filled preset to change it. */
class PresetDialogTest extends ApplicationTest {

    private PresetDialog dialog;
    private boolean voiceOn;
    private int savedSlot = -1;
    private Preset saved;

    @Override
    public void start(Stage stage) {
        Overlays host = new Overlays(new Pane());
        dialog = new PresetDialog(host, new AppState());
        dialog.setVoiceCommandOn(() -> voiceOn);
        dialog.setOnSave((slot, preset) -> {
            savedSlot = slot;
            saved = preset;
        });
        stage.setScene(new Scene(host, 900, 700));
        stage.show();
    }

    @Test
    void theKeywordsAreGrayedOutWithANoteWhileVoiceCommandIsOff() {
        voiceOn = false;
        interact(() -> dialog.open(0));
        assertTrue(dialog.keywordsField().isDisabled());
        assertTrue(dialog.keywordsNote().isVisible());
        assertEquals("Usable when Voice Command is On.", dialog.keywordsNote().getText());
        interact(dialog::hide);

        voiceOn = true;
        interact(() -> dialog.open(0));
        assertFalse(dialog.keywordsField().isDisabled());
        assertFalse(dialog.keywordsNote().isVisible());
        assertFalse(dialog.keywordsNote().isManaged(), "and takes no room");
    }

    @Test
    void savingKeepsTheKeywordsTyped() {
        voiceOn = true;
        interact(() -> {
            dialog.open(2);
            dialog.nameField().setText("Lg");
            dialog.keywordsField().setText("large, big");
            dialog.saveButton().fire();
        });
        WaitForAsyncUtils.waitForFxEvents();
        assertEquals(2, savedSlot);
        assertEquals(List.of("large", "big"), saved.keywords);
    }

    @Test
    void editingOpensFilledAndKeepsKeywordsEvenWithVoiceCommandOff() {
        voiceOn = false;
        Preset large = new Preset("Lg", 18, 18, 16);
        large.keywords.add("large");
        interact(() -> dialog.edit(0, large));
        assertEquals("Edit Preset", dialog.title());
        assertEquals("Lg", dialog.nameField().getText());
        assertEquals("large", dialog.keywordsField().getText());
        assertEquals("18", dialog.widthField().getText());
        assertEquals("16", dialog.heightField().getText());
        interact(() -> {
            dialog.heightField().textField().setText("20");
            dialog.saveButton().fire();
        });
        WaitForAsyncUtils.waitForFxEvents();
        assertEquals(0, savedSlot, "back into the same slot");
        assertEquals(20, saved.h_in, 1e-9);
        assertEquals(List.of("large"), saved.keywords, "grayed out is not thrown away");

        interact(() -> dialog.open(1));
        assertEquals("Save Preset", dialog.title(), "a new one is a new one again");
        assertEquals("", dialog.keywordsField().getText());
    }
}
