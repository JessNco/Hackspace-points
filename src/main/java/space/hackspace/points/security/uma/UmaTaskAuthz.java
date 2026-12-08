package space.hackspace.points.security.uma;

import java.util.List;
import java.util.Set;

import org.springframework.security.core.Authentication;

import space.hackspace.points.domain.Task;
import space.hackspace.points.security.CurrentUser;
import space.hackspace.points.security.Perm;
import space.hackspace.points.security.TaskAuthz;

/**
 * UMA mode: every decision is Keycloak's. Tasks are UMA resources with scopes claim/manage/delete, and a static
 * "collection" resource with scope "create" guards adding tasks. Write whatever policies you like in Keycloak
 * (roles, groups, time-of-day, "only people who aren't the last claimer"...) without touching the app.
 */
public class UmaTaskAuthz implements TaskAuthz {

    static final List<String> TASK_SCOPES = List.of(Perm.CLAIM.scope(), Perm.MANAGE.scope(), Perm.DELETE.scope());
    static final String CREATE_SCOPE = "create";

    private final KeycloakUmaClient uma;
    private final UserAccessTokens tokens;
    private final UmaTaskRegistry registry;

    public UmaTaskAuthz(KeycloakUmaClient uma, UserAccessTokens tokens, UmaTaskRegistry registry) {
        this.uma = uma;
        this.tokens = tokens;
        this.registry = registry;
    }

    @Override
    public boolean canCreate(Authentication auth) {
        String token = token(auth);
        String collection = registry.collectionResourceId();
        return token != null && collection != null
                && uma.grantedScopes(token, collection, List.of(CREATE_SCOPE)).contains(CREATE_SCOPE);
    }

    @Override
    public Set<Perm> permissionsOn(Authentication auth, Task task) {
        String token = token(auth);
        if (token == null || task.getUmaResourceId() == null) {
            return Set.of();
        }
        return KeycloakUmaClient.toPerms(uma.grantedScopes(token, task.getUmaResourceId(), TASK_SCOPES));
    }

    private String token(Authentication auth) {
        return CurrentUser.of(auth) == null ? null : tokens.of(auth);
    }
}
