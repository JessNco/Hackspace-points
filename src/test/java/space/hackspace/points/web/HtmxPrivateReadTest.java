package space.hackspace.points.web;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static space.hackspace.points.web.HtmxFrontendTest.browser;
import static space.hackspace.points.web.HtmxFrontendTest.hx;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;

/** With public-read off, fragments are as private as the pages they belong to. */
@SpringBootTest(properties = "hackspace.security.public-read=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HtmxPrivateReadTest {

    @Autowired MockMvc mvc;
    @Autowired TaskRepository tasks;

    @Test
    void fragmentsNeedLoginWhenPagesDo() throws Exception {
        Task t = tasks.save(new Task("private-task", "Private task", "", Duration.ofDays(1), 10, 3, Instant.now(), "seed"));
        String[] urls = {"/fragments/tasks", "/fragments/leaderboards", "/fragments/task/" + t.getSlug() + "/points"};
        mvc.perform(get("/")).andExpect(redirectedUrlPattern("**/oauth2/authorization/oidc"));
        for (String url : urls) {
            // a plain request is sent to log in like any page...
            mvc.perform(get(url)).andExpect(redirectedUrlPattern("**/oauth2/authorization/oidc"));
            // ...a poll from an expired session reloads the page it came from instead
            mvc.perform(hx(get(url), "http://localhost/t/" + t.getSlug()))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("HX-Redirect", "/t/" + t.getSlug()));
            mvc.perform(get(url).with(browser("dave"))).andExpect(status().isOk());
        }
        mvc.perform(get("/fragments/tasks").with(browser("dave"))).andExpect(content().string(containsString("Private task")));
        // static PWA files stay public (the browser fetches the manifest/icons without cookies)
        mvc.perform(get("/manifest.webmanifest")).andExpect(status().isOk());
        mvc.perform(get("/sw.js")).andExpect(status().isOk());
    }
}
