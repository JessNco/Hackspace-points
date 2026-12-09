package space.hackspace.points.events.sinks;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import space.hackspace.points.spi.EventSink;
import space.hackspace.points.spi.PointsEvent;

/** Logs every event as JSON at INFO (logger {@code space.hackspace.points.events}). */
public class LogSink implements EventSink {

    private static final Logger log = LoggerFactory.getLogger("space.hackspace.points.events");

    @Override
    public String name() {
        return "log";
    }

    @Override
    public void deliver(PointsEvent event) {
        log.info("{} {}", event.type(), event.json());
    }
}
