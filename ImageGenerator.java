import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

// ImageGenerator
// Takes a batch of real screenshots and saves them as jpgs in a folder.
// The bus simulator can then use them with --source pool:<folder> for the benchmarks.
// (For the video demo you don't need this, the buses take live screenshots.)
//
// How to run (needs a screen, so at a lab computer, over ssh -Y, or inside scripts/xvfb_camera.sh):
//   javac ImageGenerator.java
//   java ImageGenerator pool 100          100 screenshots, 1 second apart, into ./pool
//   java ImageGenerator pool 100 250      same but 250 ms apart
//   java ImageGenerator pool 100 250 0.5  same but shrunk to half size (matches the live --scale 0.5 default)
public class ImageGenerator {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("Usage: java ImageGenerator <folder> <numImages> [delayMs] [scale]");
            return;
        }
        String folderName = args[0];
        int numImages = Integer.parseInt(args[1]);
        long delay = args.length > 2 ? Long.parseLong(args[2]) : 1000;
        double scale = args.length > 3 ? Double.parseDouble(args[3]) : 0.5;

        // no screen = Robot can't work, so explain how to fix it instead of crashing
        if (GraphicsEnvironment.isHeadless()) {
            System.out.println("No screen found. Run this at the lab computer itself, over ssh -Y,");
            System.out.println("or inside the virtual screen script: scripts/xvfb_camera.sh java ImageGenerator pool 100");
            return;
        }

        File folder = new File(folderName);
        folder.mkdirs();

        // Initialize Robot for screen capturing and get the main display size
        Robot robot = new Robot();
        Rectangle screenRect = new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());

        for (int i = 0; i < numImages; i++) {
            // Take the screenshot
            BufferedImage screenCapture = robot.createScreenCapture(screenRect);

            // shrink it if asked (smaller images = less network and disk load)
            if (scale < 1.0) {
                int w = (int) (screenCapture.getWidth() * scale);
                int h = (int) (screenCapture.getHeight() * scale);
                BufferedImage small = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                small.getGraphics().drawImage(screenCapture, 0, 0, w, h, null);
                screenCapture = small;
            }

            // Save the screenshot to the folder (zero padded names so they sort in order)
            ImageIO.write(screenCapture, "jpg", new File(folder, String.format("image_%04d.jpg", i)));
            System.out.println("Captured screenshot " + (i + 1) + " of " + numImages);

            // Wait before the next screenshot (skip delay on the last image)
            if (i < numImages - 1) {
                Thread.sleep(delay);
            }
        }
    }
}
