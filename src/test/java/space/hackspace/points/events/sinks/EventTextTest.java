package space.hackspace.points.events.sinks;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import space.hackspace.points.events.EventsProperties.Format;
import space.hackspace.points.spi.PointsEvent;
import space.hackspace.points.spi.PointsEvent.Participant;
import space.hackspace.points.spi.PointsEvent.TaskSnapshot;

/** Task and member names are user input: they must not inject mentions, links or formatting into chat messages. */
class EventTextTest {

    static PointsEvent claimed(String taskName, String who) {
        var task = new TaskSnapshot("t", taskName, null, 0, 15, 45, 0, false, Instant.EPOCH, Instant.EPOCH, 360,
                false);
        return new PointsEvent("id", PointsEvent.TASK_CLAIMED, Instant.EPOCH, task,
                List.of(new Participant("s", who, 15)), 15, "{}");
    }

    @Test
    void slackEscapesControlCharacters() {
        String text = EventText.describe(claimed("<!channel> & <https://evil.example|click me>", "<@U123> bob"), true);
        assertThat(text).isEqualTo("&lt;@U123&gt; bob did *&lt;!channel&gt; &amp; "
                + "&lt;https://evil.example|click me&gt;* for 15 points");
        assertThat(text).doesNotContain("<", ">");
    }

    @Test
    void slackKeepsItsOwnLinkAndFlattensNewlines() {
        var task = new TaskSnapshot("t", "Bins\nline two", "https://points.example/t/t", 3, 15, 45, 0, true,
                Instant.EPOCH, Instant.EPOCH, 360, false);
        var e = new PointsEvent("id", PointsEvent.TASK_DUE, Instant.EPOCH, task, List.of(), null, "{}");
        assertThat(EventText.describe(e, true))
                .isEqualTo("*Bins line two* is due: 3 points up for grabs <https://points.example/t/t|open>");
    }

    @Test
    void discordEscapesMarkdownAndDefusesMentions() {
        String text = EventText.describe(claimed("**bold** _it_ [x](https://evil.example) `c` ~~s~~ ||spoiler||",
                "@everyone <@123>"), false);
        assertThat(text).startsWith("@\u200beveryone \\<@\u200b123\\> did **")
                .contains("\\*\\*bold\\*\\* \\_it\\_ \\[x\\]\\(https://evil.example\\) \\`c\\` \\~\\~s\\~\\~ "
                        + "\\|\\|spoiler\\|\\|")
                .endsWith("** for 15 points");
        assertThat(text).doesNotContain("@everyone").doesNotContain("<@123>");
        assertThat(EventText.discord("a\\b")).isEqualTo("a\\\\b");
    }

    @Test
    void discordPayloadDisablesAllMentionParsing() throws Exception {
        ObjectMapper json = new ObjectMapper();
        var sink = new WebhookSink(List.of(), json);
        @SuppressWarnings("unchecked")
        Map<String, Object> body = json.readValue(sink.body(Format.DISCORD, claimed("x", "@here")), Map.class);
        assertThat(body.get("allowed_mentions")).isEqualTo(Map.of("parse", List.of()));
        assertThat((String) body.get("content")).startsWith("@\u200bhere did");
    }
}
