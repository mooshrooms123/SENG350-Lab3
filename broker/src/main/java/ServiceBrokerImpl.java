import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import com.zeroc.Ice.Current;
import com.zeroc.Ice.ObjectPrx;

import BusSystem.BusObserverPrx;
import BusSystem.OperatorDisplayPrx;
import BusSystem.RegistryListenerPrx;

// ServiceBrokerImpl
// The central broker of the Broker pattern. It keeps 3 registries:
//   1. servers   (service name -> server proxy), so buses can find the OCC server without knowing its IP
//   2. buses     (busId -> that bus's observer proxy), the subscribers for notifications
//   3. displays  (station name -> operator display proxy)
//
// Variant: DIRECT-CALL broker.
// The broker only hands out the OCC server's proxy. After that the bus sends images straight to the OCC.
// We picked this over a forwarding broker because of the Performance quality attribute:
// a forwarding broker would add an extra network hop to EVERY image and every image would have to go
// through this one process, which would become the bottleneck at 100 buses.
//
// Publish-subscribe coordination:
// When a bus or display joins or leaves, the broker pushes that change out to
//   - every registered server that is a RegistryListener (the OCC), so it knows who to notify
//   - every display, so the operators see the bus tile appear or disappear in real time
//
// Dynamic attach / detach:
// Buses call heartbeat() every 2 seconds. If a bus goes quiet for longer than heartbeatTimeout
// (it crashed, or someone closed the terminal) the broker removes it, same as if it had unregistered.
public class ServiceBrokerImpl implements BusSystem.ServiceBroker {

    // registry 1: service name -> server proxy (for example "OCCIngestion" -> the OCC server)
    private Map<String, ObjectPrx> servers = new ConcurrentHashMap<>();

    // servers that also want to hear about joins and leaves (the OCC server)
    private Map<String, RegistryListenerPrx> listeners = new ConcurrentHashMap<>();

    // registry 2: busId -> that bus's observer (callback) proxy
    private Map<Integer, BusObserverPrx> buses = new ConcurrentHashMap<>();

    // busId -> last time we heard from that bus (System.currentTimeMillis)
    private Map<Integer, Long> lastHeartbeat = new ConcurrentHashMap<>();

    // registry 3: station name -> operator display proxy
    private Map<String, OperatorDisplayPrx> displays = new ConcurrentHashMap<>();

    // ONE background thread sends all the "someone joined / left" updates.
    // Using one thread means updates go out in the same order they happened
    // (a bus can't "leave" on a display before it "joined"), and the bus that is registering
    // doesn't have to wait for every display to be updated before its call returns.
    private ExecutorService notifier = Executors.newSingleThreadExecutor();

    // checks for buses that stopped sending heartbeats
    private ScheduledExecutorService heartbeatChecker = Executors.newSingleThreadScheduledExecutor();

    private long heartbeatTimeout;

    public ServiceBrokerImpl(long heartbeatTimeoutMillis) {
        this.heartbeatTimeout = heartbeatTimeoutMillis;
        // every second, look for buses we haven't heard from in a while
        heartbeatChecker.scheduleAtFixedRate(this::removeSilentBuses, 1, 1, TimeUnit.SECONDS);
    }

    public void stop() {
        heartbeatChecker.shutdownNow();
        notifier.shutdownNow();
    }

    // ---------------------------------------------------------------
    // Registry 1: servers
    // ---------------------------------------------------------------

    // The OCC server calls this when it starts
    @Override
    public void registerServer(String serviceName, ObjectPrx server, Current current) {
        servers.put(serviceName, server);
        System.out.println("[Broker] Server registered: " + serviceName + " at " + server);

        notifier.execute(() -> {
            try {
                // checkedCast asks the server "are you a RegistryListener?", returns null if not
                RegistryListenerPrx listener = RegistryListenerPrx.checkedCast(server);
                if (listener == null) {
                    return;
                }
                listener = timeLimited(listener);
                listeners.put(serviceName, listener);

                // Catch the new server up on everyone who is already here.
                // This means it doesn't matter what order things get started in.
                for (Map.Entry<Integer, BusObserverPrx> bus : buses.entrySet()) {
                    listener.busAttached(bus.getKey(), bus.getValue());
                }
                for (Map.Entry<String, OperatorDisplayPrx> display : displays.entrySet()) {
                    listener.displayAttached(display.getKey(), display.getValue());
                }
            } catch (Exception e) {
                System.out.println("[Broker] Could not reach new server " + serviceName + ": " + e);
            }
        });
    }

    // The OCC server calls this when it shuts down
    @Override
    public void unregisterServer(String serviceName, Current current) {
        servers.remove(serviceName);
        listeners.remove(serviceName);
        System.out.println("[Broker] Server unregistered: " + serviceName);
    }

    // A bus calls this to find the OCC server. This is the "service locator" part of the broker.
    // Returns null if that server isn't running right now, and the bus just tries again a second later.
    @Override
    public ObjectPrx locateServer(String serviceName, Current current) {
        return servers.get(serviceName);
    }

    // ---------------------------------------------------------------
    // Registry 2: buses (the observers / subscribers)
    // ---------------------------------------------------------------

    // A bus calls this when it starts (attach)
    @Override
    public void registerBus(int busId, BusObserverPrx observer, Current current) {
        buses.put(busId, observer);
        lastHeartbeat.put(busId, System.currentTimeMillis());
        System.out.println("[Broker] Bus " + busId + " joined. Active buses: " + buses.size());

        // tell the OCC and the displays about the new bus
        notifier.execute(() -> {
            for (Map.Entry<String, RegistryListenerPrx> listener : listeners.entrySet()) {
                try {
                    listener.getValue().busAttached(busId, observer);
                } catch (Exception e) {
                    dropListener(listener.getKey(), e);
                }
            }
            for (Map.Entry<String, OperatorDisplayPrx> display : displays.entrySet()) {
                try {
                    display.getValue().busJoined(busId);
                } catch (Exception e) {
                    dropDisplay(display.getKey(), e);
                }
            }
        });
    }

    // A bus calls this when it shuts down normally (detach)
    @Override
    public void unregisterBus(int busId, Current current) {
        removeBus(busId, "unregistered");
    }

    // A bus calls this every 2 seconds
    @Override
    public boolean heartbeat(int busId, Current current) {
        if (!buses.containsKey(busId)) {
            // we don't know this bus (maybe we removed it, or the broker restarted), so tell it to register again
            return false;
        }
        lastHeartbeat.put(busId, System.currentTimeMillis());
        return true;
    }

    @Override
    public int[] getActiveBuses(Current current) {
        return buses.keySet().stream().sorted().mapToInt(Integer::intValue).toArray();
    }

    // Takes a bus out of the registry and tells the OCC and displays it's gone
    private void removeBus(int busId, String reason) {
        // remove() returns null if the bus was already gone, so we only announce it once
        if (buses.remove(busId) == null) {
            return;
        }
        lastHeartbeat.remove(busId);
        System.out.println("[Broker] Bus " + busId + " left (" + reason + "). Active buses: " + buses.size());

        notifier.execute(() -> {
            for (Map.Entry<String, RegistryListenerPrx> listener : listeners.entrySet()) {
                try {
                    listener.getValue().busDetached(busId);
                } catch (Exception e) {
                    dropListener(listener.getKey(), e);
                }
            }
            for (Map.Entry<String, OperatorDisplayPrx> display : displays.entrySet()) {
                try {
                    display.getValue().busLeft(busId);
                } catch (Exception e) {
                    dropDisplay(display.getKey(), e);
                }
            }
        });
    }

    // Runs every second. Removes any bus that hasn't sent a heartbeat in heartbeatTimeout ms.
    private void removeSilentBuses() {
        long now = System.currentTimeMillis();
        for (Map.Entry<Integer, Long> entry : lastHeartbeat.entrySet()) {
            if (now - entry.getValue() > heartbeatTimeout) {
                removeBus(entry.getKey(), "no heartbeat for " + (now - entry.getValue()) + " ms");
            }
        }
    }

    // ---------------------------------------------------------------
    // Registry 3: operator displays
    // ---------------------------------------------------------------

    // A display station calls this when it starts
    @Override
    public void registerDisplay(String stationName, OperatorDisplayPrx display, Current current) {
        OperatorDisplayPrx limited = timeLimited(display);
        displays.put(stationName, limited);
        System.out.println("[Broker] Display station joined: " + stationName + ". Active displays: " + displays.size());

        notifier.execute(() -> {
            // tell the OCC so it starts sending frames and alerts to this station
            for (Map.Entry<String, RegistryListenerPrx> listener : listeners.entrySet()) {
                try {
                    listener.getValue().displayAttached(stationName, display);
                } catch (Exception e) {
                    dropListener(listener.getKey(), e);
                }
            }
            // catch the new display up on every bus that is already running
            try {
                for (Integer busId : buses.keySet()) {
                    limited.busJoined(busId);
                }
            } catch (Exception e) {
                dropDisplay(stationName, e);
            }
        });
    }

    // A display station calls this when it shuts down
    @Override
    public void unregisterDisplay(String stationName, Current current) {
        if (displays.remove(stationName) == null) {
            return;
        }
        System.out.println("[Broker] Display station left: " + stationName);
        notifier.execute(() -> {
            for (Map.Entry<String, RegistryListenerPrx> listener : listeners.entrySet()) {
                try {
                    listener.getValue().displayDetached(stationName);
                } catch (Exception e) {
                    dropListener(listener.getKey(), e);
                }
            }
        });
    }

    // ---------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------

    // If a server can't be reached, stop sending it updates (it probably crashed)
    private void dropListener(String serviceName, Exception e) {
        System.out.println("[Broker] Lost contact with server " + serviceName + ", removing it (" + e.getClass().getSimpleName() + ")");
        listeners.remove(serviceName);
        servers.remove(serviceName);
    }

    // If a display can't be reached, stop sending it updates
    private void dropDisplay(String stationName, Exception e) {
        System.out.println("[Broker] Lost contact with display " + stationName + ", removing it (" + e.getClass().getSimpleName() + ")");
        unregisterDisplay(stationName, null);
    }

    // Makes a proxy give up after 3 seconds instead of waiting forever on a dead component.
    // Without this, one crashed display could freeze the notifier thread for everyone.
    private static RegistryListenerPrx timeLimited(RegistryListenerPrx prx) {
        return prx.ice_invocationTimeout(3000);
    }

    private static OperatorDisplayPrx timeLimited(OperatorDisplayPrx prx) {
        return prx.ice_invocationTimeout(3000);
    }
}
