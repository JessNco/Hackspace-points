package space.hackspace.points.security;

import java.net.URI;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;

/**
 * Makes Spring Security's "please log in" and CSRF failures sensible for htmx requests (header {@code HX-Request}).
 * Redirecting an XHR to the IdP would either fail on CORS or swap a login page into a page fragment, so instead
 * we answer with {@code HX-Redirect}, which makes htmx do a full top-level navigation; the ordinary non-htmx
 * flow (login redirect, saved request, bounce back) then takes over.
 * <ul>
 * <li>Boosted GET (a link): reload exactly that URL.</li>
 * <li>Anything else (poll, POST, delete): reload the page the user is on ({@code HX-Current-URL}). Never a
 * {@code /fragments/**} URL, so nobody lands on a bare fragment after logging in.</li>
 * </ul>
 * Only the path of the redirect target is used, so it is always same-origin.
 */
public final class HtmxSecurityHandlers {

    private static final RequestCache REQUEST_CACHE = new HttpSessionRequestCache();

    private HtmxSecurityHandlers() {
    }

    public static boolean isHtmx(HttpServletRequest req) {
        return "true".equals(req.getHeader("HX-Request"));
    }

    /** Not authenticated (no or expired session): HX-Redirect for htmx, otherwise the given entry point. */
    public static AuthenticationEntryPoint entryPoint(AuthenticationEntryPoint fallback) {
        return (req, res, ex) -> {
            if (!isHtmx(req)) {
                fallback.commence(req, res, ex);
                return;
            }
            // ExceptionTranslationFilter just saved this XHR (maybe a fragment or a POST) as the post-login
            // target; drop it so the full-page load we trigger saves the real page instead.
            REQUEST_CACHE.removeRequest(req, res);
            boolean boostedGet = "GET".equals(req.getMethod()) && "true".equals(req.getHeader("HX-Boosted"));
            String target = boostedGet ? pathOf(req.getRequestURI(), req.getQueryString()) : currentPage(req);
            res.setHeader("HX-Redirect", target);
            res.setStatus(HttpStatus.UNAUTHORIZED.value());
        };
    }

    /**
     * A CSRF failure on an htmx request almost always means the session expired (the token lived in it): reload
     * the current page so the user gets a fresh session/token or the login page. Everything else (real 403s)
     * goes to the default handler; the browser script swaps the 403 page in for whole-page requests.
     */
    public static AccessDeniedHandler accessDeniedHandler() {
        AccessDeniedHandler delegate = new AccessDeniedHandlerImpl();
        return (req, res, ex) -> {
            if (isHtmx(req) && ex instanceof CsrfException) {
                res.setHeader("HX-Redirect", currentPage(req));
                res.setStatus(HttpStatus.FORBIDDEN.value());
                return;
            }
            delegate.handle(req, res, ex);
        };
    }

    static String currentPage(HttpServletRequest req) {
        String home = req.getContextPath().isEmpty() ? "/" : req.getContextPath() + "/";
        String current = req.getHeader("HX-Current-URL");
        if (current == null) {
            return home;
        }
        try {
            URI uri = URI.create(current);
            String path = pathOf(uri.getRawPath(), uri.getRawQuery());
            return path.startsWith(req.getContextPath() + "/fragments/") ? home : path;
        } catch (IllegalArgumentException e) {
            return home;
        }
    }

    /** Path + query, refusing anything that a browser could read as another origin ("//host", "/\host"). */
    static String pathOf(String path, String query) {
        if (path == null || !path.startsWith("/") || path.startsWith("//") || path.contains("\\")) {
            return "/";
        }
        return query == null ? path : path + "?" + query;
    }
}
