package space.hackspace.points.security;

import java.util.HashSet;
import java.util.Set;

import jakarta.servlet.DispatcherType;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.util.StringUtils;

@Configuration
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);
    static final String REGISTRATION_ID = "oidc";

    @Bean
    ClaimsAuthorityMapper claimsAuthorityMapper(HackspaceSecurityProperties props,
                                                ClientRegistrationRepository clients) {
        return new ClaimsAuthorityMapper(props, clients.findByRegistrationId(REGISTRATION_ID).getClientId());
    }

    @Bean
    @ConditionalOnProperty(name = "hackspace.security.mode", havingValue = "roles", matchIfMissing = true)
    TaskAuthz roleTaskAuthz() {
        return new RoleTaskAuthz();
    }

    @Bean
    @ConditionalOnProperty(name = "hackspace.security.mode", havingValue = "roles", matchIfMissing = true)
    TaskResourceRegistry noopTaskResourceRegistry() {
        return TaskResourceRegistry.NOOP;
    }

    /**
     * Validates issuer, expiry and (optionally) audience. Discovery is deferred to the first token so the app
     * can boot while the IdP is still starting.
     */
    @Bean
    JwtDecoder jwtDecoder(OAuth2ResourceServerProperties rs, HackspaceSecurityProperties props) {
        String issuer = rs.getJwt().getIssuerUri();
        return new SupplierJwtDecoder(() -> {
            NimbusJwtDecoder decoder = (NimbusJwtDecoder) JwtDecoders.fromIssuerLocation(issuer);
            OAuth2TokenValidator<Jwt> validator = JwtValidators.createDefaultWithIssuer(issuer);
            if (StringUtils.hasText(props.requiredAudience())) {
                validator = new DelegatingOAuth2TokenValidator<>(validator, audience(props.requiredAudience()));
            }
            decoder.setJwtValidator(validator);
            return decoder;
        });
    }

    static OAuth2TokenValidator<Jwt> audience(String aud) {
        OAuth2Error err = new OAuth2Error("invalid_token", "Token audience must include " + aud, null);
        return jwt -> jwt.getAudience() != null && jwt.getAudience().contains(aud)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(err);
    }

    /**
     * Login tokens (access + refresh) live in the HTTP session, which Spring Session stores in the database, so
     * any instance can use and refresh them. Replaces Boot's default in-memory authorized-client service.
     */
    @Bean
    OAuth2AuthorizedClientRepository authorizedClientRepository() {
        return new HttpSessionOAuth2AuthorizedClientRepository();
    }

    /** /api/**: stateless bearer-token resource server. */
    @Bean
    @Order(1)
    SecurityFilterChain apiChain(HttpSecurity http, HackspaceSecurityProperties props,
                                 ClaimsAuthorityMapper mapper) throws Exception {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> Set.copyOf(mapper.authorities(jwt.getClaims())));

        http.securityMatcher("/api/**")
                .authorizeHttpRequests(a -> {
                    // the container's re-dispatch of an already authorized async request (SSE stream ending)
                    a.dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll();
                    // API description is never secret
                    a.requestMatchers(HttpMethod.GET, "/api/v1/openapi.json", "/api/v1/openapi.json/**", "/api/docs",
                            "/api/swagger-ui/**").permitAll();
                    if (props.publicRead()) {
                        a.requestMatchers(HttpMethod.GET, "/api/v1/tasks", "/api/v1/tasks/*", "/api/v1/leaderboard",
                                "/api/v1/events").permitAll();
                    }
                    a.anyRequest().authenticated();
                })
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c -> c.disable());
        return http.build();
    }

    /** Everything else: browser UI with OIDC login, sessions and CSRF protection. */
    @Bean
    @Order(2)
    SecurityFilterChain webChain(HttpSecurity http, HackspaceSecurityProperties props,
                                 ClientRegistrationRepository clients,
                                 OAuth2AuthorizedClientRepository authorizedClients,
                                 OAuth2UserService<OidcUserRequest, OidcUser> oidcUserService) throws Exception {
        OidcClientInitiatedLogoutSuccessHandler logout = new OidcClientInitiatedLogoutSuccessHandler(clients);
        logout.setPostLogoutRedirectUri("{baseUrl}/");

        http.authorizeHttpRequests(a -> {
                    // the container's re-dispatch of an already authorized async request (SSE stream ending)
                    a.dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll();
                    a.requestMatchers("/css/**", "/js/**", "/favicon.ico", "/error", "/actuator/health").permitAll();
                    // PWA: manifest, icons, service worker, offline page (static, no user data)
                    a.requestMatchers("/manifest.webmanifest", "/sw.js", "/icons/**", "/offline.html")
                            .permitAll();
                    if (props.publicRead()) {
                        a.requestMatchers(HttpMethod.GET, "/", "/t/*", "/fragments/curve").permitAll();
                        a.requestMatchers(HttpMethod.GET, "/t/*/qr.svg", "/qr", "/kiosk", "/leaderboard", "/calendar.ics").permitAll();
                        // htmx polling fragments of those same pages
                        a.requestMatchers(HttpMethod.GET, "/fragments/tasks", "/fragments/leaderboards",
                                "/fragments/task/*/points").permitAll();
                        // live updates for those pages (server-sent events)
                        a.requestMatchers(HttpMethod.GET, "/events").permitAll();
                    }
                    a.anyRequest().authenticated();
                })
                .oauth2Login(o -> o
                        .authorizedClientRepository(authorizedClients)
                        .userInfoEndpoint(u -> u.oidcUserService(oidcUserService)))
                // htmx requests get HX-Redirect instead of a login page swapped into a fragment
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(eventStreamOr(HtmxSecurityHandlers.entryPoint(
                                new LoginUrlAuthenticationEntryPoint("/oauth2/authorization/" + REGISTRATION_ID))))
                        .accessDeniedHandler(HtmxSecurityHandlers.accessDeniedHandler()))
                .logout(l -> l.logoutSuccessHandler(logout));
        return http.build();
    }

    /** An EventSource can't follow a login redirect: the event stream answers 401 instead. */
    static AuthenticationEntryPoint eventStreamOr(AuthenticationEntryPoint pages) {
        AuthenticationEntryPoint unauthorized = new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED);
        return (req, res, ex) -> {
            if ("/events".equals(req.getRequestURI().substring(req.getContextPath().length()))) {
                unauthorized.commence(req, res, ex);
            } else {
                pages.commence(req, res, ex);
            }
        };
    }

    /**
     * Keycloak puts roles in the access token, not the ID token, so during browser login we validate the access
     * token with the same decoder the API uses and map its claims too. Providers with opaque access tokens fall
     * back to ID-token / userinfo claims.
     */
    @Bean
    OAuth2UserService<OidcUserRequest, OidcUser> oidcUserService(ClaimsAuthorityMapper mapper, JwtDecoder jwtDecoder) {
        OidcUserService delegate = new OidcUserService();
        return request -> {
            OidcUser user = delegate.loadUser(request);
            Set<GrantedAuthority> authorities = new HashSet<>(user.getAuthorities());
            authorities.addAll(mapper.authorities(user.getClaims()));
            try {
                Jwt access = jwtDecoder.decode(request.getAccessToken().getTokenValue());
                authorities.addAll(mapper.authorities(access.getClaims()));
            } catch (JwtException e) {
                log.warn("Access token for {} not accepted as a JWT ({}); using ID token/userinfo claims only",
                        user.getSubject(), e.getMessage());
            }
            String nameAttr = request.getClientRegistration().getProviderDetails()
                    .getUserInfoEndpoint().getUserNameAttributeName();
            if (!StringUtils.hasText(nameAttr) || user.getAttribute(nameAttr) == null) {
                nameAttr = "sub";
            }
            return new DefaultOidcUser(authorities, user.getIdToken(), user.getUserInfo(), nameAttr);
        };
    }
}
