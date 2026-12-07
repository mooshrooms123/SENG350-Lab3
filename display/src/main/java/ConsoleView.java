import java.io.File;
import java.nio.file.Files;

import BusSystem.BusImage;

// ConsoleView
// A View in MVC that prints to the terminal. Always on, so even with the window open
// the terminal shows each bus joining and leaving (handy to point at in the video).
// If a save folder is given (always in headless mode), every CRITICAL image is saved there.
public class ConsoleView implements FleetModel.Listener {

    private String stationName;
    private FleetModel model;
    private File saveFolder;

    public ConsoleView(String stationName, FleetModel model, String saveFolder) {
        this.stationName = stationName;
        this.model = model;
        if (saveFolder != null) {
            this.saveFolder = new File(saveFolder);
            this.saveFolder.mkdirs();
            System.out.println("[Display " + stationName + "] Saving CRITICAL images to " + this.saveFolder.getPath());
        }
    }

    @Override
    public void busJoined(int busId, int activeBuses) {
        System.out.println("[Display " + stationName + "] Bus " + busId + " joined. Active buses: " + activeBuses
                + " " + idsOnScreen());
    }

    @Override
    public void busLeft(int busId, int activeBuses) {
        System.out.println("[Display " + stationName + "] Bus " + busId + " left. Active buses: " + activeBuses
                + " " + idsOnScreen());
    }

    @Override
    public void frameUpdated(FleetModel.BusTile tile) {
        // frames come in all the time, printing each one would flood the terminal
    }

    @Override
    public void criticalAlert(BusImage busImage, int totalAlerts) {
        System.out.println("[Display " + stationName + "] CRITICAL alert from bus " + busImage.busId
                + " (image " + busImage.seq + ", " + busImage.timestamp + "). Total alerts: " + totalAlerts);

        if (saveFolder != null) {
            try {
                File file = new File(saveFolder, "CRITICAL-bus" + busImage.busId + "-" + busImage.seq + ".jpg");
                Files.write(file.toPath(), busImage.image);
            } catch (Exception e) {
                System.out.println("[Display " + stationName + "] Could not save CRITICAL image: " + e);
            }
        }
    }

    // e.g. "[1, 2, 3, 25]"
    private String idsOnScreen() {
        StringBuilder ids = new StringBuilder("[");
        for (FleetModel.BusTile tile : model.getTiles()) {
            if (ids.length() > 1) {
                ids.append(", ");
            }
            ids.append(tile.busId);
        }
        return ids.append("]").toString();
    }
}
