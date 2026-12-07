// BusSystem.ice
// This is the Slice contract for the whole Need 1 system.
// Every component (broker, OCC server, buses, operator displays) is built from this one file,
// so they all agree on what the messages look like and what methods they can call on each other.
//
// OCC = Operations Control Center
// MVC = Model View Controller
//
// Who implements what:
//   ServiceBroker     -> broker            (Broker pattern: the central broker with the registry)
//   OCCIngestion      -> OCC server        (Broker pattern: server-side proxy + concrete server)
//   RegistryListener  -> OCC server        (the broker pushes "who joined / who left" to it)
//   BusObserver       -> every bus         (Observer pattern: the bus is an observer of the OCC)
//   OperatorDisplay   -> operator displays (MVC pattern: the controller part of each display station)
//
// (The old Lab 3 / Assignment 2 file was Callback.ice with ChatManager and Callback in it.
//  We renamed everything so the names match our deployment diagram.)

module BusSystem
{
    // the raw bytes of a jpg image
    sequence<byte> ImageData;

    // a list of bus ids, used when someone asks the broker which buses are active
    sequence<int> BusIdList;

    // One camera frame sent from a bus to the OCC
    struct BusImage
    {
        int busId;          // which bus sent it
        long seq;           // message number for this bus (1, 2, 3...), lets us match alerts and spot lost messages
        string tag;         // NORMAL, RISK, CRITICAL or GENERALINTEREST
        string timestamp;   // bus clock time when the screenshot was taken, yyyy-MM-dd HH:mm:ss.SSS
        ImageData image;    // the screenshot itself as jpg bytes
    }

    // Implemented on every bus. The OCC calls this to notify a bus (Observer pattern "update" method).
    interface BusObserver
    {
        // message is exactly what the spec asks for: "GENERALINTEREST from BUSID" or "ACTION for BUSID"
        // originBusId and seq say which image caused it, so the bus can measure the round trip latency
        void notifyBus(string message, int originBusId, long seq);
    }

    // Implemented on each OCC operator display station (the controller part of MVC).
    interface OperatorDisplay
    {
        // the broker calls these when a bus joins or leaves, so the display can add or remove its tile
        void busJoined(int busId);
        void busLeft(int busId);

        // the OCC calls this with a small version of each bus's latest screenshot
        void showFrame(int busId, string tag, string timestamp, ImageData thumbnail);

        // the OCC calls this with the full image when a CRITICAL event happens
        void showCriticalAlert(BusImage busImage);
    }

    // Implemented by the OCC server. The broker pushes registry changes to it,
    // so the OCC always has an up to date copy of every bus observer and display
    // without having to ask the broker on every single message (that would be slow).
    interface RegistryListener
    {
        void busAttached(int busId, BusObserver* observer);
        void busDetached(int busId);
        void displayAttached(string stationName, OperatorDisplay* display);
        void displayDetached(string stationName);
    }

    // The OCC central ingestion server. Buses find it through the broker, then call it directly.
    interface OCCIngestion extends RegistryListener
    {
        // a bus calls this to send one image
        void sendBusImage(BusImage busImage);

        // how many images have been saved so far (handy for checking the success rate)
        long getArchivedCount();
    }

    // The broker. This is the ONLY address that is written in the config files.
    // Everything else (OCC server, buses, displays) registers here and gets found through here.
    interface ServiceBroker
    {
        // servers register themselves by name when they start, and unregister when they stop
        void registerServer(string serviceName, Object* server);
        void unregisterServer(string serviceName);

        // a bus asks "where is the OCCIngestion server?" and gets back its proxy (null if none is running)
        Object* locateServer(string serviceName);

        // buses register their observer proxy when they start and unregister when they stop
        void registerBus(int busId, BusObserver* observer);
        void unregisterBus(int busId);

        // buses call this every few seconds to say "I'm still alive"
        // returns false if the broker doesn't know this bus (for example the broker restarted),
        // which tells the bus to register again
        bool heartbeat(int busId);

        BusIdList getActiveBuses();

        // operator display stations register and unregister the same way
        void registerDisplay(string stationName, OperatorDisplay* display);
        void unregisterDisplay(string stationName);
    }
}
