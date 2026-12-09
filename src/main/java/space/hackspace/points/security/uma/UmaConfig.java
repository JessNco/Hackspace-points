package space.hackspace.points.security.uma;

import java.time.Clock;
import java.time.Duration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2RefreshTokenGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.security.HackspaceSecurityProperties;

@Configuration
@ConditionalOnProperty(name = "hackspace.security.mode", havingValue = "uma")
public class UmaConfig {

    @Bean
    KeycloakUmaClient keycloakUmaClient(RestClient.Builder http, OAuth2ResourceServerProperties rs,
                                        ClientRegistrationRepository clients, Clock clock) {
        ClientRegistration reg = clients.findByRegistrationId("oidc");
        return new KeycloakUmaClient(http.build(), rs.getJwt().getIssuerUri(),
                reg.getClientId(), reg.getClientSecret(), clock);
    }

    @Bean
    UmaTaskRegistry umaTaskRegistry(KeycloakUmaClient uma, TaskRepository tasks, TransactionTemplate tx,
                                    HackspaceSecurityProperties props) {
        return new UmaTaskRegistry(uma, tasks, tx,
                props.uma().taskResourceType(), props.uma().collectionResourceName());
    }

    /**
     * Request-scoped manager over the session-backed repository: tokens (and refreshed tokens) are read from and
     * written back to the shared HTTP session, so they work on whichever instance serves the next request.
     */
    @Bean
    UserAccessTokens userAccessTokens(ClientRegistrationRepository clients,
                                      OAuth2AuthorizedClientRepository authorizedClients, Clock clock,
                                      HackspaceSecurityProperties props) {
        return new UserAccessTokens(authorizedClientManager(clients, authorizedClients, clock,
                props.uma().tokenRefreshSkew(), null));
    }

    /** @param refreshClient token endpoint client for refresh_token grants; null = Spring's default (tests stub it) */
    static DefaultOAuth2AuthorizedClientManager authorizedClientManager(
            ClientRegistrationRepository clients, OAuth2AuthorizedClientRepository authorizedClients, Clock clock,
            Duration refreshSkew, OAuth2AccessTokenResponseClient<OAuth2RefreshTokenGrantRequest> refreshClient) {
        var manager = new DefaultOAuth2AuthorizedClientManager(clients, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .authorizationCode()
                .refreshToken(r -> {
                    r.clock(clock);
                    r.clockSkew(refreshSkew);
                    if (refreshClient != null) {
                        r.accessTokenResponseClient(refreshClient);
                    }
                })
                .build());
        return manager;
    }

    @Bean
    UmaTaskAuthz umaTaskAuthz(KeycloakUmaClient uma, UserAccessTokens tokens, UmaTaskRegistry registry) {
        return new UmaTaskAuthz(uma, tokens, registry);
    }
}
