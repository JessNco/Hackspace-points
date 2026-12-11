package space.hackspace.points.web;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import space.hackspace.points.service.TaskService;

/**
 * {@code canCreate} (shows "+ New task" and "One-offs" in the header) for pages whose controllers don't set it
 * themselves. Scoped to those controllers on purpose: in UMA mode the check is a call to Keycloak, so it must not
 * run for every API or fragment request.
 */
@ControllerAdvice(assignableTypes = {LeaderboardController.class, QrController.class})
public class ManagerLinksModel {

    private final TaskService service;

    public ManagerLinksModel(TaskService service) {
        this.service = service;
    }

    @ModelAttribute("canCreate")
    boolean canCreate() {
        return service.canCreate(SecurityContextHolder.getContext().getAuthentication());
    }
}
