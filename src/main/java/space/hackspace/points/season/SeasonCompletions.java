package space.hackspace.points.season;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import space.hackspace.points.domain.Completion;
import space.hackspace.points.domain.LeaderboardEntry;

/** Read-only leaderboard queries over a half-open time range. Kept apart from CompletionRepository (stream A's). */
public interface SeasonCompletions extends Repository<Completion, Long> {

    @Query("""
            select new space.hackspace.points.domain.LeaderboardEntry(c.userSub, max(c.userName), sum(c.points), count(c))
            from Completion c where c.doneAt >= :since and c.doneAt < :until
            group by c.userSub order by sum(c.points) desc, count(c) desc, max(c.userName) asc""")
    List<LeaderboardEntry> leaderboardBetween(Instant since, Instant until, Pageable page);

    @Query("select min(c.doneAt) from Completion c")
    Instant firstDoneAt();
}
