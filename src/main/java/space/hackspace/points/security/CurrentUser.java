package space.hackspace.points.security;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Who is acting: stable subject id plus a friendly display name. */
public record CurrentUser(String sub, String displayName) {

    public static CurrentUser of(Authentication auth) {
        if (auth == null || auth instanceof AnonymousAuthenticationToken || !auth.isAuthenticated()) {
            return null;
        }
        if (auth instanceof JwtAuthenticationToken jwtAuth) {
            Jwt jwt = jwtAuth.getToken();
            return new CurrentUser(jwt.getSubject(),
                    first(jwt.getClaimAsString("preferred_username"), jwt.getClaimAsString("name"),
                            jwt.getClaimAsString("client_id"), jwt.getSubject()));
        }
        if (auth.getPrincipal() instanceof OidcUser oidc) {
            return new CurrentUser(oidc.getSubject(),
                    first(oidc.getPreferredUsername(), oidc.getFullName(), oidc.getSubject()));
        }
        return new CurrentUser(auth.getName(), auth.getName());
    }

    private static String first(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "unknown";
    }
}
