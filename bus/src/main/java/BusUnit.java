import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Random;

import BusSystem.BusImage;

// BusUnit
// One simulated bus. This is the "client" in the Broker pattern.
// Its job is the bus side of the domain: take a camera frame, decide its tag, and send it.
// Everything to do with the network (finding the OCC through the broker, registering,
// heartbeats, retrying) is handled by its BusCameraProxy, the client-side proxy.
//
// Loop:
//   every <interval> ms -> take a frame -> pick a tag -> send it through the proxy -> record the timing
public class BusUnit implements Runnable {

    private static final String[] TAGS = {"NORMAL", "RISK", "CRITICAL", "GENERALINTEREST"};
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private int busId;
    private BusCamera camera;
    private BusCameraProxy proxy;
    private BusAlertReceiver receiver;
    private BusResultsLog log;
    private long interval;
    private int count;
    private int[] mix;
    private long startAt;
    private int waitForBuses;
    private String resultsFolder;

    // set to false by Ctrl+C (volatile so the bus thread sees the change right away)
    private volatile boolean running = true;

    // Picks tags at random but with a fixed seed per bus, so every run of the experiment
    // gets the same sequence of tags and the runs are fair to compare
    private Random random;

    public BusUnit(int busId, BusCamera camera, BusCameraProxy proxy, BusAlertReceiver receiver,
            BusResultsLog log, long interval, int count, int[] mix, long startAt, int waitForBuses, String resultsFolder) {
        this.busId = busId;
        this.camera = camera;
        this.proxy = proxy;
        this.receiver = receiver;
        this.log = log;
        this.interval = interval;
        this.count = count;
        this.mix = mix;
        this.startAt = startAt;
        this.waitForBuses = waitForBuses;
        this.resultsFolder = resultsFolder;
        this.random = new Random(busId * 7919L);
    }

    public void stopRunning() {
        running = false;
    }

    @Override
    public void run() {
        try {
            // register with the broker and look up the OCC server
            proxy.connect();

            // Wait so every bus starts sending together.
            // --waitForBuses N: wait until the broker says N buses have registered (what the experiment script uses).
            //   This doesn't depend on the clock, which matters because the lab computers' clocks are
            //   minutes apart from each other, so a shared clock time made buses start at different moments.
            // --startAt <epochMs>: wait until that clock time (only fair if all the clocks agree).
            if (waitForBuses > 0) {
                waitForFleet();
            } else {
                waitUntil(startAt);
            }

            long nextSend = System.nanoTime();
            long seq = 0;

            while (running && (count == 0 || seq < count)) {
                seq++;

                // 1. take a camera frame (a screenshot) and pick its tag
                byte[] frame = camera.nextFrame();
                String tag = pickTag();
                String timestamp = LocalDateTime.now().format(FORMAT);
                BusImage busImage = new BusImage(busId, seq, tag, timestamp, frame);

                // 2. record the send time. For CRITICAL we also tell the receiver to expect an
                //    ACTION alert for this seq, so it can work out the round trip when the alert comes back.
                long sendNanos = System.nanoTime();
                log.recordSend(seq, tag, System.currentTimeMillis());
                if (tag.equals("CRITICAL")) {
                    receiver.expectAlert(seq, sendNanos);
                }

                // 3. send it (the proxy handles finding the OCC and retrying)
                boolean ok = proxy.send(busImage);
                long ackNanos = System.nanoTime();

                // ack time = how long sendBusImage took to come back (image received AND stored)
                log.recordAck(seq, ok, (ackNanos - sendNanos) / 1_000_000.0);

                // 4. wait for the next slot. We keep a fixed rate ("one image every N ms"),
                //    so the time spent sending counts toward the wait.
                nextSend += interval * 1_000_000L;
                long sleepNanos = nextSend - System.nanoTime();
                if (sleepNanos > 0) {
                    Thread.sleep(sleepNanos / 1_000_000L, (int) (sleepNanos % 1_000_000L));
                } else {
                    // we fell behind (the OCC is slow), start the timing fresh instead of
                    // sending a burst to "catch up"
                    nextSend = System.nanoTime();
                }
            }

            // If we finished on our own (--count), keep listening for a bit so we still receive
            // GENERALINTEREST broadcasts from buses that are still sending. We stop once nothing has
            // arrived for 5 seconds (or after 60 seconds at most).
            if (running) {
                System.out.println("[Bus " + busId + "] Done sending " + seq + " images, waiting for the last notifications");
                receiver.waitForQuiet(5000, 60000);
            }

        } catch (InterruptedException e) {
            // Ctrl+C while sleeping, just fall through and clean up
        } catch (Exception e) {
            System.out.println("[Bus " + busId + "] Stopped because of an error: " + e);
            e.printStackTrace();
        } finally {
            // always unregister from the broker (detach) and save our CSV
            proxy.disconnect();
            log.writeToFiles(resultsFolder, receiver.getGeneralInterestReceived());
        }
    }

    // Picks NORMAL, RISK, CRITICAL or GENERALINTEREST using the --mix percentages
    // e.g. mix 70,10,10,10: a random number 0-99 under 70 is NORMAL, 70-79 is RISK, 80-89 CRITICAL, 90-99 GENERALINTEREST
    private String pickTag() {
        int roll = random.nextInt(100);
        int total = 0;
        for (int i = 0; i < 4; i++) {
            total += mix[i];
            if (roll < total) {
                return TAGS[i];
            }
        }
        return TAGS[0];
    }

    // Checks with the broker every 200 ms until waitForBuses buses have registered (gives up after 3 minutes)
    private void waitForFleet() throws InterruptedException {
        System.out.println("[Bus " + busId + "] Waiting for all " + waitForBuses + " buses to register with the broker");
        long giveUpAt = System.currentTimeMillis() + 180_000;
        while (running && System.currentTimeMillis() < giveUpAt) {
            if (proxy.activeBusCount() >= waitForBuses) {
                return;
            }
            Thread.sleep(200);
        }
        if (running) {
            System.out.println("[Bus " + busId + "] Only " + proxy.activeBusCount() + " of " + waitForBuses
                    + " buses registered after 3 minutes, starting anyway");
        }
    }

    private void waitUntil(long epochMs) throws InterruptedException {
        long wait = epochMs - System.currentTimeMillis();
        if (wait > 0) {
            System.out.println("[Bus " + busId + "] Waiting " + wait + " ms for the common start time");
            Thread.sleep(wait);
        }
    }
}
