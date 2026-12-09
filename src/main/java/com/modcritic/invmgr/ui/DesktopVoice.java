package com.modcritic.invmgr.ui;

import com.modcritic.invmgr.persist.AppDataDir;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Voice Command's speech recognizer on a desktop: Moonshine, carried inside the jar.
 *
 * <p>The jar holds, under {@code com/modcritic/invmgr/voice/}, the model's eight files in
 * {@code model/} and a folder of native libraries for each system it can listen on,
 * {@code linux-x64/} and {@code windows-x64/}. Each of those has a {@code files.txt} naming every
 * library with its SHA-256 and size, the small bridge library first. Java can load a native
 * library only from a file on disk, so the first time Voice Command listens, the libraries are
 * copied into the app's data folder, under {@code voice/}, and checked against that list. The
 * model is read from the jar straight into the recognizer's memory, so its 136 MB are never on
 * disk twice.
 *
 * <p>Only {@link DesktopListener}'s two threads call in here, one sentence at a time and one thread
 * after the other: the recognizer's thread opens, starts and feeds it, and the microphone thread
 * calls {@link #finish} once that thread has ended. So nothing here is called from two threads at
 * once.
 */
final class DesktopVoice implements DesktopListener.Recognizer {

    /** Where the jar keeps everything Voice Command needs. */
    static final String ROOT = "/com/modcritic/invmgr/voice/";

    /** The model's files, as tools/android/fetch-voice-model.sh fetches them. */
    static final List<String> MODEL_FILES = List.of("adapter.ort", "cross_kv.ort", "decoder_kv.ort",
            "encoder.ort", "frontend.model.ort", "frontend.weights.ort", "streaming_config.json",
            "tokenizer.bin");

    /** One line of a files.txt: a library's name, SHA-256 and size. */
    record Listed(String name, String sha256, long size) {
    }

    /** Reads a file the jar carries, by its path under {@link #ROOT}; the tests stand in for it. */
    interface Resources {
        byte[] read(String path) throws IOException;
    }

    /** The jar's own files. */
    static final Resources JAR = path -> read(ROOT + path);

    /** Whether the model loaded, so the next sentence starts at once. */
    private boolean opened;

    /**
     * The folder of libraries for the system this runs on, such as {@code linux-x64}, or null for a
     * system the jar has none for: a Mac, or anything but a 64-bit Intel or AMD processor.
     */
    static String platform(String osName, String osArch) {
        boolean x64 = "amd64".equals(osArch) || "x86_64".equals(osArch);
        String os = osName.toLowerCase(Locale.ROOT);
        if (!x64) {
            return null;
        }
        if (os.startsWith("linux")) {
            return "linux-x64";
        }
        if (os.startsWith("windows")) {
            return "windows-x64";
        }
        return null;
    }

    static String platform() {
        return platform(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
    }

    /**
     * Whether this copy of the app can listen here: the jar has libraries for this system and the
     * model. A plain build without them, or a Mac, says no. Cheap enough to ask whenever needed.
     */
    static boolean isAvailable() {
        String platform = platform();
        return platform != null && DesktopVoice.class.getResource(ROOT + platform + "/files.txt") != null
                && DesktopVoice.class.getResource(ROOT + "model/" + MODEL_FILES.get(0)) != null;
    }

    @Override
    public int open() {
        if (opened) {
            return 0;
        }
        String platform = platform();
        if (platform == null || !isAvailable()) {
            return -1;
        }
        try {
            byte[] listing = JAR.read(platform + "/files.txt");
            List<Listed> files = parse(listing);
            if (files.size() < 2) {
                System.err.println("InvMgr: Voice Command's library list for " + platform + " is incomplete");
                return -1;
            }
            Path folder = install(platform, listing, JAR, AppDataDir.current().resolve("voice"));
            System.load(folder.resolve(files.get(0).name()).toString());
            Listed moonshine = files.stream().filter(file -> file.name().startsWith("libmoonshine"))
                    .findFirst().orElse(null);
            if (moonshine == null) {
                System.err.println("InvMgr: Voice Command's library list for " + platform + " names no Moonshine");
                return -1;
            }
            int opened = nativeOpen(folder.resolve(moonshine.name()).toString());
            if (opened != 0) {
                System.err.println("InvMgr: Voice Command could not open Moonshine (" + opened + ")");
                return -1;
            }
            for (String name : MODEL_FILES) {
                if (nativeModelFile(name, JAR.read("model/" + name)) != 0) {
                    System.err.println("InvMgr: Voice Command could not take the model's " + name);
                    return -1;
                }
            }
            int loaded = nativeLoad();
            if (loaded != 0) {
                System.err.println("InvMgr: Voice Command's model would not load (" + loaded + ")");
                return -1;
            }
        } catch (IOException | UnsatisfiedLinkError | OutOfMemoryError e) {
            System.err.println("InvMgr: Voice Command could not start its recognizer: " + e);
            return -1;
        }
        opened = true;
        return 0;
    }

    @Override
    public int start() {
        return nativeStart();
    }

    @Override
    public int audio(short[] pcm, int count, int rate) {
        return nativeAudio(pcm, count, rate);
    }

    @Override
    public String text() {
        return nativeText();
    }

    @Override
    public float voiceEnd() {
        return nativeVoiceEnd();
    }

    @Override
    public String finish() {
        return opened ? nativeFinish() : null;
    }

    /** Reads files.txt: one library a line, "name sha256 size". */
    static List<Listed> parse(byte[] listing) {
        List<Listed> files = new ArrayList<>();
        for (String line : new String(listing, StandardCharsets.UTF_8).split("\n")) {
            String[] parts = line.trim().split(" ");
            if (parts.length == 3) {
                files.add(new Listed(parts[0], parts[1], Long.parseLong(parts[2])));
            }
        }
        return files;
    }

    /**
     * Copies the libraries {@code listing} names for {@code platform} out of {@code jar} into a folder
     * under {@code voiceDir} named for the platform and the list's hash, so a new version of the app gets a folder of its
     * own and never loads an old library. A file already there is kept if its size and SHA-256
     * match; anything else is written again, through a temporary file and a rename, so a copy cut
     * short is never mistaken for a whole one. Older versions' folders are then removed, except one
     * whose library another running copy of the app holds open, which Windows will not let go.
     *
     * @return the folder the libraries are in
     */
    static Path install(String platform, byte[] listing, Resources jar, Path voiceDir) throws IOException {
        List<Listed> files = parse(listing);
        String version = platform + "-" + HexFormat.of().formatHex(sha256(listing)).substring(0, 12);
        Path folder = voiceDir.resolve(version);
        Files.createDirectories(folder);
        for (Listed file : files) {
            Path target = folder.resolve(file.name());
            if (Files.isRegularFile(target) && Files.size(target) == file.size()
                    && HexFormat.of().formatHex(sha256(Files.readAllBytes(target))).equals(file.sha256())) {
                continue;
            }
            byte[] bytes = jar.read(platform + "/" + file.name());
            if (bytes.length != file.size() || !HexFormat.of().formatHex(sha256(bytes)).equals(file.sha256())) {
                throw new IOException(file.name() + " in the jar does not match its files.txt entry");
            }
            Path partial = folder.resolve(file.name() + ".part");
            Files.write(partial, bytes);
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        removeOlderVersions(voiceDir, platform, folder);
        return folder;
    }

    private static void removeOlderVersions(Path voiceDir, String platform, Path keep) {
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(voiceDir, platform + "-*")) {
            for (Path old : folders) {
                if (old.equals(keep) || !Files.isDirectory(old)) {
                    continue;
                }
                try (DirectoryStream<Path> inside = Files.newDirectoryStream(old)) {
                    for (Path file : inside) {
                        Files.deleteIfExists(file);
                    }
                }
                Files.deleteIfExists(old);
            }
        } catch (IOException e) {
            // Another copy of the app still has an old library open (Windows refuses to delete
            // it), or the folder is read-only. The new folder works regardless; the old one goes
            // next time.
            System.err.println("InvMgr: an old Voice Command folder could not be removed yet: " + e.getMessage());
        }
    }

    private static byte[] read(String resource) throws IOException {
        try (InputStream in = DesktopVoice.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("the jar has no " + resource);
            }
            return in.readAllBytes();
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            // Every Java runtime is required to have SHA-256.
            throw new IllegalStateException(e);
        }
    }

    private static native int nativeOpen(String moonshinePath);

    private static native int nativeModelFile(String name, byte[] bytes);

    private static native int nativeLoad();

    private static native int nativeStart();

    private static native int nativeAudio(short[] pcm, int count, int rate);

    private static native String nativeText();

    private static native float nativeVoiceEnd();

    private static native String nativeFinish();
}
