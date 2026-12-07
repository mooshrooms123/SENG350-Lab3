import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.imageio.ImageIO;

// BusCamera
// Simulates the bus's camera. Two modes:
//
//   live              takes a real screenshot of this computer's screen every time.
//                     Use this for the video demo, so what the team does on each lab computer
//                     shows up at the OCC. Needs a real screen: run it at the computer itself,
//                     over ssh -Y, or inside scripts/xvfb_camera.sh.
//
//   pool:<folder>     loads jpgs that were captured earlier (with ImageGenerator) and cycles
//                     through them. Use this for the 50 and 100 bus benchmarks, so the numbers
//                     measure our system and not the cost of taking screenshots.
//
// One camera is shared by all the buses running in the same program.
public class BusCamera {

    private boolean live;
    private double scale;
    private long minGapMs;

    // live mode
    private Robot robot;
    private Rectangle screen;
    private byte[] lastFrame;
    private long lastCaptureMs = 0;
    private int timedCaptures = 0;

    // pool mode
    private List<byte[]> pool = new ArrayList<>();
    private int poolIndex = 0;

    // source is "live" or "pool:<folder>"
    // minGapMs: if several buses ask for a frame within this many ms, they all get the same screenshot.
    //   This is "one camera per computer": 25 buses in one program don't take 25 screenshots each round.
    public static BusCamera create(String source, double scale, long minGapMs) throws Exception {
        BusCamera camera = new BusCamera();
        camera.scale = scale;
        camera.minGapMs = minGapMs;

        if (source.equals("live")) {
            camera.live = true;
            camera.startLive();
        } else if (source.startsWith("pool:")) {
            camera.live = false;
            camera.loadPool(source.substring(5));
        } else {
            throw new IllegalArgumentException("--source must be live or pool:<folder>, got " + source);
        }
        return camera;
    }

    private void startLive() throws Exception {
        // no screen = Robot can't work, so explain how to fix it instead of crashing with a long error
        if (GraphicsEnvironment.isHeadless()) {
            System.out.println("[Camera] No screen found, so live screenshots can't work here.");
            System.out.println("[Camera] Fix: run this at the lab computer itself, or use ssh -Y,");
            System.out.println("[Camera]      or run it inside scripts/xvfb_camera.sh,");
            System.out.println("[Camera]      or use --source pool:<folder> with screenshots taken earlier.");
            System.exit(1);
        }
        robot = new Robot();
        screen = new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
        System.out.println("[Camera] Live screenshots of the " + screen.width + "x" + screen.height
                + " screen, scaled by " + scale + ". Cores on this computer: " + Runtime.getRuntime().availableProcessors());
    }

    private void loadPool(String folderName) throws Exception {
        File folder = new File(folderName);
        File[] files = folder.listFiles((dir, name) -> name.toLowerCase().endsWith(".jpg"));
        if (files == null || files.length == 0) {
            System.out.println("[Camera] No .jpg files in " + folder.getAbsolutePath());
            System.out.println("[Camera] Make some first: java ImageGenerator " + folderName + " 100");
            System.exit(1);
        }
        Arrays.sort(files);
        for (File file : files) {
            pool.add(Files.readAllBytes(file.toPath()));
        }
        System.out.println("[Camera] Loaded " + pool.size() + " screenshots from " + folder.getPath());
    }

    // Returns the next camera frame as jpg bytes.
    // synchronized so buses sharing the camera take turns.
    public synchronized byte[] nextFrame() throws Exception {
        if (!live) {
            byte[] frame = pool.get(poolIndex);
            poolIndex = (poolIndex + 1) % pool.size();
            return frame;
        }

        // another bus just took a screenshot, reuse it
        long now = System.currentTimeMillis();
        if (lastFrame != null && now - lastCaptureMs < minGapMs) {
            return lastFrame;
        }

        long start = System.nanoTime();
        BufferedImage shot = robot.createScreenCapture(screen);
        BufferedImage smaller = shrink(shot, scale);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(smaller, "jpg", out);
        lastFrame = out.toByteArray();
        lastCaptureMs = System.currentTimeMillis();

        // print how long the first 5 screenshots took, so you can see the real cost on a lab computer
        if (timedCaptures < 5) {
            timedCaptures++;
            System.out.println("[Camera] Screenshot + jpg took " + (System.nanoTime() - start) / 1_000_000
                    + " ms, size " + lastFrame.length / 1024 + " KB");
        }
        return lastFrame;
    }

    // Shrinks the image by the scale (0.5 = half width and half height). 1.0 = leave it alone.
    private static BufferedImage shrink(BufferedImage image, double scale) {
        if (scale >= 1.0) {
            return image;
        }
        int width = Math.max(1, (int) (image.getWidth() * scale));
        int height = Math.max(1, (int) (image.getHeight() * scale));
        BufferedImage small = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        small.getGraphics().drawImage(image, 0, 0, width, height, null);
        return small;
    }
}
