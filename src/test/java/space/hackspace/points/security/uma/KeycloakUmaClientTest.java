package space.hackspace.points.security.uma;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Clock;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class KeycloakUmaClientTest {

    private static final String ISSUER = "http://kc/realms/hs";
    private MockRestServiceServer server;
    private KeycloakUmaClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new KeycloakUmaClient(builder.build(), ISSUER, "hackspace-points", "s3cret", Clock.systemUTC());
        server.expect(requestTo(ISSUER + "/.well-known/uma2-configuration"))
                .andRespond(withSuccess("""
                        {"token_endpoint":"http://kc/token","resource_registration_endpoint":"http://kc/rs"}""",
                        MediaType.APPLICATION_JSON));
    }

    @Test
    void grantedScopesUsesUserTokenAndParsesPermissions() {
        server.expect(requestTo("http://kc/token"))
                .andExpect(header("Authorization", "Bearer user-token"))
                .andExpect(content().formDataContains(java.util.Map.of(
                        "grant_type", KeycloakUmaClient.UMA_GRANT,
                        "audience", "hackspace-points",
                        "response_mode", "permissions")))
                .andRespond(withSuccess("""
                        [{"rsid":"r1","rsname":"task:bins","scopes":["claim"]},
                         {"rsid":"other","scopes":["delete"]}]""", MediaType.APPLICATION_JSON));
        assertThat(client.grantedScopes("user-token", "r1", List.of("claim", "manage", "delete")))
                .containsExactly("claim");
        server.verify();
    }

    @Test
    void deniedIsEmpty() {
        server.expect(requestTo("http://kc/token")).andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThat(client.grantedScopes("t", "r1", List.of("claim"))).isEmpty();
    }

    @Test
    void failsClosedOnServerError() {
        server.expect(requestTo("http://kc/token")).andRespond(withServerError());
        assertThat(client.grantedScopes("t", "r1", List.of("claim"))).isEmpty();
    }
}
