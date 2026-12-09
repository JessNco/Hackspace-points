package space.hackspace.points.web;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import space.hackspace.points.security.CurrentUser;
import space.hackspace.points.service.MemberService;

/**
 * Upserts the {@link space.hackspace.points.domain.Member} for every authenticated request handled by a controller,
 * covering both the first page after UI login and API (bearer token) use. Never breaks the request. Skips the
 * ASYNC re-dispatch that ends an event stream ({@link SseHub}): the stream's own request already counted, and on
 * shutdown that dispatch runs while the database (embedded H2 closes on JVM exit) may already be gone.
 */
@Configuration
public class MemberTracking implements WebMvcConfigurer, HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(MemberTracking.class);

    private final MemberService members;

    public MemberTracking(MemberService members) {
        this.members = members;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).excludePathPatterns("/css/**", "/js/**", "/error", "/actuator/**",
                "/api/v1/openapi.json/**", "/api/swagger-ui/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getDispatcherType() == DispatcherType.ASYNC) {
            return true;
        }
        CurrentUser who = CurrentUser.of(SecurityContextHolder.getContext().getAuthentication());
        if (who != null) {
            try {
                members.seen(who);
            } catch (RuntimeException e) {
                // most likely two first requests racing to insert the same member: the other one won
                log.debug("Member upsert for {} skipped: {}", who.sub(), e.getMessage());
            }
        }
        return true;
    }
}
