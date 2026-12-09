package space.hackspace.points.security.uma;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Finds the caller's access token: the bearer token on the API, or the login token in the UI (refreshed when it
 * has expired). Returns null, which means deny, if no usable token can be had, e.g. the refresh token expired
 * or Keycloak is down.
 * <p>
 * Login tokens are kept in the HTTP session (stored in the database by Spring Session), so this needs the current
 * request; outside a request (e.g. a scheduler thread) there is no browser token and the answer is null.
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
            RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
            if (!(attrs instanceof ServletRequestAttributes servlet) || servlet.getResponse() == null) {
                log.debug("No current request; no login token for {}", auth.getName());
                return null;
            }
            try {
                OAuth2AuthorizedClient client = clients.authorize(OAuth2AuthorizeRequest
                        .withClientRegistrationId(oauth.getAuthorizedClientRegistrationId())
                        .principal(auth)
                        .attribute(HttpServletRequest.class.getName(), servlet.getRequest())
                        .attribute(HttpServletResponse.class.getName(), servlet.getResponse())
                        .build());
                return client == null ? null : client.getAccessToken().getTokenValue();
            } catch (RuntimeException e) {
                log.warn("No usable access token for {} (denying; log in again): {}", auth.getName(), e.getMessage());
                return null;
            }
        }
        return null;
    }
}
