import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.ServiceLoader;
import java.util.Set;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Line;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import javax.sound.sampled.spi.MixerProvider;

/**
 * Measures where Java Sound's time goes on this computer, for InvMgr's Voice Command: how long
 * listing the sound devices takes, whether a second listing is faster, how long the system's
 * default takes to find, what each recording device can record, and Linux's own list of the
 * devices, which says which can record without opening any. Runs with nothing but a JDK.
 *
 * usage: java MicCheck.java
 */
public class MicCheck {
    public static void main(String[] args) throws Exception {
        System.out.println("Java " + System.getProperty("java.version"));
        for (MixerProvider provider : ServiceLoader.load(MixerProvider.class)) {
            long t = System.nanoTime();
            int count = provider.getMixerInfo().length;
            System.out.printf("provider %s: %d devices in %d ms%n", provider.getClass().getSimpleName(), count, ms(t));
        }
        long t = System.nanoTime();
        Mixer.Info[] infos = AudioSystem.getMixerInfo();
        System.out.printf("AudioSystem.getMixerInfo, first time: %d ms%n", ms(t));
        t = System.nanoTime();
        AudioSystem.getMixerInfo();
        System.out.printf("AudioSystem.getMixerInfo, second time: %d ms%n", ms(t));

        AudioFormat mono16 = new AudioFormat(16000, 16, 1, true, false);
        t = System.nanoTime();
        try {
            TargetDataLine line = AudioSystem.getTargetDataLine(mono16);
            long found = ms(t);
            t = System.nanoTime();
            line.open(mono16);
            line.close();
            System.out.printf("System default: found in %d ms, opened and closed in %d ms%n", found, ms(t));
        } catch (Exception e) {
            System.out.printf("System default: none after %d ms (%s)%n", ms(t), e.getMessage());
        }

        for (Mixer.Info info : infos) {
            if (!info.getName().contains("plughw") && !info.getName().contains("[default]")) {
                continue;
            }
            t = System.nanoTime();
            Mixer mixer = AudioSystem.getMixer(info);
            long first = ms(t);
            t = System.nanoTime();
            AudioSystem.getMixer(info);
            long again = ms(t);
            Set<String> formats = new LinkedHashSet<>();
            for (Line.Info lineInfo : mixer.getTargetLineInfo()) {
                if (lineInfo instanceof DataLine.Info dataInfo) {
                    for (AudioFormat format : dataInfo.getFormats()) {
                        formats.add(format.getEncoding() + " " + format.getSampleSizeInBits() + "-bit "
                                + format.getChannels() + "ch " + (format.getSampleRate() < 0 ? "any rate" : (int) format.getSampleRate() + "Hz")
                                + (format.getSampleSizeInBits() > 8 ? (format.isBigEndian() ? " big-endian" : " little-endian") : ""));
                    }
                }
            }
            System.out.printf("%n[%s] got in %d ms, again in %d ms; records: %s%n", info.getName(), first, again,
                    formats.isEmpty() ? "nothing" : "");
            int shown = 0;
            for (String format : formats) {
                if (shown++ == 16) {
                    System.out.println("    ... " + (formats.size() - 16) + " more");
                    break;
                }
                System.out.println("    " + format);
            }
        }
        Path pcm = Path.of("/proc/asound/pcm");
        if (Files.exists(pcm)) {
            System.out.println("\n/proc/asound/pcm:");
            System.out.print(Files.readString(pcm));
        }
    }

    private static long ms(long since) {
        return (System.nanoTime() - since) / 1_000_000;
    }
}
