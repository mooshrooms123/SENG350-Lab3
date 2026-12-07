import java.util.ArrayList;
import java.util.List;

import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.Util;

// BrokerServer
// Starts the broker, which is the central component of the Broker pattern.
// It is the only address in the system that is written in config files (port 6969).
// The OCC (Operations Control Center) server, the buses and the operator displays all
// register here, and buses ask the broker where the OCC server is instead of hardcoding it.
//
// How to run:
//   java -jar broker/build/libs/broker.jar
// Optional:
//   --heartbeatTimeout 6000   (ms of silence before a bus is treated as gone)
public class BrokerServer {
    public static void main(String[] args) {

        // Ice takes out any --Ice.xxx settings and leaves our own flags in extraArgs
        List<String> extraArgs = new ArrayList<>();
        try (Communicator communicator = Util.initialize(args, "broker.cfg", extraArgs)) {

            long heartbeatTimeout = Long.parseLong(getArg(extraArgs, "--heartbeatTimeout", "6000"));

            // "Broker" matches Broker.Endpoints in broker.cfg (tcp -p 6969)
            ObjectAdapter adapter = communicator.createObjectAdapter("Broker");

            ServiceBrokerImpl broker = new ServiceBrokerImpl(heartbeatTimeout);
            adapter.add(broker, Util.stringToIdentity("ServiceBroker"));
            adapter.activate();

            System.out.println("[Broker] Running. Listening on: " + adapter.getEndpoints()[0]);
            System.out.println("[Broker] Buses that miss heartbeats for " + heartbeatTimeout + " ms get removed");

            // Ctrl+C stops the broker cleanly
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("[Broker] Shutting down");
                broker.stop();
                communicator.destroy();
            }));

            communicator.waitForShutdown();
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
