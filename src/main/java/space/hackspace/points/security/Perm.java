package space.hackspace.points.security;

import java.util.Locale;

/** What a user may do to a task. Names double as UMA scope names. */
public enum Perm {
    /** Claim a task's points. */
    CLAIM,
    /** Create and edit tasks. */
    MANAGE,
    /** Remove (archive) tasks. */
    DELETE;

    public String authority() {
        return "PERM_" + name();
    }

    public String scope() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Perm fromScope(String scope) {
        for (Perm p : values()) {
            if (p.scope().equals(scope)) {
                return p;
            }
        }
        return null;
    }
}
