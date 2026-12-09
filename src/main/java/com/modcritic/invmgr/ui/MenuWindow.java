package com.modcritic.invmgr.ui;

import com.modcritic.invmgr.engine.Conform;
import com.modcritic.invmgr.model.AppState;
import com.modcritic.invmgr.model.Item;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;

/**
 * The window the Menu button opens: switches and pages that do not belong on the bar.
 *
 * <p>The first piece of interface the original (the single-file HTML app this one rewrites) never
 * had, so there is no reference screenshot for it. The user approved it as a mockup on 2026-09-24,
 * and every size here is in {@link Tokens} under "the Menu", built from the colors the rest of the
 * app already uses.
 *
 * <p>The entries: <b>Metric</b>, the Units button's job moved out of the bar, and <b>Theme</b>,
 * drawn gray with "coming soon" until themes exist to switch between. <b>Reset Room</b>, in the
 * red the app keeps for things that cannot be undone, hands over to {@link ResetRoomDialog}.
 * <b>About</b> opens the app's information pages. <b>Settings</b> holds Invert look and pan
 * and Voice Command, and on a phone the system bars too; until Voice Command came to the desktop on
 * 2026-11-11 it was shown only on a phone. <b>Feedback</b> was added on 2026-09-26. Only
 * entries that work are ever shown; see {@link TopBar}'s class comment on inert buttons.
 *
 * <h2>Pages</h2>
 *
 * <p>About opens a page inside this same square, and it has two of its own: Privacy policy and
 * Licenses. Licenses opens one page per license text, and one for the Java class library's list
 * of the smaller licenses it brings, whose entries open texts too. Settings is a page too. Each
 * page below the Menu has a {@code ‹} in its title row that goes back one page, and Escape, the
 * phone's Back and a tap outside the window do the same, which is what Back means everywhere else
 * on a phone. On the Menu itself they close the window. The {@code ×} closes it from any page, and
 * it always opens on the Menu.
 *
 * <h2>One box, the same width on every page</h2>
 *
 * <p>Later pages (Settings, About) replace what is in the window rather than opening a second window
 * on top. That is the user's rule, so that a translucent theme later can never show one window
 * through another.
 *
 * <p>The width never changes. On a desktop it is {@link Tokens#MENU_WINDOW_SIDE}, 334 px; on a phone
 * it is worked out from the screen by {@link #phoneSide}, which comes to the same 334 on the test
 * phone either way up. Most pages are that tall as well, a square. Two are taller, on the user's
 * word of 2026-11-21: the Menu itself, tall enough that all its entries show without scrolling,
 * and Settings, about 40 percent taller than the square. Neither grows past the screen; on a phone
 * on its side there is barely room for the square, so both scroll there as before. The window
 * stays centered, so its title row moves when the height does. See {@link #pageHeight}.
 *
 * <h2>Closing it</h2>
 *
 * <p>Four ways, and none of them loses anything, because the window holds no half-filled form: the
 * {@code ×} in the title row, and on the Menu itself a tap on the darkened room outside it, Escape,
 * and the phone's Back button, which {@code InvMgrActivity} already delivers as Escape.
 */
public final class MenuWindow extends ModalDialog {

    private final Overlays host;

    /** What the phone's own bars take right now. Read on every layout, because rotation moves them. */
    private final Supplier<SystemInsets> insets;

    private AppState state;

    private Runnable onMetric = () -> { };
    private Runnable onResetRoom = () -> { };
    private Consumer<String> onOpenLink = url -> { };
    private Consumer<Boolean> onHideSystemBars = hidden -> { };
    private Consumer<Boolean> onVoiceCommand = on -> { };
    private Consumer<Boolean> onInvertLookAndPan = on -> { };
    private Consumer<String> onFeedbackByEmail = message -> { };
    private Consumer<String> onFeedbackByIssue = message -> { };

    /** Whether the bars are hidden now, as the app last said. The toggle shows this. */
    private boolean barsHidden;

    /** Whether Voice Command is on, as the app last said. */
    private boolean voiceOn;

    /** Whether a drag in the 3D view pulls the room along, as the app last said. On by default. */
    private boolean lookInverted = true;

    /**
     * Whether this device has a touchscreen, as far as the app can tell: always on a phone, and on a
     * desktop once a touch has arrived. Without one the Invert look and pan switch is grayed out.
     */
    private boolean touchscreenFound;

    /** Which page the square is showing. Each page below MENU goes back to the one it came from. */
    enum Page {
        MENU("Menu", null),
        SETTINGS("Settings", MENU),
        FEEDBACK_NOTICE("Feedback", MENU),
        FEEDBACK("Feedback", MENU),
        ABOUT("About", MENU),
        PRIVACY("Privacy policy", ABOUT),
        LICENSES("Licenses", ABOUT),
        /** A group of license texts. Its title is the group's own, kept in {@code groupTitle}. */
        LICENSE_GROUP(null, LICENSES),
        /**
         * One license text, titled with its name. It goes back to whichever page opened it,
         * Licenses or a group, which {@code textParent} remembers.
         */
        LICENSE_TEXT(null, LICENSES);

        final String title;
        final Page parent;

        Page(String title, Page parent) {
            this.title = title;
            this.parent = parent;
        }
    }

    private Page page = Page.MENU;

    private final Button close = titleButton("×");
    private final Button back = titleButton("‹");
    private final Label pageTitle = new Label();

    private final Button metric;
    private final HBox theme;
    private final Button about;
    private final Button resetRoom;

    private final Button feedback;
    private final Button feedbackOk = pageButton("OK", Dialogs.ButtonKind.CONFIRM);
    private final SkinnedTextArea feedbackText = new SkinnedTextArea();
    private final Button byEmail = pageButton("Email", Dialogs.ButtonKind.CONFIRM);
    private final Button byIssue = pageButton("GitHub", Dialogs.ButtonKind.CONFIRM);
    /** What happened to the last message: handed to which app, or why not. */
    private final Label feedbackResult = new Label();

    private final Button settingsEntry;
    private final Button hideBars = toggleButton();
    private final Button voiceCommand = toggleButton();
    private final Button invertLookAndPan = toggleButton();
    private final Label invertName = new Label("Invert look and pan");
    /** Under the switch while it is grayed out, saying why; empty, and so hidden, otherwise. */
    private final Label invertMessage = new Label();
    /** Why Voice Command could not be switched on, when it could not. Empty otherwise. */
    private final Label voiceMessage = new Label();
    /**
     * The desktop's microphone for Voice Command: "System default" and then every input device
     * that can record, asked afresh each time Settings opens, since a headset can come and go. Its
     * items are Java Sound's names, which are what Settings saves; each is shown by its label.
     */
    private final ComboBox<String> voiceInput = new ComboBox<>();
    /** The heading above it, which says when the list is still being looked up. */
    private final Label voiceInputHeading = new Label(INPUT_HEADING);
    private Supplier<CompletableFuture<List<DesktopMicrophone.Input>>> inputDevices =
            () -> CompletableFuture.completedFuture(List.of());
    /** The devices the last lookup found, shown at once while the next one runs; null before the first. */
    private List<DesktopMicrophone.Input> knownInputs;
    /** What each device in the dropdown is shown as, by its name. */
    private final Map<String, String> inputLabels = new LinkedHashMap<>();
    private Consumer<String> onVoiceInput = name -> { };
    /** The input device chosen, by name; blank for the system's default. */
    private String voiceInputName = "";

    /**
     * Settings' "How conformable should items be?": one choice per entry of
     * {@link AppState#CONFORM_TOLERANCES_IN}, in its order. A room setting, kept in the room file.
     */
    private final ComboBox<String> conformChoice = new ComboBox<>();
    /** "Only items with this in the ID become conformable:", grayed out while the choice is Not. */
    private final TextField conformIdField =
            Dialogs.textInput(0, TouchType.menuFont(), Item.MAX_CUSTOM_ID_LENGTH);
    private Runnable onConformChanged = () -> { };
    /** True while the two are being set from the room, so that does not count as a change. */
    private boolean showingConform;

    private final Button sourceCode;
    private final Button privacy;
    private final Button licenses;
    /** The Licenses page's link to this version's source. */
    private final Button releaseSource;
    /** Every license entry built so far, by its title, for the tests to press. */
    private final Map<String, Button> licenseEntries = new LinkedHashMap<>();

    /** Each page's body, built once. Privacy's words arrive from the app; see setPrivacyPolicy. */
    private final Node menuBody;
    private final Node aboutBody;
    private final VBox privacyText = new VBox(Tokens.MENU_ENTRY_GAP);
    private final Node privacyBody;
    private final Node licensesBody;
    /** The open group's and the open text's pages, built when they are opened. */
    private Node groupBody;
    private Node textBody;
    private String groupTitle;
    private String textTitle;
    private Page textParent = Page.LICENSES;
    private final Node settingsBody;
    private final Node feedbackNoticeBody;
    private final Node feedbackBody;

    /** The Menu page's entries, whose height decides how tall that page has to be. */
    private final VBox menuEntries;

    /** The label on the right of the Metric entry, which reads "on" or "off". */
    private final Label metricState = rightLabel("", TouchType.menuFont());

    public MenuWindow(Overlays host, AppState state, Supplier<SystemInsets> insets) {
        super(host);
        this.host = host;
        this.state = state;
        this.insets = insets;

        VBox box = content();
        box.setPadding(new Insets(TouchType.menuPadding()));

        close.setOnAction(event -> hide());
        back.setOnAction(event -> goBack());
        pageTitle.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuTitleFont()));
        textColor(pageTitle, Tokens.TEXT_INPUT);

        metric = entry("Metric", metricState);
        metric.setOnAction(event -> {
            onMetric.run();
            refresh();
        });
        if (!Device.isTouch()) {
            // Lifted under the pointer while off, like the bar's toggles; on, its green stays.
            metric.setOnMouseEntered(event -> styleMetric(true));
            metric.setOnMouseExited(event -> styleMetric(false));
        }
        theme = inertEntry("Theme", "coming soon");

        about = plainEntry("About", "›");
        about.setOnAction(event -> showPage(Page.ABOUT));

        // Last, where the spec lists it, and red. It closes this window before handing over, so
        // the Reset Room window replaces the Menu rather than opening on top of it.
        resetRoom = entry("Reset Room", rightLabel("", TouchType.menuFont()));
        styleEntry(resetRoom, Tokens.BUTTON_DANGER_BG, Tokens.BUTTON_DANGER_BORDER,
                Tokens.TEXT_PRIMARY);
        if (!Device.isTouch()) {
            // The original's red under the pointer for a button that deletes (.danger:hover).
            resetRoom.setOnMouseEntered(event -> styleEntry(resetRoom, Tokens.BUTTON_DANGER_BG_HOVER,
                    Tokens.BUTTON_DANGER_BORDER, Tokens.TEXT_PRIMARY));
            resetRoom.setOnMouseExited(event -> styleEntry(resetRoom, Tokens.BUTTON_DANGER_BG,
                    Tokens.BUTTON_DANGER_BORDER, Tokens.TEXT_PRIMARY));
        }
        resetRoom.setOnAction(event -> {
            hide();
            onResetRoom.run();
        });

        VBox entries = new VBox(Tokens.MENU_ENTRY_GAP, metric, theme);
        settingsEntry = plainEntry("Settings", "›");
        settingsEntry.setOnAction(event -> showPage(Page.SETTINGS));
        entries.getChildren().add(settingsEntry);
        feedback = plainEntry("Feedback", "›");
        feedback.setOnAction(event -> showPage(Page.FEEDBACK_NOTICE));
        entries.getChildren().addAll(feedback, about, resetRoom);
        // Six entries on a phone no longer fit the 334 px square, which five filled to within a
        // pixel. The user decided on 2026-09-25 that the page then scrolls WITH A VISIBLE
        // SCROLLBAR, which on a phone is ScrollHint's, since JavaFX draws none there until a
        // finger is already scrolling.
        menuBody = scrolling(Tokens.MENU_ENTRY_GAP, entries.getChildren().toArray(Node[]::new));
        // scrolling moves the entries into a column of its own, inside the scroll pane.
        menuEntries = (VBox) metric.getParent();

        feedbackOk.setOnAction(event -> showPage(Page.FEEDBACK));
        feedbackNoticeBody = scrolling(Tokens.MENU_PROSE_GAP,
                prose(FEEDBACK_NOTICE, Tokens.TEXT_DIALOG_LABEL),
                prose(FEEDBACK_ROUTES, Tokens.TEXT_DIALOG_LABEL), Dialogs.buttonRow(feedbackOk));

        feedbackText.setWrapText(true);
        feedbackText.setPrefRowCount(4);
        feedbackText.setPromptText("What would you like to say?");
        feedbackText.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuPageProseFont()));
        feedbackText.setStyle("-fx-control-inner-background: " + Tokens.hex(Tokens.DIALOG_INPUT_BG)
                + "; -fx-text-fill: " + Tokens.hex(Tokens.TEXT_INPUT) + ";"
                + "-fx-prompt-text-fill: "
                + Tokens.hex(Tokens.placeholderOver(Tokens.DIALOG_INPUT_BG)) + ";"
                + "-fx-background-color: " + Tokens.hex(Tokens.CONTROL_BORDER) + ", "
                + Tokens.hex(Tokens.DIALOG_INPUT_BG) + ";"
                + "-fx-background-insets: 0, 1; -fx-background-radius: 0;");
        Dialogs.limitLength(feedbackText, AppInfo.FEEDBACK_MAX_LENGTH);
        // Past four lines the box scrolls its own text. That scroll pane stops at its ends rather
        // than stretching past them, and coasts after a flick, like the page around it (the
        // user's rules, 2026-09-26 and 2026-10-31).
        feedbackText.onScrollPane(inside -> {
            ScrollEnds.install(inside);
            ListCoast.install(inside);
        });
        byEmail.setOnAction(event -> sendFeedback(onFeedbackByEmail, message -> true,
                "Opened in your mail app. Send it from there."));
        byIssue.setOnAction(event -> sendFeedback(onFeedbackByIssue, AppInfo::fitsInIssueUrl,
                "Opened in your browser. Post it from there; GitHub needs you signed in."));
        feedbackResult.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuPageProseFont()));
        feedbackResult.setWrapText(true);
        textColor(feedbackResult, Tokens.TEXT_ID_LABEL);
        // The box, the buttons and nothing between them. Where each button goes is said on the
        // warning page instead: under the box it pushed the buttons 16 px below the fold on a
        // phone (TouchLayoutTest.theFeedbackPageOnAPhone).
        feedbackBody = scrolling(Tokens.MENU_PROSE_GAP, feedbackText,
                Dialogs.buttonRow(byIssue, byEmail), feedbackResult);

        hideBars.setOnAction(event -> onHideSystemBars.accept(!barsHidden));
        HBox hideBarsRow = switchRow(new Label("Hide system bars"), hideBars);
        invertLookAndPan.setOnAction(event -> onInvertLookAndPan.accept(!lookInverted));
        HBox invertRow = switchRow(invertName, invertLookAndPan);
        Label invertNote = prose(INVERT_NOTE, Tokens.TEXT_ID_LABEL);
        invertMessage.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuPageProseFont()));
        invertMessage.setWrapText(true);
        textColor(invertMessage, Tokens.TEXT_PRIMARY);
        invertMessage.managedProperty().bind(invertMessage.textProperty().isNotEmpty());
        invertMessage.visibleProperty().bind(invertMessage.textProperty().isNotEmpty());
        voiceCommand.setOnAction(event -> onVoiceCommand.accept(!voiceOn));
        HBox voiceRow = switchRow(new Label("Voice Command"), voiceCommand);
        voiceMessage.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuPageProseFont()));
        voiceMessage.setWrapText(true);
        textColor(voiceMessage, Tokens.TEXT_PRIMARY);
        voiceMessage.managedProperty().bind(voiceMessage.textProperty().isNotEmpty());
        voiceMessage.visibleProperty().bind(voiceMessage.textProperty().isNotEmpty());
        Node conformGroup = conformGroup();
        Label conformNote = prose(CONFORM_NOTE, Tokens.TEXT_ID_LABEL);
        if (Device.isAndroid()) {
            settingsBody = scrolling(Tokens.MENU_PROSE_GAP, hideBarsRow, prose(HIDE_BARS_NOTE,
                    Tokens.TEXT_ID_LABEL), invertRow, invertMessage, invertNote, voiceRow, voiceMessage,
                    prose(VOICE_NOTE, Tokens.TEXT_ID_LABEL), conformGroup, conformNote);
        } else {
            // A desktop has no system bars to hide, and picks its microphone here instead.
            voiceInputHeading.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuFont()));
            textColor(voiceInputHeading, Tokens.TEXT_DIALOG_LABEL);
            voiceInput.getStyleClass().add("voice-input");
            voiceInput.setMaxWidth(Double.MAX_VALUE);
            voiceInput.setCellFactory(list -> inputCell(inputLabels));
            SteadyTapCells.install(voiceInput);
            voiceInput.setButtonCell(inputCell(inputLabels));
            pinHeight(voiceInput, TouchType.menuEntryHeight());
            voiceInput.setOnAction(event -> {
                String chosen = voiceInput.getValue();
                if (chosen == null) {
                    return;
                }
                voiceInputName = SYSTEM_DEFAULT.equals(chosen) ? "" : chosen;
                onVoiceInput.accept(voiceInputName);
            });
            inputDevices = DesktopMicrophone::lookUp;
            // Where a phone has the bars, a desktop starts with the switch a touchscreen needs.
            settingsBody = scrolling(Tokens.MENU_PROSE_GAP, invertRow, invertMessage, invertNote,
                    voiceRow, voiceMessage, new VBox(Tokens.MENU_ENTRY_GAP, voiceInputHeading, voiceInput),
                    prose(VOICE_NOTE_DESKTOP, Tokens.TEXT_ID_LABEL), conformGroup, conformNote);
        }
        refreshHideBars();
        refreshVoiceCommand();
        refreshInvertLookAndPan();
        showConform();

        sourceCode = linkEntry("Source code", AppInfo.RELEASE_URL);
        privacy = plainEntry("Privacy policy", "›");
        privacy.setOnAction(event -> showPage(Page.PRIVACY));
        licenses = plainEntry("Licenses", "›");
        licenses.setOnAction(event -> showPage(Page.LICENSES));

        Label version = new Label("InvMgr " + AppInfo.VERSION);
        version.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuFont()));
        textColor(version, Tokens.TEXT_INPUT);
        Label description = prose(AppInfo.DESCRIPTION, Tokens.TEXT_ID_LABEL);
        aboutBody = scrolling(Tokens.MENU_ABOUT_GAP, version, description,
                new VBox(Tokens.MENU_ENTRY_GAP, sourceCode, privacy, licenses));

        privacyBody = scrolling(Tokens.MENU_PROSE_GAP, privacyText);

        // The Licenses page: what its index says above the list, then the list. The source link
        // and the written offer under it are what the GPL asks of an app handed out where its
        // source is not, which is how the Play Store hands it out.
        LicenseNotices notices = LicenseNotices.load(Device.isAndroid(), AppInfo.VERSION);
        List<Node> licensesPage = new ArrayList<>();
        Button source = null;
        for (LicenseNotices.Block block : notices.blocks()) {
            switch (block.kind()) {
                case PARAGRAPH, CREDIT -> licensesPage.add(prose(block.text(), Tokens.TEXT_DIALOG_LABEL));
                case NOTE -> licensesPage.add(prose(block.text(), Tokens.TEXT_ID_LABEL));
                case SOURCE -> {
                    source = linkEntry(block.text(), AppInfo.RELEASE_URL);
                    licensesPage.add(source);
                }
            }
        }
        releaseSource = source;
        VBox licenseList = new VBox(Tokens.MENU_ENTRY_GAP);
        for (LicenseNotices.Entry entry : notices.entries()) {
            licenseList.getChildren().add(licenseEntry(entry, Page.LICENSES));
        }
        licensesPage.add(licenseList);
        licensesBody = scrolling(Tokens.MENU_PROSE_GAP, licensesPage.toArray(Node[]::new));

        refresh();
        showPage(Page.MENU);
    }

    /** What the Metric entry does. The app points it at {@link TopBar#toggleMetric}. */
    public void setOnMetric(Runnable handler) {
        this.onMetric = handler == null ? () -> { } : handler;
    }

    /** What the Reset Room entry opens. The app points it at {@link ResetRoomDialog#open}. */
    public void setOnResetRoom(Runnable handler) {
        this.onResetRoom = handler == null ? () -> { } : handler;
    }

    /**
     * What the Source code entry does with its address. The app opens it in a browser: an Android
     * intent on a phone, {@code HostServices.showDocument} on a desktop. This app never fetches it
     * itself.
     */
    public void setOnOpenLink(Consumer<String> handler) {
        this.onOpenLink = handler == null ? url -> { } : handler;
    }

    /**
     * What the Hide system bars toggle does. The app points it at its own setting, which hides
     * or shows the bars, saves the choice, and then tells this window through
     * {@link #setHideSystemBars}.
     */
    public void setOnHideSystemBars(Consumer<Boolean> handler) {
        this.onHideSystemBars = handler == null ? hidden -> { } : handler;
    }

    /** Shows whether the bars are hidden now. */
    public void setHideSystemBars(boolean hidden) {
        this.barsHidden = hidden;
        refreshHideBars();
    }

    /**
     * What the Voice Command switch does. The app points it at its own setting, which asks Android
     * for the microphone when switching on, saves the choice, and then tells this window through
     * {@link #setVoiceCommand} and, when the microphone was refused, {@link #setVoiceCommandMessage}.
     */
    public void setOnVoiceCommand(Consumer<Boolean> handler) {
        this.onVoiceCommand = handler == null ? on -> { } : handler;
    }

    /** Shows whether Voice Command is on now. */
    public void setVoiceCommand(boolean on) {
        this.voiceOn = on;
        refreshVoiceCommand();
    }

    /**
     * What the Invert look and pan switch does. The app points it at its own setting, which hands
     * the choice to the 3D view, saves it, and then tells this window through
     * {@link #setInvertLookAndPan}.
     */
    public void setOnInvertLookAndPan(Consumer<Boolean> handler) {
        this.onInvertLookAndPan = handler == null ? on -> { } : handler;
    }

    /** Shows whether a drag in the 3D view pulls the room along now. */
    public void setInvertLookAndPan(boolean inverted) {
        this.lookInverted = inverted;
        refreshInvertLookAndPan();
    }

    /**
     * Grays out the Invert look and pan switch without a touchscreen, and brings it back once there
     * is one. The app says yes at once on a phone, and on a desktop when the first touch arrives.
     */
    public void setTouchscreenFound(boolean found) {
        this.touchscreenFound = found;
        refreshInvertLookAndPan();
    }

    /**
     * What choosing a microphone does: the app saves the name, blank for the system's default. A
     * desktop's Settings only.
     */
    public void setOnVoiceInput(Consumer<String> handler) {
        this.onVoiceInput = handler == null ? name -> { } : handler;
    }

    /**
     * Which microphone is chosen, by name; blank for the system's default. Shown when Settings
     * next opens: building the list asks the sound system for every device, which nothing should
     * do at every launch when Voice Command may be off.
     */
    public void setVoiceInput(String name) {
        voiceInputName = name == null ? "" : name;
        if (page == Page.SETTINGS) {
            refillVoiceInput();
        }
    }

    /** Where the list of microphones comes from; the tests stand in for the computer's. */
    void setInputDevices(Supplier<CompletableFuture<List<DesktopMicrophone.Input>>> devices) {
        this.inputDevices = devices;
        if (page == Page.SETTINGS) {
            refillVoiceInput();
        }
    }

    /** The microphone dropdown's heading, and the same while the first lookup is under way. */
    static final String INPUT_HEADING = "Microphone";
    static final String INPUT_HEADING_LOOKING = "Microphone (looking...)";

    /**
     * Fills the microphone dropdown with what the last lookup found, at once, and asks for a fresh
     * list, which replaces it when it comes. The lookup runs off the app's thread, since on some
     * computers it takes half a minute; before the first one ends the heading says it is looking.
     */
    private void refillVoiceInput() {
        if (Device.isAndroid()) {
            return;
        }
        fillVoiceInput();
        if (knownInputs == null) {
            voiceInputHeading.setText(INPUT_HEADING_LOOKING);
        }
        inputDevices.get().whenComplete((inputs, error) -> Platform.runLater(() -> {
            if (error != null) {
                System.err.println("InvMgr: looking for microphones failed: " + error);
            }
            knownInputs = error == null ? inputs : List.of();
            voiceInputHeading.setText(INPUT_HEADING);
            fillVoiceInput();
        }));
    }

    /**
     * Puts "System default" and the known microphones in the dropdown and selects the one chosen.
     * A microphone chosen earlier and now unplugged stays in the list and selected, shown by its
     * saved name, since it is still what is saved; Voice Command records from the default until it
     * is back.
     */
    private void fillVoiceInput() {
        inputLabels.clear();
        inputLabels.put(SYSTEM_DEFAULT, SYSTEM_DEFAULT);
        for (DesktopMicrophone.Input input : knownInputs == null ? List.<DesktopMicrophone.Input>of() : knownInputs) {
            inputLabels.put(input.name(), input.label());
        }
        List<String> names = new ArrayList<>(inputLabels.keySet());
        if (!voiceInputName.isEmpty() && !names.contains(voiceInputName)) {
            names.add(voiceInputName);
        }
        voiceInput.getItems().setAll(names);
        voiceInput.setValue(voiceInputName.isEmpty() ? SYSTEM_DEFAULT : voiceInputName);
    }

    /**
     * A line in the microphone dropdown, in the menu's own type, showing the device's label, or its
     * saved name when it is not plugged in. Colors are in canvas.css.
     */
    private static ListCell<String> inputCell(Map<String, String> labels) {
        ListCell<String> cell = new ListCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : labels.getOrDefault(item, item));
            }
        };
        cell.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuPageProseFont()));
        return cell;
    }

    /** A line under the switch saying why it did not switch on; empty hides it. */
    public void setVoiceCommandMessage(String message) {
        voiceMessage.setText(message == null ? "" : message);
    }

    /** What the Feedback entry says first, before the message box. */
    static final String FEEDBACK_NOTICE = "Sending feedback needs the internet. InvMgr never"
            + " goes online itself: it hands your message to your mail app or your browser, and"
            + " they send it.";

    /** On the warning page, under the warning: where each of the next page's buttons sends it. */
    static final String FEEDBACK_ROUTES = "Email opens your mail app, addressed to "
            + AppInfo.FEEDBACK_EMAIL + ". GitHub opens a public issue in your browser, and needs"
            + " a GitHub account.";

    /**
     * What the GitHub button says instead of opening an address GitHub would refuse. Only a message
     * full of characters outside plain ASCII gets here; see {@link AppInfo#ISSUE_URL_MAX}.
     */
    static final String TOO_LONG_FOR_GITHUB = "Too long for a GitHub link. Shorten it, or send it"
            + " by Email.";

    /** What Feedback's Email button does with the message. The app hands it to a mail app. */
    public void setOnFeedbackByEmail(Consumer<String> handler) {
        this.onFeedbackByEmail = handler == null ? message -> { } : handler;
    }

    /** What Feedback's GitHub button does with the message. The app opens a new issue with it. */
    public void setOnFeedbackByIssue(Consumer<String> handler) {
        this.onFeedbackByIssue = handler == null ? message -> { } : handler;
    }

    /**
     * The mockup's wording, with one change: it said "the top or bottom edge", and on its side
     * the phone's navigation bar is on the right, so it now names the edge the bar was on.
     */
    static final String HIDE_BARS_NOTE = "Hides the clock and battery bar and the navigation"
            + " bar. Swipe in from the edge a bar was on to see them for a moment.";

    /**
     * Under the Voice Command switch: how to use it, and where the sound goes. The user's wording,
     * 2026-11-11. "Is not saved" was checked against the code that day: the app keeps the
     * microphone's sound in memory only until the recognizer has it, and the recognizer's one
     * option for writing its input to a file is never set.
     */
    static final String VOICE_NOTE = "Triple-tapping on an empty part of the room starts listening"
            + " to add an item. Say the name, width, length, and height in that order, plus \"ID\""
            + " then its ID, if it has one. Audio recorded is only used within this app and goes"
            + " nowhere else, and is not saved.";

    /**
     * The same note on a desktop, where the microphone button beside Menu starts listening: the
     * user's wording of 2026-11-11 with its first sentence changed to match.
     */
    /** The heading above the conformable dropdown. The user's wording, 2026-11-21. */
    static final String CONFORM_HEADING = "How conformable should items be?";

    /** The heading above the ID box. The user's wording, 2026-11-21. */
    static final String CONFORM_ID_HEADING = "Only items with this in the ID become conformable:";

    /** The dropdown's choices, one per {@link AppState#CONFORM_TOLERANCES_IN} in its order. */
    static final List<String> CONFORM_CHOICES =
            List.of("Not", "Within 1/8\"", "Within 1/4\"", "Within 1/2\"");

    /** Under the two, the mockup's wording as the user corrected it on 2026-11-21. */
    static final String CONFORM_NOTE = "Items that press into each other by up to this much, side by"
            + " side, stay side by side instead of one climbing onto the other. Blank means every"
            + " item; anything typed means only items whose ID contains it.";

    static final String VOICE_NOTE_DESKTOP = "The microphone button beside Menu starts listening to"
            + " add an item. Say the name, width, length, and height in that order, plus \"ID\" then"
            + " its ID, if it has one. Audio recorded is only used within this app and goes nowhere"
            + " else, and is not saved.";

    /**
     * Under the Invert look and pan switch. The wording the user approved on the mockup,
     * 2026-11-21.
     */
    static final String INVERT_NOTE = "In the 3D view, a drag pulls the room along with your"
            + " finger: drag left and you turn right. Off, you turn and slide the way you drag."
            + " Pinch is the same either way.";

    /**
     * Above that note on a desktop that has sent no touch yet, while the switch is grayed out. "Yet",
     * because the first touch on the screen turns it on.
     */
    static final String NO_TOUCHSCREEN = "No touchscreen found yet.";

    /** What the microphone dropdown shows for the system's own default microphone. */
    static final String SYSTEM_DEFAULT = "System default";

    private void refreshVoiceCommand() {
        showSwitch(voiceCommand, voiceOn);
    }

    private void refreshHideBars() {
        showSwitch(hideBars, barsHidden);
    }

    /**
     * Shows the Invert look and pan switch: On or Off in the usual colors with a touchscreen, and
     * without one the same words in the gray of the Theme entry, which cannot be pressed.
     *
     * <p>Disabled rather than only drawn gray, so nothing can press it, and with JavaFX's own
     * dimming of a disabled control canceled by an inline {@code -fx-opacity}: it would otherwise
     * fade the gray to 40 percent, the smudge {@link #inertEntry} explains.
     */
    private void refreshInvertLookAndPan() {
        if (touchscreenFound) {
            showSwitch(invertLookAndPan, lookInverted);
            textColor(invertName, Tokens.TEXT_DIALOG_LABEL);
            invertMessage.setText("");
        } else {
            invertLookAndPan.setText(lookInverted ? "On" : "Off");
            styleButton(invertLookAndPan, Tokens.DIALOG_BG, Tokens.MENU_INERT_BORDER,
                    Tokens.MENU_INERT_TEXT, Tokens.MENU_ENTRY_PADDING_H);
            invertLookAndPan.setStyle(invertLookAndPan.getStyle() + "-fx-opacity: 1;");
            textColor(invertName, Tokens.MENU_INERT_TEXT);
            invertMessage.setText(NO_TOUCHSCREEN);
        }
        invertLookAndPan.setDisable(!touchscreenFound);
    }

    /**
     * A Settings switch's look: "On" in the Metric entry's green, or "Off" in the toggles' gray.
     */
    private static void showSwitch(Button button, boolean on) {
        button.setText(on ? "On" : "Off");
        if (on) {
            styleButton(button, Tokens.TOGGLE_METRIC_BG, Tokens.TOGGLE_METRIC_BORDER,
                    Tokens.TOGGLE_METRIC_TEXT, Tokens.MENU_ENTRY_PADDING_H);
        } else {
            styleButton(button, Tokens.BUTTON_TOGGLE_BG, Tokens.CONTROL_BORDER,
                    Tokens.TEXT_PRIMARY, Tokens.MENU_ENTRY_PADDING_H);
        }
    }

    /**
     * The privacy policy's paragraphs, from {@link AppInfo#privacyPolicy}. Handed in by the app,
     * which knows which platform this is and where the autosave lives.
     */
    public void setPrivacyPolicy(List<String> paragraphs) {
        privacyText.getChildren().setAll(paragraphs.stream()
                .map(line -> prose(line, Tokens.TEXT_DIALOG_LABEL)).toArray(Node[]::new));
    }

    /** Points the window at a freshly loaded room, whose metric switch may differ. */
    public void setState(AppState newState) {
        this.state = newState;
        refresh();
        showConform();
    }

    /**
     * What a change to how conformable items are does. The window has already written it into the
     * room; the app points this at restacking the room and redrawing it.
     */
    public void setOnConformChanged(Runnable handler) {
        this.onConformChanged = handler == null ? () -> { } : handler;
    }

    /** Sets the two conformable controls from the room, without that counting as a change. */
    private void showConform() {
        showingConform = true;
        int chosen = Math.max(0, AppState.CONFORM_TOLERANCES_IN.indexOf(state.conformTolerance_in));
        conformChoice.getSelectionModel().select(chosen);
        conformIdField.setText(state.conformIdFilter);
        conformIdField.setDisable(chosen == 0);
        showingConform = false;
    }

    /**
     * Yes, except on the Feedback page. A tap outside is the same as Back here ({@link #cancel}):
     * it closes the Menu, and on any other page goes back one. On the message page that would put
     * away a half-written message and the keyboard with it, so there a stray tap does nothing, for
     * the same reason the original's dialogs never close on one. The message is kept anyway, for
     * when the page is left some other way.
     */
    @Override
    protected boolean closesOnOutsideTap() {
        return page != Page.FEEDBACK;
    }

    /** Escape and the phone's Back: back one page, or closed from the Menu itself. */
    @Override
    protected void cancel() {
        if (page == Page.MENU) {
            hide();
        } else {
            goBack();
        }
    }

    @Override
    protected void onShown() {
        showPage(Page.MENU);
        relayout();
        refresh();
        // Focus inside the window, or Escape never reaches it. A key goes to the focused node and
        // travels up that node's own parents; the canvas behind is not inside this overlay, so
        // while it held focus the Escape filter was never on the route. Same for the phone's Back.
        content().requestFocus();
    }

    /**
     * Sizes the window for the page it shows and keeps it clear of the phone's bars.
     *
     * <p>Called on show, on every change of page, and again by the app on every rotation, because
     * turning the phone moves the navigation bar and changes the space the window is centered in.
     */
    public void relayout() {
        double side = side();
        SystemInsets now = Device.isTouch() ? insets.get() : SystemInsets.NONE;
        double room = Device.isTouch()
                ? host.getHeight() - now.top() - now.bottom()
                : host.getHeight() - 2 * Tokens.MENU_WINDOW_SIDE_MARGIN;
        double height = pageHeight(page, side, page == Page.MENU ? menuNeeds() : 0, room);
        VBox box = content();
        box.setMinSize(side, height);
        box.setPrefSize(side, height);
        box.setMaxSize(side, height);

        setSafeArea(new Insets(now.top(), now.right(), now.bottom(), now.left()));
    }

    /**
     * How tall the window is on this page: a square for most, and taller for the Menu and for
     * Settings, as far as the screen has room.
     *
     * <ul>
     *   <li><b>The Menu</b>: tall enough to show every entry without scrolling ({@code menuNeeds}),
     *       and never shorter than the square.
     *   <li><b>Settings</b>: {@link Tokens#MENU_SETTINGS_HEIGHT_SHARE} times the square, rounded to
     *       a whole pixel: 468 on the test phone and on a desktop.
     *   <li><b>Everything else</b>: the square.
     * </ul>
     *
     * <p>{@code room} is the height the screen has for it. Neither taller page grows past that, but
     * no page is ever shorter than the square, which is what every page was before and which
     * {@link #phoneSide} already fits to the screen. On the test phone on its side the room is 336,
     * so there the Menu and Settings come out 336 tall and scroll.
     *
     * <p>Pure, so the rule can be checked at any size without a window.
     */
    static double pageHeight(Page page, double side, double menuNeeds, double room) {
        double wanted = switch (page) {
            case MENU -> Math.ceil(menuNeeds);
            case SETTINGS -> Math.round(side * Tokens.MENU_SETTINGS_HEIGHT_SHARE);
            default -> side;
        };
        return Math.max(side, Math.min(wanted, Math.floor(room)));
    }

    /**
     * How tall the window has to be for the Menu page to show all its entries without scrolling:
     * the window's padding and border, the title row with its margin, the gap below it, and the
     * entries themselves. Measured off the nodes rather than added up from tokens, so an entry
     * added later is counted without anyone remembering to.
     *
     * <p>The title row is rebuilt on every page change, so its size is only known once CSS has
     * given its label and buttons their skins; {@code applyCss} does that now. Before the window is
     * in a scene it does nothing and the row measures 0, which only ever happens while the
     * constructor runs, before anything is on screen.
     */
    private double menuNeeds() {
        VBox box = content();
        box.applyCss();
        Node title = box.getChildren().get(0);
        Insets margin = VBox.getMargin(title);
        double titleMargin = margin == null ? 0 : margin.getTop() + margin.getBottom();
        return box.snappedTopInset() + box.snappedBottomInset() + title.prefHeight(-1) + titleMargin
                + box.getSpacing() + menuEntries.prefHeight(-1);
    }

    /** Redraws the Metric entry from the room's own switch. */
    public void refresh() {
        metricState.setText(state.metricMode ? "on" : "off");
        // Pressing it leaves the pointer on it, so switching it off shows it lifted at once.
        styleMetric(!Device.isTouch() && metric.isHover());
    }

    /**
     * The Metric entry's colors: its green while on, whatever the pointer does, as the bar's toggles
     * keep theirs; off, the toggles' gray, lifted to the hover gray under the pointer.
     */
    private void styleMetric(boolean hovered) {
        if (state.metricMode) {
            styleEntry(metric, Tokens.TOGGLE_METRIC_BG, Tokens.TOGGLE_METRIC_BORDER,
                    Tokens.TOGGLE_METRIC_TEXT);
        } else {
            styleEntry(metric, hovered ? Tokens.BUTTON_BG_HOVER : Tokens.BUTTON_TOGGLE_BG,
                    Tokens.CONTROL_BORDER, Tokens.TEXT_PRIMARY);
        }
    }

    /** How big the square is on this device, right now. */
    double side() {
        if (!Device.isTouch()) {
            return Tokens.MENU_WINDOW_SIDE;
        }
        return phoneSide(host.getWidth(), host.getHeight(), insets.get());
    }

    /**
     * The window's edge on a phone, from the screen's size and what its bars take.
     *
     * <p>The user's rule (2026-09-24) is half the height of the phone held upright, and the same
     * size turned on its side. Worked out in two halves, and the smallest number wins.
     *
     * <p><b>The same both ways up</b>: three limits that come out identical whichever way the phone
     * is held, because each reads the screen's long or short side rather than its current width or
     * height.
     *
     * <ul>
     *   <li><b>Half the upright height</b> between the status bar and the navigation bar. On the
     *       test phone that is (740 − 24 − 48) / 2 = 334.
     *   <li><b>The height left below the status bar on its side</b>, 360 − 24 = 336 on the test
     *       phone. A taller phone is why this limit exists: at 360 × 800 half the upright
     *       height is 364, which will not go sideways, so both come out at 336.
     *   <li><b>The upright width</b>, less {@link Tokens#MENU_WINDOW_SIDE_MARGIN} a side, so the
     *       window never touches the edges of a narrow phone. It matters with the bars hidden (the
     *       Settings option), where the first two limits are 370 and 360 and this one, 344,
     *       decides.
     * </ul>
     *
     * <p><b>On the glass right now</b>: the width and height the app actually has at this moment.
     * Neither bites on the test phone. They are here because the second limit above <b>assumes the
     * navigation bar moves to the side when the phone turns</b>, which it does on the test phone;
     * one that keeps the bar along the bottom has less height on its side than that limit thinks,
     * and these keep the window on the screen regardless.
     *
     * <p>Pure, and taking the insets as an argument, so the arithmetic can be checked at any screen
     * size without a phone or a window.
     */
    static double phoneSide(double width, double height, SystemInsets bars) {
        double longSide = Math.max(width, height);
        double shortSide = Math.min(width, height);
        double navigation = Math.max(bars.bottom(), Math.max(bars.left(), bars.right()));
        double margins = 2 * Tokens.MENU_WINDOW_SIDE_MARGIN;

        double halfUpright = (longSide - bars.top() - navigation) / 2;
        double sideways = shortSide - bars.top();
        double uprightWidth = shortSide - margins;
        double sameBothWays = Math.min(halfUpright, Math.min(sideways, uprightWidth));

        double widthNow = width - bars.left() - bars.right() - margins;
        double heightNow = height - bars.top() - bars.bottom();
        double onTheGlass = Math.min(widthNow, heightNow);

        return Math.floor(Math.min(sameBothWays, onTheGlass));
    }

    // -------------------------------------------------------------- building

    /**
     * Puts a page in the square, replacing whatever was there: a title row, then the page's body.
     *
     * <p>Replacing rather than stacking is the window's rule (see the class comment). The width stays
     * the same; the height is the new page's own, from {@link #pageHeight}.
     */
    private void showPage(Page next) {
        page = next;
        pageTitle.setText(switch (next) {
            case LICENSE_GROUP -> groupTitle;
            case LICENSE_TEXT -> textTitle;
            default -> next.title;
        });
        Node body = switch (next) {
            case MENU -> menuBody;
            case ABOUT -> aboutBody;
            case PRIVACY -> privacyBody;
            case LICENSES -> licensesBody;
            case LICENSE_GROUP -> groupBody;
            case LICENSE_TEXT -> textBody;
            case SETTINGS -> settingsBody;
            case FEEDBACK_NOTICE -> feedbackNoticeBody;
            case FEEDBACK -> feedbackBody;
        };
        content().getChildren().setAll(titleRow(next != Page.MENU), body);
        relayout();
        // ⚠ And focus back inside the window, every time. Swapping a page out removes whatever
        // had focus with it (the ‹ that was just pressed, or the entry), and JavaFX then hands
        // focus to something outside this window, where Escape and the phone's Back never reach
        // it. Found by MenuWindowAppTest.backGoesBackOnePage: the second Escape, back on the Menu,
        // did nothing.
        content().requestFocus();
        if (next == Page.SETTINGS) {
            // The microphones as they are now: one may have been plugged in since last time.
            refillVoiceInput();
        }
        if (next == Page.FEEDBACK) {
            // Straight to the box, so a desktop can type at once. A phone shows the caret and
            // waits for a tap before raising the keyboard: JavaFX's Android skin for a text area
            // raises it only on a click on a focused box (TextAreaSkinAndroid, read 2026-09-25),
            // the same as every other box in the app.
            //
            // The box sits inside a scroll pane, and a scroll pane puts its content into the scene
            // only once it has a skin; before that, asking for focus silently does nothing.
            // applyCss builds the skin now. Waiting a turn with runLater was tried first and is not
            // enough, because a queued task can run before the next layout pass:
            // MenuWindowAppTest.feedbackWarnsFirst caught focus still on the window, with the box
            // already in the scene by then.
            content().applyCss();
            feedbackText.requestFocus();
        }
    }

    /**
     * What the Feedback page's two buttons do: hand the message to the app's chosen route, and say
     * what happened.
     *
     * <p>"Opened in your mail app", not "sent": InvMgr hands the message over and never learns
     * whether it went, so the page says only that it was handed over. The message stays in the
     * box, so the other button still has it.
     *
     * <p>{@code fits} is the route's own limit, checked before anything leaves: the GitHub button
     * passes {@link AppInfo#fitsInIssueUrl}, and Email has none.
     */
    private void sendFeedback(Consumer<String> route, Predicate<String> fits, String handedOver) {
        String message = feedbackText.getText() == null ? "" : feedbackText.getText().strip();
        if (message.isEmpty()) {
            feedbackResult.setText("Write something first.");
            return;
        }
        if (!fits.test(message)) {
            feedbackResult.setText(TOO_LONG_FOR_GITHUB);
            return;
        }
        route.accept(message);
        feedbackResult.setText(handedOver);
    }

    private void goBack() {
        if (page == Page.LICENSE_TEXT) {
            showPage(textParent);
        } else if (page.parent != null) {
            showPage(page.parent);
        }
    }

    /**
     * An entry on the Licenses page or in a group: a text opens its page, a group its list.
     *
     * @param from the page the entry is on, which a text's {@code ‹} returns to
     */
    private Button licenseEntry(LicenseNotices.Entry entry, Page from) {
        Button button = plainEntry(entry.title(), "›");
        button.setOnAction(event -> {
            if (entry.isGroup()) {
                showGroup(entry);
            } else {
                showText(entry, from);
            }
        });
        licenseEntries.put(entry.title(), button);
        return button;
    }

    /** A group's page: what it is, then one entry per text in it. */
    private void showGroup(LicenseNotices.Entry group) {
        VBox items = new VBox(Tokens.MENU_ENTRY_GAP);
        for (LicenseNotices.Entry item : group.items()) {
            items.getChildren().add(licenseEntry(item, Page.LICENSE_GROUP));
        }
        groupBody = scrolling(Tokens.MENU_PROSE_GAP, prose(group.intro(), Tokens.TEXT_ID_LABEL), items);
        groupTitle = group.title();
        showPage(Page.LICENSE_GROUP);
    }

    /**
     * A license text's page: what uses it, in the dimmer gray, then the text a paragraph to a
     * label. Built when opened rather than up front, since nobody reads most of them and the
     * longest runs to 19 KB.
     */
    private void showText(LicenseNotices.Entry text, Page from) {
        List<Node> nodes = new ArrayList<>();
        if (text.usedBy() != null) {
            nodes.add(prose(text.usedBy(), Tokens.TEXT_ID_LABEL));
        }
        for (String paragraph : LicenseNotices.paragraphs(text.resource())) {
            nodes.add(prose(paragraph, Tokens.TEXT_DIALOG_LABEL));
        }
        textBody = scrolling(Tokens.MENU_PROSE_GAP, nodes.toArray(Node[]::new));
        textTitle = text.title();
        textParent = from;
        showPage(Page.LICENSE_TEXT);
    }

    /**
     * The page's heading, with {@code ‹} at the left below the Menu, the close button at the
     * right, and the dialogs' hairline under all of it.
     */
    private HBox titleRow(boolean withBack) {
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);

        HBox row = new HBox(Tokens.MENU_ENTRY_GAP);
        if (withBack) {
            row.getChildren().add(back);
        }
        row.getChildren().addAll(pageTitle, gap, close);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(0, 0, Tokens.DIALOG_TITLE_PADDING_BOTTOM, 0));
        Dialogs.headingUnderline(row);
        VBox.setMargin(row, new Insets(0, 0, Tokens.DIALOG_TITLE_MARGIN_BOTTOM, 0));
        return row;
    }

    /**
     * One entry: a full-width button with its name on the left and a note on the right.
     *
     * <p>The two labels are a single graphic stretched across the button. A {@code Button} lays its
     * graphic out at the graphic's own width, so the graphic's width is tied to the button's; the
     * gap in the middle then takes up the rest and pushes the note to the far end.
     */
    private static Button entry(String name, Label note) {
        Label left = new Label(name);
        left.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuFont()));

        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox inside = new HBox(left, gap, note);
        inside.setAlignment(Pos.CENTER_LEFT);

        Button button = new Button();
        button.setGraphic(inside);
        button.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        button.setAlignment(Pos.CENTER_LEFT);
        button.setMaxWidth(Double.MAX_VALUE);
        pinHeight(button, TouchType.menuEntryHeight());
        inside.prefWidthProperty().bind(button.widthProperty()
                .subtract(2 * Tokens.MENU_ENTRY_PADDING_H + 2));
        return button;
    }

    /**
     * An entry that opens something: plain gray, with a hover on a desktop.
     *
     * @param note the mark at the right-hand end, {@code ›} for a page and {@code ↗} for a link
     */
    private static Button plainEntry(String name, String note) {
        Button button = entry(name, rightLabel(note, TouchType.menuFont()));
        styleEntry(button, Tokens.BUTTON_BG, Tokens.CONTROL_BORDER, Tokens.TEXT_PRIMARY);
        if (!Device.isTouch()) {
            button.setOnMouseEntered(event -> styleEntry(button, Tokens.BUTTON_BG_HOVER,
                    Tokens.CONTROL_BORDER, Tokens.TEXT_PRIMARY));
            button.setOnMouseExited(event -> styleEntry(button, Tokens.BUTTON_BG,
                    Tokens.CONTROL_BORDER, Tokens.TEXT_PRIMARY));
        }
        return button;
    }

    /**
     * The Settings page's On/Off switch: as tall as an entry, as wide as its words, and the Metric
     * entry's green when on, the one color this window already uses for "switched on".
     */
    private static Button toggleButton() {
        Button button = new Button("Off");
        button.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuFont()));
        pinHeight(button, TouchType.menuEntryHeight());
        button.setMinWidth(Region.USE_PREF_SIZE);
        return button;
    }

    /**
     * A Settings row: the setting's name on the left in the Menu's type, its switch at the far
     * right.
     */
    private static HBox switchRow(Label name, Button toggle) {
        name.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuFont()));
        textColor(name, Tokens.TEXT_DIALOG_LABEL);
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox row = new HBox(Tokens.MENU_ENTRY_GAP, name, gap, toggle);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    /**
     * An entry that opens an address in the browser, marked {@code ↗}. The arrow is drawn in the
     * math face, the only bundled face that has it; see {@link Fonts#SYMBOL_FAMILY}.
     */
    private Button linkEntry(String name, String url) {
        Button button = plainEntry(name, "↗");
        noteOf(button).setFont(Fonts.symbol(TouchType.menuFont()));
        button.setOnAction(event -> onOpenLink.accept(url));
        return button;
    }

    /** The label at the right-hand end of an entry. */
    private static Label noteOf(Button entry) {
        HBox inside = (HBox) entry.getGraphic();
        return (Label) inside.getChildren().get(2);
    }

    /** A paragraph on one of the About pages. */
    private static Label prose(String text, Color color) {
        Label label = new Label(text);
        label.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuPageProseFont()));
        label.setWrapText(true);
        textColor(label, color);
        return label;
    }

    /**
     * Settings' two conformable rows: a heading and the dropdown, a heading and the ID box. Both
     * write straight into the room and then call {@link #setOnConformChanged}'s handler.
     *
     * <p>The ID box shows {@value Conform#EVERY_ITEM} in gray when it is empty, which means every
     * item, and is grayed out itself while the dropdown says Not, since it then picks nothing.
     */
    private Node conformGroup() {
        Label heading = new Label(CONFORM_HEADING);
        Label idHeading = new Label(CONFORM_ID_HEADING);
        for (Label label : new Label[] {heading, idHeading}) {
            label.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuFont()));
            label.setWrapText(true);
            textColor(label, Tokens.TEXT_DIALOG_LABEL);
        }
        conformChoice.getItems().setAll(CONFORM_CHOICES);
        // A finger's tap on a row picks it even when it slides a little; see SteadyTapCells.
        SteadyTapCells.install(conformChoice);
        // The microphone dropdown's look: the dialog input's colors, squared.
        conformChoice.getStyleClass().add("voice-input");
        conformChoice.setMaxWidth(Double.MAX_VALUE);
        pinHeight(conformChoice, TouchType.menuEntryHeight());
        conformChoice.setOnAction(event -> {
            int chosen = conformChoice.getSelectionModel().getSelectedIndex();
            if (showingConform || chosen < 0) {
                return;
            }
            state.conformTolerance_in = AppState.CONFORM_TOLERANCES_IN.get(chosen);
            conformIdField.setDisable(chosen == 0);
            onConformChanged.run();
        });
        conformIdField.setMinWidth(0);
        conformIdField.setMaxWidth(Double.MAX_VALUE);
        conformIdField.setPromptText(Conform.EVERY_ITEM);
        conformIdField.textProperty().addListener((property, before, text) -> {
            if (showingConform) {
                return;
            }
            state.conformIdFilter = text;
            onConformChanged.run();
        });
        return new VBox(Tokens.MENU_ENTRY_GAP, heading, conformChoice, idHeading, conformIdField);
    }

    /**
     * A page's body, which scrolls when it is taller than the square.
     *
     * <p>Two pages scroll on the test phone (the phone this project's device tests run on): the
     * Menu, with six entries, and the Privacy policy. A phone draws no scrollbar of its own until
     * a finger is already scrolling, so text below the fold would be text nobody knows is there;
     * {@link ScrollHint} draws one that shows. Styled the item list's way, in the window's own gray
     * so it shows no box of its own. On Android a finger arrives twice, as a touch and as a
     * synthesized mouse copy, and the copy is what scrolls lists.
     */
    private static Node scrolling(double gap, Node... children) {
        VBox inside = new VBox(gap, children);
        String gray = Tokens.hex(Tokens.DIALOG_BG);
        inside.setStyle("-fx-background-color: " + gray + ";");
        ScrollPane scroller = new ScrollPane(inside);
        scroller.setFitToWidth(true);
        scroller.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroller.setStyle("-fx-background: " + gray + "; -fx-background-color: " + gray + ";"
                + "-fx-padding: 0; -fx-background-insets: 0;");
        // A finger that scrolls the page does not also press the entry it started on, and the page
        // stops at its ends rather than stretching past them and springing back.
        DragCancelsTap.install(scroller);
        ScrollEnds.install(scroller);
        // And it carries on after a flick, with the item list's coast and the room's (the user,
        // 2026-10-31); see ListCoast for why a list on a phone needs one of its own.
        ListCoast.install(scroller);
        // On a phone, a scrollbar that shows: ScrollHint's, because JavaFX's own appears there only
        // while a finger is already scrolling (the user's rule, 2026-09-25).
        Node body = ScrollHint.around(scroller);
        VBox.setVgrow(body, Priority.ALWAYS);
        return body;
    }

    /** A button inside a page, in the Menu's own sizes. */
    private static Button pageButton(String text, Dialogs.ButtonKind kind) {
        return Dialogs.button(text, kind, TouchType.menuFont(), TouchType.menuButtonHeight());
    }

    /**
     * An entry for something that does not work yet: gray, and not a button at all.
     *
     * <p>A disabled {@code Button} would do, except JavaFX draws a disabled control at 40% opacity
     * whatever its colors say, which turns the gray into a smudge. This is a plain row with the
     * look set directly, and nothing to press.
     */
    private static HBox inertEntry(String name, String note) {
        Label left = new Label(name);
        left.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuFont()));
        textColor(left, Tokens.MENU_INERT_TEXT);

        Label right = rightLabel(note, Tokens.FONT_MENU_NOTE);
        textColor(right, Tokens.MENU_INERT_TEXT);

        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox row = new HBox(left, gap, right);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(0, Tokens.MENU_ENTRY_PADDING_H, 0, Tokens.MENU_ENTRY_PADDING_H));
        row.setMinHeight(TouchType.menuEntryHeight());
        row.setPrefHeight(TouchType.menuEntryHeight());
        row.setMaxHeight(TouchType.menuEntryHeight());
        row.setStyle("-fx-background-color: " + Tokens.hex(Tokens.DIALOG_BG) + ";"
                + "-fx-border-color: " + Tokens.hex(Tokens.MENU_INERT_BORDER) + ";"
                + "-fx-border-width: 1;");
        return row;
    }

    private static Label rightLabel(String text, double fontSize) {
        Label label = new Label(text);
        label.setFont(Font.font(Tokens.FONT_FAMILY, fontSize));
        return label;
    }

    /** The square {@code ×} in the title row: four fifths of an entry's height. */
    private static Button titleButton(String glyph) {
        Button button = new Button(glyph);
        button.setFont(Font.font(Tokens.FONT_FAMILY, TouchType.menuFont()));
        double side = Tokens.MENU_TITLE_BUTTON_SHARE * TouchType.menuEntryHeight();
        button.setMinSize(side, side);
        button.setPrefSize(side, side);
        button.setMaxSize(side, side);
        styleButton(button, Tokens.BUTTON_BG, Tokens.CONTROL_BORDER, Tokens.TEXT_PRIMARY, 0);
        hover(button, Tokens.BUTTON_BG, 0);
        return button;
    }

    /**
     * Paints an entry, and its labels with it.
     *
     * <p>The labels get their color as an inline style, the way every recolor in this app does it.
     * The trap where a node with an inline background loses a {@code setTextFill} to a derived
     * inline color (JavaFX derives the text color inline too, and inline beats code) does not reach
     * these labels: they sit inside the button and have no background of their own. Measured, not
     * reasoned: {@code MenuWindowAppTest} reads the words' pixels off the screen, and they came out
     * right with {@code setTextFill} as well (2026-09-24). The inline style stays so there is one
     * way text gets its color.
     */
    private static void styleEntry(Button button, Color background, Color border, Color text) {
        styleButton(button, background, border, text, Tokens.MENU_ENTRY_PADDING_H);
        if (button.getGraphic() instanceof HBox inside) {
            inside.getChildren().forEach(child -> {
                if (child instanceof Label label) {
                    textColor(label, text);
                }
            });
        }
    }

    private static void styleButton(Button button, Color background, Color border, Color text,
            double paddingH) {
        button.setStyle("-fx-background-color: " + Tokens.hex(background) + ";"
                + "-fx-text-fill: " + Tokens.hex(text) + ";"
                + "-fx-border-color: " + Tokens.hex(border) + ";"
                + "-fx-border-width: 1;"
                + "-fx-background-radius: 0; -fx-border-radius: 0;"
                + "-fx-padding: 0 " + paddingH + " 0 " + paddingH + ";");
    }

    /**
     * Lightens a plain button under the pointer, on a desktop only.
     *
     * <p>Not on a phone, for the reason {@code TopBar.onHover} gives: Android leaves its made-up
     * mouse wherever the last tap was, so a hover color would stick to whatever slid under it.
     */
    private static void hover(Button button, Color resting, double paddingH) {
        if (Device.isTouch()) {
            return;
        }
        button.setOnMouseEntered(event -> styleButton(button, Tokens.BUTTON_BG_HOVER,
                Tokens.CONTROL_BORDER, Tokens.TEXT_PRIMARY, paddingH));
        button.setOnMouseExited(event -> styleButton(button, resting,
                Tokens.CONTROL_BORDER, Tokens.TEXT_PRIMARY, paddingH));
    }

    private static void textColor(Label label, Color color) {
        label.setStyle("-fx-text-fill: " + Tokens.hex(color) + ";");
    }

    private static void pinHeight(Region region, double height) {
        region.setMinHeight(height);
        region.setPrefHeight(height);
        region.setMaxHeight(height);
    }

    // ------------------------------------------------------------ for tests

    public Button closeButton() {
        return close;
    }

    public Button metricEntry() {
        return metric;
    }

    /** The heading above the microphone dropdown, which says when the list is still being looked up. */
    Label voiceInputHeading() {
        return voiceInputHeading;
    }

    public HBox themeEntry() {
        return theme;
    }

    public Button resetRoomEntry() {
        return resetRoom;
    }

    public Button aboutEntry() {
        return about;
    }

    public Button settingsEntry() {
        return settingsEntry;
    }

    public Button hideSystemBarsToggle() {
        return hideBars;
    }

    public ComboBox<String> voiceInputChoice() {
        return voiceInput;
    }

    public ComboBox<String> conformChoice() {
        return conformChoice;
    }

    public TextField conformIdField() {
        return conformIdField;
    }

    public Button voiceCommandToggle() {
        return voiceCommand;
    }

    public Button invertLookAndPanToggle() {
        return invertLookAndPan;
    }

    public Label invertLookAndPanMessage() {
        return invertMessage;
    }

    public Label voiceCommandMessage() {
        return voiceMessage;
    }

    public Button feedbackEntry() {
        return feedback;
    }

    public Button feedbackOkButton() {
        return feedbackOk;
    }

    public TextArea feedbackText() {
        return feedbackText;
    }

    public Button feedbackByEmailButton() {
        return byEmail;
    }

    public Button feedbackByIssueButton() {
        return byIssue;
    }

    public Label feedbackResult() {
        return feedbackResult;
    }

    public Button sourceCodeEntry() {
        return sourceCode;
    }

    public Button privacyEntry() {
        return privacy;
    }

    public Button licensesEntry() {
        return licenses;
    }

    /** The Licenses page's source link. */
    public Button releaseSourceEntry() {
        return releaseSource;
    }

    /** The license entry of that title, on the Licenses page or the group last opened. */
    public Button licenseEntry(String title) {
        return licenseEntries.get(title);
    }

    public Button backButton() {
        return back;
    }

    public Label pageTitle() {
        return pageTitle;
    }

    /** The words on the page showing now, in order: what the tests read the pages by. */
    List<String> pageText() {
        return content().lookupAll(".label").stream()
                .map(node -> ((Label) node).getText())
                .toList();
    }

    public VBox panel() {
        return content();
    }
}
