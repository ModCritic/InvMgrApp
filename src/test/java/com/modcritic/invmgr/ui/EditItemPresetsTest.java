package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.modcritic.invmgr.model.AppState;
import com.modcritic.invmgr.model.Item;
import com.modcritic.invmgr.model.Preset;
import javafx.scene.Scene;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;
import org.testfx.util.WaitForAsyncUtils;

/** Edit Item's row of presets: the room's presets, filling in the box's sizes as Add Item's do. */
class EditItemPresetsTest extends ApplicationTest {

    private AppState state;
    private EditItemDialog dialog;
    private Item box;

    @Override
    public void start(Stage stage) {
        state = new AppState();
        state.presets.set(0, new Preset("Lg", 18, 18, 16));
        box = new Item();
        box.w_in = 8.25;
        box.l_in = 9.25;
        box.h_in = 25.5;
        box.name = "Books";
        Overlays host = new Overlays(new Pane());
        dialog = new EditItemDialog(host, state);
        stage.setScene(new Scene(host, 900, 700));
        stage.show();
    }

    @Test
    void aPresetFillsTheSizesOfTheBoxBeingEdited() {
        interact(() -> dialog.open(box));
        assertEquals("8.25", dialog.widthField().getText());
        interact(() -> dialog.presetSlots().slotButton(0).fire());
        WaitForAsyncUtils.waitForFxEvents();
        assertEquals("18", dialog.widthField().getText());
        assertEquals("18", dialog.lengthField().getText());
        assertEquals("16", dialog.heightField().getText());
        assertEquals(8.25, box.w_in, 1e-9, "nothing changes until OK");
    }

    @Test
    void aPresetSavedElsewhereShowsTheNextTimeItOpens() {
        interact(() -> dialog.open(box));
        interact(dialog::hide);
        state.presets.set(1, new Preset("M", 16, 12, 12));
        interact(() -> dialog.open(box));
        interact(() -> dialog.presetSlots().slotButton(1).fire());
        WaitForAsyncUtils.waitForFxEvents();
        assertEquals("16", dialog.widthField().getText());
    }
}
