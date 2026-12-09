package space.hackspace.points.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.security.web.savedrequest.DefaultSavedRequest;
import org.springframework.security.web.savedrequest.SavedRequest;
import org.springframework.session.Session;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.FlashMap;

/**
 * Stateless backend (C3): sessions go to the database (Flyway V20 tables) and everything the app puts in them
 * survives the JDBC repository's serialise/deserialise round trip, i.e. another instance can read it.
 */
@SpringBootTest
@ActiveProfiles("test")
class JdbcSessionTest {

    @Autowired JdbcIndexedSessionRepository sessions;
    @Autowired ClientRegistrationRepository clients;
    @Autowired ClaimsAuthorityMapper mapper;
    @Autowired OAuth2AuthorizedClientRepository authorizedClients;

    @Test
    void authorizedClientsAreStoredInTheSessionNotInMemory() {
        assertThat(authorizedClients.getClass().getSimpleName())
                .isEqualTo("HttpSessionOAuth2AuthorizedClientRepository");
    }

    private static <S extends Session> String store(org.springframework.session.SessionRepository<S> repo,
                                                    Map<String, Object> attributes) {
        S s = repo.createSession();
        attributes.forEach(s::setAttribute);
        repo.save(s);
        return s.getId();
    }

    @Test
    void loginStateRoundTripsThroughTheDatabase() {
        Instant now = Instant.now();
        var reg = clients.findByRegistrationId("oidc");
        Map<String, Object> claims = Map.of("sub", "alice-sub", "preferred_username", "alice",
                "realm_access", Map.of("roles", List.of("points-claim")));
        var idToken = new OidcIdToken("id-token", now, now.plusSeconds(300), claims);
        Set<GrantedAuthority> authorities = new HashSet<>(mapper.authorities(claims));
        authorities.add(new OidcUserAuthority(idToken));
        var user = new DefaultOidcUser(authorities, idToken, "preferred_username");
        var auth = new OAuth2AuthenticationToken(user, authorities, "oidc");

        var access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access", now, now.plusSeconds(300),
                Set.of("openid", "profile"));
        var client = new OAuth2AuthorizedClient(reg, "alice", access, new OAuth2RefreshToken("refresh", now));
        var authzRequest = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("http://idp.invalid/auth").clientId("hackspace-points")
                .redirectUri("http://localhost/login/oauth2/code/oidc").state("st")
                .attributes(a -> a.put("registration_id", "oidc")).build();
        var req = new MockHttpServletRequest("GET", "/t/bins");
        req.setServerPort(8080);
        SavedRequest saved = new DefaultSavedRequest.Builder().setRequestURI("/t/bins").setServletPath("/t/bins")
                .setScheme("http").setServerName("localhost").setServerPort(8080).setMethod("GET").build();
        var flash = new FlashMap();
        flash.put("flash", "Nice one alice! +10 points.");

        String id = store(sessions, Map.of(
                "SPRING_SECURITY_CONTEXT", new SecurityContextImpl(auth),
                "authorizedClients", new HashMap<>(Map.of("oidc", client)),
                "authorizationRequest", authzRequest,
                "csrf", new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", "tok"),
                "savedRequest", saved,
                "flashMaps", new java.util.ArrayList<>(List.of(flash))));

        // a different "instance" reading the same row
        Session back = sessions.findById(id);

        assertThat(back).isNotNull();
        SecurityContextImpl ctx = back.getAttribute("SPRING_SECURITY_CONTEXT");
        var backAuth = (OAuth2AuthenticationToken) ctx.getAuthentication();
        assertThat(backAuth.getName()).isEqualTo("alice");
        assertThat(backAuth.getAuthorities()).extracting(GrantedAuthority::getAuthority).contains("PERM_CLAIM");
        Map<String, OAuth2AuthorizedClient> backClients = back.getAttribute("authorizedClients");
        assertThat(backClients.get("oidc").getRefreshToken().getTokenValue()).isEqualTo("refresh");
        assertThat(back.<OAuth2AuthorizationRequest>getAttribute("authorizationRequest").getState()).isEqualTo("st");
        assertThat(back.<List<FlashMap>>getAttribute("flashMaps").get(0).get("flash")).asString().contains("+10");
        assertThat(back.<SavedRequest>getAttribute("savedRequest").getRedirectUrl()).contains("/t/bins");
        // principal index used by Spring Session (e.g. "log out everywhere" later)
        assertThat(sessions.findByPrincipalName("alice")).containsKey(id);
        sessions.deleteById(id);
    }
}
