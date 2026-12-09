package space.hackspace.points.metrics;

import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Binds the management server to {@code hackspace.management-address} ({@code MANAGEMENT_ADDRESS}, default
 * 127.0.0.1), but only when it has a port of its own. With {@code MANAGEMENT_PORT} equal to {@code PORT}, actuator
 * runs on the main server and Boot refuses to start if any management address is set, so none is (actuator then
 * shares the main bind address and its security, see {@link MetricsSecurityConfig}). An explicit
 * {@code management.server.address} still wins.
 */
public class SamePortManagementAddress implements EnvironmentPostProcessor {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        String address = env.getProperty("hackspace.management-address");
        if (address == null || address.isBlank() || env.containsProperty("management.server.address")
                || sharesMainPort(env)) {
            return;
        }
        env.getPropertySources().addLast(new MapPropertySource("hackspace-management-address",
                Map.of("management.server.address", address.trim())));
    }

    /** Same rule as Boot's {@code ManagementPortType.SAME}. */
    static boolean sharesMainPort(ConfigurableEnvironment env) {
        Integer management = env.getProperty("management.server.port", Integer.class);
        Integer server = env.getProperty("server.port", Integer.class);
        return management == null || (server == null && management == 8080)
                || (management != 0 && management.equals(server));
    }
}
