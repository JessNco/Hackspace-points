package space.hackspace.points.security.uma;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.support.TransactionTemplate;

import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.security.TaskResourceRegistry;

/** Keeps Keycloak's UMA resources in step with tasks. */
public class UmaTaskRegistry implements TaskResourceRegistry {

    private static final Logger log = LoggerFactory.getLogger(UmaTaskRegistry.class);

    private final KeycloakUmaClient uma;
    private final TaskRepository tasks;
    private final TransactionTemplate tx;
    private final String taskType;
    private final String collectionName;
    private volatile String collectionId;

    public UmaTaskRegistry(KeycloakUmaClient uma, TaskRepository tasks, TransactionTemplate tx,
                           String taskType, String collectionName) {
        this.uma = uma;
        this.tasks = tasks;
        this.tx = tx;
        this.taskType = taskType;
        this.collectionName = collectionName;
    }

    static String resourceName(Task t) {
        return "task:" + t.getSlug();
    }

    /** Fails (and so rolls back task creation) if Keycloak can't be reached: no unprotected tasks. */
    @Override
    public void created(Task task) {
        task.setUmaResourceId(uma.ensureResource(resourceName(task), task.getName(), taskType,
                List.of("/t/" + task.getSlug()), UmaTaskAuthz.TASK_SCOPES));
    }

    @Override
    public void archived(Task task) {
        if (task.getUmaResourceId() != null) {
            try {
                uma.deleteResource(task.getUmaResourceId());
            } catch (RuntimeException e) {
                log.warn("Could not remove UMA resource for archived task {}: {}", task.getSlug(), e.getMessage());
            }
        }
    }

    public String collectionResourceId() {
        if (collectionId == null) {
            try {
                collectionId = uma.ensureResource(collectionName, "Hackspace Points tasks", null,
                        List.of("/new"), List.of(UmaTaskAuthz.CREATE_SCOPE));
            } catch (RuntimeException e) {
                log.warn("UMA collection resource unavailable, denying create: {}", e.getMessage());
            }
        }
        return collectionId;
    }

    /** Register the collection and any tasks created before UMA mode was switched on. */
    @EventListener(ApplicationReadyEvent.class)
    public void syncAll() {
        try {
            collectionResourceId();
            tx.executeWithoutResult(s -> {
                for (Task t : tasks.findByArchivedFalseAndUmaResourceIdIsNull()) {
                    created(t);
                    log.info("Registered UMA resource for task {}", t.getSlug());
                }
            });
        } catch (RuntimeException e) {
            log.warn("UMA resource sync failed (will retry lazily): {}", e.getMessage());
        }
    }
}
