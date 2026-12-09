package space.hackspace.points.events;

import java.net.InetAddress;
import java.util.UUID;

/** Unique per process: host name plus a random suffix. */
final class InstanceId {

    private static final String ID = compute();

    private InstanceId() {
    }

    static String get() {
        return ID;
    }

    private static String compute() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName().replaceAll("[^A-Za-z0-9-]", "");
        } catch (Exception e) {
            host = "host";
        }
        return (host.isEmpty() ? "host" : host) + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
