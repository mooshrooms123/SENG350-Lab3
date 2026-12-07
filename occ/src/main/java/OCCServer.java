import java.util.ArrayList;
import java.util.List;

import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Util;

import BusSystem.ServiceBrokerPrx;

// OCCServer
// Starts the OCC (Operations Control Center) central ingestion server.
// It listens on a RANDOM free port (OCC.Endpoints = tcp in occ.cfg) and then registers
// itself with the broker, so no bus ever needs to know the OCC's address or port.
//
// How to run:
//   java -jar occ/build/libs/occ.jar --broker elw-b238-39
// Optional:
//   --frameEveryMs 1000   how often each bus's thumbnail goes to the displays (0 = never)
//   --results results     folder for the archive log CSV
//   --quiet               don't print the throughput lines
//   --Ice.ThreadPool.Server.Size=12   change the thread pool without editing occ.cfg
public class OCCServer {

    public static final String SERVICE_NAME = "OCCIngestion";

    public static void main(String[] args) {

        List<String> extraArgs = new ArrayList<>();
        try (Communicator communicator = Util.initialize(args, "occ.cfg", extraArgs)) {

            long frameEveryMs = Long.parseLong(getArg(extraArgs, "--frameEveryMs", "1000"));
            String resultsFolder = getArg(extraArgs, "--results", "results");
            boolean quiet = extraArgs.contains("--quiet");

            // find the broker first, we can't do anything without it
            ServiceBrokerPrx broker = connectToBroker(communicator, extraArgs);

            // build the OCC out of its parts
            ImageArchive archive = new ImageArchive("storage");
            AlertDispatcher dispatcher = new AlertDispatcher(frameEveryMs);
            ArchiveLog log = new ArchiveLog(resultsFolder, quiet);
            OCCIngestionProxy occ = new OCCIngestionProxy(archive, dispatcher, log);

            // "OCC" matches OCC.Endpoints in occ.cfg
            ObjectAdapter adapter = communicator.createObjectAdapter("OCC");
            ObjectPrx occPrx = adapter.add(occ, Util.stringToIdentity(SERVICE_NAME));
            adapter.activate();

            // tell the broker where we are. From now on buses can find us.
            broker.registerServer(SERVICE_NAME, occPrx);
            System.out.println("[OCC] Running at " + occPrx);
            System.out.println("[OCC] Registered with broker as " + SERVICE_NAME
                    + ", thread pool size = " + communicator.getProperties().getProperty("Ice.ThreadPool.Server.Size"));

            // Ctrl+C: unregister from the broker and save the archive log
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("[OCC] Shutting down");
                try {
                    broker.unregisterServer(SERVICE_NAME);
                } catch (Exception e) {
                    System.out.println("[OCC] Could not reach broker to unregister");
                }
                dispatcher.stop();
                log.writeToFile();
                communicator.destroy();
            }));

            communicator.waitForShutdown();
        }
    }

    // Makes the broker proxy. Uses --broker <host> if given, otherwise Broker.Proxy from occ.cfg.
    // Keeps trying every 2 seconds until the broker answers.
    static ServiceBrokerPrx connectToBroker(Communicator communicator, List<String> extraArgs) {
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
                    System.out.println("[OCC] Connected to broker at " + base);
                    return broker;
                }
            } catch (Exception e) {
                System.out.println("[OCC] Waiting for broker at " + base + " ...");
            }
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                return null;
            }
        }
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
