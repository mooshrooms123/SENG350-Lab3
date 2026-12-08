import java.io.File;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Util;

import BusSystem.ServiceBrokerPrx;

// BusSimulator
// Starts one or more simulated buses in this program (this used to be Client.java).
//
// Video demo, one bus per terminal:
//   java -jar bus/build/libs/bus.jar --busId 5 --broker elw-b238-39
//
// Benchmark, many buses in one program (the run_experiment.sh script does this for you):
//   java -jar bus/build/libs/bus.jar --busIds 1-25 --broker elw-b238-39 --count 300 --source pool:pool --quiet
//
// All the options:
//   --busId 5 or --busIds 1-25 or --busIds 1,4,9   which bus ids to run
//   --broker <host>          machine the broker runs on (otherwise Broker.Proxy in bus.cfg)
//   --interval 1000          send one image every N milliseconds (the spec's "every N ms")
//   --count 0                images per bus, 0 = keep going until Ctrl+C
//   --mix 70,10,10,10        percent of NORMAL,RISK,CRITICAL,GENERALINTEREST tags
//   --source live            take real screenshots of this computer's screen (default)
//   --source pool:<folder>   instead, cycle through jpgs that were captured earlier
//   --scale 0.5              shrink live screenshots to this size (0.5 = half width and height)
//   --waitForBuses 50        wait until 50 buses have registered with the broker, then start (so all buses start together)
//   --startAt <epochMs>      or: wait until this exact clock time before sending (only if the computers' clocks agree)
//   --warmup 10              first N images of each bus are marked as warm up in the CSV
//   --results results        folder for the CSV files
//   --doneFile <path>        create this file when finished (the experiment script waits for it)
//   --quiet                  don't print every notification
public class BusSimulator {

    public static void main(String[] args) throws Exception {

        List<String> extraArgs = new ArrayList<>();
        Communicator communicator = Util.initialize(args, "bus.cfg", extraArgs);

        // ---- read the options ----
        List<Integer> busIds = parseBusIds(extraArgs);
        if (busIds.isEmpty()) {
            System.out.println("Usage: java -jar bus.jar --busId 5 [--broker host] [--interval 1000] ...");
            System.out.println("   or: java -jar bus.jar --busIds 1-25 ...");
            communicator.destroy();
            return;
        }
        long interval = Long.parseLong(getArg(extraArgs, "--interval", "1000"));
        int count = Integer.parseInt(getArg(extraArgs, "--count", "0"));
        int[] mix = parseMix(getArg(extraArgs, "--mix", "70,10,10,10"));
        String source = getArg(extraArgs, "--source", "live");
        double scale = Double.parseDouble(getArg(extraArgs, "--scale", "0.5"));
        long startAt = Long.parseLong(getArg(extraArgs, "--startAt", "0"));
        int waitForBuses = Integer.parseInt(getArg(extraArgs, "--waitForBuses", "0"));
        int warmup = Integer.parseInt(getArg(extraArgs, "--warmup", "10"));
        String resultsFolder = getArg(extraArgs, "--results", "results");
        String doneFile = getArg(extraArgs, "--doneFile", null);
        boolean quiet = extraArgs.contains("--quiet");

        String host = InetAddress.getLocalHost().getHostName();
        System.out.println("[Bus] Starting buses " + busIds + " on " + host
                + ", interval " + interval + " ms, count " + (count == 0 ? "unlimited" : count)
                + ", mix NORMAL/RISK/CRITICAL/GENERALINTEREST = " + mix[0] + "/" + mix[1] + "/" + mix[2] + "/" + mix[3]);

        // ---- the camera, shared by all the buses in this program ----
        // (if several buses share one camera, they take at most one screenshot per half interval between them)
        BusCamera camera = BusCamera.create(source, scale, interval / 2);

        // ---- find the broker ----
        ServiceBrokerPrx broker = connectToBroker(communicator, extraArgs);

        // One adapter for all the buses in this program. BusObserver.Endpoints = tcp in bus.cfg
        // means Ice picks a free port, so 4 buses can run on the same computer without clashing
        // (in Assignment 2 the port was fixed at 6970, so only one bus could run per computer).
        ObjectAdapter adapter = communicator.createObjectAdapter("BusObserver");
        adapter.activate();

        // a couple of background threads that send heartbeats for every bus in this program
        ScheduledExecutorService heartbeatThreads = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "heartbeat");
            t.setDaemon(true); // don't keep the program alive just for heartbeats
            return t;
        });

        // ---- make each bus ----
        List<BusUnit> units = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (int busId : busIds) {
            BusResultsLog log = new BusResultsLog(busId, warmup);
            BusAlertReceiver receiver = new BusAlertReceiver(busId, log, quiet);

            // each bus gets its own observer object on the shared adapter, named BusObserver-<busId>
            ObjectPrx observerPrx = adapter.add(receiver, Util.stringToIdentity("BusObserver-" + busId));
            BusCameraProxy proxy = new BusCameraProxy(broker, busId,
                    BusSystem.BusObserverPrx.uncheckedCast(observerPrx), heartbeatThreads);

            BusUnit unit = new BusUnit(busId, camera, proxy, receiver, log,
                    interval, count, mix, startAt, waitForBuses, resultsFolder);
            units.add(unit);
            Thread thread = new Thread(unit, "bus-" + busId);
            threads.add(thread);
        }

        // Ctrl+C: stop every bus cleanly (each one unregisters from the broker and saves its CSV)
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (BusUnit unit : units) {
                unit.stopRunning();
            }
            try {
                // most buses notice the stop within one interval, give them a moment
                for (Thread thread : threads) {
                    thread.join(1500);
                }
                // any bus still stuck (for example waiting for an OCC that never started) gets woken up
                for (Thread thread : threads) {
                    if (thread.isAlive()) {
                        thread.interrupt();
                    }
                }
                for (Thread thread : threads) {
                    thread.join(5000);
                }
            } catch (InterruptedException e) {
                // just keep going
            }
        }));

        // ---- go ----
        for (Thread thread : threads) {
            thread.start();
        }
        // wait for every bus to finish (only happens on its own when --count is more than 0)
        for (Thread thread : threads) {
            thread.join();
        }

        System.out.println("[Bus] All buses " + busIds + " finished");

        // tell the experiment script we are done
        if (doneFile != null) {
            new File(doneFile).getAbsoluteFile().getParentFile().mkdirs();
            new File(doneFile).createNewFile();
        }
        communicator.destroy();
    }

    // Makes the broker proxy from --broker <host> or Broker.Proxy in bus.cfg.
    // Keeps trying every 2 seconds until the broker answers.
    static ServiceBrokerPrx connectToBroker(Communicator communicator, List<String> extraArgs) throws InterruptedException {
        String host = getArg(extraArgs, "--broker", null);
        ObjectPrx base;
        if (host != null) {
            base = communicator.stringToProxy("ServiceBroker:tcp -h " + host + " -p 6969");
        } else {
            base = communicator.propertyToProxy("Broker.Proxy");
        }
        while (true) {
            try {
                ServiceBrokerPrx broker = ServiceBrokerPrx.checkedCast(base);
                if (broker != null) {
                    System.out.println("[Bus] Connected to broker at " + base);
                    return broker;
                }
            } catch (Exception e) {
                System.out.println("[Bus] Waiting for broker at " + base + " ...");
            }
            Thread.sleep(2000);
        }
    }

    // --busId 5, --busIds 1-25, or --busIds 1,4,9
    static List<Integer> parseBusIds(List<String> args) {
        List<Integer> ids = new ArrayList<>();
        String text = getArg(args, "--busIds", getArg(args, "--busId", null));
        if (text == null) {
            return ids;
        }
        for (String part : text.split(",")) {
            if (part.contains("-")) {
                String[] range = part.split("-");
                int from = Integer.parseInt(range[0].trim());
                int to = Integer.parseInt(range[1].trim());
                for (int id = from; id <= to; id++) {
                    ids.add(id);
                }
            } else {
                ids.add(Integer.parseInt(part.trim()));
            }
        }
        return ids;
    }

    // "70,10,10,10" -> {70, 10, 10, 10}  (NORMAL, RISK, CRITICAL, GENERALINTEREST)
    static int[] parseMix(String text) {
        String[] parts = text.split(",");
        if (parts.length != 4) {
            throw new IllegalArgumentException("--mix needs 4 numbers: NORMAL,RISK,CRITICAL,GENERALINTEREST");
        }
        int[] mix = new int[4];
        int total = 0;
        for (int i = 0; i < 4; i++) {
            mix[i] = Integer.parseInt(parts[i].trim());
            total += mix[i];
        }
        if (total != 100) {
            throw new IllegalArgumentException("--mix has to add up to 100, it adds up to " + total);
        }
        return mix;
    }

    // Looks for "--name value" in the arguments, returns the default if it's not there.
    // If the same option is given twice, the LAST one wins (so extra options added on the end override earlier ones).
    static String getArg(List<String> args, String name, String defaultValue) {
        int i = args.lastIndexOf(name);
        if (i >= 0 && i + 1 < args.size()) {
            return args.get(i + 1);
        }
        return defaultValue;
    }
}
