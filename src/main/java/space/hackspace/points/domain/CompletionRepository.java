package space.hackspace.points.domain;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface CompletionRepository extends JpaRepository<Completion, Long> {

    /** Newest first; rows of one joint claim share doneAt, so id breaks the tie (stable order on every database). */
    List<Completion> findByTaskOrderByDoneAtDescIdAsc(Task task, Pageable page);

    List<Completion> findByClaimGroupIdOrderByIdAsc(String claimGroupId);

    long countByUserSubAndDoneAtGreaterThanEqual(String userSub, Instant since);

    /** The latest completion of a task strictly before an instant. */
    Completion findFirstByTaskAndDoneAtBeforeOrderByDoneAtDesc(Task task, Instant before);

    @Query("select c from Completion c join fetch c.task t where t.archived = false order by c.doneAt desc, c.id asc")
    List<Completion> recent(Pageable page);

    @Query("""
            select new space.hackspace.points.domain.LeaderboardEntry(c.userSub, max(c.userName), sum(c.points), count(c))
            from Completion c where c.doneAt >= :since
            group by c.userSub order by sum(c.points) desc, count(c) desc""")
    List<LeaderboardEntry> leaderboard(Instant since, Pageable page);

    /** Totals per member since an instant, uncapped (for ranks). */
    @Query("""
            select new space.hackspace.points.domain.UserTotal(c.userSub, sum(c.points))
            from Completion c where c.doneAt >= :since group by c.userSub""")
    List<UserTotal> totalsSince(Instant since);
}
