package com.modcritic.invmgr.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import javax.sound.sampled.UnsupportedAudioFileException;
import javax.sound.sampled.spi.MixerProvider;

/**
 * A desktop microphone for Voice Command, through Java's own sound support (Java Sound, in the
 * JDK's {@code javax.sound.sampled}), so it needs no library of its own.
 *
 * <p>Java Sound calls each input device a mixer. On Linux its names come from the sound system
 * (ALSA), such as "Pro [plughw:2,0]", and the dropdown shows a better one; see {@link #labeled}. On
 * Windows they are the names Windows shows, such as "Microphone (USB Audio Device)". The recognizer
 * wants 16,000 samples a second; a device that will not record at that rate is asked for 44,100 or
 * 48,000 instead, and the recognizer converts.
 */
final class DesktopMicrophone implements DesktopListener.Microphone {

    /** The rates asked for, best first. */
    static final float[] RATES = {16000, 44100, 48000};

    /**
     * How much sound the device may hold while the listening thread is busy, in seconds, as on
     * the phone, where reading the words back once took 1.74 s.
     */
    static final int BUFFER_SECONDS = 4;

    /** How long a read waits between looks at whether a reading's worth of sound is in. */
    static final int POLL_MS = 5;

    /** How long a read waits that way before leaving it to Java Sound's own read. */
    static final long WAIT_LIMIT_MS = 500;

    /** What Java Sound's ALSA description of a device starts with, before the card's name. */
    private static final String ALSA_DEVICE = "Direct Audio Device: ";

    private final TargetDataLine line;
    private final int rate;
    private byte[] bytes = new byte[0];

    /** The lookup under way, or the last one; see {@link #lookUp}. */
    private static CompletableFuture<List<Input>> lookup;

    /** What a lookup runs: {@link #inputDevices}, or a test's stand-in. */
    static volatile Supplier<List<Input>> lookupWork = DesktopMicrophone::inputDevices;

    /** Where Linux lists every sound device, with whether each can record. */
    static final Path ALSA_DEVICES = Path.of("/proc/asound/pcm");

    /** A Java Sound name's ALSA address, "Pro [plughw:3,0]" giving card 3, device 0. */
    private static final Pattern ALSA_ADDRESS = Pattern.compile("\\[plughw:(\\d+),(\\d+)\\]$");

    /** A line of {@link #ALSA_DEVICES} for a device that records: "03-00: USB Audio : USB Audio : capture 1". */
    private static final Pattern ALSA_CAPTURE = Pattern.compile("^(\\d+)-(\\d+):.*\\bcapture \\d+");

    /**
     * The devices the last lookup found, kept so that recording starts without asking Java Sound
     * again: {@code system} is the one "System default" records from, {@code byName} the others.
     */
    record Kept(Mixer system, Map<String, Mixer> byName) {
        static final Kept NOTHING = new Kept(null, Map.of());

        boolean isEmpty() {
            return system == null && byName.isEmpty();
        }
    }

    private static volatile Kept kept = Kept.NOTHING;

    DesktopMicrophone(TargetDataLine line, int rate) {
        this.line = line;
        this.rate = rate;
    }

    /**
     * One input device: {@code name} is Java Sound's own, which is what Settings saves and what
     * {@link #open} looks for, and {@code label} is what the dropdown shows.
     */
    record Input(String name, String label) {
    }

    /**
     * Looks the input devices up on a thread of its own and hands the list over when it is done.
     * Java Sound asks every device, and on some computers it takes half a minute to answer (a
     * Linux PC with two USB microphones, 2026-11-14), so asking on the app's own thread froze the
     * window for that long, once when Settings opened and again when Voice Command was switched
     * on. A lookup already under way is shared rather than started a second time.
     */
    static synchronized CompletableFuture<List<Input>> lookUp() {
        if (lookup == null || lookup.isDone()) {
            lookup = CompletableFuture.supplyAsync(lookupWork, task -> {
                Thread thread = new Thread(task, "InvMgr microphone lookup");
                thread.setDaemon(true);
                thread.start();
            });
        }
        return lookup;
    }

    /**
     * The input devices that can record what Voice Command needs, in Java Sound's order, without
     * ALSA's own "default" device, which is the route "System default" already takes, and keeps
     * them for {@link #open}. Slow on some computers: see {@link #lookUp}.
     *
     * <p><b>It goes to Java Sound's device providers once, rather than through {@code AudioSystem},
     * and on Linux it asks only the devices Linux says can record.</b> Measured on a Linux PC with
     * two graphics cards' HDMI sound, 2026-11-14: every {@code AudioSystem} call made new providers,
     * and each new provider looks at every sound card again (OpenJDK's
     * {@code DirectAudioDeviceProvider.init}), 0.2 to 1.9 s a time there. Asking each of its 19
     * devices that way took 37 s, 13 of them HDMI outputs and controls that can never record. A
     * provider's own {@code getMixer} does not look again, and {@link #ALSA_DEVICES} says which
     * devices can record without opening any of them.
     */
    static List<Input> inputDevices() {
        long started = System.nanoTime();
        Set<String> recording = alsaRecording();
        Mixer system = null;
        Map<String, Mixer> byName = new LinkedHashMap<>();
        List<String[]> found = new ArrayList<>();
        for (MixerProvider provider : ServiceLoader.load(MixerProvider.class)) {
            for (Mixer.Info info : provider.getMixerInfo()) {
                boolean alsaDefault = info.getName().endsWith(" [default]");
                if (!worthAsking(info.getName(), recording)) {
                    continue;
                }
                Mixer mixer;
                try {
                    mixer = provider.getMixer(info);
                } catch (IllegalArgumentException e) {
                    continue;
                }
                if (!records(mixer)) {
                    continue;
                }
                // The first device that records is the one Java Sound's own default would pick.
                if (system == null) {
                    system = mixer;
                }
                if (!alsaDefault) {
                    byName.put(info.getName(), mixer);
                    found.add(new String[] {info.getName(), info.getDescription()});
                }
            }
        }
        kept = new Kept(system, byName);
        List<Input> inputs = labeled(found);
        // One line a lookup, for anyone wondering why the dropdown takes its time on their computer.
        System.out.println("InvMgr: found " + inputs.size() + " microphone(s) in "
                + (System.nanoTime() - started) / 1_000_000 + " ms"
                + (system == null ? ", and no system default" : "")
                + (inputs.isEmpty() ? "" : ": " + String.join(", ", inputs.stream().map(Input::label).toList())));
        return inputs;
    }

    /** Whether a device can record 16-bit mono at one of {@link #RATES}. */
    private static boolean records(Mixer mixer) {
        for (float rate : RATES) {
            if (mixer.isLineSupported(new DataLine.Info(TargetDataLine.class, format(rate)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The ALSA addresses ("3,0") of the devices Linux says can record, from {@link #ALSA_DEVICES};
     * null where that file is not there, which is everywhere but Linux, and then every device is
     * asked.
     */
    private static Set<String> alsaRecording() {
        try {
            return Files.exists(ALSA_DEVICES) ? alsaRecording(Files.readAllLines(ALSA_DEVICES)) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** The addresses of the recording devices in the lines of {@link #ALSA_DEVICES}. */
    static Set<String> alsaRecording(List<String> lines) {
        Set<String> addresses = new HashSet<>();
        for (String line : lines) {
            Matcher matched = ALSA_CAPTURE.matcher(line);
            if (matched.find()) {
                addresses.add(Integer.parseInt(matched.group(1)) + "," + Integer.parseInt(matched.group(2)));
            }
        }
        return addresses;
    }

    /**
     * Whether to ask the device Java Sound calls {@code name} what it records: always where Linux's
     * list is not there ({@code recording} null), and on Linux only ALSA's default device and the
     * devices the list says record.
     */
    static boolean worthAsking(String name, Set<String> recording) {
        return recording == null || name.endsWith(" [default]") || recording.contains(alsaAddress(name));
    }

    /** The ALSA address in a Java Sound name, "3,0" for "Pro [plughw:3,0]"; null when it has none. */
    static String alsaAddress(String name) {
        Matcher matched = ALSA_ADDRESS.matcher(name);
        return matched.find() ? matched.group(1) + "," + matched.group(2) : null;
    }

    /** Sets what the last lookup found; the tests stand in their own devices. */
    static void keep(Kept devices) {
        kept = devices;
    }

    /** What the last lookup found. */
    static Kept kept() {
        return kept;
    }

    /**
     * Names the input devices for people, from Java Sound's name and description of each.
     *
     * <p>On Linux Java Sound's names are ALSA's short card ids and addresses, "Pro [plughw:2,0]" or
     * "Generic [plughw:1,0]", which say little. Its description of each holds the card's full name:
     * "Direct Audio Device: Pyle USB Microphone Pro, USB Audio, USB Audio" (the card, the device on
     * it, the subdevice). The card's name is the one other programs show (PipeWire builds "Razer
     * Kiyo Pro Analog Stereo" from it), so that is the label, with the device's own name added when
     * two inputs share a card. Elsewhere, Windows among them, Java Sound's own name is already the
     * one the system shows, and is kept.
     *
     * @param found each device's name and description, in order
     */
    static List<Input> labeled(List<String[]> found) {
        List<String[]> cards = new ArrayList<>();
        Map<String, Integer> perCard = new HashMap<>();
        for (String[] device : found) {
            String description = device[1] == null ? "" : device[1];
            String[] parts = description.startsWith(ALSA_DEVICE)
                    ? description.substring(ALSA_DEVICE.length()).split(", ") : new String[0];
            // A card's own name may hold a comma; the device and subdevice are the last two parts.
            String card = parts.length >= 3 ? String.join(", ", List.of(parts).subList(0, parts.length - 2)) : null;
            String place = parts.length >= 3 ? parts[parts.length - 2] : null;
            cards.add(new String[] {card, place});
            if (card != null) {
                perCard.merge(card, 1, Integer::sum);
            }
        }
        List<String> labels = new ArrayList<>();
        Map<String, Integer> perLabel = new HashMap<>();
        for (int i = 0; i < found.size(); i++) {
            String card = cards.get(i)[0];
            String label = card == null || card.isBlank() ? found.get(i)[0]
                    : perCard.get(card) > 1 ? card + ": " + cards.get(i)[1] : card;
            labels.add(label);
            perLabel.merge(label, 1, Integer::sum);
        }
        List<Input> inputs = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) {
            String label = labels.get(i);
            String address = alsaAddress(found.get(i)[0]);
            // Two devices of one card can share a name too (ALSA's loopback card has two "Loopback
            // PCM"s): their address tells them apart.
            if (perLabel.get(label) > 1 && address != null) {
                label += " (" + address + ")";
            }
            inputs.add(new Input(found.get(i)[0], label));
        }
        return inputs;
    }

    /**
     * Opens the input device called {@code device} and starts recording, or the system's default
     * when {@code device} is blank or no longer there (a headset unplugged since it was chosen).
     * Null when nothing would record.
     *
     * <p>It opens a device the last lookup kept, which starts recording at once (0.26 s on the PC
     * measured in {@link #inputDevices}), where asking {@code AudioSystem} for a line took 3.9 s
     * there, long enough to miss the start of a sentence. With nothing kept yet it waits for a
     * lookup, the one started at launch if it is still running.
     *
     * <p>A chosen device that will not open, unplugged since the lookup or held by a program that
     * does not share it, hands over to the system's device at once, and the devices are looked up
     * again behind it for the next sentence: looking first took 17 s on that PC, with nothing
     * recorded meanwhile. Only when the system's device will not open either does it wait for a
     * fresh lookup and try once more.
     */
    static DesktopListener.Microphone open(String device) {
        boolean fresh = false;
        if (kept.isEmpty()) {
            lookUp().join();
            fresh = true;
        }
        Kept devices = kept;
        Mixer wanted = chosen(devices, device);
        DesktopListener.Microphone microphone = openOn(wanted);
        if (microphone == null && !fresh) {
            if (wanted != devices.system() && devices.system() != null) {
                System.err.println("InvMgr: " + device + " would not open, so System default is recording;"
                        + " looking for microphones again");
                lookUp();
                microphone = openOn(devices.system());
            }
            if (microphone == null) {
                lookUp().join();
                microphone = openOn(chosen(kept, device));
            }
        }
        return microphone;
    }

    /** The kept device called {@code device}, or the system's when it is blank or not kept. */
    private static Mixer chosen(Kept devices, String device) {
        Mixer named = device == null || device.isBlank() ? null : devices.byName().get(device);
        return named != null ? named : devices.system();
    }

    /** Starts recording on {@code mixer} at the first rate it takes; null when none, or no mixer. */
    private static DesktopListener.Microphone openOn(Mixer mixer) {
        if (mixer == null) {
            return null;
        }
        for (float rate : RATES) {
            AudioFormat format = format(rate);
            try {
                TargetDataLine line = (TargetDataLine) mixer.getLine(new DataLine.Info(TargetDataLine.class, format));
                try {
                    line.open(format, (int) rate * 2 * BUFFER_SECONDS);
                } catch (LineUnavailableException | IllegalArgumentException e) {
                    // Some devices refuse a buffer that large; their own size still works.
                    line.open(format);
                }
                line.start();
                return new DesktopMicrophone(line, (int) rate);
            } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) {
                System.err.println("InvMgr: the microphone would not record at " + (int) rate + " Hz: " + e.getMessage());
            }
        }
        return null;
    }

    /** 16-bit signed mono, little-endian, which is how the samples are read below. */
    private static AudioFormat format(float rate) {
        return new AudioFormat(rate, 16, 1, true, false);
    }

    @Override
    public int rate() {
        return rate;
    }

    /**
     * Waits for {@code into.length} samples and reads them.
     *
     * <p><b>It waits here, in steps of {@link #POLL_MS}, rather than in Java Sound's read.</b> That
     * read, whenever less sound is in than was asked for, sleeps for a quarter of the line's buffer,
     * at most a second (OpenJDK's {@code DirectAudioDevice}, the same on Linux and Windows): with the
     * 4-second buffer here, a whole second. A 25 ms reading asked for a moment too early then came a
     * second late, and the next forty all at once, so the listening lines jumped in one-second
     * bursts and trailed the voice, and the words came late too. Waiting here keeps the readings 25
     * ms apart, as the sound arrives. After {@link #WAIT_LIMIT_MS} with too little sound in (a device
     * pulled out, say) it leaves it to Java Sound's read, which reports the error as before.
     */
    @Override
    public int read(short[] into) {
        if (bytes.length != into.length * 2) {
            bytes = new byte[into.length * 2];
        }
        long deadline = System.nanoTime() + WAIT_LIMIT_MS * 1_000_000;
        while (line.isOpen() && line.available() < bytes.length && System.nanoTime() < deadline) {
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
        }
        int read = line.read(bytes, 0, bytes.length);
        if (read <= 0) {
            return line.isOpen() ? 0 : -1;
        }
        return toSamples(bytes, read, into);
    }

    @Override
    public void close() {
        line.stop();
        line.close();
    }

    /** Turns {@code count} little-endian bytes into samples; returns how many samples. */
    static int toSamples(byte[] bytes, int count, short[] into) {
        int samples = count / 2;
        for (int i = 0; i < samples; i++) {
            into[i] = (short) ((bytes[2 * i] & 0xff) | (bytes[2 * i + 1] << 8));
        }
        return samples;
    }

    /**
     * A recording played in place of the microphone, at the speed it was recorded, so Voice Command
     * can be tried and measured on a machine with nobody speaking or no microphone at all. The app
     * uses it only when started with {@code -Dinvmgr.voiceFeed=<file>}; the file must be 16-bit
     * mono WAV. Once the recording ends it gives silence, as a quiet room would.
     */
    static DesktopListener.Microphone feed(Path wav) {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(wav.toFile())) {
            AudioFormat format = in.getFormat();
            if (format.getChannels() != 1 || format.getSampleSizeInBits() != 16 || format.isBigEndian()
                    || format.getEncoding() != AudioFormat.Encoding.PCM_SIGNED) {
                System.err.println("InvMgr: the voice feed must be 16-bit mono WAV: " + wav);
                return null;
            }
            byte[] bytes = in.readAllBytes();
            short[] samples = new short[bytes.length / 2];
            toSamples(bytes, bytes.length, samples);
            return new Feed(samples, (int) format.getSampleRate());
        } catch (IOException | UnsupportedAudioFileException e) {
            System.err.println("InvMgr: the voice feed could not be read: " + e.getMessage());
            return null;
        }
    }

    /** Plays a recording out at the rate it was made. */
    private static final class Feed implements DesktopListener.Microphone {

        private final short[] samples;
        private final int rate;
        private final long startedNanos = System.nanoTime();
        private long played;

        Feed(short[] samples, int rate) {
            this.samples = samples;
            this.rate = rate;
        }

        @Override
        public int rate() {
            return rate;
        }

        @Override
        public int read(short[] into) {
            long due = startedNanos + (played + into.length) * 1_000_000_000L / rate;
            long wait = due - System.nanoTime();
            if (wait > 0) {
                try {
                    Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return -1;
                }
            }
            for (int i = 0; i < into.length; i++) {
                long at = played + i;
                into[i] = at < samples.length ? samples[(int) at] : 0;
            }
            played += into.length;
            return into.length;
        }

        @Override
        public void close() {
            // Nothing is held open: the recording was read into memory.
        }
    }
}
