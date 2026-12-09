package space.hackspace.points.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;

class ClaimsAuthorityMapperTest {

    private final HackspaceSecurityProperties props = new HackspaceSecurityProperties(
            HackspaceSecurityProperties.Mode.ROLES, true, "",
            List.of("realm_access.roles", "resource_access.{client}.roles", "roles", "groups"),
            Map.of(Perm.CLAIM, List.of("points-claim", "points-manage", "members", "SCOPE_points:claim"),
                    Perm.MANAGE, List.of("points-manage"),
                    Perm.DELETE, List.of("points-admin")),
            new HackspaceSecurityProperties.Uma("t", "c", java.time.Duration.ofSeconds(60)));
    private final ClaimsAuthorityMapper mapper = new ClaimsAuthorityMapper(props, "hackspace-points");

    private Set<String> map(Map<String, Object> claims) {
        return mapper.authorities(claims).stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }

    @Test
    void keycloakRealmRoles() {
        Map<String, Object> claims = Map.of(
                "sub", "abc",
                "realm_access", Map.of("roles", List.of("offline_access", "points-manage")),
                "scope", "openid profile");
        assertThat(map(claims)).contains("PERM_CLAIM", "PERM_MANAGE", "ROLE_points-manage", "SCOPE_openid")
                .doesNotContain("PERM_DELETE");
    }

    @Test
    void keycloakClientRolesUseConfiguredClientId() {
        Map<String, Object> claims = Map.of("resource_access", Map.of(
                "hackspace-points", Map.of("roles", List.of("points-admin")),
                "other-app", Map.of("roles", List.of("points-manage"))));
        assertThat(map(claims)).contains("PERM_DELETE").doesNotContain("PERM_MANAGE", "PERM_CLAIM");
    }

    @Test
    void groupPathsAndScopes() {
        assertThat(map(Map.of("groups", List.of("/members")))).contains("PERM_CLAIM");
        assertThat(map(Map.of("scope", "points:claim"))).containsExactlyInAnyOrder("PERM_CLAIM", "SCOPE_points:claim");
        assertThat(map(Map.of("scp", List.of("points:claim")))).contains("PERM_CLAIM");
    }

    @Test
    void nothingGrantedForUnrelatedClaims() {
        assertThat(map(Map.of("sub", "x", "realm_access", "garbage", "groups", List.of("visitors"))))
                .noneMatch(a -> a.startsWith("PERM_"));
    }
}
