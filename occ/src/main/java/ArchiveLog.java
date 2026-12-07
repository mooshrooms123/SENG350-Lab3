import java.io.File;
import java.io.PrintWriter;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

// ArchiveLog
// Remembers when every image was received and stored, for the benchmark numbers
// (throughput and success rate). Rows are kept in memory while the test runs and only
// written to results/occ_archive.csv when the OCC shuts down, so writing the CSV
// doesn't slow down the timed part of the test.
public class ArchiveLog {

    // one line per stored image: busId,seq,tag,receivedMs,storedMs
    // ConcurrentLinkedQueue because many Ice threads add rows at the same time
    private ConcurrentLinkedQueue<String> rows = new ConcurrentLinkedQueue<>();

    private AtomicLong count = new AtomicLong();
    private long firstReceivedMs = 0;

    private String resultsFolder;
    private boolean quiet;

    public ArchiveLog(String resultsFolder, boolean quiet) {
        this.resultsFolder = resultsFolder;
        this.quiet = quiet;
    }

    public void record(int busId, long seq, String tag, long receivedMs, long storedMs) {
        rows.add(busId + "," + seq + "," + tag + "," + receivedMs + "," + storedMs);
        long n = count.incrementAndGet();
        if (n == 1) {
            firstReceivedMs = receivedMs;
        }

        // print the rate every 500 images (not every image, printing is slow)
        if (!quiet && n % 500 == 0) {
            double seconds = (storedMs - firstReceivedMs) / 1000.0;
            System.out.println("[OCC] Images stored: " + n + ", Images per second: "
                    + String.format("%.1f", n / seconds));
        }
    }

    public long getCount() {
        return count.get();
    }

    // Called once when the OCC shuts down
    public synchronized void writeToFile() {
        File folder = new File(resultsFolder);
        folder.mkdirs();
        File file = new File(folder, "occ_archive.csv");
        try (PrintWriter out = new PrintWriter(file)) {
            out.println("busId,seq,tag,receivedMs,storedMs");
            for (String row : rows) {
                out.println(row);
            }
            System.out.println("[OCC] Wrote " + count.get() + " rows to " + file.getPath());
        } catch (Exception e) {
            System.out.println("[OCC] Could not write " + file.getPath() + ": " + e);
        }
    }
}
