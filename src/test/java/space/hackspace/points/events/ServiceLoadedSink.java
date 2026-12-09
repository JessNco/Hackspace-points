package space.hackspace.points.events;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import space.hackspace.points.spi.EventSink;
import space.hackspace.points.spi.PointsEvent;
import space.hackspace.points.spi.SinkContext;

/** Found via META-INF/services (test resources), like a drop-in plugin. */
public class ServiceLoadedSink implements EventSink {

    static final List<PointsEvent> EVENTS = new CopyOnWriteArrayList<>();
    static volatile boolean started;

    @Override
    public String name() {
        return "service-loaded";
    }

    @Override
    public void start(SinkContext context) {
        started = context.instanceId() != null;
    }

    @Override
    public void deliver(PointsEvent event) {
        EVENTS.add(event);
    }
}
