package com.questlearn.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClientAddressesTest {

    @Test
    void aDirectPublicClientIsItsOwnAddressAndItsHeaderIsIgnored() {
        MockHttpServletRequest request = requestFrom("198.51.100.7");
        request.addHeader(ClientAddresses.FORWARDED_FOR, "203.0.113.99");

        assertEquals("198.51.100.7", ClientAddresses.resolve(request),
                "a direct client must not be able to choose its limiter bucket");
    }

    @Test
    void aLoopbackProxyIsFollowedToTheRightmostForwardedAddress() {
        MockHttpServletRequest request = requestFrom("127.0.0.1");
        // The client sent the left entry; nginx appended the address it observed.
        request.addHeader(ClientAddresses.FORWARDED_FOR, "203.0.113.5, 198.51.100.9");

        assertEquals("198.51.100.9", ClientAddresses.resolve(request));
    }

    @Test
    void anIpv6LoopbackProxyIsTrusted() {
        MockHttpServletRequest request = requestFrom("0:0:0:0:0:0:0:1");
        request.addHeader(ClientAddresses.FORWARDED_FOR, "2001:db8::1");

        assertEquals("2001:db8::1", ClientAddresses.resolve(request));
    }

    @Test
    void aPrivatePeerCountsAsAProxy() {
        MockHttpServletRequest request = requestFrom("192.168.1.20");
        request.addHeader(ClientAddresses.FORWARDED_FOR, "203.0.113.8");

        assertEquals("203.0.113.8", ClientAddresses.resolve(request));
    }

    @Test
    void realIpIsTheFallbackWhenNoForwardedChainIsPresent() {
        MockHttpServletRequest request = requestFrom("127.0.0.1");
        request.addHeader(ClientAddresses.REAL_IP, "203.0.113.12");

        assertEquals("203.0.113.12", ClientAddresses.resolve(request));
    }

    @Test
    void aJunkForwardedValueFallsBackToThePeer() {
        MockHttpServletRequest request = requestFrom("127.0.0.1");
        request.addHeader(ClientAddresses.FORWARDED_FOR, "not-an-address");

        assertEquals("127.0.0.1", ClientAddresses.resolve(request));
    }

    @Test
    void aMissingPeerAddressStillGetsAKey() {
        MockHttpServletRequest request = requestFrom(null);

        assertEquals("unknown", ClientAddresses.resolve(request));
    }

    private MockHttpServletRequest requestFrom(String remoteAddress) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddress);
        return request;
    }
}
