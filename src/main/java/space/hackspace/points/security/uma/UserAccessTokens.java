package space.hackspace.points.security.uma;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Finds the caller's access token: the bearer token on the API, or the login token in the UI (refreshed when it
 * has expired). Returns null, which means deny, if no usable token can be had, e.g. the refresh token expired
 * or Keycloak is down.
 */
public class UserAccessTokens {

    private static final Logger log = LoggerFactory.getLogger(UserAccessTokens.class);

    private final OAuth2AuthorizedClientManager clients;

    public UserAccessTokens(OAuth2AuthorizedClientManager clients) {
        this.clients = clients;
    }

    public String of(Authentication auth) {
        if (auth instanceof JwtAuthenticationToken jwt) {
            return jwt.getToken().getTokenValue();
        }
        if (auth instanceof OAuth2AuthenticationToken oauth) {
            try {
                OAuth2AuthorizedClient client = clients.authorize(OAuth2AuthorizeRequest
                        .withClientRegistrationId(oauth.getAuthorizedClientRegistrationId())
                        .principal(auth).build());
                return client == null ? null : client.getAccessToken().getTokenValue();
            } catch (RuntimeException e) {
                log.warn("No usable access token for {} (denying; log in again): {}", auth.getName(), e.getMessage());
                return null;
            }
        }
        return null;
    }
}
