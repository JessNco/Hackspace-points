package space.hackspace.points.domain;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface CompletionRepository extends JpaRepository<Completion, Long> {

    List<Completion> findByTaskOrderByDoneAtDesc(Task task, Pageable page);

    @Query("select c from Completion c join fetch c.task t where t.archived = false order by c.doneAt desc")
    List<Completion> recent(Pageable page);

    @Query("""
            select new space.hackspace.points.domain.LeaderboardEntry(c.userSub, max(c.userName), sum(c.points), count(c))
            from Completion c where c.doneAt >= :since
            group by c.userSub order by sum(c.points) desc, count(c) desc""")
    List<LeaderboardEntry> leaderboard(Instant since, Pageable page);
}
