package space.hackspace.points.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import jakarta.servlet.DispatcherType;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import space.hackspace.points.security.CurrentUser;
import space.hackspace.points.service.MemberService;

class MemberTrackingTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void countsTheRequestButNotTheAsyncDispatchThatEndsAnEventStream() {
        MemberService members = mock(MemberService.class);
        MemberTracking tracking = new MemberTracking(members);
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("alice", "x", "ROLE_USER"));

        MockHttpServletRequest async = new MockHttpServletRequest("GET", "/events");
        async.setDispatcherType(DispatcherType.ASYNC);
        tracking.preHandle(async, new MockHttpServletResponse(), null);
        verify(members, never()).seen(any());

        tracking.preHandle(new MockHttpServletRequest("GET", "/events"), new MockHttpServletResponse(), null);
        verify(members).seen(new CurrentUser("alice", "alice"));
    }
}
