import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.List;

import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Util;

import BusSystem.OperatorDisplayPrx;
import BusSystem.ServiceBrokerPrx;

// OperatorDisplayStation
// Starts one OCC (Operations Control Center) operator display station.
// The video needs two of these, on two different lab computers.
//
// It is built with the MVC (Model View Controller) pattern:
//   Model      FleetModel          which buses are active, their latest frame, the CRITICAL alerts
//   View       FleetWallView       the window the operator looks at (a grid of live bus tiles)
//              ConsoleView         prints joins / leaves / alerts in the terminal (and saves CRITICAL images if asked)
//   Controller DisplayController   receives the calls from the broker and the OCC and updates the model
// The model doesn't know anything about Swing or Ice, the views only read the model,
// and only the controller changes the model.
//
// How to run:
//   java -jar display/build/libs/display.jar --name station1 --broker elw-b238-39
// Optional:
//   --headless       no window, just the console (for benchmarks or plain SSH)
//   --save <folder>  save every CRITICAL image to this folder (on by default in headless mode)
public class OperatorDisplayStation {

    public static void main(String[] args) throws Exception {

        List<String> extraArgs = new ArrayList<>();
        Communicator communicator = Util.initialize(args, "display.cfg", extraArgs);

        String name = getArg(extraArgs, "--name", "station1");
        boolean headless = extraArgs.contains("--headless");
        String saveFolder = getArg(extraArgs, "--save", headless ? "operator-" + name : null);

        // a window can't open without a screen (for example over plain SSH), so fall back to the console
        if (!headless && GraphicsEnvironment.isHeadless()) {
            System.out.println("[Display " + name + "] No screen found, running headless (console only).");
            System.out.println("[Display " + name + "] Run it at the lab computer itself or over ssh -Y to get the window.");
            headless = true;
        }

        // ---- MVC: build the model, the views, and the controller ----
        FleetModel model = new FleetModel();
        model.addListener(new ConsoleView(name, model, saveFolder));
        if (!headless) {
            model.addListener(new FleetWallView(name, model));
        }
        DisplayController controller = new DisplayController(model);

        // ---- connect to the system ----
        ServiceBrokerPrx broker = connectToBroker(communicator, extraArgs, name);

        // "Display" matches Display.Endpoints in display.cfg (tcp = any free port)
        ObjectAdapter adapter = communicator.createObjectAdapter("Display");
        ObjectPrx prx = adapter.add(controller, Util.stringToIdentity("OperatorDisplay-" + name));
        adapter.activate();

        // register with the broker. The broker tells the OCC about us, and sends us every bus that's already running.
        broker.registerDisplay(name, OperatorDisplayPrx.uncheckedCast(prx));
        System.out.println("[Display " + name + "] Registered with broker, waiting for buses...");

        // Ctrl+C (or closing the window): unregister so the OCC stops sending us frames
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                broker.unregisterDisplay(name);
                System.out.println("[Display " + name + "] Unregistered from broker");
            } catch (Exception e) {
                System.out.println("[Display " + name + "] Could not reach broker to unregister");
            }
            communicator.destroy();
        }));

        communicator.waitForShutdown();
    }

    // Makes the broker proxy from --broker <host> or Broker.Proxy in display.cfg, retries until it answers
    static ServiceBrokerPrx connectToBroker(Communicator communicator, List<String> extraArgs, String name)
            throws InterruptedException {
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
                    System.out.println("[Display " + name + "] Connected to broker at " + base);
                    return broker;
                }
            } catch (Exception e) {
                System.out.println("[Display " + name + "] Waiting for broker at " + base + " ...");
            }
            Thread.sleep(2000);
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
