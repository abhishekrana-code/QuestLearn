package com.questlearn.security;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/**
 * Works out which client a request came from, for the per-address abuse limits.
 *
 * <p>{@code getRemoteAddr()} is the address of the TCP peer. Behind the bundled
 * nginx that is the proxy itself, so every visitor would otherwise share one
 * bucket. Forwarded headers are therefore honoured only when the peer is a local
 * address: nginx runs on the same host or LAN, while a direct client from the
 * internet has a public peer address and cannot move itself into a fresh bucket by
 * inventing a header.</p>
 *
 * <p>The rightmost {@code X-Forwarded-For} entry is the one our own proxy appended.
 * Anything left of it was supplied by the client, so it is never trusted.</p>
 */
public final class ClientAddresses {

    public static final String FORWARDED_FOR = "X-Forwarded-For";
    public static final String REAL_IP = "X-Real-IP";
    private static final String UNKNOWN = "unknown";

    private static final Pattern IPV4 = Pattern.compile("^(?:\\d{1,3}\\.){3}\\d{1,3}$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9a-fA-F:.]{2,45}$");

    private ClientAddresses() {
    }

    /** The client address to key a per-IP limit on; never null or blank. */
    public static String resolve(HttpServletRequest request) {
        String peer = trimToNull(request.getRemoteAddr());
        if (peer == null) {
            return UNKNOWN;
        }
        if (!isLocalPeer(peer)) {
            return peer;
        }

        String forwarded = rightmostAddress(request.getHeader(FORWARDED_FOR));
        if (forwarded != null) {
            return forwarded;
        }
        String realIp = trimToNull(request.getHeader(REAL_IP));
        if (realIp != null && isAddressLiteral(realIp)) {
            return realIp;
        }
        return peer;
    }

    /** Loopback, private, link-local or unspecified: a proxy on this host or LAN. */
    public static boolean isLocalPeer(String address) {
        try {
            InetAddress inet = InetAddress.getByName(address);
            return inet.isLoopbackAddress() || inet.isSiteLocalAddress()
                    || inet.isLinkLocalAddress() || inet.isAnyLocalAddress();
        } catch (UnknownHostException ex) {
            return false;
        }
    }

    private static String rightmostAddress(String header) {
        if (header == null) {
            return null;
        }
        String[] parts = header.split(",");
        for (int i = parts.length - 1; i >= 0; i--) {
            String candidate = parts[i].trim();
            if (isAddressLiteral(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /** Only literal addresses: a hostname would turn a header into a DNS lookup. */
    private static boolean isAddressLiteral(String value) {
        return IPV4.matcher(value).matches()
                || (value.contains(":") && IPV6.matcher(value).matches());
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
