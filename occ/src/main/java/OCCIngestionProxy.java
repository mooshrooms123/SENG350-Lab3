import com.zeroc.Ice.Current;

import BusSystem.BusImage;
import BusSystem.BusObserverPrx;
import BusSystem.OperatorDisplayPrx;

// OCCIngestionProxy
// The server-side proxy of the Broker pattern (this used to be ChatManagerImp in Assignment 2).
// Ice does the low level part for us: it receives the marshaled byte stream off the network
// and turns it back into a BusImage object before calling sendBusImage().
// This class then unpacks the message and hands each job to the concrete server parts:
//   ImageArchive     saves the image under ./storage/<busId>/
//   AlertDispatcher  sends notifications to buses and frames / alerts to the operator displays
//   ArchiveLog       records when each image was received and stored (for the benchmarks)
//
// It also implements RegistryListener, so the broker can push "bus joined / left" and
// "display joined / left" updates to us. We just pass those on to the AlertDispatcher.
public class OCCIngestionProxy implements BusSystem.OCCIngestion {

    private ImageArchive archive;
    private AlertDispatcher dispatcher;
    private ArchiveLog log;

    public OCCIngestionProxy(ImageArchive archive, AlertDispatcher dispatcher, ArchiveLog log) {
        this.archive = archive;
        this.dispatcher = dispatcher;
        this.log = log;
    }

    // A bus calls this to send one image.
    // This runs on one of the Ice thread pool threads, so many of these run at the same time
    // (up to Ice.ThreadPool.Server.Size in occ.cfg).
    @Override
    public void sendBusImage(BusImage busImage, Current current) {
        long receivedMs = System.currentTimeMillis();

        try {
            // 1. every image gets saved, no matter what its tag is
            archive.store(busImage);
        } catch (Exception e) {
            // if we can't save it, throw the error back to the bus so it counts this image as failed
            System.out.println("[OCC] Could not save image " + busImage.seq + " from bus " + busImage.busId + ": " + e);
            throw new RuntimeException("could not store image", e);
        }
        long storedMs = System.currentTimeMillis();
        log.record(busImage.busId, busImage.seq, busImage.tag, receivedMs, storedMs);

        // 2. notify buses / displays depending on the tag
        dispatcher.route(busImage);
    }

    @Override
    public long getArchivedCount(Current current) {
        return log.getCount();
    }

    // ---- the broker calls these (RegistryListener) ----

    @Override
    public void busAttached(int busId, BusObserverPrx observer, Current current) {
        dispatcher.addBus(busId, observer);
    }

    @Override
    public void busDetached(int busId, Current current) {
        dispatcher.removeBus(busId);
    }

    @Override
    public void displayAttached(String stationName, OperatorDisplayPrx display, Current current) {
        dispatcher.addDisplay(stationName, display);
    }

    @Override
    public void displayDetached(String stationName, Current current) {
        dispatcher.removeDisplay(stationName);
    }
}
