import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import com.zeroc.Ice.Current;

// BusAlertReceiver
// The bus's observer (this used to be CallbackImp). The OCC calls notifyBus() on it.
//   "ACTION for BUSID"           -> a CRITICAL image we sent was handled. We work out the round trip latency.
//   "GENERALINTEREST from BUSID" -> some bus (maybe us) sent a GENERALINTEREST image. We count it.
public class BusAlertReceiver implements BusSystem.BusObserver {

    private int busId;
    private BusResultsLog log;
    private boolean quiet;

    // seq -> System.nanoTime() when we sent that CRITICAL image
    // (filled in by BusUnit just before it sends, emptied here when the ACTION alert arrives)
    private Map<Long, Long> waitingForAlert = new ConcurrentHashMap<>();

    // how many GENERALINTEREST notifications this bus has received (for the success rate)
    private AtomicLong generalInterestReceived = new AtomicLong();

    // when the last notification of any kind arrived
    private volatile long lastNotificationNanos = System.nanoTime();

    public BusAlertReceiver(int busId, BusResultsLog log, boolean quiet) {
        this.busId = busId;
        this.log = log;
        this.quiet = quiet;
    }

    // BusUnit calls this right before sending a CRITICAL image
    public void expectAlert(long seq, long sendNanos) {
        waitingForAlert.put(seq, sendNanos);
    }

    @Override
    public void notifyBus(String message, int originBusId, long seq, Current current) {
        long now = System.nanoTime();
        lastNotificationNanos = now;

        if (message.startsWith("ACTION") && originBusId == busId) {
            // CRITICAL round trip: our send time -> stored at the OCC -> alert back here
            // both times are taken on THIS computer, so clock differences between machines don't matter
            Long sendNanos = waitingForAlert.remove(seq);
            if (sendNanos != null) {
                log.recordAlert(seq, (now - sendNanos) / 1_000_000.0);
            }
        } else if (message.startsWith("GENERALINTEREST")) {
            generalInterestReceived.incrementAndGet();
        }

        if (!quiet) {
            System.out.println("[Bus " + busId + "] Notification: " + message);
        }
    }

    public long getGeneralInterestReceived() {
        return generalInterestReceived.get();
    }

    // Waits until no notification has arrived for quietMs (or maxMs has passed)
    public void waitForQuiet(long quietMs, long maxMs) throws InterruptedException {
        long giveUpAt = System.nanoTime() + maxMs * 1_000_000L;
        while (System.nanoTime() < giveUpAt) {
            long sinceLast = (System.nanoTime() - lastNotificationNanos) / 1_000_000L;
            if (sinceLast >= quietMs) {
                return;
            }
            Thread.sleep(200);
        }
    }
}
