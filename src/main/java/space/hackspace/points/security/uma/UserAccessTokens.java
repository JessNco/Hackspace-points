package space.hackspace.points.security.uma;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Finds the caller's access token: the bearer token on the API, or the (refreshed) login token in the UI. */
public class UserAccessTokens {

    private final OAuth2AuthorizedClientManager clients;

    public UserAccessTokens(OAuth2AuthorizedClientManager clients) {
        this.clients = clients;
    }

    public String of(Authentication auth) {
        if (auth instanceof JwtAuthenticationToken jwt) {
            return jwt.getToken().getTokenValue();
        }
        if (auth instanceof OAuth2AuthenticationToken oauth) {
            OAuth2AuthorizedClient client = clients.authorize(OAuth2AuthorizeRequest
                    .withClientRegistrationId(oauth.getAuthorizedClientRegistrationId())
                    .principal(auth).build());
            return client == null ? null : client.getAccessToken().getTokenValue();
        }
        return null;
    }
}
