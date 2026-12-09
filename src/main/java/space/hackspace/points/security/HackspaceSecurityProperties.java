package space.hackspace.points.security;

import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("hackspace.security")
public record HackspaceSecurityProperties(
        @DefaultValue("roles") Mode mode,
        @DefaultValue("true") boolean publicRead,
        @DefaultValue("") String requiredAudience,
        @DefaultValue({"realm_access.roles", "resource_access.{client}.roles", "roles", "groups"}) List<String> roleClaims,
        Map<Perm, List<String>> permissions,
        @DefaultValue Uma uma) {

    public enum Mode { ROLES, UMA }

    public record Uma(
            @DefaultValue("urn:hackspace-points:task") String taskResourceType,
            @DefaultValue("hackspace-points-tasks") String collectionResourceName,
            /** Refresh the login access token this long before it expires (Spring's default is 60s). */
            @DefaultValue("60s") java.time.Duration tokenRefreshSkew) {
    }

    public Map<Perm, List<String>> permissions() {
        return permissions == null ? Map.of() : permissions;
    }
}
