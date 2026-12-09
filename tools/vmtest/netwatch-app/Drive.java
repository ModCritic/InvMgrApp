import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.event.InputEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Presses InvMgr's microphone button on the screen, waits while Voice Command listens, and saves a
 * picture of the screen.
 *
 * <p>usage: java Drive.java &lt;milliseconds to wait after pressing&gt; &lt;picture.png&gt;
 *
 * <p>Finds the button by color rather than by a fixed position: the window's top edge is the first
 * row of the top bar's #252525 down the middle of the screen, and the microphone button is the last
 * thing on the bar, so the rightmost pixel of a button's #555555 border on the bar's middle row is
 * its right edge. With Voice Command off the button's border is #444444, and the rightmost #555555
 * would be the Menu button's, which the picture would then show open.
 */
public class Drive {

    private static final int TOP_BAR = 0x252525;
    private static final int BUTTON_BORDER = 0x555555;

    public static void main(String[] args) throws Exception {
        long waitMs = Long.parseLong(args[0]);
        File picture = new File(args[1]);
        Robot robot = new Robot();
        Rectangle screen = new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());

        int top = -1;
        long deadline = System.currentTimeMillis() + 180_000;
        while (top < 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(1000);
            top = windowTop(robot.createScreenCapture(screen), screen.width / 2);
        }
        if (top < 0) {
            ImageIO.write(robot.createScreenCapture(screen), "png", picture);
            System.out.println("Drive: no InvMgr window appeared in 3 minutes; the screen is in " + picture);
            System.exit(1);
        }
        // Let the window finish its first layout.
        Thread.sleep(3000);
        BufferedImage shot = robot.createScreenCapture(screen);
        int row = top + 21;
        int right = -1;
        for (int x = 0; x < shot.getWidth(); x++) {
            if ((shot.getRGB(x, row) & 0xFFFFFF) == BUTTON_BORDER) {
                right = x;
            }
        }
        if (right < 0) {
            ImageIO.write(shot, "png", picture);
            System.out.println("Drive: no button border on the top bar's row " + row + "; the screen is in " + picture);
            System.exit(1);
        }
        robot.mouseMove(right - 13, row);
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        System.out.println("Drive: pressed (" + (right - 13) + ", " + row + "), the window's top at " + top);
        Thread.sleep(waitMs);
        ImageIO.write(robot.createScreenCapture(screen), "png", picture);
        System.out.println("Drive: the screen " + waitMs / 1000 + " s later is in " + picture);
    }

    private static int windowTop(BufferedImage shot, int column) {
        for (int y = 0; y < shot.getHeight(); y++) {
            if ((shot.getRGB(column, y) & 0xFFFFFF) == TOP_BAR) {
                return y;
            }
        }
        return -1;
    }
}
