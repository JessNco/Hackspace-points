package space.hackspace.points.security;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * Turns token claims into authorities. Role/group names are read from the configured claim paths
 * (Keycloak's realm_access.roles and resource_access.&lt;client&gt;.roles by default, plus generic roles/groups),
 * token scopes become SCOPE_&lt;name&gt;, and each {@link Perm} is granted as PERM_&lt;NAME&gt; when any of the names
 * configured for it is present.
 */
public class ClaimsAuthorityMapper {

    private final List<String[]> claimPaths;
    private final Map<Perm, List<String>> permissions;

    public ClaimsAuthorityMapper(HackspaceSecurityProperties props, String clientId) {
        this.claimPaths = props.roleClaims().stream()
                .map(p -> p.replace("{client}", clientId).split("\\."))
                .toList();
        this.permissions = props.permissions();
    }

    /** Raw role, group and scope names found in the claims. */
    public Set<String> names(Map<String, Object> claims) {
        Set<String> names = new LinkedHashSet<>();
        for (String[] path : claimPaths) {
            addStrings(names, resolve(claims, path), "");
        }
        Object scope = claims.get("scope");
        if (scope instanceof String s) {
            for (String part : s.trim().split("\\s+")) {
                if (!part.isEmpty()) {
                    names.add("SCOPE_" + part);
                }
            }
        } else {
            addStrings(names, claims.get("scp"), "SCOPE_");
        }
        // Keycloak group paths come through as "/members"; accept either form.
        Set<String> withoutSlash = new LinkedHashSet<>();
        for (String n : names) {
            if (n.startsWith("/")) {
                withoutSlash.add(n.substring(1));
            }
        }
        names.addAll(withoutSlash);
        return names;
    }

    public Set<GrantedAuthority> authorities(Map<String, Object> claims) {
        Set<String> names = names(claims);
        Set<GrantedAuthority> out = new LinkedHashSet<>();
        for (Perm perm : Perm.values()) {
            List<String> granting = permissions.getOrDefault(perm, List.of());
            if (granting.stream().anyMatch(names::contains)) {
                out.add(new SimpleGrantedAuthority(perm.authority()));
            }
        }
        for (String n : names) {
            out.add(new SimpleGrantedAuthority(n.startsWith("SCOPE_") ? n : "ROLE_" + n));
        }
        return out;
    }

    private static Object resolve(Map<String, Object> claims, String[] path) {
        Object cur = claims;
        for (String key : path) {
            if (!(cur instanceof Map<?, ?> m)) {
                return null;
            }
            cur = m.get(key);
        }
        return cur;
    }

    private static void addStrings(Set<String> into, Object value, String prefix) {
        if (value instanceof Collection<?> c) {
            for (Object o : c) {
                if (o != null) {
                    into.add(prefix + o);
                }
            }
        } else if (value instanceof String s && !s.isBlank()) {
            into.add(prefix + s);
        }
    }
}
