package space.hackspace.points.web;

import java.time.Duration;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.CacheControl;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import space.hackspace.points.season.FeatureProperties;
import space.hackspace.points.security.HackspaceSecurityProperties;

/**
 * Absolute URLs for things that leave the browser (QR codes, calendar entries). {@code hackspace.public-base-url}
 * wins; otherwise the request's own scheme/host/context path, which already reflects X-Forwarded-* headers because
 * {@code server.forward-headers-strategy=framework}.
 */
@Component
public class PublicUrls {

    private final FeatureProperties props;

    public PublicUrls(FeatureProperties props) {
        this.props = props;
    }

    /** Base URL without a trailing slash, e.g. {@code https://points.example.org}. */
    public String base(HttpServletRequest request) {
        String b = StringUtils.hasText(props.publicBaseUrl()) ? props.publicBaseUrl().trim()
                : ServletUriComponentsBuilder.fromContextPath(request).replaceQuery(null).build().toUriString();
        return b.replaceAll("/+$", "");
    }

    public String task(HttpServletRequest request, String slug) {
        return base(request) + "/t/" + slug;
    }

    /**
     * Cache policy for responses built from {@link #base}: never for shared caches. With public-read the browser may
     * keep it for {@code maxAge} ({@code private}); without, {@code no-store}, as for any page behind a login. A
     * shared cache could otherwise hand a logged-in response to anonymous users, or keep a QR code whose host came
     * from a forged X-Forwarded-Host.
     */
    public static CacheControl cacheControl(HackspaceSecurityProperties security, Duration maxAge) {
        return security.publicRead() ? CacheControl.maxAge(maxAge).cachePrivate() : CacheControl.noStore();
    }

    /** For printing: drop the scheme, e.g. {@code points.example.org/t/bins}. */
    public static String shortForm(String url) {
        return url.replaceFirst("^[a-zA-Z][a-zA-Z0-9+.-]*://", "");
    }
}
