package space.hackspace.points.metrics;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import space.hackspace.points.security.Perm;

/**
 * MANAGEMENT_PORT == PORT: actuator is served on the main port. Health stays public; prometheus, metrics and info
 * need the admin permission, not just any member's token.
 */
@SpringBootTest(properties = {"server.port=8080", "management.server.port=8080"})
@AutoConfigureMockMvc
@AutoConfigureObservability
@ActiveProfiles("test")
class SamePortActuatorTest {

    @Autowired MockMvc mvc;

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/prometheus", "/actuator/metrics", "/actuator/info"})
    void sensitiveEndpointsNeedTheAdminPermission(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(jwt())).andExpect(status().isForbidden());
        mvc.perform(get(path).with(jwt().authorities(new SimpleGrantedAuthority(Perm.CLAIM.authority()),
                new SimpleGrantedAuthority(Perm.MANAGE.authority())))).andExpect(status().isForbidden());
        mvc.perform(get(path).with(jwt().authorities(new SimpleGrantedAuthority(Perm.DELETE.authority()))))
                .andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health", "/healthz"})
    void healthStaysPublic(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isOk());
    }
}
