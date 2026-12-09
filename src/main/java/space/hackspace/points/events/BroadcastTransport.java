package space.hackspace.points.events;

import org.springframework.messaging.Message;

/**
 * Carries live updates to the {@value EventChannelsConfig#BROADCAST} channel of every instance
 * ({@code hackspace.events.broadcast.transport}). Losing one is acceptable: browsers re-poll and resync on reconnect.
 */
public interface BroadcastTransport {

    /**
     * True if {@link #publish} must run inside the publishing transaction (it writes to the database, so a rollback
     * discards it); false if it must run after the commit (in-memory transports).
     */
    boolean transactional();

    void publish(Message<String> event);
}
