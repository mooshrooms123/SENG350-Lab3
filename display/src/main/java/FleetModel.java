import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

import BusSystem.BusImage;

// FleetModel
// The Model in MVC. Holds what the operator needs to know:
//   - which buses are active right now, and for each one its latest thumbnail, tag and time
//   - how many CRITICAL alerts came in, and the most recent CRITICAL image
// It has no Swing or Ice code in it. When something changes it tells its listeners (the views),
// which is the Observer pattern again, this time inside the display station.
public class FleetModel {

    // what the operator sees for one bus
    public static class BusTile {
        public int busId;
        public String tag = "-";
        public String timestamp = "waiting for first frame";
        public byte[] thumbnail;
        public long lastCriticalMs = 0;   // when this bus last had a CRITICAL event (0 = never)
    }

    // the views implement this so the model can tell them about changes
    public interface Listener {
        void busJoined(int busId, int activeBuses);
        void busLeft(int busId, int activeBuses);
        void frameUpdated(BusTile tile);
        void criticalAlert(BusImage busImage, int totalAlerts);
    }

    // busId -> tile. TreeMap keeps the buses sorted by id for the grid.
    private Map<Integer, BusTile> tiles = new TreeMap<>();

    private int criticalCount = 0;
    private BusImage lastCritical;

    private List<Listener> listeners = new CopyOnWriteArrayList<>();

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public void addBus(int busId) {
        int active;
        synchronized (this) {
            if (tiles.containsKey(busId)) {
                return; // already have it
            }
            BusTile tile = new BusTile();
            tile.busId = busId;
            tiles.put(busId, tile);
            active = tiles.size();
        }
        for (Listener l : listeners) {
            l.busJoined(busId, active);
        }
    }

    public void removeBus(int busId) {
        int active;
        synchronized (this) {
            if (tiles.remove(busId) == null) {
                return; // didn't have it
            }
            active = tiles.size();
        }
        for (Listener l : listeners) {
            l.busLeft(busId, active);
        }
    }

    public void updateFrame(int busId, String tag, String timestamp, byte[] thumbnail) {
        BusTile tile;
        synchronized (this) {
            tile = tiles.get(busId);
            if (tile == null) {
                // a late frame from a bus that already left, ignore it so the tile doesn't come back
                return;
            }
            tile.tag = tag;
            tile.timestamp = timestamp;
            tile.thumbnail = thumbnail;
        }
        for (Listener l : listeners) {
            l.frameUpdated(tile);
        }
    }

    public void criticalAlert(BusImage busImage) {
        int total;
        synchronized (this) {
            criticalCount++;
            total = criticalCount;
            lastCritical = busImage;
            BusTile tile = tiles.get(busImage.busId);
            if (tile != null) {
                tile.lastCriticalMs = System.currentTimeMillis();
            }
        }
        for (Listener l : listeners) {
            l.criticalAlert(busImage, total);
        }
    }

    // ---- read only access for the views ----

    public synchronized List<BusTile> getTiles() {
        return new ArrayList<>(tiles.values());
    }

    public synchronized int getActiveBusCount() {
        return tiles.size();
    }

    public synchronized int getCriticalCount() {
        return criticalCount;
    }

    public synchronized BusImage getLastCritical() {
        return lastCritical;
    }
}
