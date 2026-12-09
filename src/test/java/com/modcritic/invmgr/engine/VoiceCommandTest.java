package com.modcritic.invmgr.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Voice Command's reading of a sentence. The first tests are real recognizer output: the user's
 * own recordings of two sentences, transcribed by the speech models compared for the feature.
 */
class VoiceCommandTest {

    private static VoiceCommand.Reading read(String heard) {
        return VoiceCommand.read(heard).orElseThrow(() -> new AssertionError("read nothing from: " + heard));
    }

    private static void assertBox(String name, double w, double l, double h, String heard) {
        VoiceCommand.Reading reading = read(heard);
        assertEquals(name, reading.name(), "name, from: " + heard);
        assertEquals(w, reading.width(), 1e-9, "width, from: " + heard);
        assertEquals(l, reading.length(), 1e-9, "length, from: " + heard);
        assertEquals(h, reading.height(), 1e-9, "height, from: " + heard);
        assertEquals("", reading.id(), "id, from: " + heard);
        assertFalse(reading.idSaid(), "idSaid, from: " + heard);
    }

    // --- What the chosen model heard on the phone -------------------------------------------

    @Test
    void theAtariSentenceAsMoonshineHeardItOnThreeMicrophones() {
        String name = "Atari console, sega and Nintendo games, afx controllers";
        assertBox(name, 22, 14.375, 56.55,
                "Atari console, sega and Nintendo games, afx controllers, Twenty two. 14.375. Fifty six point fifty five.");
        assertBox(name, 22, 14.375, 56.55,
                "Atari console, sega and Nintendo games, afx controllers. Twenty two. Fourteen points, three, seven, five. "
                        + "Fifty six point fifty five.");
        assertBox("Atari console, Sega and Nintendo games AFX controllers", 22, 14.375, 56.55,
                "Atari console. Sega and Nintendo games AFX controllers Twenty two. 14.375 56.55");
    }

    @Test
    void theKitchenSentenceAsMoonshineHeardItOnThreeMicrophones() {
        assertBox("Kitchen set cookie cutters trays", 15, 17, 13,
                "Kitchen set cookie cutters trays with fifteen length seventeen height thirteen");
        assertBox("Kitchen set, Cookie cutters, Trays", 15, 17, 13,
                "Kitchen set. Cookie cutters. Trays. With fifteen length, seventeen height, thirteen.");
        // The webcam's "scent" is the recognizer's mistake; the reading keeps what it heard.
        assertBox("Kitchen scent cookie cutters trays", 15, 17, 13,
                "Kitchen scent cookie cutters trays with 15. 17, height 13.");
    }

    /**
     * The ten sentences the user recorded on the phone on 2026-11-09, as Moonshine gave its final
     * words: one line per stretch of speech, the way the app receives them. The user confirmed every
     * word is what they said.
     */
    @Test
    void theTenSentencesRecordedOnThePhone() {
        assertBox("Kitchen set, Alarm clock, Firefox", 13, 17, 15,
                "Kitchen set.\nAlarm clock.\nFirefox.\nThirteen, seventeen, fifteen.");
        assertBox("Staples, Glass, microphone", 13, 30, 15,
                "Staples,\nGlass,\nmicrophone\nThirteen, thirty,\nFifteen.");
        assertBox("Disk drive, iridium, Youtube", 15, 50, 3.55,
                "Disk drive, iridium,\nYoutube.\nFifteen.\nFifty.\nThree point five, five.");
        assertBox("Documents, Music, Projects", 42, 13.72, 73,
                "Documents.\nMusic.\nProjects.\nForty two.\nThirteen point seventy two.\nSeventy three.");
        // "Five nine" was said as two numbers, so the 18 before them is part of the name.
        assertBox("Plasma, Driver, Gnome, Eighteen", 99, 5, 9,
                "Plasma.\nDriver.\nGnome.\nEighteen.\nNinety-nine.\nFive nine.");
        assertBox("Computer, Printer, Scanner", 13, 30, 12.375,
                "Computer.\nPrinter,\nScanner.\nThirteen.\nThirty.\nTwelve point three, seven, five.");
        assertBox("Control panel, Dvd, Alarm clock", 33, 3.3, 38,
                "Control panel.\nDvd.\nAlarm clock.\nThirty three.\nThree point three.\nThirty eight.");
        assertBox("Videos", 17.2, 18.9, 99.55,
                "Videos.\nSeventeen point two.\nEighteen point nine.\nNinety nine point fifty five.");

        VoiceCommand.Reading deodorant =
                read("Deodorant.\nShelving,\nWebcam.\nTwelve.\n11.\nThirteen point fifty five.\nId.\nBox");
        assertEquals("Deodorant, Shelving, Webcam", deodorant.name());
        assertEquals(List.of(12.0, 11.0, 13.55), List.of(deodorant.width(), deodorant.length(), deodorant.height()));
        assertEquals("Box", deodorant.id());

        VoiceCommand.Reading mouse = read("Computer mouse,\nDoorknob.\nDesktop.\nThirty three.\n99.\nFifty five.\n"
                + "Point seventeen.\nBox,\nID.\nBin.");
        assertEquals("Computer mouse, Doorknob, Desktop, Box", mouse.name());
        assertEquals(List.of(33.0, 99.0, 55.17), List.of(mouse.width(), mouse.length(), mouse.height()));
        assertEquals("Bin", mouse.id());
    }

    // --- What the other models heard, which spell numbers differently -------------------------

    @Test
    void decimalsSpokenTheWaysOtherModelsWroteThem() {
        String name = "Atari console, Sega and Nintendo Games, AFX Controllers";
        assertBox(name, 22, 14.375, 56.55,
                "Atari console, Sega and Nintendo Games, AFX Controllers twenty two fourteen point three seven five "
                        + "fifty six point five five.");
        assertBox("Atari console, Sega and Nintendo Games AFX controllers", 22, 14.375, 56.5,
                "Atari console, Sega and Nintendo Games AFX controllers twenty two fourteen points three hundred "
                        + "seventy five fifty six point five.");
    }

    @Test
    void measurementWordsAroundTheNumbersAreNotPartOfTheName() {
        assertBox("Kitchen set, cookie cutters, trays", 15, 17, 13,
                "Kitchen set, cookie cutters, trays, width, fifteen, length, seventeen, height, thirteen.");
        assertBox("Kitchen Scent Cookie Cutters Trays", 15, 17, 13,
                "Kitchen Scent Cookie Cutters Trays Width fifteen Length seventeen Height thirteen.");
    }

    // --- The rule -------------------------------------------------------------------------

    @Test
    void theLastThreeNumbersAreTheMeasurementsAndEarlierOnesBelongToTheName() {
        assertBox("two by four lumber", 96, 4, 2, "two by four lumber, ninety six, four, two");
        // A fourth number moves the window: the 15 said first becomes part of the name.
        assertBox("box 15", 17, 13, 14, "box 15 17 13 14");
    }

    @Test
    void nothingIsReadUntilThereIsANameAndThreeNumbers() {
        assertTrue(VoiceCommand.read("kitchen set fifteen seventeen").isEmpty());
        assertTrue(VoiceCommand.read("fifteen seventeen thirteen").isEmpty());
        assertTrue(VoiceCommand.read("width fifteen length seventeen height thirteen").isEmpty());
        assertTrue(VoiceCommand.read("").isEmpty());
        assertTrue(VoiceCommand.read(null).isEmpty());
        assertTrue(VoiceCommand.read("kitchen set fifteen seventeen thirteen").isPresent());
    }

    @Test
    void sayingAddItemFirstIsAllowedAndNotPartOfTheName() {
        assertBox("kitchen set", 15, 17, 13, "Add item, kitchen set, width 15, length 17, height 13");
    }

    // --- The ID ---------------------------------------------------------------------------

    @Test
    void wordsAfterIdGoToTheIdField() {
        VoiceCommand.Reading reading = read("toolbox 15 17 13 ID garage shelf two");
        assertEquals("toolbox", reading.name());
        assertEquals(13, reading.height(), 1e-9);
        assertEquals("garage shelf two", reading.id());
        assertTrue(reading.idSaid());

        assertEquals("A12", read("toolbox fifteen seventeen thirteen. I.D. A12").id());
        assertEquals("shelf 3", read("toolbox fifteen seventeen thirteen, I-D, shelf 3.").id());
    }

    // --- The user's second phone recording, 2026-11-21: Moonshine's words, as the app heard them

    @Test
    void quartersAndEighthsJoinTheNumberBeforeThem() {
        VoiceCommand.Reading mixed = read("Books and computer stuff.\nThree and a quarter,\nFive and a half.\nSeven.\n"
                + "And three-eighths.");
        assertEquals("Books and computer stuff", mixed.name());
        assertEquals(3.25, mixed.width(), 1e-9);
        assertEquals(5.5, mixed.length(), 1e-9);
        assertEquals(7.375, mixed.height(), 1e-9, "a pause before \"and three-eighths\" does not part it from its number");

        VoiceCommand.Reading quarters = read("Books and computer stuff.\nEight and a quarter.\nNine and a quarter.\n"
                + "Twenty five and a half.\nI d. Ben.");
        assertEquals(8.25, quarters.width(), 1e-9);
        assertEquals(9.25, quarters.length(), 1e-9);
        assertEquals(25.5, quarters.height(), 1e-9);
        assertEquals("Ben", quarters.id());

        VoiceCommand.Reading chips = read("Thirteen bags of chips.\nThree.\nEight and three-eighths.\nNine and five eighths,\n"
                + "ID.\nbeen");
        assertEquals("Thirteen bags of chips", chips.name(), "a number in the name stays in the name");
        assertEquals(3, chips.width(), 1e-9);
        assertEquals(8.375, chips.length(), 1e-9);
        assertEquals(9.625, chips.height(), 1e-9);
        assertEquals("been", chips.id());

        assertEquals(List.of(2.75, 1.125, 3.625, 4.125, 6.25),
                VoiceCommand.numbersIn("two and three quarters, one and an eighth, 3 and 5 eighths, four and one eighth,"
                        + " six and one quarter"));
        assertEquals(List.of(2.0, 3.0, 4.0), VoiceCommand.numbersIn("two and three, four"),
                "\"and three\" with no fraction after it is the next number");
    }

    @Test
    void idHeardAsIDidOrIdStillStartsTheId() {
        VoiceCommand.Reading brackets = read("Books.\nElbow brackets.\nTwo by fours.\nAh, bookends.\nThree.\nThirty two.\n"
                + "Eight.\nAnd a half.\nI didn't\nbox");
        assertEquals("Books, Elbow brackets, Two by fours, bookends", brackets.name(), "\"I didn't\" is not left in the name");
        assertEquals(8.5, brackets.height(), 1e-9);
        assertEquals("box", brackets.id());
        assertTrue(brackets.idSaid());

        assertEquals("shelf two", read("toolbox 15 17 13 I did shelf two").id());
        assertEquals("bin", read("toolbox 15 17 13 I'd bin").id());
        assertEquals("bin", read("toolbox 15 17 13 I\u2019d bin").id(), "a curly apostrophe too");
        assertEquals("bin", read("toolbox 15 17 13 I didn\u2019t bin").id());
        assertEquals("I did laundry", read("I did laundry 15 17 13").name(),
                "before three numbers, \"I did\" is part of the name");
    }

    /** The user's three presets from the recording of 2026-11-21, with sizes of the test's own. */
    private static final List<VoiceCommand.Shortcut> PRESETS = List.of(
            new VoiceCommand.Shortcut("Lg", List.of("large"), 18, 18, 16),
            new VoiceCommand.Shortcut("M", List.of("medium"), 16, 12, 12),
            new VoiceCommand.Shortcut("FB", List.of("file box"), 15, 12, 10));

    private static VoiceCommand.Reading readWithPresets(String heard) {
        return VoiceCommand.read(heard, PRESETS).orElseThrow(() -> new AssertionError("read nothing from: " + heard));
    }

    @Test
    void aPresetSaidStandsForItsThreeSizes() {
        // As Moonshine wrote the user's sentences on 2026-11-21.
        VoiceCommand.Reading letters = readWithPresets("Books and computer stuff.\nPreset, L. G..");
        assertEquals("Books and computer stuff", letters.name());
        assertEquals(List.of(18.0, 18.0, 16.0), List.of(letters.width(), letters.length(), letters.height()));
        assertEquals("box", readWithPresets("Books and computer stuff.\nPreset lg id box").id());
        assertEquals(18, readWithPresets("Books and computer stuff.\nPreset large.").width(), 1e-9);
        assertEquals("Ben", readWithPresets("Books and computer stuff.\nPreset large, Id..\nBen.").id());
        assertEquals(16, readWithPresets("Books and computer stuff.\nPreset M..").width(), 1e-9);
        assertEquals(16, readWithPresets("Books and computer stuff.\nPreset,\nMedium.").width(), 1e-9);
        VoiceCommand.Reading fileBox = readWithPresets("Books and computer stuff.\nPreset file box id box");
        assertEquals(List.of(15.0, 12.0, 10.0), List.of(fileBox.width(), fileBox.length(), fileBox.height()));
        assertEquals("box", fileBox.id(), "the keyword's two words are the preset's, not the ID's");
        assertEquals(18, readWithPresets("books pre set LG").width(), 1e-9, "\"pre set\" and capitals too");
    }

    @Test
    void presetWithoutAKnownNameIsAnOrdinaryWord() {
        assertEquals(Optional.empty(), VoiceCommand.read("Books. Preset small.", PRESETS));
        assertEquals("Preset shelf", readWithPresets("Preset shelf 15 17 13").name());
        assertEquals(Optional.empty(), VoiceCommand.read("Books. Preset Lg", List.of()), "no presets, nothing to stand for");
        assertEquals(Optional.empty(), VoiceCommand.read("Books. Large", PRESETS), "a keyword needs \"preset\" before it");
    }

    @Test
    void theLongestPresetNameThatFitsWins() {
        List<VoiceCommand.Shortcut> two = List.of(
                new VoiceCommand.Shortcut("F", List.of("file"), 1, 2, 3),
                new VoiceCommand.Shortcut("FB", List.of("file box"), 15, 12, 10));
        VoiceCommand.Reading reading = VoiceCommand.read("Papers preset file box", two).orElseThrow();
        assertEquals(15, reading.width(), 1e-9);
        assertEquals("Papers", reading.name(), "and nothing is left over for the name");
    }

    @Test
    void endAfterAPresetIsAWordOfTheName() {
        assertEquals(Optional.empty(), VoiceCommand.ended("Books preset Lg end", PRESETS),
                "the preset counts as three numbers");
        assertEquals(Optional.of("Books"), VoiceCommand.ended("Books end preset Lg", PRESETS));
    }

    @Test
    void aLastAndBeforeThreeNumbersGivesTheNameBeforeIt() {
        // How Moonshine wrote the user's recording on 2026-11-21, up to the long pause.
        assertEquals(Optional.of("Books and computer stuff, And encyclopedias, Other books, Coats"),
                VoiceCommand.endedOnAnd("Books and computer stuff,\nAnd encyclopedias,\nOther books,\nCoats,\nAnd,", List.of()));
        assertEquals(Optional.of("Books, Phones, Headphones, mouses, mice"),
                VoiceCommand.endedOnAnd("Books,\nPhones,\nHeadphones, mouses, mice.\nAnd,", List.of()),
                "a real \"end\" written as \"and\"");
        assertEquals(Optional.of(""), VoiceCommand.endedOnAnd("And.", List.of()));
        assertEquals(Optional.empty(), VoiceCommand.endedOnAnd("Coats, and books", List.of()),
                "only as the last word");
        assertEquals(Optional.empty(), VoiceCommand.endedOnAnd("Books. Bookstand", List.of()),
                "a word that only contains it does not count");
        assertEquals(Optional.empty(), VoiceCommand.endedOnAnd("toolbox 15 17 13 and", List.of()),
                "after three numbers the sentence is already whole");
        assertEquals(Optional.empty(), VoiceCommand.endedOnAnd("Books preset Lg and", PRESETS),
                "a preset counts as the three");
        assertEquals(Optional.empty(), VoiceCommand.endedOnAnd(null, List.of()));
        assertEquals(Optional.of("Coats"), VoiceCommand.endedOnAnd("Coats,\nAnd,\nAnd,", List.of()),
                "\"end\" said twice and written \"and\" both times");
    }

    @Test
    void anAndJustBeforeEndIsLeftOutToo() {
        assertEquals(Optional.of("Books, Coats"), VoiceCommand.ended("Books,\nCoats,\nAnd,\nEnd."),
                "an \"end\" written as \"and\", then said again");
        assertEquals(Optional.of("Books"), VoiceCommand.ended("Books and and end"));
        assertEquals(Optional.of(""), VoiceCommand.ended("And. End."));
        assertEquals(Optional.of("Books and computer stuff"), VoiceCommand.ended("Books and computer stuff end"),
                "an \"and\" inside the name stays");
    }

    @Test
    void endBeforeThreeNumbersEndsTheSentence() {
        assertEquals(Optional.of("Books, Phones, Headphones, mouses, mice"),
                VoiceCommand.ended("Books,\nPhones,\nHeadphones, mouses, mice.\nEnd."));
        assertEquals(Optional.of("Books, Elbow brackets"), VoiceCommand.ended("Books. Elbow brackets, end"));
        assertEquals(Optional.of(""), VoiceCommand.ended("End."), "said first, it ends with an empty name");
        assertEquals(Optional.empty(), VoiceCommand.ended("Books. Elbow brackets. Ah, bookends. Three."),
                "a word that only contains it does not count");
        assertEquals(Optional.empty(), VoiceCommand.ended("toolbox 15 17 13 end table"),
                "after three numbers it is a word of the name");
        assertEquals("toolbox, end table", read("toolbox 15 17 13 end table").name());
        assertEquals(Optional.empty(), VoiceCommand.ended(null));
    }

    @Test
    void numbersAfterIdDoNotMoveTheMeasurements() {
        VoiceCommand.Reading reading = read("toolbox 15 17 13 ID shelf 4 5 6");
        assertEquals(15, reading.width(), 1e-9);
        assertEquals(17, reading.length(), 1e-9);
        assertEquals(13, reading.height(), 1e-9);
        assertEquals("shelf 4 5 6", reading.id());
    }

    @Test
    void idWithNothingAfterItIsSaidButEmpty() {
        VoiceCommand.Reading reading = read("toolbox 15 17 13 ID");
        assertTrue(reading.idSaid());
        assertEquals("", reading.id());
    }

    @Test
    void anIdBeforeTheMeasurementsIsPartOfTheName() {
        VoiceCommand.Reading reading = read("ID cards box 3 4 5");
        assertEquals("ID cards box", reading.name());
        assertFalse(reading.idSaid());
    }

    // --- Numbers --------------------------------------------------------------------------

    @Test
    void numbersInEveryFormRecognizersUse() {
        assertEquals(List.of(15.0), VoiceCommand.numbersIn("fifteen"));
        assertEquals(List.of(22.0), VoiceCommand.numbersIn("twenty-two"));
        assertEquals(List.of(105.0), VoiceCommand.numbersIn("one hundred and five"));
        assertEquals(List.of(100.0), VoiceCommand.numbersIn("a hundred"));
        assertEquals(List.of(105.0), VoiceCommand.numbersIn("one oh five"));
        assertEquals(List.of(2026.0), VoiceCommand.numbersIn("two thousand twenty six"));
        assertEquals(List.of(1250.0), VoiceCommand.numbersIn("1,250"));
        assertEquals(List.of(15.5), VoiceCommand.numbersIn("fifteen and a half"));
        assertEquals(List.of(15.5), VoiceCommand.numbersIn("fifteen point five"));
        assertEquals(List.of(14.375), VoiceCommand.numbersIn("14 point 375"));
        assertEquals(List.of(0.5), VoiceCommand.numbersIn("zero point five"));
        assertEquals(List.of(56.05), VoiceCommand.numbersIn("fifty six point oh five"));
    }

    @Test
    void numbersSaidWithoutPausesStillSplit() {
        assertEquals(List.of(22.0, 14.375, 56.55),
                VoiceCommand.numbersIn("twenty two fourteen point three seven five fifty six point fifty five"));
        assertEquals(List.of(15.0, 17.0, 13.0), VoiceCommand.numbersIn("fifteen seventeen thirteen"));
        assertEquals(List.of(1.0, 5.0), VoiceCommand.numbersIn("one five"));
    }

    @Test
    void aPauseTheRecognizerMarkedEndsANumber() {
        assertEquals(List.of(53.0), VoiceCommand.numbersIn("fifty three"));
        assertEquals(List.of(50.0, 3.0), VoiceCommand.numbersIn("Fifty. Three"));
        assertEquals(List.of(50.0, 3.0), VoiceCommand.numbersIn("Fifty\nthree"));
        assertEquals(List.of(50.0, 3.55), VoiceCommand.numbersIn("Fifty.\nThree point five, five."));
        assertEquals(List.of(100.0, 5.0), VoiceCommand.numbersIn("one hundred and\nfive"));
        assertEquals(List.of(1.0, 5.0), VoiceCommand.numbersIn("one oh.\nfive"));
        assertEquals(List.of(15.5, 5.0), VoiceCommand.numbersIn("fifteen point five.\nfive"));
    }

    @Test
    void pointCarriesANumberOverAPauseAndCommasNeverEndOne() {
        assertEquals(List.of(55.17), VoiceCommand.numbersIn("Fifty five.\nPoint seventeen."));
        assertEquals(List.of(14.375), VoiceCommand.numbersIn("Fourteen points, three, seven, five."));
        assertEquals(List.of(14.375), VoiceCommand.numbersIn("Fourteen, point three, seven, five"));
        assertEquals(List.of(33.0), VoiceCommand.numbersIn("Thirty, three"));
    }

    @Test
    void wordsAfterTheMeasurementsJoinTheName() {
        assertEquals("toolbox, blue", read("toolbox 15 17 13 blue").name());
        VoiceCommand.Reading withId = read("toolbox 15 17 13 blue ID shelf");
        assertEquals("toolbox, blue", withId.name());
        assertEquals("shelf", withId.id());
        assertEquals("toolbox", read("toolbox 15 by 17 by 13 inches").name(), "a unit said last is not a name");
        assertEquals("toolbox", read("toolbox 15 17 13 inches ID shelf").name());
    }

    @Test
    void leftoverWordsGoToTheNameOnOneLine() {
        assertEquals("Staples, Glass, microphone, Thirteen", VoiceCommand.asName("Staples,\nGlass,\nmicrophone\nThirteen."));
        assertEquals("", VoiceCommand.asName(null));
    }

    /**
     * The sentence the user tried on the phone on 2026-11-10 whose ID came out as "10.33, 10.3,
     * Box". Said this way, the reader files every part where it belongs; the extra numbers were in
     * what the recognizer wrote after "ID", which no recording has caught yet.
     */
    @Test
    void theDeskSentenceFromThePhoneReadsAsSaid() {
        VoiceCommand.Reading reading = read(
                "Desk,\nComputer,\nPrinter.\nTwelve point three.\nNine point three seven five.\nNine point thirty-three.\nID box.");
        assertEquals("Desk, Computer, Printer", reading.name());
        assertEquals(12.3, reading.width(), 1e-9);
        assertEquals(9.375, reading.length(), 1e-9);
        assertEquals(9.33, reading.height(), 1e-9);
        assertEquals("box", reading.id());
    }

    @Test
    void hesitationsAreNotPartOfAnything() {
        assertBox("desk, computer, printer", 12.3, 9.375, 9.33,
                "Um, desk, uh, computer, printer. Twelve, um, point three. Nine point three seven five. Uhh. Nine point thirty-three.");
        assertBox("Documents, Disc, drive", 15, 17, 13, "Documents.\nMm-hmm\nDisc, ah, drive. Hmm. Fifteen, seventeen, thirteen.");
        assertEquals("box", read("Shelf 1 2 3 ID, uh, box. Mhm.").id());
        assertEquals("Desk, Computer", read("Desk... Computer... Uh-huh. 1 2 3").name());
        assertEquals("toolbox, fifteen", VoiceCommand.asName("Uh, toolbox, um... fifteen..."));
        assertEquals("", VoiceCommand.asName("Um."));
        assertEquals("Big blue box", read("Big um blue uh box 1 2 3").name());
    }

    @Test
    void wordsThatStartOrEndLikeAHesitationKeepTheirLetters() {
        assertBox("Umbrella stand, Uhaul boxes, Hmong quilt, Ahmed's mugs, size M", 1, 2, 3,
                "Umbrella stand, Uhaul boxes, Hmong quilt, Ahmed's mugs, size M, 1 2 3");
        assertBox("Utah plates, aquarium, Ohm meter, Shahmm", 1, 2, 3,
                "Utah plates, aquarium, Ohm meter, Shahmm, 1 2 3");
    }

    @Test
    void anEllipsisIsAPauseAndLeavesNoDots() {
        assertEquals(List.of(50.0, 3.0), VoiceCommand.numbersIn("Fifty\u2026 three"));
        assertEquals(List.of(50.0, 3.0), VoiceCommand.numbersIn("Fifty... three"));
        assertEquals(List.of(55.17), VoiceCommand.numbersIn("Fifty five\u2026 point seventeen"));
        assertEquals("Desk, Computer, Printer", read("Desk\u2026 Computer\u2026 Printer\u2026 1 2 3").name());
        assertEquals("shelf", read("Box 1 2 3 ID shelf\u2026").id());
        assertEquals("Bin", read("Box 1 2 3. I. d.. Bin.").id());
        assertEquals("shelf 2.5, I.D", read("Box 1 2 3 ID shelf 2.5. I.D.").id());
    }

    @Test
    void wordsThatOnlyLookLikeNumbersAreLeftAlone() {
        assertEquals(List.of(), VoiceCommand.numbersIn("a box and a bag of each"));
        assertEquals(List.of(), VoiceCommand.numbersIn("point to the shelf"));
        assertEquals(List.of(), VoiceCommand.numbersIn("12345678901234567890"));
    }
}
