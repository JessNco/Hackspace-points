package space.hackspace.points.security.uma;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2RefreshTokenGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The login token lives in the HTTP session. When it has expired, UserAccessTokens refreshes it and writes the new
 * token back into the session (which Spring Session persists), so the next instance sees the refreshed token.
 */
class UserAccessTokensRefreshTest {

    static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    final ClientRegistration reg = ClientRegistration.withRegistrationId("oidc")
            .clientId("hackspace-points").clientSecret("s")
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
            .authorizationUri("http://idp.invalid/auth").tokenUri("http://idp.invalid/token")
            .scope("openid").build();
    final HttpSessionOAuth2AuthorizedClientRepository repo = new HttpSessionOAuth2AuthorizedClientRepository();
    final AtomicInteger refreshCalls = new AtomicInteger();
    final OAuth2AccessTokenResponseClient<OAuth2RefreshTokenGrantRequest> idp = req -> {
        refreshCalls.incrementAndGet();
        assertThat(req.getRefreshToken().getTokenValue()).isEqualTo("refresh-1");
        return OAuth2AccessTokenResponse.withToken("access-2").tokenType(OAuth2AccessToken.TokenType.BEARER)
                .expiresIn(300).refreshToken("refresh-2").build();
    };

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    private UserAccessTokens tokens() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        return new UserAccessTokens(UmaConfig.authorizedClientManager(
                new InMemoryClientRegistrationRepository(reg), repo, clock, java.time.Duration.ofSeconds(60), idp));
    }

    private static OAuth2AuthenticationToken login() {
        OidcIdToken id = new OidcIdToken("id", NOW.minusSeconds(3600), NOW.plusSeconds(3600),
                Map.of("sub", "alice-sub", "preferred_username", "alice"));
        var user = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("PERM_CLAIM")), id, "preferred_username");
        return new OAuth2AuthenticationToken(user, user.getAuthorities(), "oidc");
    }

    private void store(OAuth2AuthenticationToken auth, MockHttpServletRequest req, Instant expiresAt) {
        var access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-1",
                expiresAt.minusSeconds(300), expiresAt);
        repo.saveAuthorizedClient(new OAuth2AuthorizedClient(reg, auth.getName(), access,
                new OAuth2RefreshToken("refresh-1", expiresAt.minusSeconds(300))), auth, req,
                new MockHttpServletResponse());
    }

    private static MockHttpServletRequest bind(MockHttpSession session) {
        var req = new MockHttpServletRequest();
        req.setSession(session);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, new MockHttpServletResponse()));
        return req;
    }

    @Test
    void validTokenIsUsedAsIs() {
        var auth = login();
        var req = bind(new MockHttpSession());
        store(auth, req, NOW.plusSeconds(200));
        assertThat(tokens().of(auth)).isEqualTo("access-1");
        assertThat(refreshCalls).hasValue(0);
    }

    @Test
    void expiredTokenIsRefreshedAndWrittenBackToTheSession() throws Exception {
        var auth = login();
        var session = new MockHttpSession();
        store(auth, bind(session), NOW.minusSeconds(10));

        // "instance A" refreshes
        assertThat(tokens().of(auth)).isEqualTo("access-2");
        assertThat(refreshCalls).hasValue(1);

        // the session attributes survive Java serialisation (what Spring Session JDBC does) ...
        MockHttpSession copy = new MockHttpSession();
        for (String name : Collections.list(session.getAttributeNames())) {
            copy.setAttribute(name, roundTrip(session.getAttribute(name)));
        }
        // ... and "instance B", reading the copied session, gets the refreshed token without refreshing again
        var reqB = bind(copy);
        OAuth2AuthorizedClient fromB = repo.loadAuthorizedClient("oidc", auth, reqB);
        assertThat(fromB.getAccessToken().getTokenValue()).isEqualTo("access-2");
        assertThat(fromB.getRefreshToken().getTokenValue()).isEqualTo("refresh-2");
        assertThat(tokens().of(auth)).isEqualTo("access-2");
        assertThat(refreshCalls).hasValue(1);
    }

    @Test
    void noCurrentRequestMeansNoToken() {
        assertThat(tokens().of(login())).isNull();
    }

    static Object roundTrip(Object o) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ObjectOutputStream(bytes)) {
            out.writeObject(o);
        }
        try (var in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return in.readObject();
        }
    }
}
