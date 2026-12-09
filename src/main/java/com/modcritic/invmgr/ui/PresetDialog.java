package com.modcritic.invmgr.ui;

import com.modcritic.invmgr.model.AppState;
import com.modcritic.invmgr.model.Item;
import com.modcritic.invmgr.model.Preset;
import com.modcritic.invmgr.model.Units;
import java.util.function.BooleanSupplier;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;

/**
 * The small dialog for defining a preset: a two-letter shorthand for a box size.
 *
 * <p>Opened by clicking an empty slot in the Add Item or Edit Item dialog, and as "Edit Preset"
 * by double-clicking (or double-tapping) a filled one. It sits <em>on top</em> of that dialog
 * rather than replacing it, so the half-filled form underneath survives.
 *
 * <p>The name is capped at two characters because the slot it goes into is 28 pixels wide. An
 * empty name becomes {@code ??} rather than being rejected; a nameless preset is still a
 * usable size shortcut, and refusing to save one would be a dead end.
 *
 * <p><b>Voice keywords</b> are other words Voice Command takes for this preset, such as "large"
 * for "Lg", separated by commas. They belong to the room, like the preset itself. While Voice
 * Command is off the row is grayed out, with a line under it saying when it works, but what it
 * holds is still saved, so turning Voice Command off and editing a preset keeps its keywords.
 */
public final class PresetDialog extends ModalDialog {

    /** What an empty preset name becomes. */
    private static final String FALLBACK_NAME = "??";

    /** Room for a few words, separated by commas. */
    private static final int KEYWORDS_MAX_LENGTH = 60;

    /** Under the keywords while Voice Command is off. */
    static final String KEYWORDS_OFF_NOTE = "Usable when Voice Command is On.";

    /** Told the finished preset and which slot it belongs in. */
    @FunctionalInterface
    public interface SaveHandler {
        void save(int slot, Preset preset);
    }

    private AppState state;

    /** Which slot is being filled in, or -1 while the dialog is closed. */
    private int slot = -1;

    private final TextField nameField =
            Dialogs.textInput(TouchType.dialogTextWidth(), TouchType.dialogFont(),
                    Preset.MAX_NAME_LENGTH);
    private final TextField keywordsField =
            Dialogs.textInput(TouchType.dialogTextWidth(), TouchType.dialogFont(), KEYWORDS_MAX_LENGTH);
    private final Label keywordsLabel = Dialogs.fieldLabel("Voice keywords:");
    private final Label keywordsNote = new Label(KEYWORDS_OFF_NOTE);
    private final Label title = Dialogs.title("Save Preset");
    private final NumberField widthField = NumberField.dialogField();
    private final NumberField lengthField = NumberField.dialogField();
    private final NumberField heightField = NumberField.dialogField();

    private final Label widthLabel = Dialogs.fieldLabel("Width (in):");
    private final Label lengthLabel = Dialogs.fieldLabel("Length (in):");
    private final Label heightLabel = Dialogs.fieldLabel("Height (in):");

    private final Button saveButton = Dialogs.button("Save", Dialogs.ButtonKind.CONFIRM);
    private final Button cancelButton = Dialogs.button("Cancel", Dialogs.ButtonKind.PLAIN);

    private SaveHandler onSave = (index, preset) -> { };
    private BooleanSupplier voiceCommandOn = () -> true;

    public PresetDialog(Overlays host, AppState state) {
        super(host);
        this.state = state;

        nameField.setPromptText("AB");
        keywordsField.setPromptText("large");
        keywordsNote.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuPageProseFont()));
        keywordsNote.setWrapText(true);
        // Inline, like every other dialog text color: see AddItemDialog.titleRow for why a color
        // set from code can lose to one JavaFX derives inline.
        keywordsNote.setStyle("-fx-text-fill: " + Tokens.hex(Tokens.TEXT_ID_LABEL) + ";");
        HBox keywordsRow = Dialogs.row(keywordsLabel, keywordsField);
        VBox.setMargin(keywordsRow, new Insets(0, 0, Tokens.DIALOG_ROW_MARGIN_BOTTOM / 2, 0));
        VBox.setMargin(keywordsNote, new Insets(0, 0, Tokens.DIALOG_ROW_MARGIN_BOTTOM, 0));

        content().getChildren().addAll(
                title,
                Dialogs.row(Dialogs.fieldLabel("Preset name:"), nameField),
                keywordsRow,
                keywordsNote,
                Dialogs.row(widthLabel, widthField),
                Dialogs.row(lengthLabel, lengthField),
                Dialogs.row(heightLabel, heightField),
                Dialogs.buttonRow(cancelButton, saveButton));

        cancelButton.setOnAction(event -> cancel());
        saveButton.setOnAction(event -> confirm());
        nameField.setOnAction(event -> confirm());
        heightField.setOnAction(event -> confirm());
        nameField.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ENTER) {
                confirm();
                event.consume();
            }
        });
    }

    public void setOnSave(SaveHandler handler) {
        this.onSave = handler == null ? (index, preset) -> { } : handler;
    }

    public void setState(AppState state) {
        this.state = state;
    }

    /** Asked each time the dialog opens, to gray out the keywords while Voice Command is off. */
    public void setVoiceCommandOn(BooleanSupplier on) {
        this.voiceCommandOn = on == null ? () -> true : on;
    }

    /** Opens the dialog for one slot, blank, with the default 12-inch cube filled in. */
    public void open(int slot) {
        this.slot = slot;
        String unit = state.metricMode ? "cm" : "in";
        widthLabel.setText("Width (" + unit + "):");
        lengthLabel.setText("Length (" + unit + "):");
        heightLabel.setText("Height (" + unit + "):");

        title.setText("Save Preset");
        nameField.clear();
        keywordsField.clear();
        boolean listening = voiceCommandOn.getAsBoolean();
        keywordsLabel.setDisable(!listening);
        keywordsField.setDisable(!listening);
        keywordsNote.setVisible(!listening);
        keywordsNote.setManaged(!listening);
        double def = Units.round3(state.metricMode
                ? Units.inToCm(Item.DEFAULT_DIMENSION_IN) : Item.DEFAULT_DIMENSION_IN);
        widthField.setValue(def);
        lengthField.setValue(def);
        heightField.setValue(def);

        show();
    }

    /** Opens the dialog on a filled slot, to change its name, sizes or keywords. */
    public void edit(int slot, Preset preset) {
        open(slot);
        title.setText("Edit Preset");
        nameField.setText(preset.name);
        keywordsField.setText(String.join(", ", preset.keywords));
        widthField.setValue(displayed(preset.w_in));
        lengthField.setValue(displayed(preset.l_in));
        heightField.setValue(displayed(preset.h_in));
    }

    private double displayed(double inches) {
        return Units.round3(state.metricMode ? Units.inToCm(inches) : inches);
    }

    @Override
    protected void onShown() {
        Platform.runLater(nameField::requestFocus);
    }

    @Override
    protected void cancel() {
        slot = -1;
        hide();
    }

    private void confirm() {
        if (slot < 0) {
            return;
        }
        int target = slot;
        slot = -1;
        hide();

        String name = nameField.getText() == null ? "" : nameField.getText().trim();
        if (name.isEmpty()) {
            name = FALLBACK_NAME;
        }
        double w = widthField.value().orElse(Item.DEFAULT_DIMENSION_IN);
        double l = lengthField.value().orElse(Item.DEFAULT_DIMENSION_IN);
        double h = heightField.value().orElse(Item.DEFAULT_DIMENSION_IN);

        Preset preset = new Preset(name,
                Units.dimensionInputToInches(w, state.metricMode),
                Units.dimensionInputToInches(l, state.metricMode),
                Units.dimensionInputToInches(h, state.metricMode));
        preset.keywords.addAll(Preset.keywordsFrom(keywordsField.getText()));
        onSave.save(target, preset);
    }

    // ------------------------------------------------------------- for tests

    public TextField nameField() {
        return nameField;
    }

    public TextField keywordsField() {
        return keywordsField;
    }

    public Label keywordsNote() {
        return keywordsNote;
    }

    public String title() {
        return title.getText();
    }

    public NumberField widthField() {
        return widthField;
    }

    public NumberField lengthField() {
        return lengthField;
    }

    public NumberField heightField() {
        return heightField;
    }

    public Button saveButton() {
        return saveButton;
    }
}
