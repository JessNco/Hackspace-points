package space.hackspace.points.metrics;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** With public-read off, /metrics needs a bearer token (401, not a login redirect, for Prometheus). */
@SpringBootTest(properties = "hackspace.security.public-read=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PrivateMetricsTest {

    @Autowired MockMvc mvc;

    @Test
    void anonymousIsRejected() throws Exception {
        mvc.perform(get("/metrics")).andExpect(status().isUnauthorized());
    }

    @Test
    void bearerTokenIsAccepted() throws Exception {
        mvc.perform(get("/metrics").with(jwt())).andExpect(status().isOk());
    }
}
