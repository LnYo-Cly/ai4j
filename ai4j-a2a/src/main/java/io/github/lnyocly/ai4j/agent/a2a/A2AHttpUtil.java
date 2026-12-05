package io.github.lnyocly.ai4j.agent.a2a;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Package-private HTTP/URL helpers extracted from {@link A2AServer} to keep server complexity bounded.
 */
final class A2AHttpUtil {

    private A2AHttpUtil() {
    }

    static boolean isPublicHttpsUrl(String value) {
        try {
            URL url = new URL(value);
            if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getHost() == null || url.getHost().isEmpty()) {
                return false;
            }
            for (InetAddress address : InetAddress.getAllByName(url.getHost())) {
                if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                        || address.isSiteLocalAddress() || address.isMulticastAddress() || isUniqueLocalIpv6(address)) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isUniqueLocalIpv6(InetAddress address) {
        if (!(address instanceof Inet6Address)) {
            return false;
        }
        byte first = address.getAddress()[0];
        return (first & 0xfe) == 0xfc;
    }

    static void drain(InputStream input) throws IOException {
        if (input == null) {
            return;
        }
        try {
            byte[] buffer = new byte[1024];
            while (input.read(buffer) != -1) {
                // Drain response body so connection pooling can release cleanly.
            }
        } finally {
            input.close();
        }
    }

    static String readBody(InputStream input, int maxBytes) throws IOException {
        if (input == null) {
            return "";
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int read;
        int total = 0;
        try {
            while ((read = input.read(chunk)) != -1) {
                if (read > maxBytes - total) {
                    throw new IOException("A2A request body exceeds " + maxBytes + " bytes");
                }
                buffer.write(chunk, 0, read);
                total += read;
            }
        } finally {
            input.close();
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }
}
