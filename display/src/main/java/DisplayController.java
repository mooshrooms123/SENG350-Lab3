import com.zeroc.Ice.Current;

import BusSystem.BusImage;

// DisplayController
// The Controller in MVC. The broker and the OCC call these methods over the network (Ice),
// and the controller turns each call into a change to the model. It doesn't draw anything itself.
//   busJoined / busLeft      come from the broker  (dynamic attach / detach of buses)
//   showFrame                comes from the OCC    (latest thumbnail of a bus)
//   showCriticalAlert        comes from the OCC    (full image of a CRITICAL event)
public class DisplayController implements BusSystem.OperatorDisplay {

    private FleetModel model;

    public DisplayController(FleetModel model) {
        this.model = model;
    }

    @Override
    public void busJoined(int busId, Current current) {
        model.addBus(busId);
    }

    @Override
    public void busLeft(int busId, Current current) {
        model.removeBus(busId);
    }

    @Override
    public void showFrame(int busId, String tag, String timestamp, byte[] thumbnail, Current current) {
        model.updateFrame(busId, tag, timestamp, thumbnail);
    }

    @Override
    public void showCriticalAlert(BusImage busImage, Current current) {
        model.criticalAlert(busImage);
    }
}
