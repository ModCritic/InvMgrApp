package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The desktop recognizer's housekeeping, without the recognizer: which system gets which
 * libraries, how the list of them is read, and how they are copied out of the jar and checked.
 */
class DesktopVoiceTest {

    @TempDir
    Path voiceDir;

    @Test
    void eachSystemGetsItsOwnLibrariesAndAMacGetsNone() {
        assertEquals("linux-x64", DesktopVoice.platform("Linux", "amd64"));
        assertEquals("linux-x64", DesktopVoice.platform("Linux", "x86_64"));
        assertEquals("windows-x64", DesktopVoice.platform("Windows 11", "amd64"));
        assertEquals("windows-x64", DesktopVoice.platform("Windows 10", "amd64"));
        assertNull(DesktopVoice.platform("Mac OS X", "x86_64"));
        assertNull(DesktopVoice.platform("Mac OS X", "aarch64"));
        assertNull(DesktopVoice.platform("Linux", "aarch64"), "no ARM build exists");
        assertNull(DesktopVoice.platform("Windows 11", "aarch64"));
    }

    @Test
    void theListReadsOneLibraryALineInOrder() {
        byte[] listing = ("libinvmgr_voice.so aa 10\nlibmoonshine.so bb 20\n\n"
                + "libonnxruntime.so.1 cc 30\n").getBytes(StandardCharsets.UTF_8);
        assertEquals(List.of(new DesktopVoice.Listed("libinvmgr_voice.so", "aa", 10),
                new DesktopVoice.Listed("libmoonshine.so", "bb", 20),
                new DesktopVoice.Listed("libonnxruntime.so.1", "cc", 30)), DesktopVoice.parse(listing));
    }

    /** A jar stand-in holding two libraries for linux-x64 and their list. */
    private static final class FakeJar implements DesktopVoice.Resources {
        final Map<String, byte[]> files = new HashMap<>();
        final byte[] listing;

        FakeJar(byte[] bridge, byte[] moonshine) {
            files.put("linux-x64/libinvmgr_voice.so", bridge);
            files.put("linux-x64/libmoonshine.so", moonshine);
            listing = ("libinvmgr_voice.so " + sha(bridge) + " " + bridge.length + "\n"
                    + "libmoonshine.so " + sha(moonshine) + " " + moonshine.length + "\n")
                    .getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public byte[] read(String path) throws IOException {
            byte[] bytes = files.get(path);
            if (bytes == null) {
                throw new IOException("no " + path);
            }
            return bytes.clone();
        }
    }

    private static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final byte[] BRIDGE = "the bridge".getBytes(StandardCharsets.UTF_8);
    private static final byte[] MOONSHINE = "the recognizer".getBytes(StandardCharsets.UTF_8);

    @Test
    void theLibrariesAreCopiedOutIntoAFolderNamedForTheirList() throws IOException {
        FakeJar jar = new FakeJar(BRIDGE, MOONSHINE);
        Path folder = DesktopVoice.install("linux-x64", jar.listing, jar, voiceDir);
        assertEquals(voiceDir, folder.getParent());
        assertTrue(folder.getFileName().toString().startsWith("linux-x64-"));
        assertArrayEquals(BRIDGE, Files.readAllBytes(folder.resolve("libinvmgr_voice.so")));
        assertArrayEquals(MOONSHINE, Files.readAllBytes(folder.resolve("libmoonshine.so")));
        try (var left = Files.list(folder)) {
            assertEquals(2, left.count(), "no half-written file is left behind");
        }
    }

    @Test
    void anIntactCopyIsKeptAndADamagedOneWrittenAgain() throws IOException {
        FakeJar jar = new FakeJar(BRIDGE, MOONSHINE);
        Path folder = DesktopVoice.install("linux-x64", jar.listing, jar, voiceDir);
        FileTime old = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(folder.resolve("libinvmgr_voice.so"), old);
        Files.write(folder.resolve("libmoonshine.so"), "the recognizeR".getBytes(StandardCharsets.UTF_8));

        DesktopVoice.install("linux-x64", jar.listing, jar, voiceDir);
        assertEquals(old, Files.getLastModifiedTime(folder.resolve("libinvmgr_voice.so")),
                "a file that matches its list is not copied again");
        assertArrayEquals(MOONSHINE, Files.readAllBytes(folder.resolve("libmoonshine.so")),
                "the same size but other bytes is caught by the hash and replaced");
    }

    @Test
    void aJarWhoseFileDoesNotMatchItsListIsRefused() {
        FakeJar jar = new FakeJar(BRIDGE, MOONSHINE);
        jar.files.put("linux-x64/libmoonshine.so", "something else".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> DesktopVoice.install("linux-x64", jar.listing, jar, voiceDir));
    }

    @Test
    void aNewVersionRemovesTheOldVersionsFolder() throws IOException {
        FakeJar first = new FakeJar(BRIDGE, MOONSHINE);
        Path old = DesktopVoice.install("linux-x64", first.listing, first, voiceDir);
        Files.createDirectories(voiceDir.resolve("windows-x64-0123456789ab"));
        FakeJar second = new FakeJar(BRIDGE, "a newer recognizer".getBytes(StandardCharsets.UTF_8));
        Path current = DesktopVoice.install("linux-x64", second.listing, second, voiceDir);
        assertFalse(current.equals(old), "a different list gets a different folder");
        assertFalse(Files.exists(old), "the old version's folder is gone");
        assertTrue(Files.isDirectory(voiceDir.resolve("windows-x64-0123456789ab")),
                "another system's folder is not this system's to remove");
    }

    @Test
    void theModelsFilesAreTheEightTheFetchScriptFetches() throws IOException {
        String script = Files.readString(Path.of("tools/android/fetch-voice-model.sh"));
        for (String name : DesktopVoice.MODEL_FILES) {
            assertTrue(script.contains("\"" + name + " "), name + " is fetched");
        }
        assertEquals(8, DesktopVoice.MODEL_FILES.size());
        String shared = Files.readString(Path.of("native/invmgr_moonshine.c"));
        for (String name : DesktopVoice.MODEL_FILES) {
            assertTrue(shared.contains("\"" + name + "\""), name + " is one the recognizer loads");
        }
    }
}
