package space.hackspace.points.season;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import space.hackspace.points.domain.LeaderboardEntry;

/** Seasonal leaderboards. Seasons are pure date maths ({@link Season}); nothing is stored. */
@Service
public class SeasonService {

    /** How far back the selector and the winners list go. */
    static final int MAX_SEASONS = 40;

    public record SeasonBoard(Season season, List<LeaderboardEntry> entries) {
        public String label() {
            return season.label();
        }
    }

    private final SeasonCompletions completions;
    private final FeatureProperties props;
    private final Clock clock;

    public SeasonService(SeasonCompletions completions, FeatureProperties props, Clock clock) {
        this.completions = completions;
        this.props = props;
        this.clock = clock;
    }

    public ZoneId zone() {
        return props.timezone();
    }

    public SeasonLength length() {
        return props.season();
    }

    public Season current() {
        return Season.containing(clock.instant(), props.season(), props.timezone());
    }

    /** "current"/blank → this season; anything else must be a valid label, else 400. */
    public Season parseOrCurrent(String label) {
        if (!StringUtils.hasText(label) || label.equalsIgnoreCase("current")) {
            return current();
        }
        try {
            return Season.parse(label, props.season(), props.timezone());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public List<LeaderboardEntry> leaderboard(Season s, int limit) {
        return completions.leaderboardBetween(s.start(), s.end(), PageRequest.of(0, limit));
    }

    @Transactional(readOnly = true)
    public List<LeaderboardEntry> allTime(int limit) {
        return completions.leaderboardBetween(Instant.EPOCH, Instant.parse("9999-01-01T00:00:00Z"),
                PageRequest.of(0, limit));
    }

    /** Seasons from the current one back to the one holding the first ever claim (newest first, capped). */
    @Transactional(readOnly = true)
    public List<Season> seasons() {
        Season cur = current();
        Instant first = completions.firstDoneAt();
        List<Season> out = new ArrayList<>();
        out.add(cur);
        if (first == null) {
            return out;
        }
        Season s = cur;
        while (out.size() < MAX_SEASONS && s.start().isAfter(first)) {
            s = s.previous();
            out.add(s);
        }
        return out;
    }

    /** Podium (top 3) of each finished season that had any claims, newest first. */
    @Transactional(readOnly = true)
    public List<SeasonBoard> pastWinners() {
        List<SeasonBoard> out = new ArrayList<>();
        for (Season s : seasons()) {
            if (s.equals(current())) {
                continue;
            }
            List<LeaderboardEntry> top = leaderboard(s, 3);
            if (!top.isEmpty()) {
                out.add(new SeasonBoard(s, top));
            }
        }
        return out;
    }
}
