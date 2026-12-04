package io.github.lnyocly.ai4j.plugin.auth.oidc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Minimal pure-Java HTTP GET abstraction for fetching OIDC Discovery and JWKS documents.
 */
public interface OidcHttpFetcher {

    String get(String url) throws IOException;

    /** Default {@link HttpURLConnection} implementation with bounded timeouts and response size. */
    final class JdkDefault implements OidcHttpFetcher {

        private static final int MAX_BYTES = 1024 * 1024;
        private final int connectTimeoutMillis;
        private final int readTimeoutMillis;

        public JdkDefault() {
            this(5_000, 10_000);
        }

        public JdkDefault(int connectTimeoutMillis, int readTimeoutMillis) {
            this.connectTimeoutMillis = connectTimeoutMillis;
            this.readTimeoutMillis = readTimeoutMillis;
        }

        @Override
        public String get(String url) throws IOException {
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            try {
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(connectTimeoutMillis);
                connection.setReadTimeout(readTimeoutMillis);
                connection.setRequestProperty("Accept", "application/json");
                int status = connection.getResponseCode();
                if (status < 200 || status >= 300) {
                    throw new IOException("OIDC HTTP GET failed with status " + status + " for " + url);
                }
                try (InputStream in = connection.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int total = 0;
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        total += read;
                        if (total > MAX_BYTES) {
                            throw new IOException("OIDC HTTP response exceeded max size (" + MAX_BYTES + " bytes)");
                        }
                        out.write(buffer, 0, read);
                    }
                    return new String(out.toByteArray(), StandardCharsets.UTF_8);
                }
            } finally {
                connection.disconnect();
            }
        }
    }
}
