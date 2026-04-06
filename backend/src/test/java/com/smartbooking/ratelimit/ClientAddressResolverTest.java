package com.smartbooking.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.config.AppProperties;
import com.smartbooking.config.RuntimeRole;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.util.unit.DataSize;

/** Forwarding headers are believed only from our own hops (REDIS-07). */
class ClientAddressResolverTest {

    private static final String SECRET = "origin-secret-from-terraform";

    private final ClientAddressResolver resolver = new ClientAddressResolver(new AppProperties(
            new AppProperties.Runtime(RuntimeRole.API),
            new AppProperties.Web("http://localhost:3000", DataSize.ofKilobytes(64), List.of("10.0.0.0/16", "172.16.0.0/12"),
                    SECRET)));

    @Test
    void aClientTalkingDirectlyCannotChooseItsAddress() {
        MockHttpServletRequest request = request("198.51.100.7");
        request.addHeader("X-Forwarded-For", "1.2.3.4");
        request.addHeader(ClientAddressResolver.CLOUDFRONT_VIEWER_HEADER, "5.6.7.8:443");
        request.addHeader(ClientAddressResolver.ORIGIN_VERIFY_HEADER, SECRET);

        assertThat(resolver.resolve(request)).isEqualTo("198.51.100.7");
    }

    @Test
    void behindOurProxyTheFirstUntrustedHopFromTheRightIsTheClient() {
        MockHttpServletRequest request = request("172.18.0.5"); // nginx on the Compose network
        // The client prepended a fake address; nginx appended the real one.
        request.addHeader("X-Forwarded-For", "6.6.6.6, 203.0.113.9");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.9");
    }

    @Test
    void ourOwnHopsInTheChainAreSkipped() {
        MockHttpServletRequest request = request("10.0.1.20");
        request.addHeader("X-Forwarded-For", "203.0.113.9, 172.18.0.5, 10.0.2.30");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.9");
    }

    @Test
    void aMalformedHopStopsTheWalkAtTheLastAddressWeCanVouchFor() {
        MockHttpServletRequest request = request("10.0.1.20");
        request.addHeader("X-Forwarded-For", "203.0.113.9, not-an-ip, 10.0.2.30");

        assertThat(resolver.resolve(request)).isEqualTo("10.0.2.30");
    }

    @Test
    void cloudFrontViewerAddressIsUsedOnlyWithTheOriginSecret() {
        MockHttpServletRequest genuine = request("10.0.1.20"); // the ALB
        genuine.addHeader("X-Forwarded-For", "192.0.2.44, 130.176.0.1"); // viewer, CloudFront edge
        genuine.addHeader(ClientAddressResolver.ORIGIN_VERIFY_HEADER, SECRET);
        genuine.addHeader(ClientAddressResolver.CLOUDFRONT_VIEWER_HEADER, "192.0.2.44:51234");

        MockHttpServletRequest forged = request("10.0.1.20");
        forged.addHeader("X-Forwarded-For", "192.0.2.44, 130.176.0.1");
        forged.addHeader(ClientAddressResolver.ORIGIN_VERIFY_HEADER, "guess");
        forged.addHeader(ClientAddressResolver.CLOUDFRONT_VIEWER_HEADER, "9.9.9.9:1");

        assertThat(resolver.resolve(genuine)).isEqualTo("192.0.2.44");
        // Without the secret the chain is walked: the CloudFront edge is the first untrusted hop.
        assertThat(resolver.resolve(forged)).isEqualTo("130.176.0.1");
    }

    @Test
    void ipv6ViewerAddressesKeepTheirAddressPart() {
        MockHttpServletRequest request = request("10.0.1.20");
        request.addHeader(ClientAddressResolver.ORIGIN_VERIFY_HEADER, SECRET);
        request.addHeader(ClientAddressResolver.CLOUDFRONT_VIEWER_HEADER, "2001:db8::1:51234");

        assertThat(resolver.resolve(request)).isEqualTo("2001:db8::1");
    }

    @Test
    void withNoTrustedProxiesForwardingHeadersAreNeverBelieved() {
        ClientAddressResolver strict = new ClientAddressResolver(new AppProperties(
                new AppProperties.Runtime(RuntimeRole.API),
                new AppProperties.Web("http://localhost:3000", DataSize.ofKilobytes(64), List.of(), null)));
        MockHttpServletRequest request = request("10.0.1.20");
        request.addHeader("X-Forwarded-For", "203.0.113.9");

        assertThat(strict.resolve(request)).isEqualTo("10.0.1.20");
    }

    private static MockHttpServletRequest request(String peer) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setRemoteAddr(peer);
        return request;
    }
}
