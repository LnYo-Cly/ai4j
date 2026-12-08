package io.github.lnyocly.ai4j.harness.fleet;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import okhttp3.OkHttpClient;
import okhttp3.internal.tls.OkHostnameVerifier;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * TLS, optional mTLS, and SPKI SHA-256 certificate pinning configuration shared by
 * {@link HttpFleetServer} and {@link HttpFleetTransport}.
 */
public final class FleetTlsConfig {

    public static final String SPKI_PREFIX = "sha256/";

    private final SSLContext sslContext;
    private final X509TrustManager trustManager;
    private final boolean needClientAuth;
    private final Set<String> pinnedSpkiSha256;
    private final boolean allowLoopbackHostnameBypass;

    private FleetTlsConfig(Builder builder) {
        this.sslContext = builder.sslContext;
        this.trustManager = builder.trustManager;
        this.needClientAuth = builder.needClientAuth;
        this.pinnedSpkiSha256 = Collections.unmodifiableSet(new LinkedHashSet<String>(builder.pinnedSpkiSha256));
        this.allowLoopbackHostnameBypass = builder.allowLoopbackHostnameBypass;
    }

    public static Builder builder() {
        return new Builder();
    }

    public SSLContext getSslContext() {
        return sslContext;
    }

    public X509TrustManager getTrustManager() {
        return trustManager;
    }

    public boolean isNeedClientAuth() {
        return needClientAuth;
    }

    public Set<String> getPinnedSpkiSha256() {
        return pinnedSpkiSha256;
    }

    public boolean isAllowLoopbackHostnameBypass() {
        return allowLoopbackHostnameBypass;
    }

    /**
     * Computes the canonical SPKI SHA-256 pin ({@code sha256/<base64>}) for an X.509 certificate.
     */
    public static String computeSpkiSha256(X509Certificate certificate) {
        if (certificate == null || certificate.getPublicKey() == null) {
            throw new IllegalArgumentException("certificate with public key is required");
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(certificate.getPublicKey().getEncoded());
            return SPKI_PREFIX + Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }

    /**
     * Normalizes a pin string to {@code sha256/<base64>}.
     */
    public static String normalizeSpkiPin(String rawPin) {
        String trimmed = HarnessSupport.trimToNull(rawPin);
        if (trimmed == null) {
            return null;
        }
        if (trimmed.startsWith(SPKI_PREFIX)) {
            return trimmed;
        }
        if (trimmed.startsWith("sha256:")) {
            return SPKI_PREFIX + trimmed.substring("sha256:".length());
        }
        return SPKI_PREFIX + trimmed;
    }

    /**
     * Builds a server-side {@link FleetTlsConfig} from a PKCS12/JKS keystore and optional truststore.
     */
    public static FleetTlsConfig forServerKeyStore(Path keyStorePath,
                                                   String keyStoreType,
                                                   char[] keyStorePassword,
                                                   char[] keyPassword,
                                                   Path trustStorePath,
                                                   String trustStoreType,
                                                   char[] trustStorePassword,
                                                   boolean needClientAuth) throws IOException, GeneralSecurityException {
        KeyStore ks = loadKeyStore(keyStorePath, keyStoreType, keyStorePassword);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, keyPassword != null ? keyPassword : keyStorePassword);

        TrustManager[] trustManagers = null;
        X509TrustManager x509TrustManager = null;
        if (trustStorePath != null) {
            KeyStore ts = loadKeyStore(trustStorePath, trustStoreType, trustStorePassword);
            x509TrustManager = extractX509TrustManager(ts);
            trustManagers = new TrustManager[]{x509TrustManager};
        }
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), trustManagers, new SecureRandom());
        return builder()
                .sslContext(ctx)
                .trustManager(x509TrustManager)
                .needClientAuth(needClientAuth)
                .build();
    }

    /**
     * Builds a client-side {@link FleetTlsConfig} with optional custom CA truststore, optional client
     * keystore (mTLS), and optional SPKI SHA-256 pin set.
     */
    public static FleetTlsConfig forClient(KeyStore trustStore,
                                           KeyStore clientKeyStore,
                                           char[] clientKeyPassword,
                                           Collection<String> pinnedSpkiSha256,
                                           boolean allowLoopbackHostnameBypass) throws GeneralSecurityException {
        KeyManager[] keyManagers = null;
        if (clientKeyStore != null) {
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(clientKeyStore, clientKeyPassword);
            keyManagers = kmf.getKeyManagers();
        }
        X509TrustManager baseTrustManager = extractX509TrustManager(trustStore);
        Set<String> normalizedPins = new LinkedHashSet<String>();
        if (pinnedSpkiSha256 != null) {
            for (String pin : pinnedSpkiSha256) {
                String norm = normalizeSpkiPin(pin);
                if (norm != null) {
                    normalizedPins.add(norm);
                }
            }
        }
        X509TrustManager effectiveTrustManager = normalizedPins.isEmpty()
                ? baseTrustManager
                : new SpkiPinningTrustManager(baseTrustManager, normalizedPins);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(keyManagers, new TrustManager[]{effectiveTrustManager}, new SecureRandom());
        return builder()
                .sslContext(ctx)
                .trustManager(effectiveTrustManager)
                .pinnedSpkiSha256(normalizedPins)
                .allowLoopbackHostnameBypass(allowLoopbackHostnameBypass)
                .build();
    }

    /**
     * Applies this TLS &amp; SPKI pinning configuration to an {@link OkHttpClient.Builder}.
     */
    public OkHttpClient.Builder configureOkHttpClient(OkHttpClient.Builder clientBuilder) {
        if (clientBuilder == null) {
            throw new IllegalArgumentException("OkHttpClient.Builder is required");
        }
        if (sslContext == null) {
            throw new IllegalStateException("FleetTlsConfig requires an SSLContext for client configuration");
        }
        X509TrustManager effectiveTm = trustManager;
        if (effectiveTm == null) {
            try {
                effectiveTm = extractX509TrustManager(null);
            } catch (GeneralSecurityException error) {
                throw new IllegalStateException("unable to initialize default X509TrustManager", error);
            }
        }
        // Always preserve caller-provided SSLContext (including any mTLS KeyManagers).
        clientBuilder.sslSocketFactory(sslContext.getSocketFactory(), effectiveTm);
        final boolean enforcePinsInVerifier = !pinnedSpkiSha256.isEmpty()
                && !(effectiveTm instanceof SpkiPinningTrustManager);
        if (allowLoopbackHostnameBypass || enforcePinsInVerifier) {
            final boolean bypassLoopback = allowLoopbackHostnameBypass;
            final Set<String> pins = pinnedSpkiSha256;
            clientBuilder.hostnameVerifier(new HostnameVerifier() {
                @Override
                public boolean verify(String hostname, SSLSession session) {
                    boolean hostOk = (bypassLoopback && isLoopbackHost(hostname))
                            || OkHostnameVerifier.INSTANCE.verify(hostname, session);
                    if (!hostOk) {
                        return false;
                    }
                    if (!enforcePinsInVerifier) {
                        return true;
                    }
                    return matchesAnyPeerPin(session, pins);
                }
            });
        }
        return clientBuilder;
    }

    private static boolean matchesAnyPeerPin(SSLSession session, Set<String> pins) {
        if (session == null || pins == null || pins.isEmpty()) {
            return false;
        }
        try {
            Certificate[] peerCerts = session.getPeerCertificates();
            if (peerCerts == null || peerCerts.length == 0) {
                return false;
            }
            for (Certificate cert : peerCerts) {
                if (cert instanceof X509Certificate) {
                    String pin = computeSpkiSha256((X509Certificate) cert);
                    if (pins.contains(pin)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (SSLPeerUnverifiedException ex) {
            return false;
        }
    }

    static boolean isLoopbackHost(String host) {
        if (host == null) {
            return false;
        }
        String trimmed = host.trim().toLowerCase(java.util.Locale.ROOT);
        return "127.0.0.1".equals(trimmed)
                || "localhost".equals(trimmed)
                || "::1".equals(trimmed)
                || "[::1]".equals(trimmed);
    }

    private static KeyStore loadKeyStore(Path path, String type, char[] password)
            throws IOException, GeneralSecurityException {
        if (path == null) {
            throw new IllegalArgumentException("keystore path is required");
        }
        String effectiveType = HarnessSupport.trimToNull(type) == null ? "PKCS12" : type.trim();
        KeyStore ks = KeyStore.getInstance(effectiveType);
        try (InputStream in = Files.newInputStream(path)) {
            ks.load(in, password);
        }
        return ks;
    }

    private static X509TrustManager extractX509TrustManager(KeyStore trustStore) throws GeneralSecurityException {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        TrustManager[] managers = tmf.getTrustManagers();
        if (managers != null) {
            for (TrustManager manager : managers) {
                if (manager instanceof X509TrustManager) {
                    return (X509TrustManager) manager;
                }
            }
        }
        throw new IllegalStateException("No X509TrustManager available in TrustManagerFactory: "
                + Arrays.toString(managers));
    }

    private static final class SpkiPinningTrustManager implements X509TrustManager {
        private final X509TrustManager delegate;
        private final Set<String> pinnedSpki;

        private SpkiPinningTrustManager(X509TrustManager delegate, Set<String> pinnedSpki) {
            this.delegate = delegate;
            this.pinnedSpki = Collections.unmodifiableSet(new LinkedHashSet<String>(pinnedSpki));
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            delegate.checkClientTrusted(chain, authType);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            delegate.checkServerTrusted(chain, authType);
            if (chain == null || chain.length == 0) {
                throw new CertificateException("empty server certificate chain during SPKI pin verification");
            }
            for (X509Certificate cert : chain) {
                if (cert == null) {
                    continue;
                }
                String pin = computeSpkiSha256(cert);
                if (pinnedSpki.contains(pin)) {
                    return;
                }
            }
            throw new CertificateException("SPKI_PIN_MISMATCH: server certificate chain did not match any pinned SPKI SHA-256");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return delegate.getAcceptedIssuers();
        }
    }

    public static final class Builder {
        private SSLContext sslContext;
        private X509TrustManager trustManager;
        private boolean needClientAuth;
        private final Set<String> pinnedSpkiSha256 = new LinkedHashSet<String>();
        private boolean allowLoopbackHostnameBypass;

        public Builder sslContext(SSLContext sslContext) {
            this.sslContext = sslContext;
            return this;
        }

        public Builder trustManager(X509TrustManager trustManager) {
            this.trustManager = trustManager;
            return this;
        }

        public Builder needClientAuth(boolean needClientAuth) {
            this.needClientAuth = needClientAuth;
            return this;
        }

        public Builder pinnedSpkiSha256(Collection<String> pins) {
            this.pinnedSpkiSha256.clear();
            if (pins != null) {
                for (String pin : pins) {
                    String norm = normalizeSpkiPin(pin);
                    if (norm != null) {
                        this.pinnedSpkiSha256.add(norm);
                    }
                }
            }
            return this;
        }

        public Builder pinSpkiSha256(String pin) {
            String norm = normalizeSpkiPin(pin);
            if (norm != null) {
                this.pinnedSpkiSha256.add(norm);
            }
            return this;
        }

        public Builder allowLoopbackHostnameBypass(boolean allowLoopbackHostnameBypass) {
            this.allowLoopbackHostnameBypass = allowLoopbackHostnameBypass;
            return this;
        }

        public FleetTlsConfig build() {
            if (sslContext == null) {
                throw new IllegalArgumentException("sslContext is required");
            }
            return new FleetTlsConfig(this);
        }
    }
}
