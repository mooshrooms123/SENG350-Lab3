import java.io.File;
import java.io.PrintWriter;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

// BusResultsLog
// Keeps the timing of every image one bus sends, and writes it to CSV when the bus stops.
// Everything stays in memory while the test runs so writing files doesn't slow down the timed part.
//
// Two files per bus, in the results folder:
//   bus_<id>.csv          one row per image: busId,seq,tag,sendEpochMs,ackMs,alertMs,acked,warmup
//                           ackMs   = time for sendBusImage to return (image received and stored)
//                           alertMs = CRITICAL only: send -> ACTION alert back at the bus (-1 if none)
//   bus_<id>_summary.csv  one row of totals, including how many GENERALINTEREST notifications we got
public class BusResultsLog {

    // what we remember about one image
    // (volatile because the alert time is filled in by a different thread than the send time)
    private static class Row {
        volatile String tag;
        volatile long sendEpochMs;
        volatile double ackMs = -1;
        volatile double alertMs = -1;
        volatile boolean acked = false;
    }

    private int busId;
    private int warmup;

    // seq -> row. Concurrent because the bus thread and the notification thread both write to it.
    private Map<Long, Row> rows = new ConcurrentHashMap<>();

    private boolean written = false;

    public BusResultsLog(int busId, int warmup) {
        this.busId = busId;
        this.warmup = warmup;
    }

    public void recordSend(long seq, String tag, long sendEpochMs) {
        Row row = new Row();
        row.tag = tag;
        row.sendEpochMs = sendEpochMs;
        rows.put(seq, row);
    }

    public void recordAck(long seq, boolean acked, double ackMs) {
        Row row = rows.get(seq);
        if (row != null) {
            row.acked = acked;
            row.ackMs = ackMs;
        }
    }

    public void recordAlert(long seq, double alertMs) {
        Row row = rows.get(seq);
        if (row != null) {
            row.alertMs = alertMs;
        }
    }

    // Writes both CSV files. Only does it once even if called twice (normal stop and Ctrl+C).
    public synchronized void writeToFiles(String resultsFolder, long generalInterestReceived) {
        if (written) {
            return;
        }
        written = true;

        File folder = new File(resultsFolder);
        folder.mkdirs();

        // TreeMap sorts the rows by seq
        Map<Long, Row> sorted = new TreeMap<>(rows);

        int sent = 0, acked = 0, criticalSent = 0, alertsReceived = 0, generalInterestSent = 0;

        File detail = new File(folder, "bus_" + busId + ".csv");
        try (PrintWriter out = new PrintWriter(detail)) {
            out.println("busId,seq,tag,sendEpochMs,ackMs,alertMs,acked,warmup");
            for (Map.Entry<Long, Row> entry : sorted.entrySet()) {
                long seq = entry.getKey();
                Row row = entry.getValue();
                boolean isWarmup = seq <= warmup;
                out.println(busId + "," + seq + "," + row.tag + "," + row.sendEpochMs + ","
                        + String.format("%.3f", row.ackMs) + "," + String.format("%.3f", row.alertMs) + ","
                        + row.acked + "," + isWarmup);

                sent++;
                if (row.acked) acked++;
                if (row.tag.equals("CRITICAL")) criticalSent++;
                if (row.alertMs >= 0) alertsReceived++;
                if (row.tag.equals("GENERALINTEREST")) generalInterestSent++;
            }
        } catch (Exception e) {
            System.out.println("[Bus " + busId + "] Could not write " + detail.getPath() + ": " + e);
        }

        File summary = new File(folder, "bus_" + busId + "_summary.csv");
        try (PrintWriter out = new PrintWriter(summary)) {
            out.println("busId,sent,acked,criticalSent,alertsReceived,generalInterestSent,generalInterestReceived");
            out.println(busId + "," + sent + "," + acked + "," + criticalSent + "," + alertsReceived + ","
                    + generalInterestSent + "," + generalInterestReceived);
        } catch (Exception e) {
            System.out.println("[Bus " + busId + "] Could not write " + summary.getPath() + ": " + e);
        }

        System.out.println("[Bus " + busId + "] Saved results: sent " + sent + ", acked " + acked
                + ", CRITICAL " + criticalSent + " (alerts back " + alertsReceived + ")"
                + ", GENERALINTEREST received " + generalInterestReceived);
    }
}
