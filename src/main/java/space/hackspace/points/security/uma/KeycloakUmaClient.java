package space.hackspace.points.security.uma;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import space.hackspace.points.security.Perm;

/**
 * Minimal Keycloak Authorization Services (UMA 2.0) client:
 * the Protection API to register resources, and the uma-ticket grant to ask for decisions.
 * Endpoints come from {issuer}/.well-known/uma2-configuration.
 */
public class KeycloakUmaClient {

    private static final Logger log = LoggerFactory.getLogger(KeycloakUmaClient.class);
    static final String UMA_GRANT = "urn:ietf:params:oauth:grant-type:uma-ticket";

    private final RestClient http;
    private final String issuer;
    private final String clientId;
    private final String clientSecret;
    private final Clock clock;

    private volatile String tokenEndpoint;
    private volatile String resourceEndpoint;
    private volatile String pat;
    private volatile Instant patExpires = Instant.EPOCH;

    public KeycloakUmaClient(RestClient http, String issuer, String clientId, String clientSecret, Clock clock) {
        this.http = http;
        this.issuer = issuer.replaceAll("/+$", "");
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.clock = clock;
    }

    public String clientId() {
        return clientId;
    }

    private void discover() {
        if (tokenEndpoint != null) {
            return;
        }
        JsonNode cfg = http.get().uri(issuer + "/.well-known/uma2-configuration").retrieve().body(JsonNode.class);
        if (cfg == null || !cfg.hasNonNull("token_endpoint") || !cfg.hasNonNull("resource_registration_endpoint")) {
            throw new IllegalStateException("Issuer " + issuer + " does not advertise UMA 2.0 endpoints");
        }
        resourceEndpoint = cfg.get("resource_registration_endpoint").asText();
        tokenEndpoint = cfg.get("token_endpoint").asText();
    }

    /** Protection API token, obtained with the client's own credentials (its service account). */
    private synchronized String pat() {
        discover();
        if (pat != null && clock.instant().isBefore(patExpires)) {
            return pat;
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        JsonNode tok = http.post().uri(tokenEndpoint).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form).retrieve().body(JsonNode.class);
        if (tok == null || !tok.hasNonNull("access_token")) {
            throw new IllegalStateException("No PAT returned by " + tokenEndpoint);
        }
        pat = tok.get("access_token").asText();
        patExpires = clock.instant().plusSeconds(Math.max(10, tok.path("expires_in").asLong(60) - 30));
        return pat;
    }

    /** Find a resource id by exact name, or null. */
    public String findResource(String name) {
        String[] ids = http.get()
                .uri(resourceEndpoint() + "?name={n}&exactName=true", name)
                .headers(h -> h.setBearerAuth(pat()))
                .retrieve().body(String[].class);
        return ids == null || ids.length == 0 ? null : ids[0];
    }

    /** Create the resource, or return the existing one with the same name. */
    public String ensureResource(String name, String displayName, String type, List<String> uris,
                                 Collection<String> scopes) {
        String existing = findResource(name);
        if (existing != null) {
            return existing;
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("name", name);
        body.put("displayName", displayName);
        if (type != null) {
            body.put("type", type);
        }
        body.put("uris", uris);
        body.put("resource_scopes", scopes);
        JsonNode created = http.post().uri(resourceEndpoint())
                .headers(h -> h.setBearerAuth(pat()))
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().body(JsonNode.class);
        if (created == null || !created.hasNonNull("_id")) {
            throw new IllegalStateException("Keycloak did not return a resource id for " + name);
        }
        return created.get("_id").asText();
    }

    public void deleteResource(String id) {
        try {
            http.delete().uri(resourceEndpoint() + "/{id}", id)
                    .headers(h -> h.setBearerAuth(pat()))
                    .retrieve().toBodilessEntity();
        } catch (HttpClientErrorException.NotFound e) {
            // already gone
        }
    }

    private String resourceEndpoint() {
        discover();
        return resourceEndpoint;
    }

    /**
     * Ask Keycloak which of the given scopes the user holds on a resource. Uses the user's own access token
     * with the uma-ticket grant (response_mode=permissions). Fails closed: any error means nothing granted.
     */
    public Set<String> grantedScopes(String userAccessToken, String resourceId, Collection<String> scopes) {
        try {
            discover();
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", UMA_GRANT);
            form.add("audience", clientId);
            form.add("response_mode", "permissions");
            for (String s : scopes) {
                form.add("permission", resourceId + "#" + s);
            }
            JsonNode perms = http.post().uri(tokenEndpoint)
                    .headers(h -> h.setBearerAuth(userAccessToken))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                    .retrieve().body(JsonNode.class);
            Set<String> granted = new java.util.HashSet<>();
            if (perms != null && perms.isArray()) {
                for (JsonNode p : perms) {
                    if (resourceId.equals(p.path("rsid").asText())) {
                        p.path("scopes").forEach(s -> granted.add(s.asText()));
                    }
                }
            }
            return granted;
        } catch (HttpClientErrorException e) {
            HttpStatusCode code = e.getStatusCode();
            if (code.value() != HttpStatus.FORBIDDEN.value()) {
                log.warn("UMA decision for resource {} failed: {} {}", resourceId, code, e.getResponseBodyAsString());
            }
            return Set.of();
        } catch (RestClientException | IllegalStateException e) {
            log.warn("UMA decision for resource {} failed, denying: {}", resourceId, e.getMessage());
            return Set.of();
        }
    }

    public static Set<Perm> toPerms(Set<String> scopes) {
        Set<Perm> perms = EnumSet.noneOf(Perm.class);
        for (String s : scopes) {
            Perm p = Perm.fromScope(s);
            if (p != null) {
                perms.add(p);
            }
        }
        return perms;
    }
}
