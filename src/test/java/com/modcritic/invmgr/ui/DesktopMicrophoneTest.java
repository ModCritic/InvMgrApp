package com.modcritic.invmgr.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The desktop microphone's logic that needs no sound hardware: the names the Settings dropdown
 * shows, and how a read waits for its sound.
 *
 * <p>The descriptions here are in the form Java Sound gives on Linux, "Direct Audio Device: card,
 * device, subdevice", as read from a real machine's mixers on 2026-11-14 ("Direct Audio Device: HDA
 * ATI HDMI, HDMI 0, HDMI 0"); the card names are the ones PipeWire showed on the user's PC.
 */
class DesktopMicrophoneTest {

    private static final int RATE = 16000;
    /** A 25 ms reading at 16,000 samples a second, as the listening code asks for. */
    private static final int PIECE = RATE * DesktopListener.READING_MS / 1000;

    @Test
    @DisplayName("on Linux a device is shown by its card's full name, and saved by Java Sound's")
    void labelsComeFromTheCardsName() {
        List<DesktopMicrophone.Input> inputs = DesktopMicrophone.labeled(List.of(
                new String[] {"Pro [plughw:2,0]", "Direct Audio Device: Pyle USB Microphone Pro, USB Audio, USB Audio"},
                new String[] {"Pro_1 [plughw:3,0]", "Direct Audio Device: Razer Kiyo Pro, USB Audio, USB Audio"}));
        assertEquals(new DesktopMicrophone.Input("Pro [plughw:2,0]", "Pyle USB Microphone Pro"), inputs.get(0));
        assertEquals(new DesktopMicrophone.Input("Pro_1 [plughw:3,0]", "Razer Kiyo Pro"), inputs.get(1));
    }

    @Test
    @DisplayName("two inputs on one card are told apart by the device's own name")
    void twoInputsOnOneCard() {
        List<DesktopMicrophone.Input> inputs = DesktopMicrophone.labeled(List.of(
                new String[] {"Generic [plughw:1,0]", "Direct Audio Device: HD-Audio Generic, ALC897 Analog, ALC897 Analog"},
                new String[] {"Generic [plughw:1,2]", "Direct Audio Device: HD-Audio Generic, ALC897 Alt Analog, ALC897 Alt Analog"},
                new String[] {"Pro [plughw:2,0]", "Direct Audio Device: Pyle USB Microphone Pro, USB Audio, USB Audio"}));
        assertEquals("HD-Audio Generic: ALC897 Analog", inputs.get(0).label());
        assertEquals("HD-Audio Generic: ALC897 Alt Analog", inputs.get(1).label());
        assertEquals("Pyle USB Microphone Pro", inputs.get(2).label(), "a card with one input keeps its plain name");
    }

    @Test
    @DisplayName("two devices of one card with the same name are told apart by their address")
    void twoDevicesWithOneName() {
        // ALSA's loopback card, as the Linux test VMs give it to the app.
        List<DesktopMicrophone.Input> inputs = DesktopMicrophone.labeled(List.of(
                new String[] {"Loopback [plughw:1,0]", "Direct Audio Device: Loopback, Loopback PCM, subdevice #0"},
                new String[] {"Loopback [plughw:1,1]", "Direct Audio Device: Loopback, Loopback PCM, subdevice #0"}));
        assertEquals("Loopback: Loopback PCM (1,0)", inputs.get(0).label());
        assertEquals("Loopback: Loopback PCM (1,1)", inputs.get(1).label());
    }

    @Test
    @DisplayName("a card name with a comma in it stays whole, and other systems keep Java Sound's name")
    void oddDescriptions() {
        List<DesktopMicrophone.Input> inputs = DesktopMicrophone.labeled(List.of(
                new String[] {"Mic [plughw:4,0]", "Direct Audio Device: Acme, Inc. Desk Mic, USB Audio, USB Audio"},
                new String[] {"Microphone (Razer Kiyo Pro)", "Direct Audio Device: DirectSound Capture"},
                new String[] {"Odd [plughw:5,0]", null}));
        assertEquals("Acme, Inc. Desk Mic", inputs.get(0).label());
        assertEquals("Microphone (Razer Kiyo Pro)", inputs.get(1).label(), "Windows' names are already the system's");
        assertEquals("Odd [plughw:5,0]", inputs.get(2).label(), "no description, no better name");
    }

    @Test
    @DisplayName("readings come as the sound does, not in bursts a second apart")
    void readingsComeAsTheSoundDoes() {
        DesktopMicrophone microphone = new DesktopMicrophone(javaSoundLike(true), RATE);
        short[] piece = new short[PIECE];
        List<Long> arrivals = new ArrayList<>();
        long start = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            assertEquals(PIECE, microphone.read(piece));
            arrivals.add(System.nanoTime());
        }
        long longest = 0;
        long previous = start;
        for (long at : arrivals) {
            longest = Math.max(longest, at - previous);
            previous = at;
        }
        // Each reading is 25 ms of sound; a read that let Java Sound wait would take a second.
        assertTrue(longest < 200_000_000L, "the longest wait between readings was " + longest / 1_000_000 + " ms");
        long total = (previous - start) / 1_000_000;
        assertTrue(total >= 450 && total < 900, "20 readings of 25 ms took " + total + " ms");
    }

    @Test
    @DisplayName("a device that stops sending is left to Java Sound's read after half a second, not waited on forever")
    void aDeviceThatStopsIsNotWaitedOnForever() {
        DesktopMicrophone microphone = new DesktopMicrophone(javaSoundLike(false), RATE);
        long start = System.nanoTime();
        assertEquals(0, microphone.read(new short[PIECE]), "nothing read, the line still open");
        long took = (System.nanoTime() - start) / 1_000_000;
        assertTrue(took >= DesktopMicrophone.WAIT_LIMIT_MS - 50 && took < DesktopMicrophone.WAIT_LIMIT_MS + 400,
                "it waited " + took + " ms");
    }

    @Test
    @DisplayName("Linux's own list says which devices record, so the others are never opened")
    void linuxSaysWhichDevicesRecord() {
        // /proc/asound/pcm from the user's main PC, 2026-11-14: two graphics cards' HDMI outputs,
        // the onboard sound, a Razer Kiyo Pro and a Pyle USB microphone.
        List<String> pcm = List.of(
                "00-03: HDMI 0 : HDMI 0 : playback 1",
                "01-09: HDMI 3 : HDMI 3 : playback 1",
                "02-00: ALCS1200A Analog : ALCS1200A Analog : playback 1 : capture 1",
                "02-01: ALCS1200A Digital : ALCS1200A Digital : playback 1",
                "02-02: ALCS1200A Alt Analog : ALCS1200A Alt Analog : capture 1",
                "03-00: USB Audio : USB Audio : capture 1",
                "04-00: USB Audio : USB Audio : capture 1");
        assertEquals(Set.of("2,0", "2,2", "3,0", "4,0"), DesktopMicrophone.alsaRecording(pcm));
        assertEquals("3,0", DesktopMicrophone.alsaAddress("Pro [plughw:3,0]"));
        assertEquals("2,2", DesktopMicrophone.alsaAddress("Generic_1 [plughw:2,2]"));
        assertEquals(null, DesktopMicrophone.alsaAddress("Port Pro [hw:3]"), "a control has no device address");
        assertEquals(null, DesktopMicrophone.alsaAddress("alsa_playback.java [default]"));

        Set<String> recording = DesktopMicrophone.alsaRecording(pcm);
        assertTrue(DesktopMicrophone.worthAsking("Pro [plughw:3,0]", recording));
        assertTrue(DesktopMicrophone.worthAsking("alsa_playback.java [default]", recording), "the default always");
        assertTrue(!DesktopMicrophone.worthAsking("NVidia [plughw:0,3]", recording), "an HDMI output never");
        assertTrue(!DesktopMicrophone.worthAsking("Port Pro [hw:3]", recording), "nor a control");
        assertTrue(DesktopMicrophone.worthAsking("Microphone (USB Audio Device)", null),
                "and without Linux's list, every device");
    }

    @Test
    @DisplayName("recording opens a device the lookup kept, without looking again")
    void recordingOpensAKeptDevice() {
        AtomicInteger system = new AtomicInteger();
        AtomicInteger kiyo = new AtomicInteger();
        DesktopMicrophone.keep(new DesktopMicrophone.Kept(standIn(system, true),
                Map.of("Pro [plughw:3,0]", standIn(kiyo, true))));
        try {
            DesktopMicrophone.open("").close();
            assertEquals(1, system.get(), "System default records from the system's device");
            DesktopMicrophone.open("Pro [plughw:3,0]").close();
            assertEquals(1, kiyo.get(), "a chosen device from its own");
            DesktopMicrophone.open("Gone [plughw:9,0]").close();
            assertEquals(2, system.get(), "and one unplugged since from the system's");
        } finally {
            DesktopMicrophone.keep(DesktopMicrophone.Kept.NOTHING);
        }
    }

    @Test
    @DisplayName("a kept device that will not open makes it look again")
    void aKeptDeviceThatWillNotOpenMakesItLookAgain() {
        AtomicInteger tries = new AtomicInteger();
        DesktopMicrophone.Kept stale = new DesktopMicrophone.Kept(standIn(tries, false), Map.of());
        DesktopMicrophone.keep(stale);
        try {
            DesktopMicrophone.open("");
            assertEquals(DesktopMicrophone.RATES.length, tries.get(), "every rate was tried on the kept device");
            assertTrue(DesktopMicrophone.kept() != stale, "and then the devices were looked up again");
        } finally {
            DesktopMicrophone.keep(DesktopMicrophone.Kept.NOTHING);
        }
    }

    @Test
    @DisplayName("a chosen device that will not open hands over to the system's at once, and looks again behind it")
    void aChosenDeviceThatWillNotOpenHandsOverAtOnce() throws Exception {
        AtomicInteger system = new AtomicInteger();
        AtomicInteger pyle = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        Supplier<List<DesktopMicrophone.Input>> real = DesktopMicrophone.lookupWork;
        // A lookup that takes as long as the test says, as one on the PC that took 17 s.
        DesktopMicrophone.lookupWork = () -> {
            awaitUninterruptibly(release);
            return List.of();
        };
        DesktopMicrophone.keep(new DesktopMicrophone.Kept(standIn(system, true),
                Map.of("Pyle [plughw:4,0]", standIn(pyle, false))));
        CompletableFuture<List<DesktopMicrophone.Input>> again = null;
        try {
            DesktopListener.Microphone microphone = assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> DesktopMicrophone.open("Pyle [plughw:4,0]"), "recording does not wait for a lookup");
            assertNotNull(microphone, "something records");
            assertEquals(DesktopMicrophone.RATES.length, pyle.get(), "the chosen device was tried at every rate");
            assertEquals(1, system.get(), "and the system's device records");
            again = DesktopMicrophone.lookUp();
            assertFalse(again.isDone(), "while the devices are looked up again behind it");
            microphone.close();
        } finally {
            release.countDown();
            if (again != null) {
                again.join();
            }
            DesktopMicrophone.lookupWork = real;
            DesktopMicrophone.keep(DesktopMicrophone.Kept.NOTHING);
        }
    }

    @Test
    @DisplayName("a press while the launch's lookup runs waits for that lookup rather than starting another")
    void aPressDuringTheLaunchLookupSharesIt() throws Exception {
        AtomicInteger lookups = new AtomicInteger();
        AtomicInteger system = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        Supplier<List<DesktopMicrophone.Input>> real = DesktopMicrophone.lookupWork;
        DesktopMicrophone.lookupWork = () -> {
            lookups.incrementAndGet();
            awaitUninterruptibly(release);
            DesktopMicrophone.keep(new DesktopMicrophone.Kept(standIn(system, true), Map.of()));
            return List.of();
        };
        DesktopMicrophone.keep(DesktopMicrophone.Kept.NOTHING);
        CompletableFuture<List<DesktopMicrophone.Input>> launch = DesktopMicrophone.lookUp();
        try {
            CompletableFuture<DesktopListener.Microphone> press =
                    CompletableFuture.supplyAsync(() -> DesktopMicrophone.open(""));
            Thread.sleep(200);
            assertFalse(press.isDone(), "the press waits for the lookup");
            release.countDown();
            DesktopListener.Microphone microphone = press.get(5, TimeUnit.SECONDS);
            assertNotNull(microphone, "and records from what it found");
            assertEquals(1, lookups.get(), "one lookup, shared");
            assertEquals(1, system.get());
            microphone.close();
        } finally {
            release.countDown();
            launch.join();
            DesktopMicrophone.lookupWork = real;
            DesktopMicrophone.keep(DesktopMicrophone.Kept.NOTHING);
        }
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * A device whose lines either open, counting each, or refuse, as one unplugged would.
     */
    private static Mixer standIn(AtomicInteger asked, boolean opens) {
        return (Mixer) Proxy.newProxyInstance(Mixer.class.getClassLoader(), new Class<?>[] {Mixer.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("getLine")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    asked.incrementAndGet();
                    if (!opens) {
                        throw new LineUnavailableException("unplugged");
                    }
                    return idleLine();
                });
    }

    /** A line that opens, starts and closes, and is never read here. */
    private static TargetDataLine idleLine() {
        return (TargetDataLine) Proxy.newProxyInstance(TargetDataLine.class.getClassLoader(),
                new Class<?>[] {TargetDataLine.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "open", "start", "stop", "close":
                            return null;
                        case "isOpen":
                            return true;
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    /**
     * A capture line that behaves as OpenJDK's does: sound arrives at 16,000 16-bit samples a second
     * (or never, when {@code sending} is false), and a read asked for more than is in sleeps for a
     * second, a quarter of a 4-second buffer, before it looks again. A dead line's read reports
     * nothing at once, as Java Sound's does after a device error.
     */
    private static TargetDataLine javaSoundLike(boolean sending) {
        long start = System.nanoTime();
        long[] consumed = {0};
        return (TargetDataLine) Proxy.newProxyInstance(TargetDataLine.class.getClassLoader(),
                new Class<?>[] {TargetDataLine.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "isOpen":
                            return true;
                        case "available":
                            return available(sending, start, consumed);
                        case "read":
                            if (!sending) {
                                return 0;
                            }
                            int wanted = (Integer) args[2];
                            int got = 0;
                            while (got < wanted) {
                                int take = Math.min(wanted - got, available(true, start, consumed));
                                consumed[0] += take;
                                got += take;
                                if (got < wanted) {
                                    Thread.sleep(1000);
                                }
                            }
                            return got;
                        case "stop":
                        case "close":
                            return null;
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private static int available(boolean sending, long start, long[] consumed) {
        if (!sending) {
            return 0;
        }
        long arrived = (System.nanoTime() - start) / 1_000_000 * RATE * 2 / 1000;
        return (int) (arrived - consumed[0]);
    }
}
