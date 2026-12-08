package space.hackspace.points.domain;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskRepository extends JpaRepository<Task, Long> {

    Optional<Task> findBySlugAndArchivedFalse(String slug);

    boolean existsBySlug(String slug);

    List<Task> findByArchivedFalse();

    List<Task> findByArchivedFalseAndUmaResourceIdIsNull();
}
