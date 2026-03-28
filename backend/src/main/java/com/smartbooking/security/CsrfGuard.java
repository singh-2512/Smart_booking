package com.smartbooking.security;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.config.AppProperties;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.stereotype.Component;

/**
 * CSRF defence for the two endpoints that authenticate with the refresh <em>cookie</em>
 * ({@code /auth/refresh}, {@code /auth/logout}) rather than a bearer token (AUTH-11, SEC-03).
 * Three independent layers:
 * <ol>
 *   <li>the cookie is {@code SameSite=Strict}, so browsers do not send it on cross-site requests;</li>
 *   <li>{@code Origin} (or, if absent, {@code Referer}) must equal {@code app.web.public-origin};</li>
 *   <li>a custom header {@code X-Requested-With} must be present. A cross-site page cannot add
 *       custom headers without a CORS preflight, which this API never approves.</li>
 * </ol>
 */
@ApiProcess
@Component
public class CsrfGuard {

    public static final String REQUIRED_HEADER = "X-Requested-With";

    private final String publicOrigin;

    public CsrfGuard(AppProperties properties) {
        this.publicOrigin = origin(properties.web().publicOrigin());
    }

    public void verify(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null) {
            String referer = request.getHeader("Referer");
            origin = referer == null ? null : origin(referer);
        }
        if (origin == null || !origin.equalsIgnoreCase(publicOrigin) || request.getHeader(REQUIRED_HEADER) == null) {
            throw new ApiException(ProblemType.ACCESS_DENIED, "Cross-site request rejected.");
        }
    }

    /** scheme://host[:port] of a URL, or null if it is not a valid absolute URL. */
    static String origin(String url) {
        try {
            URI uri = URI.create(url.strip());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
