import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.zeroc.Ice.ObjectPrx;

import BusSystem.BusImage;
import BusSystem.BusObserverPrx;
import BusSystem.OCCIngestionPrx;
import BusSystem.ServiceBrokerPrx;

// BusCameraProxy
// The client-side proxy of the Broker pattern. The bus (BusUnit) just calls send(image),
// and this class takes care of everything to do with the network:
//   - registering this bus and its observer with the broker (attach), and unregistering (detach)
//   - asking the broker where the OCC server is (no hardcoded server address anywhere)
//   - sending a heartbeat to the broker every 2 seconds so it knows we're still alive
//   - if the OCC stops answering, looking it up in the broker again and retrying once
// Ice's generated OCCIngestionPrx does the actual marshaling of the BusImage into bytes.
public class BusCameraProxy {

    private ServiceBrokerPrx broker;
    private int busId;
    private BusObserverPrx myObserver;
    private ScheduledExecutorService heartbeatThreads;
    private ScheduledFuture<?> heartbeatTask;

    // the OCC server, found through the broker (volatile because the heartbeat thread can see it too)
    private volatile OCCIngestionPrx occ;
    private volatile boolean connected = false;

    public BusCameraProxy(ServiceBrokerPrx broker, int busId, BusObserverPrx myObserver,
            ScheduledExecutorService heartbeatThreads) {
        this.broker = broker;
        this.busId = busId;
        this.myObserver = myObserver;
        this.heartbeatThreads = heartbeatThreads;
    }

    // Attach: register with the broker, start heartbeats, and find the OCC
    public void connect() throws InterruptedException {
        broker.registerBus(busId, myObserver);
        connected = true;
        System.out.println("[Bus " + busId + "] Registered with broker");

        heartbeatTask = heartbeatThreads.scheduleAtFixedRate(this::sendHeartbeat, 2, 2, TimeUnit.SECONDS);

        findOcc();

        // give the broker a moment to pass our registration on to the OCC,
        // otherwise our very first CRITICAL alert could arrive before the OCC knows about us
        Thread.sleep(500);
    }

    // Asks the broker for the OCC server, and keeps asking every second until one is running.
    // This is the service locator in action: the bus only knows the broker's address.
    private void findOcc() throws InterruptedException {
        boolean printed = false;
        while (true) {
            try {
                ObjectPrx found = broker.locateServer("OCCIngestion");
                if (found != null) {
                    occ = OCCIngestionPrx.uncheckedCast(found);
                    System.out.println("[Bus " + busId + "] Broker says the OCC is at " + found);
                    return;
                }
            } catch (Exception e) {
                // the broker itself isn't answering, keep trying
            }
            if (!printed) {
                System.out.println("[Bus " + busId + "] No OCC server registered with the broker yet, waiting...");
                printed = true;
            }
            Thread.sleep(1000);
        }
    }

    // Sends one image to the OCC. Returns true if the OCC got it and stored it.
    public boolean send(BusImage busImage) throws InterruptedException {
        try {
            occ.sendBusImage(busImage);
            return true;
        } catch (Exception e) {
            // the OCC we had might have stopped or moved, so ask the broker again and try one more time
            System.out.println("[Bus " + busId + "] Lost the OCC (" + e.getClass().getSimpleName() + "), looking it up again");
            findOcc();
            try {
                occ.sendBusImage(busImage);
                return true;
            } catch (Exception again) {
                System.out.println("[Bus " + busId + "] Image " + busImage.seq + " failed");
                return false;
            }
        }
    }

    // Asks the broker how many buses are registered right now (-1 if the broker doesn't answer)
    public int activeBusCount() {
        try {
            return broker.getActiveBuses().length;
        } catch (Exception e) {
            return -1;
        }
    }

    // Runs every 2 seconds on a heartbeat thread
    private void sendHeartbeat() {
        if (!connected) {
            return;
        }
        try {
            boolean known = broker.heartbeat(busId);
            if (!known) {
                // the broker forgot us (it restarted, or we were too quiet), so register again
                System.out.println("[Bus " + busId + "] Broker didn't know us, registering again");
                broker.registerBus(busId, myObserver);
            }
        } catch (Exception e) {
            System.out.println("[Bus " + busId + "] Broker not answering heartbeat");
        }
    }

    // Detach: stop heartbeats and unregister from the broker. Safe to call more than once.
    public void disconnect() {
        if (!connected) {
            return;
        }
        connected = false;
        if (heartbeatTask != null) {
            heartbeatTask.cancel(false);
        }
        try {
            broker.unregisterBus(busId);
            System.out.println("[Bus " + busId + "] Unregistered from broker");
        } catch (Exception e) {
            System.out.println("[Bus " + busId + "] Could not reach broker to unregister (it will time us out)");
        }
    }
}
