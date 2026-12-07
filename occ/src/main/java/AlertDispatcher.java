import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.imageio.ImageIO;

import BusSystem.BusImage;
import BusSystem.BusObserverPrx;
import BusSystem.OperatorDisplayPrx;

// AlertDispatcher
// Part of the concrete server. Decides who gets told about each image (publish-subscribe):
//   GENERALINTEREST -> EVERY subscribed bus gets "GENERALINTEREST from BUSID"   (1 to all broadcast)
//   CRITICAL        -> ONLY the bus that sent it gets "ACTION for BUSID"        (1 to 1 targeted alert)
//                      and every operator display gets the full image
//   NORMAL, RISK    -> no bus notification, the image is already saved for audit logging
// On top of that, every display gets a small thumbnail of each bus's latest frame
// (at most one per bus every frameEveryMs), so operators can watch the whole fleet live.
//
// The bus and display lists here are a COPY of the broker's registry. The broker pushes changes to us
// (addBus / removeBus / addDisplay / removeDisplay), so we never have to ask the broker on each message.
//
// Performance choices:
//   - notifications are sent ONEWAY and ASYNC. In Assignment 2 we called notifyBus() on each bus one at a
//     time and waited for each answer, so a broadcast to 100 buses meant 100 round trips before the
//     thread could take the next image. Now we just put the message on the wire and move on.
//   - making thumbnails (decode, shrink, re-encode the jpg) is slow, so it happens on a separate
//     small thread pool and never holds up the Ice threads that receive images.
public class AlertDispatcher {

    // busId -> that bus's observer proxy (oneway version)
    private Map<Integer, BusObserverPrx> buses = new ConcurrentHashMap<>();

    // station name -> operator display proxy (oneway version)
    private Map<String, OperatorDisplayPrx> displays = new ConcurrentHashMap<>();

    // busId -> last time we sent that bus's thumbnail to the displays
    private Map<Integer, Long> lastFrameSent = new ConcurrentHashMap<>();

    // 2 threads that only make and send thumbnails / critical images to the displays
    private ExecutorService displayWorkers = Executors.newFixedThreadPool(2);

    private long frameEveryMs;

    // numbers used to measure notification throughput (same idea as Assignment 2)
    private int notificationCount = 0;
    private long firstNotificationTime = 0;

    public AlertDispatcher(long frameEveryMs) {
        this.frameEveryMs = frameEveryMs;
    }

    public void stop() {
        displayWorkers.shutdownNow();
    }

    // ---------------------------------------------------------------
    // the broker tells us (through OCCIngestionProxy) who is around
    // ---------------------------------------------------------------

    public void addBus(int busId, BusObserverPrx observer) {
        // ice_oneway() = "send it and don't wait for a reply"
        buses.put(busId, observer.ice_oneway());
        System.out.println("[OCC] Bus " + busId + " attached. Subscribed buses: " + buses.size());
    }

    public void removeBus(int busId) {
        if (buses.remove(busId) != null) {
            lastFrameSent.remove(busId);
            System.out.println("[OCC] Bus " + busId + " detached. Subscribed buses: " + buses.size());
        }
    }

    public void addDisplay(String stationName, OperatorDisplayPrx display) {
        displays.put(stationName, display.ice_oneway());
        System.out.println("[OCC] Display station " + stationName + " attached. Displays: " + displays.size());
    }

    public void removeDisplay(String stationName) {
        if (displays.remove(stationName) != null) {
            System.out.println("[OCC] Display station " + stationName + " detached. Displays: " + displays.size());
        }
    }

    // ---------------------------------------------------------------
    // routing one image
    // ---------------------------------------------------------------

    public void route(BusImage busImage) {
        if (busImage.tag.equals("GENERALINTEREST")) {
            notifyAllBuses("GENERALINTEREST from " + busImage.busId, busImage.busId, busImage.seq);
        } else if (busImage.tag.equals("CRITICAL")) {
            notifyOriginatingBus("ACTION for " + busImage.busId, busImage.busId, busImage.seq);
            sendCriticalToDisplays(busImage);
        }
        // NORMAL and RISK: nothing to notify

        maybeSendThumbnail(busImage);
    }

    // 1 to all: every subscribed bus (this is the "notify all observers" part of the Observer pattern)
    private void notifyAllBuses(String message, int originBusId, long seq) {
        for (Map.Entry<Integer, BusObserverPrx> entry : buses.entrySet()) {
            sendToBus(entry.getKey(), entry.getValue(), message, originBusId, seq);
        }
    }

    // 1 to 1: look up only the bus that sent the image
    private void notifyOriginatingBus(String message, int busId, long seq) {
        BusObserverPrx observer = buses.get(busId);
        if (observer == null) {
            // that bus isn't subscribed (maybe it just left), the image is still saved either way
            System.out.println("[OCC] CRITICAL from bus " + busId + " but that bus isn't subscribed, no alert sent");
            return;
        }
        // for an ACTION alert the bus being told is also the bus the image came from
        sendToBus(busId, observer, message, busId, seq);
    }

    // Sends one notification without waiting. If the send fails (bus is gone) we drop it from our copy.
    // The broker will also notice the missing heartbeats and tell everyone it left.
    private void sendToBus(int busId, BusObserverPrx observer, String message, int originBusId, long seq) {
        observer.notifyBusAsync(message, originBusId, seq).whenComplete((result, error) -> {
            if (error != null) {
                System.out.println("[OCC] Could not reach bus " + busId + ", removing it");
                buses.remove(busId);
            }
        });
        countNotification();
    }

    // ---------------------------------------------------------------
    // the operator displays (MVC: we feed the controller on each station)
    // ---------------------------------------------------------------

    // CRITICAL images always go to the displays in full size
    private void sendCriticalToDisplays(BusImage busImage) {
        if (displays.isEmpty()) {
            return;
        }
        displayWorkers.execute(() -> {
            for (Map.Entry<String, OperatorDisplayPrx> entry : displays.entrySet()) {
                entry.getValue().showCriticalAlertAsync(busImage).whenComplete((result, error) -> {
                    if (error != null) {
                        removeDisplay(entry.getKey());
                    }
                });
            }
        });
    }

    // Every bus's frames go to the displays as small thumbnails, but at most one per bus every frameEveryMs.
    // That way 28 buses sending often won't flood the operator stations.
    private void maybeSendThumbnail(BusImage busImage) {
        if (frameEveryMs <= 0 || displays.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastFrameSent.get(busImage.busId);
        if (last != null && now - last < frameEveryMs) {
            return; // sent this bus's frame recently, skip this one
        }
        lastFrameSent.put(busImage.busId, now);

        displayWorkers.execute(() -> {
            byte[] thumbnail = makeThumbnail(busImage.image, 320);
            if (thumbnail == null) {
                return;
            }
            for (Map.Entry<String, OperatorDisplayPrx> entry : displays.entrySet()) {
                entry.getValue().showFrameAsync(busImage.busId, busImage.tag, busImage.timestamp, thumbnail)
                        .whenComplete((result, error) -> {
                            if (error != null) {
                                removeDisplay(entry.getKey());
                            }
                        });
            }
        });
    }

    // Shrinks a jpg to the given width (keeps the shape) and returns the new jpg bytes
    private static byte[] makeThumbnail(byte[] jpgBytes, int width) {
        try {
            BufferedImage full = ImageIO.read(new ByteArrayInputStream(jpgBytes));
            if (full == null) {
                return null; // not a picture we can read
            }
            int height = Math.max(1, full.getHeight() * width / full.getWidth());
            BufferedImage small = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = small.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(full, 0, 0, width, height, null);
            g.dispose();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(small, "jpg", out);
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    // Counts one sent notification and prints the rate every 500 notifications
    private synchronized void countNotification() {
        long now = System.currentTimeMillis();
        if (notificationCount == 0) {
            firstNotificationTime = now;
        }
        notificationCount++;
        if (notificationCount % 500 == 0) {
            double seconds = (now - firstNotificationTime) / 1000.0;
            System.out.println("[OCC] Notifications: " + notificationCount + ", Notifications per second: "
                    + String.format("%.1f", notificationCount / seconds));
        }
    }
}
