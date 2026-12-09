package com.modcritic.invmgr.persist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The settings file beside the autosave: what it reads, what it writes, what it says. */
class SettingsFileTest {

    @TempDir
    Path dir;

    private final List<String> log = new ArrayList<>();

    private SettingsFile file() {
        return new SettingsFile(dir, log::add);
    }

    @Test
    @DisplayName("what is saved comes back")
    void roundTrip() throws IOException {
        SettingsFile.Settings on = new SettingsFile.Settings();
        on.hideSystemBars = true;
        file().save(on);
        assertTrue(file().load().hideSystemBars);

        on.hideSystemBars = false;
        file().save(on);
        assertFalse(file().load().hideSystemBars, "and a second save replaces the first");
    }

    @Test
    @DisplayName("the desktop's input device is the system default until one is chosen, and comes back whole")
    void voiceInput() throws IOException {
        assertEquals("", new SettingsFile.Settings().voiceInput, "blank means the system's default");
        assertEquals("", file().load().voiceInput, "and so does a file with no such line");
        SettingsFile.Settings settings = new SettingsFile.Settings();
        settings.voiceInput = "Microphone (USB Audio Device) = left";
        file().save(settings);
        assertEquals("Microphone (USB Audio Device) = left", file().load().voiceInput,
                "an equals sign in the name is part of the name");

        settings.voiceInput = "two\nlines";
        file().save(settings);
        SettingsFile.Settings back = file().load();
        assertEquals("two lines", back.voiceInput, "a line break cannot end the line early");
        assertFalse(back.voiceCommand, "or spill into the next setting");
    }

    @Test
    @DisplayName("Voice Command is off until switched on, and each setting keeps its own value")
    void voiceCommand() throws IOException {
        assertFalse(new SettingsFile.Settings().voiceCommand, "off by default");
        SettingsFile.Settings settings = new SettingsFile.Settings();
        settings.voiceCommand = true;
        file().save(settings);
        SettingsFile.Settings back = file().load();
        assertTrue(back.voiceCommand);
        assertFalse(back.hideSystemBars, "switching Voice Command on leaves the bars alone");

        List<String> problems = new ArrayList<>();
        SettingsFile.Settings odd = SettingsFile.parse("voiceCommand=maybe\nhideSystemBars=true", problems::add);
        assertFalse(odd.voiceCommand, "a value that makes no sense keeps the default");
        assertTrue(odd.hideSystemBars);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).startsWith("voiceCommand"), problems.toString());
    }

    @Test
    @DisplayName("inverted look and pan is on until switched off, including for a file from before it existed")
    void invertLookAndPan() throws IOException {
        assertTrue(new SettingsFile.Settings().invertLookAndPan, "on by default");
        assertTrue(file().load().invertLookAndPan, "with no file at all");
        Files.writeString(dir.resolve(SettingsFile.FILE_NAME),
                "hideSystemBars=true\nvoiceCommand=false\nvoiceInput=\n");
        SettingsFile.Settings older = file().load();
        assertTrue(older.invertLookAndPan, "a file written before the setting existed loads inverted");
        assertTrue(older.hideSystemBars, "and keeps what it does say");

        older.invertLookAndPan = false;
        file().save(older);
        SettingsFile.Settings back = file().load();
        assertFalse(back.invertLookAndPan, "switched off, it stays off");
        assertTrue(back.hideSystemBars, "and leaves the bars alone");

        List<String> problems = new ArrayList<>();
        assertTrue(SettingsFile.parse("invertLookAndPan=sideways", problems::add).invertLookAndPan,
                "a value that makes no sense keeps the default, which is on");
        assertEquals(1, problems.size(), problems.toString());
    }

    @Test
    @DisplayName("no touch has been seen until one is, and once one has, the file says so")
    void touchscreenSeen() throws IOException {
        assertFalse(new SettingsFile.Settings().touchscreenSeen, "off by default");
        SettingsFile.Settings settings = new SettingsFile.Settings();
        settings.touchscreenSeen = true;
        file().save(settings);
        SettingsFile.Settings back = file().load();
        assertTrue(back.touchscreenSeen);
        assertTrue(back.invertLookAndPan, "seeing a touch leaves the inversion alone");
        assertTrue(Files.readString(dir.resolve(SettingsFile.FILE_NAME))
                .contains("\ntouchscreenSeen=true\n"), "one line of its own");
    }

    @Test
    @DisplayName("it sits beside the autosave, in the folder the app already uses")
    void itLivesBesideTheAutosave() throws IOException {
        file().save(new SettingsFile.Settings());
        assertEquals(dir.resolve(SettingsFile.FILE_NAME), file().file());
        assertTrue(Files.exists(dir.resolve("settings.txt")));
    }

    @Test
    @DisplayName("no file yet means the defaults, and the log says so")
    void noFileMeansDefaults() {
        assertFalse(file().load().hideSystemBars);
        assertEquals(1, log.size());
        assertTrue(log.get(0).startsWith("no settings file yet"), log.get(0));
    }

    @Test
    @DisplayName("a file that cannot be read means the defaults, and the log says why")
    void anUnreadableFileMeansDefaults() throws IOException {
        // A folder where the file should be: it exists, and reading it as text fails.
        Files.createDirectories(dir.resolve(SettingsFile.FILE_NAME));
        assertFalse(file().load().hideSystemBars);
        assertEquals(1, log.size());
        assertTrue(log.get(0).startsWith("could not read"), log.get(0));
    }

    @Test
    @DisplayName("a value that makes no sense keeps the default, and is reported")
    void aBadValueKeepsTheDefault() throws IOException {
        Files.writeString(dir.resolve(SettingsFile.FILE_NAME), "hideSystemBars=maybe\n");
        assertFalse(file().load().hideSystemBars);
        assertEquals(1, log.size());
        assertTrue(log.get(0).contains("should be true or false, not \"maybe\""), log.get(0));
    }

    @Test
    @DisplayName("a newer version's setting, a comment and a blank line are all passed over quietly")
    void whatItDoesNotKnowIsSkipped() throws IOException {
        Files.writeString(dir.resolve(SettingsFile.FILE_NAME),
                "# a comment\n\nsomeFutureSetting=42\nhideSystemBars = TRUE\n");
        assertTrue(file().load().hideSystemBars, "spaces and capitals are forgiven");
        assertTrue(log.isEmpty(), "and nothing there is a problem: " + log);
    }

    @Test
    @DisplayName("a line that is not name=value is reported and skipped")
    void aStrayLineIsReported() throws IOException {
        Files.writeString(dir.resolve(SettingsFile.FILE_NAME), "hideSystemBars\n");
        assertFalse(file().load().hideSystemBars);
        assertTrue(log.get(0).contains("not name=value"), log.get(0));
    }

    @Test
    @DisplayName("saving leaves no temporary file behind")
    void noTemporaryFileIsLeft() throws IOException {
        file().save(new SettingsFile.Settings());
        try (Stream<Path> left = Files.list(dir)) {
            assertEquals(List.of(dir.resolve(SettingsFile.FILE_NAME)), left.toList());
        }
    }
}
