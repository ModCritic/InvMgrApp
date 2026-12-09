package com.modcritic.invmgr.ui;

import com.modcritic.invmgr.model.AppState;
import com.modcritic.invmgr.model.Item;
import com.modcritic.invmgr.model.Preset;
import com.modcritic.invmgr.model.Units;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;

/**
 * The dialog for putting a new box in the room.
 *
 * <p>Name, three measurements, an optional ID of your own, and a row of preset shortcuts along
 * the top.
 *
 * <p>Two behaviors that look like oversights and are not:
 *
 * <ul>
 *   <li><b>Only the name is cleared when it opens.</b> The measurements stay as you last left
 *       them, which is the whole point; someone unpacking a shelf of identical boxes types the
 *       size once and then just the names.
 *   <li><b>The measurements are not converted when you switch units.</b> A field showing 12 in
 *       imperial still shows 12 after switching to metric, and now means 12 cm. This is exactly
 *       what the original does, and it follows from the first behavior: the number is a
 *       remembered <em>entry</em>, not a stored measurement. Only the labels change.
 * </ul>
 */
public final class AddItemDialog extends ModalDialog {

    /** Told what to add. Every value is already in the units the app stores. */
    @FunctionalInterface
    public interface AddHandler {
        void add(double w_in, double l_in, double h_in, String name, String customId);
    }

    private AppState state;

    private final NameField nameField = new NameField(TouchType.dialogFont());
    private final NumberField widthField = NumberField.dialogField();
    private final NumberField lengthField = NumberField.dialogField();
    private final NumberField heightField = NumberField.dialogField();
    private final TextField idField =
            Dialogs.textInput(TouchType.idInputWidth(), TouchType.idInputFont(),
                    Item.MAX_CUSTOM_ID_LENGTH);

    private final Label widthLabel = Dialogs.fieldLabel("Width (in):");
    private final Label lengthLabel = Dialogs.fieldLabel("Length (in):");
    private final Label heightLabel = Dialogs.fieldLabel("Height (in):");

    private final PresetSlots presets;
    private final Button confirmButton = Dialogs.button("Confirm", Dialogs.ButtonKind.CONFIRM);
    private final Button cancelButton = Dialogs.button("Cancel", Dialogs.ButtonKind.PLAIN);

    private AddHandler onAdd = (w, l, h, name, id) -> { };

    /** Above the title while Voice Command is listening; hidden, and taking no room, otherwise. */
    private final ListeningBars listeningBars = new ListeningBars();
    private Runnable onClosed = () -> { };

    public AddItemDialog(Overlays host, AppState state) {
        super(host);
        this.state = state;
        this.presets = new PresetSlots(state);

        widthField.setValue(Item.DEFAULT_DIMENSION_IN);
        lengthField.setValue(Item.DEFAULT_DIMENSION_IN);
        heightField.setValue(Item.DEFAULT_DIMENSION_IN);

        VBox.setMargin(listeningBars, new Insets(0, 0, Tokens.DIALOG_TITLE_MARGIN_BOTTOM, 0));
        content().getChildren().addAll(
                listeningBars,
                titleRow(),
                Dialogs.topAlignedRow(Dialogs.fieldLabel("Name:"), nameField),
                Dialogs.row(widthLabel, widthField),
                Dialogs.row(lengthLabel, lengthField),
                Dialogs.row(heightLabel, heightField),
                Dialogs.buttonRow(Dialogs.idField(idField), cancelButton, confirmButton));

        cancelButton.setOnAction(event -> cancel());
        confirmButton.setOnAction(event -> confirm());

        presets.setOnApply(this::applyPreset);

        // Enter moves on rather than submitting, because the name is the first thing you type
        // and almost never the last.
        //
        // Tab moves on too. A JavaFX TextArea treats Tab as text and indents with it, but the
        // original's Name box is an HTML <textarea>, and in a browser Tab has always moved to the
        // next control there, so leaving JavaFX's behavior in place is the divergence, not
        // changing it. Shift+Tab is consumed as well: the Name box is the first field, so there
        // is nothing before it to move to, and inserting whitespace into a name is never what
        // was meant.
        nameField.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ENTER
                    || (event.getCode() == KeyCode.TAB && !event.isShiftDown())) {
                widthField.textField().requestFocus();
                // On a phone the Name box going out of focus put the keyboard away, so Width had
                // the focus and nothing to type with. Found 2026-10-01.
                AndroidBridge.keepTheKeyboardUp();
                event.consume();
            } else if (event.getCode() == KeyCode.TAB) {
                event.consume();
            }
        });
        heightField.setOnAction(event -> confirm());
    }

    // ------------------------------------------------------------------ wiring

    public void setOnAdd(AddHandler handler) {
        this.onAdd = handler == null ? (w, l, h, name, id) -> { } : handler;
    }

    /** Passed straight through to the preset row: which slot wants defining. */
    public void setOnDefinePreset(java.util.function.IntConsumer handler) {
        presets.setOnDefine(handler);
    }

    /** Passed straight through to the preset row: which filled slot wants changing. */
    public void setOnEditPreset(java.util.function.BiConsumer<Integer, com.modcritic.invmgr.model.Preset> handler) {
        presets.setOnEdit(handler);
    }

    public void setOnStatus(java.util.function.Consumer<String> handler) {
        presets.setOnStatus(handler);
    }

    /** Told every time the dialog closes, however it closed: Confirm, Cancel or Escape. */
    public void setOnClosed(Runnable handler) {
        this.onClosed = handler == null ? () -> { } : handler;
    }

    public void setState(AppState state) {
        this.state = state;
        presets.setState(state);
        refreshUnitLabels();
    }

    /** Redraws the preset slots; call after one is saved or deleted elsewhere. */
    public void refreshPresets() {
        presets.rebuild();
    }

    /**
     * Re-labels the three measurement rows for the current unit.
     *
     * <p>Only the labels. See the class comment for why the numbers deliberately stay put.
     */
    public void refreshUnitLabels() {
        String unit = state.metricMode ? "cm" : "in";
        widthLabel.setText("Width (" + unit + "):");
        lengthLabel.setText("Length (" + unit + "):");
        heightLabel.setText("Height (" + unit + "):");
    }

    // ---------------------------------------------------------------- building

    /**
     * The heading, which is also the preset row.
     *
     * <p>It scrolls sideways, because presets can be added without limit and the dialog must
     * not grow wider than the window to accommodate forty of them.
     */
    private VBox titleRow() {
        // Both colors are set as an INLINE STYLE, not with setTextFill, and it matters.
        //
        // These two labels sit inside the title ScrollPane, which needs an inline
        // "-fx-background: transparent" to stop JavaFX painting a pale box behind the preset
        // row. JavaFX's default stylesheet then says a label's color is
        // "-fx-text-background-color", which is a ladder() computed FROM that background, so
        // the value it produces carries the INLINE origin of the style it was derived from.
        // Inline beats a value set from code, so setTextFill() here was silently discarded and
        // both labels rendered pure white: "| Presets:" measured #E6E6E6 against the #777 it
        // should be. Setting the color inline as well puts it at the same precedence, and it
        // wins because it names the property directly.
        Label heading = new Label("Add Item");
        heading.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.dialogTitleFont()));
        heading.setStyle("-fx-text-fill: " + Tokens.hex(Tokens.TEXT_INPUT) + ";");

        Label presetsLabel = new Label("| Presets:");
        presetsLabel.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.dialogTitleFont()));
        presetsLabel.setStyle("-fx-text-fill: " + Tokens.hex(Tokens.TEXT_PRESET_LABEL) + ";");

        ScrollPane scroller = presets.inStrip(heading, presetsLabel);

        // The underline and the space beneath it belong to the row as a whole, so they go on a
        // wrapper rather than on the scroller; a border on the scroller would scroll with it.
        VBox row = new VBox(scroller);
        row.setPadding(new Insets(0, 0, Tokens.DIALOG_TITLE_ROW_PADDING_BOTTOM, 0));
        Dialogs.headingUnderline(row);
        VBox.setMargin(row, new Insets(0, 0, Tokens.DIALOG_TITLE_MARGIN_BOTTOM, 0));
        return row;
    }

    // --------------------------------------------------------------- behavior

    /** Opens the dialog, clearing the name and nothing else. */
    @Override
    public void show() {
        presets.rebuild();
        nameField.clear();
        nameField.resizeToFit();
        refreshUnitLabels();
        presets.rebuild();
        super.show();
    }

    @Override
    protected void onShown() {
        // Not the Name box while listening: on a phone it raises the keyboard over half the screen,
        // and the person is talking, not typing. The focus still has to be somewhere in the dialog,
        // because the dialog catches Escape, which is what the phone's Back key sends, on its way
        // to whatever has the focus; left in the room behind, Back did nothing and the microphone
        // ran on to its limit (found on the phone 2026-11-10). The listening lines take it: they
        // are in the dialog and are not a text box, so no keyboard comes up.
        if (listeningBars.isListening()) {
            Platform.runLater(listeningBars::requestFocus);
            return;
        }
        // Deferred: a control cannot take focus until it is actually part of a shown window,
        // and asking any earlier silently does nothing.
        Platform.runLater(nameField::requestFocus);
    }

    /** Opens the dialog for Voice Command: the same as {@link #show()}, with the bars moving. */
    public void showListening() {
        listeningBars.setListening(true);
        show();
    }

    /** The bars stop; the dialog stays open for the person to check it and press Confirm. */
    public void endListening() {
        listeningBars.setListening(false);
    }

    /** Fills the boxes from what Voice Command read, numbers in the units on screen. */
    public void fillFromVoice(String name, double width, double length, double height, String id) {
        nameField.setText(name);
        nameField.resizeToFit();
        widthField.setValue(width);
        lengthField.setValue(length);
        heightField.setValue(height);
        idField.setText(id);
    }

    /**
     * Puts everything that was heard in the Name box, for a sentence that ended without a name and
     * three numbers, so the words are there to fix rather than lost.
     */
    public void fillNameFromVoice(String heard) {
        nameField.setText(heard);
        nameField.resizeToFit();
    }

    @Override
    public void hide() {
        boolean wasShowing = isShowing();
        super.hide();
        if (wasShowing) {
            listeningBars.setListening(false);
            onClosed.run();
        }
    }

    private void applyPreset(Preset preset) {
        widthField.setValue(displayed(preset.w_in));
        lengthField.setValue(displayed(preset.l_in));
        heightField.setValue(displayed(preset.h_in));
    }

    /** A stored inches value as the dimension boxes should show it. */
    private double displayed(double inches) {
        return Units.round3(state.metricMode ? Units.inToCm(inches) : inches);
    }

    private void confirm() {
        // An unreadable box falls back to 12, the same default the original uses; refusing
        // to add anything because one field was empty would be worse than adding a 12-inch cube.
        double w = widthField.value().orElse(Item.DEFAULT_DIMENSION_IN);
        double l = lengthField.value().orElse(Item.DEFAULT_DIMENSION_IN);
        double h = heightField.value().orElse(Item.DEFAULT_DIMENSION_IN);

        hide();
        onAdd.add(Units.dimensionInputToInches(w, state.metricMode),
                Units.dimensionInputToInches(l, state.metricMode),
                Units.dimensionInputToInches(h, state.metricMode),
                nameField.getText(), idField.getText());
    }

    // ------------------------------------------------------------- for tests

    public ListeningBars listeningBars() {
        return listeningBars;
    }

    public NameField nameField() {
        return nameField;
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

    public TextField idField() {
        return idField;
    }

    public Button confirmButton() {
        return confirmButton;
    }

    public Button cancelButton() {
        return cancelButton;
    }

    public PresetSlots presetSlots() {
        return presets;
    }

    public Label widthLabel() {
        return widthLabel;
    }
}
