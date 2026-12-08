package space.hackspace.points.security.uma;

import java.time.Clock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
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

    @Bean
    UserAccessTokens userAccessTokens(ClientRegistrationRepository clients,
                                      OAuth2AuthorizedClientService authorizedClients) {
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(clients, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .authorizationCode().refreshToken().build());
        return new UserAccessTokens(manager);
    }

    @Bean
    UmaTaskAuthz umaTaskAuthz(KeycloakUmaClient uma, UserAccessTokens tokens, UmaTaskRegistry registry) {
        return new UmaTaskAuthz(uma, tokens, registry);
    }
}
