package com.smartbooking.ratelimit;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * The address of the real client, for per-client limits (REDIS-06, REDIS-07). Forwarding headers
 * are believed only from hops we operate:
 *
 * <ol>
 *   <li>If the direct peer is not a trusted proxy, the peer <em>is</em> the client; any
 *       {@code X-Forwarded-For} it sent is ignored (a client can write anything there).</li>
 *   <li>In AWS (viewer → CloudFront → ALB → ECS, D-02): CloudFront adds a secret origin header and
 *       {@code CloudFront-Viewer-Address}. When the peer is trusted (the ALB) and the secret matches,
 *       that header is the client. Walking {@code X-Forwarded-For} would not work there: its last
 *       hop is a CloudFront edge address, which is public and not ours.</li>
 *   <li>Otherwise (Compose: browser → nginx → API) {@code X-Forwarded-For} is read from the right,
 *       skipping trusted proxies; the first untrusted address is the client.</li>
 * </ol>
 */
@Component
@ApiProcess
public class ClientAddressResolver {

    static final String ORIGIN_VERIFY_HEADER = "X-Origin-Verify";
    static final String CLOUDFRONT_VIEWER_HEADER = "CloudFront-Viewer-Address";

    private final List<IpAddressMatcher> trustedProxies;
    private final byte[] originSecret;

    public ClientAddressResolver(AppProperties properties) {
        this.trustedProxies = properties.web().trustedProxies().stream().map(IpAddressMatcher::new).toList();
        String secret = properties.web().originVerifySecret();
        this.originSecret = StringUtils.hasText(secret) ? secret.getBytes(StandardCharsets.UTF_8) : null;
    }

    public String resolve(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (!trusted(peer)) {
            return peer;
        }
        String viewer = cloudFrontViewer(request);
        if (viewer != null) {
            return viewer;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (!StringUtils.hasText(forwarded)) {
            return peer;
        }
        String[] hops = forwarded.split(",");
        String leftmost = peer;
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = hops[i].trim();
            if (!isIpAddress(hop)) {
                return leftmost; // malformed chain: stop at the last address we could vouch for
            }
            if (!trusted(hop)) {
                return hop;
            }
            leftmost = hop;
        }
        return leftmost; // every hop is one of ours (e.g. a health check from inside the network)
    }

    private String cloudFrontViewer(HttpServletRequest request) {
        if (originSecret == null) {
            return null;
        }
        String presented = request.getHeader(ORIGIN_VERIFY_HEADER);
        if (presented == null
                || !MessageDigest.isEqual(originSecret, presented.getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        String viewer = request.getHeader(CLOUDFRONT_VIEWER_HEADER);
        if (viewer == null) {
            return null;
        }
        // "198.51.100.10:46532" or "2001:db8::1:46532": the port follows the last colon.
        int colon = viewer.lastIndexOf(':');
        String address = colon > 0 ? viewer.substring(0, colon) : viewer;
        return isIpAddress(address) ? address : null;
    }

    private boolean trusted(String address) {
        if (!isIpAddress(address)) {
            return false;
        }
        for (IpAddressMatcher proxy : trustedProxies) {
            if (proxy.matches(address)) {
                return true;
            }
        }
        return false;
    }

    /** Literal IPv4/IPv6 only — never a host name, which would trigger a DNS lookup. */
    static boolean isIpAddress(String value) {
        if (value == null || value.isEmpty() || value.length() > 45) {
            return false;
        }
        boolean ipv4 = value.matches("\\d{1,3}(\\.\\d{1,3}){3}");
        boolean ipv6 = value.contains(":") && value.matches("[0-9A-Fa-f:.]+");
        return ipv4 || ipv6;
    }
}
