package space.hackspace.points.domain;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface TaskRepository extends JpaRepository<Task, Long> {

    Optional<Task> findBySlugAndArchivedFalse(String slug);

    boolean existsBySlug(String slug);

    List<Task> findByArchivedFalse();

    List<Task> findByArchivedFalseAndUmaResourceIdIsNull();

    /** Row lock so two simultaneous claims can't both take the full pot. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Task t where t.slug = :slug and t.archived = false")
    Optional<Task> lockBySlug(String slug);
}
