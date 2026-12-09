package space.hackspace.points.metrics;

import java.util.Set;

import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.actuate.endpoint.web.WebServerNamespace;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementPortType;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.web.context.support.WebApplicationContextUtils;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

import space.hackspace.points.security.ClaimsAuthorityMapper;
import space.hackspace.points.security.HackspaceSecurityProperties;
import space.hackspace.points.security.Perm;

/**
 * Security for the metrics endpoints. Without these chains, the browser {@code webChain} would also catch the
 * management port (Boot applies the main filter chain there too) and redirect Prometheus to the OIDC login.
 */
@Configuration
public class MetricsSecurityConfig {

    /**
     * Actuator endpoints. With a separate management port (the default, 9190 on 127.0.0.1) this matches only
     * requests on that port, which is protected by binding to loopback/an internal network: no auth.
     * If MANAGEMENT_PORT is set to the main port, only health is public and the rest (prometheus, metrics, info)
     * needs a bearer token with the admin permission ({@code delete}, i.e. points-admin): any member's token
     * must not be enough to read JVM/HTTP internals.
     * Also covers the status-only health group served on the main port at {@code /healthz}.
     */
    @Bean
    @Order(-10)
    SecurityFilterChain actuatorChain(HttpSecurity http, org.springframework.core.env.Environment env,
                                      ClaimsAuthorityMapper mapper) throws Exception {
        boolean separatePort = ManagementPortType.get(env) == ManagementPortType.DIFFERENT;
        var mainPortHealth = EndpointRequest.toAdditionalPaths(WebServerNamespace.SERVER, HealthEndpoint.class);
        // With a separate port, EndpointRequest.toAnyEndpoint() missed management requests in tests (they fell
        // through to the browser chain: 302 to login; probably its lazily cached context was the main one).
        // Match the management server directly by its web server namespace instead.
        RequestMatcher actuator = separatePort ? MetricsSecurityConfig::onManagementServer
                : EndpointRequest.toAnyEndpoint();
        http.securityMatcher(new OrRequestMatcher(actuator, mainPortHealth))
                .authorizeHttpRequests(a -> {
                    a.requestMatchers(mainPortHealth).permitAll();
                    if (separatePort) {
                        a.anyRequest().permitAll();
                    } else {
                        a.requestMatchers(EndpointRequest.to("health")).permitAll();
                        a.anyRequest().hasAuthority(Perm.DELETE.authority());
                    }
                })
                .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(jwtConverter(mapper))))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(c -> c.disable())
                .csrf(c -> c.disable());
        return http.build();
    }

    /** Token roles/groups/scopes → PERM_* authorities, as for the API. */
    private static JwtAuthenticationConverter jwtConverter(ClaimsAuthorityMapper mapper) {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> Set.copyOf(mapper.authorities(jwt.getClaims())));
        return converter;
    }

    static boolean onManagementServer(HttpServletRequest request) {
        var ctx = WebApplicationContextUtils.getWebApplicationContext(request.getServletContext());
        return ctx != null && WebServerApplicationContext.hasServerNamespace(ctx, "management");
    }

    /** Public {@code GET /metrics}: anonymous when public-read, otherwise a bearer token (Prometheus can send one). */
    @Bean
    @Order(-9)
    SecurityFilterChain publicMetricsChain(HttpSecurity http, HackspaceSecurityProperties props,
                                           ClaimsAuthorityMapper mapper) throws Exception {
        JwtAuthenticationConverter converter = jwtConverter(mapper);
        http.securityMatcher("/metrics")
                .authorizeHttpRequests(a -> {
                    if (props.publicRead()) {
                        a.requestMatchers(HttpMethod.GET, "/metrics").permitAll();
                    }
                    a.anyRequest().authenticated();
                })
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(c -> c.disable())
                .csrf(c -> c.disable());
        return http.build();
    }
}
