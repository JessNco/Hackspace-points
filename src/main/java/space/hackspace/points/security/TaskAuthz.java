package space.hackspace.points.security;

import java.util.Set;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;

import space.hackspace.points.domain.Task;

/**
 * The single place permission decisions are made. {@link RoleTaskAuthz} answers from token roles;
 * {@link space.hackspace.points.security.uma.UmaTaskAuthz} asks Keycloak Authorization Services.
 */
public interface TaskAuthz {

    boolean canCreate(Authentication auth);

    /** Permissions the user holds on this particular task. Empty for anonymous users. */
    Set<Perm> permissionsOn(Authentication auth, Task task);

    default void require(Authentication auth, Task task, Perm perm) {
        if (CurrentUser.of(auth) == null || !permissionsOn(auth, task).contains(perm)) {
            throw new AccessDeniedException("Missing permission " + perm.scope() + " on task " + task.getSlug());
        }
    }

    default void requireCreate(Authentication auth) {
        if (CurrentUser.of(auth) == null || !canCreate(auth)) {
            throw new AccessDeniedException("Missing permission to create tasks");
        }
    }
}
