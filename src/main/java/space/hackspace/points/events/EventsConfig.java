package space.hackspace.points.events;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import com.fasterxml.jackson.databind.ObjectMapper;

import space.hackspace.points.events.sinks.LogSink;
import space.hackspace.points.events.sinks.MqttSink;
import space.hackspace.points.events.sinks.WebhookSink;

/** Built-in sinks (each off unless configured) and the alert scheduler. */
@Configuration
@EnableScheduling
public class EventsConfig {

    @Bean
    @ConditionalOnProperty(name = "hackspace.events.log.enabled", havingValue = "true")
    LogSink logSink() {
        return new LogSink();
    }

    @Bean
    @ConditionalOnProperty(name = "hackspace.events.mqtt.enabled", havingValue = "true")
    MqttSink mqttSink(EventsProperties props, ObjectMapper json) {
        return new MqttSink(props.mqtt(), json);
    }

    @Bean
    @Conditional(WebhooksConfigured.class)
    WebhookSink webhookSink(EventsProperties props, ObjectMapper json) {
        return new WebhookSink(props.webhooks(), json);
    }

    @Bean
    @ConditionalOnProperty(name = "hackspace.events.scheduler.enabled", havingValue = "true", matchIfMissing = true)
    AlertSchedule alertSchedule(TaskAlertScanner scanner) {
        return new AlertSchedule(scanner);
    }

    /** Every instance runs it; the database decides which instance emits each transition. */
    static class AlertSchedule {
        private final TaskAlertScanner scanner;

        AlertSchedule(TaskAlertScanner scanner) {
            this.scanner = scanner;
        }

        @Scheduled(initialDelayString = "${hackspace.events.scheduler.initial-delay:10s}",
                fixedDelayString = "${hackspace.events.scheduler.interval:30s}")
        void tick() {
            scanner.scan();
        }
    }

    static class WebhooksConfigured implements Condition {
        @Override
        public boolean matches(ConditionContext ctx, AnnotatedTypeMetadata md) {
            return Binder.get(ctx.getEnvironment())
                    .bind("hackspace.events.webhooks", Bindable.listOf(EventsProperties.Webhook.class))
                    .map(l -> l.stream().anyMatch(w -> w.url() != null && !w.url().isBlank()))
                    .orElse(false);
        }
    }
}
