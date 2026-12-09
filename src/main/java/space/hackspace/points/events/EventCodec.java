package space.hackspace.points.events;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import space.hackspace.points.spi.PointsEvent;
import space.hackspace.points.spi.PointsEvent.Participant;
import space.hackspace.points.spi.PointsEvent.TaskSnapshot;

/**
 * Events travel through the channels as messages whose payload is the event JSON ({@link PointsEvent#json()}, the
 * documented wire format), so the stored bytes are plain strings and never depend on Java classes of the SPI.
 */
@Component
public class EventCodec {

    /** Header: the event type, for logs. */
    public static final String TYPE = "hp_eventType";
    /** Header: the event id. */
    public static final String EVENT_ID = "hp_eventId";
    /** Header: delivery attempt number for a sink, starting at 1. */
    public static final String ATTEMPT = "hp_attempt";

    private final ObjectMapper json;

    public EventCodec(ObjectMapper json) {
        this.json = json;
    }

    public Message<String> toMessage(PointsEvent event) {
        return MessageBuilder.withPayload(event.json()).setHeader(TYPE, event.type())
                .setHeader(EVENT_ID, event.id()).build();
    }

    /** Rebuilds the event from its JSON. */
    public PointsEvent decode(String body) throws JsonProcessingException {
        JsonNode n = json.readTree(body);
        TaskSnapshot task = json.treeToValue(n.get("task"), TaskSnapshot.class);
        List<Participant> participants = new ArrayList<>();
        if (n.hasNonNull("participants")) {
            for (JsonNode p : n.get("participants")) {
                participants.add(json.treeToValue(p, Participant.class));
            }
        }
        Integer points = n.hasNonNull("points") ? n.get("points").asInt() : null;
        return new PointsEvent(n.get("id").asText(), n.get("type").asText(),
                Instant.parse(n.get("occurredAt").asText()), task, List.copyOf(participants), points, body);
    }
}
