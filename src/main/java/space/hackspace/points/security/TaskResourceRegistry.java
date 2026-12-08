package space.hackspace.points.security;

import space.hackspace.points.domain.Task;

/** Lifecycle hook so the authorization backend can track tasks (UMA registers them as resources). */
public interface TaskResourceRegistry {

    void created(Task task);

    void archived(Task task);

    TaskResourceRegistry NOOP = new TaskResourceRegistry() {
        @Override
        public void created(Task task) {
        }

        @Override
        public void archived(Task task) {
        }
    };
}
