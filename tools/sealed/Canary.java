import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Does one of the things the seal is there to catch, so sealed.py's self-test can show that each
 * one is caught. Every address below is one set aside for documentation (RFC 5737 and RFC 3849) or
 * a name under example.com, so nothing real could answer even outside the seal.
 *
 * <p>usage: java Canary.java &lt;what&gt;, where what is one of: nothing, lookup, connect-name,
 * connect-ip, udp-ip, connect-ipv6, file-home, file-tmp, resolver-socket, bus, linger.
 */
public class Canary {

    public static void main(String[] args) throws Exception {
        String what = args[0];
        switch (what) {
            case "nothing" -> { }
            case "lookup" -> lookUp("canary.example.com");
            case "connect-name" -> connect(new InetSocketAddress("canary.example.com", 443));
            case "connect-ip" -> connect(new InetSocketAddress(InetAddress.getByName("203.0.113.7"), 443));
            case "udp-ip" -> {
                try (DatagramSocket socket = new DatagramSocket()) {
                    byte[] data = "canary".getBytes(StandardCharsets.US_ASCII);
                    socket.send(new DatagramPacket(data, data.length, InetAddress.getByName("198.51.100.9"), 9));
                }
            }
            case "connect-ipv6" -> connect(new InetSocketAddress(InetAddress.getByName("2001:db8::7"), 443));
            case "file-home" -> write(Path.of(System.getProperty("user.home"), ".cache", "canary", "device-id"));
            case "file-tmp" -> write(Path.of("/tmp", ".ses"));
            case "resolver-socket" -> unix("/run/systemd/resolve/io.systemd.Resolve");
            case "bus" -> unix(System.getenv("DBUS_SESSION_BUS_ADDRESS").replaceFirst("^unix:path=", ""));
            // A process that outlives this one, as an uploader started in the background would.
            case "linger" -> new ProcessBuilder("sleep", "60").start();
            default -> throw new IllegalArgumentException("no such canary: " + what);
        }
        System.out.println("canary: " + what + " done");
    }

    private static void lookUp(String name) {
        try {
            InetAddress.getAllByName(name);
        } catch (IOException e) {
            System.out.println("canary: the lookup failed, as it may: " + e);
        }
    }

    private static void connect(InetSocketAddress address) {
        try (Socket socket = new Socket()) {
            socket.connect(address, 2000);
            socket.getOutputStream().write("canary".getBytes(StandardCharsets.US_ASCII));
        } catch (IOException e) {
            System.out.println("canary: the connection failed, as it may: " + e);
        }
    }

    private static void write(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "canary\n");
    }

    private static void unix(String path) {
        try (SocketChannel channel = SocketChannel.open(UnixDomainSocketAddress.of(path))) {
            channel.write(ByteBuffer.wrap("canary".getBytes(StandardCharsets.US_ASCII)));
        } catch (IOException e) {
            System.out.println("canary: the connection failed, as it may: " + e);
        }
    }
}
