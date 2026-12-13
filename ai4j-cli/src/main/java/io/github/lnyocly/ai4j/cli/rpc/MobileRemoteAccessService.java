package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.plugin.channel.ChannelLongConnectionManager;
import io.github.lnyocly.ai4j.plugin.channel.ChannelPluginConfig;
import io.github.lnyocly.ai4j.plugin.channel.ChannelReceiverHealth;
import io.github.lnyocly.ai4j.plugin.channel.ReceiverStatus;
import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelConfig;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Built-in Mobile Remote Access & QR Pairing service ({@code builtin-mobile-remote}).
 *
 * <p>Security by default: remote access is {@code enabled = false} (loopback {@code 127.0.0.1} only)
 * until explicitly enabled via {@code POST /remote/config}. Paired device tokens are never stored
 * in plaintext on disk — only their SHA-256 hashes are persisted in {@code paired-devices.json}.</p>
 */
public final class MobileRemoteAccessService {

    public static final int DEFAULT_PAIRING_TTL_SECONDS = 300;
    public static final int MIN_PAIRING_TTL_SECONDS = 30;
    public static final int MAX_PAIRING_TTL_SECONDS = 900;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public static final class PairingException extends SecurityException {
        private final String reasonCode;

        public PairingException(String reasonCode, String message) {
            super(message);
            this.reasonCode = reasonCode;
        }

        public String getReasonCode() {
            return reasonCode;
        }
    }

    private final Path configFile;
    private final Path devicesFile;
    private final LongSupplier clockEpochMs;
    private final Object lock = new Object();

    private boolean enabled = false;
    private String publicUrl = "";
    private final List<String> allowedHosts = new ArrayList<String>();

    private final Map<String, PendingPairingToken> pendingTokens =
            new LinkedHashMap<String, PendingPairingToken>();
    private final Map<String, PairedDeviceRecord> pairedDevices =
            new LinkedHashMap<String, PairedDeviceRecord>();

    public MobileRemoteAccessService() {
        this(resolveDefaultAi4jHome());
    }

    public MobileRemoteAccessService(Path ai4jHome) {
        this(ai4jHome == null ? resolveDefaultAi4jHome() : ai4jHome, new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.currentTimeMillis();
            }
        });
    }

    public MobileRemoteAccessService(Path ai4jHome, LongSupplier clockEpochMs) {
        this((ai4jHome == null ? resolveDefaultAi4jHome() : ai4jHome.toAbsolutePath().normalize()).resolve("remote-access.json"),
                (ai4jHome == null ? resolveDefaultAi4jHome() : ai4jHome.toAbsolutePath().normalize()).resolve("paired-devices.json"),
                clockEpochMs);
    }

    public MobileRemoteAccessService(Path configFile, Path devicesFile, LongSupplier clockEpochMs) {
        this.configFile = configFile.toAbsolutePath().normalize();
        this.devicesFile = devicesFile.toAbsolutePath().normalize();
        this.clockEpochMs = clockEpochMs == null ? new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.currentTimeMillis();
            }
        } : clockEpochMs;
        loadFromDisk();
    }

    public static Path resolveDefaultAi4jHome() {
        String home = System.getProperty("user.home", ".");
        return Paths.get(home).resolve(".ai4j").toAbsolutePath().normalize();
    }

    public Path getConfigFile() {
        return configFile;
    }

    public Path getDevicesFile() {
        return devicesFile;
    }

    public boolean isEnabled() {
        synchronized (lock) {
            return enabled;
        }
    }

    public String getPublicUrl() {
        synchronized (lock) {
            return publicUrl;
        }
    }

    public List<String> getAllowedHosts() {
        synchronized (lock) {
            return new ArrayList<String>(allowedHosts);
        }
    }

    public Map<String, Object> getStatus(String bindHost, int port) {
        synchronized (lock) {
            pruneExpiredTokensLocked();
            String effectiveBindHost = isBlank(bindHost) ? "127.0.0.1" : bindHost.trim();
            List<String> lanUrls = detectLanUrls(port);
            int activeDeviceCount = 0;
            for (PairedDeviceRecord rec : pairedDevices.values()) {
                if (!rec.revoked) {
                    activeDeviceCount++;
                }
            }
            Map<String, Object> status = new LinkedHashMap<String, Object>();
            status.put("enabled", Boolean.valueOf(enabled));
            status.put("bindHost", effectiveBindHost);
            status.put("port", Integer.valueOf(port));
            status.put("publicUrl", publicUrl);
            status.put("lanUrls", lanUrls);
            status.put("allowedHosts", new ArrayList<String>(allowedHosts));
            status.put("pairingActive", Boolean.valueOf(!pendingTokens.isEmpty()));
            status.put("pairedDeviceCount", Integer.valueOf(activeDeviceCount));
            return status;
        }
    }

    public Map<String, Object> updateConfig(Boolean nextEnabled,
                                            String nextPublicUrl,
                                            List<String> nextAllowedHosts,
                                            String bindHost,
                                            int port) {
        synchronized (lock) {
            if (nextEnabled != null) {
                this.enabled = nextEnabled.booleanValue();
            }
            if (nextPublicUrl != null) {
                this.publicUrl = normalizePublicUrl(nextPublicUrl);
            }
            if (nextAllowedHosts != null) {
                this.allowedHosts.clear();
                Set<String> dedup = new LinkedHashSet<String>();
                for (String raw : nextAllowedHosts) {
                    String cleaned = normalizeAllowedHostEntry(raw);
                    if (!isBlank(cleaned)) {
                        dedup.add(cleaned);
                    }
                }
                this.allowedHosts.addAll(dedup);
            }
            saveConfigLocked();
            return getStatus(bindHost, port);
        }
    }

    public Map<String, Object> createPairingToken(int ttlSeconds, String label, int serverPort) {
        int clampedTtl = ttlSeconds <= 0
                ? DEFAULT_PAIRING_TTL_SECONDS
                : Math.max(MIN_PAIRING_TTL_SECONDS, Math.min(MAX_PAIRING_TTL_SECONDS, ttlSeconds));
        long now = clockEpochMs.getAsLong();
        long expiresAt = now + (clampedTtl * 1000L);
        String token = "ai4j_pair_" + generateRandomUrlSafeToken(24);
        String tokenHash = sha256Hex(token);
        String cleanLabel = isBlank(label) ? "Mobile Pairing" : label.trim();

        String pairUrl;
        synchronized (lock) {
            pruneExpiredTokensLocked();
            PendingPairingToken pending = new PendingPairingToken();
            pending.label = cleanLabel;
            pending.expiresAtEpochMs = expiresAt;
            pending.consumed = false;
            pendingTokens.put(tokenHash, pending);

            String baseUrl = resolvePreferredBaseUrlLocked(serverPort);
            pairUrl = baseUrl + "/?pair=" + token;
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("pairingToken", token);
        out.put("expiresAtEpochMs", Long.valueOf(expiresAt));
        out.put("ttlSeconds", Integer.valueOf(clampedTtl));
        out.put("label", cleanLabel);
        out.put("pairUrl", pairUrl);
        out.put("qrPayload", pairUrl);
        return out;
    }

    public Map<String, Object> redeemPairingToken(String pairingToken,
                                                  String deviceName,
                                                  String remoteAddress) {
        return redeemPairingToken(pairingToken, deviceName, remoteAddress, null);
    }

    public Map<String, Object> redeemPairingToken(String pairingToken,
                                                  String deviceName,
                                                  String remoteAddress,
                                                  String userAgent) {
        if (isBlank(pairingToken)) {
            throw new PairingException("MISSING_TOKEN", "Pairing token is required");
        }
        String tokenHash = sha256Hex(pairingToken.trim());
        long now = clockEpochMs.getAsLong();

        PairedDeviceRecord device;
        String plaintextDeviceToken;
        synchronized (lock) {
            PendingPairingToken pending = pendingTokens.get(tokenHash);
            if (pending == null) {
                throw new PairingException("INVALID_TOKEN", "Pairing token is invalid or already redeemed");
            }
            if (pending.consumed) {
                pendingTokens.remove(tokenHash);
                throw new PairingException("ALREADY_REDEEMED", "Pairing token has already been used");
            }
            if (now > pending.expiresAtEpochMs) {
                pendingTokens.remove(tokenHash);
                throw new PairingException("EXPIRED_TOKEN", "Pairing token has expired");
            }
            // Atomically consume the one-time token before minting credentials
            pending.consumed = true;
            pendingTokens.remove(tokenHash);

            String deviceId = "dev-" + generateRandomHex(8);
            plaintextDeviceToken = "ai4j_dev_" + generateRandomUrlSafeToken(32);
            String cleanName = isBlank(deviceName)
                    ? (!isBlank(pending.label) ? pending.label : "Mobile Device")
                    : deviceName.trim();

            device = new PairedDeviceRecord();
            device.deviceId = deviceId;
            device.deviceName = cleanName;
            device.userAgent = isBlank(userAgent) ? null : userAgent.trim();
            device.tokenHash = sha256Hex(plaintextDeviceToken);
            device.pairedAtEpochMs = now;
            device.lastSeenAtEpochMs = now;
            device.remoteAddress = isBlank(remoteAddress) ? "unknown" : remoteAddress.trim();
            device.revoked = false;

            pairedDevices.put(deviceId, device);
            saveDevicesLocked();
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("deviceId", device.deviceId);
        out.put("deviceToken", plaintextDeviceToken);
        out.put("deviceName", device.deviceName);
        out.put("pairedAtEpochMs", Long.valueOf(device.pairedAtEpochMs));
        return out;
    }

    public boolean validateDeviceToken(String bearerToken, String remoteAddress) { return authenticateDeviceToken(bearerToken, remoteAddress) != null; }

    /** Authenticates a paired mobile device bearer token and returns its bound {@code deviceId}, or {@code null}. */
    public String authenticateDeviceToken(String bearerToken, String remoteAddress) {
        if (isBlank(bearerToken)) return null;
        byte[] candidateHashBytes = sha256Hex(bearerToken.trim()).getBytes(StandardCharsets.UTF_8);
        long now = clockEpochMs.getAsLong();
        synchronized (lock) {
            for (PairedDeviceRecord rec : pairedDevices.values()) {
                if (rec.revoked || isBlank(rec.tokenHash)) continue;
                byte[] storedHashBytes = rec.tokenHash.getBytes(StandardCharsets.UTF_8);
                if (MessageDigest.isEqual(candidateHashBytes, storedHashBytes)) {
                    boolean addrChanged = !isBlank(remoteAddress) && !remoteAddress.trim().equals(rec.remoteAddress);
                    boolean timeChanged = (now - rec.lastSeenAtEpochMs) >= 10_000L;
                    rec.lastSeenAtEpochMs = now;
                    if (!isBlank(remoteAddress)) rec.remoteAddress = remoteAddress.trim();
                    if (addrChanged || timeChanged) saveDevicesLocked();
                    return rec.deviceId;
                }
            }
            return null;
        }
    }

    public List<Map<String, Object>> listDevices() {
        synchronized (lock) {
            List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
            for (PairedDeviceRecord rec : pairedDevices.values()) {
                if (rec.revoked) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("deviceId", rec.deviceId);
                item.put("deviceName", rec.deviceName);
                if (!isBlank(rec.userAgent)) {
                    item.put("userAgent", rec.userAgent);
                }
                item.put("pairedAtEpochMs", Long.valueOf(rec.pairedAtEpochMs));
                item.put("lastSeenAtEpochMs", Long.valueOf(rec.lastSeenAtEpochMs));
                item.put("remoteAddress", rec.remoteAddress);
                result.add(item);
            }
            return result;
        }
    }

    public boolean revokeDevice(String deviceId) {
        if (isBlank(deviceId)) {
            return false;
        }
        String key = deviceId.trim();
        synchronized (lock) {
            PairedDeviceRecord rec = pairedDevices.get(key);
            if (rec == null || rec.revoked) {
                return false;
            }
            rec.revoked = true;
            rec.tokenHash = "";
            saveDevicesLocked();
            return true;
        }
    }

    /**
     * Host header allowlist check. Loopback addresses and the daemon bind host are always allowed.
     * External hosts are only permitted when {@code enabled == true} and allowed by {@code allowedHosts},
     * {@code publicUrl}, or (when {@code allowedHosts} is empty) local LAN IPv4 addresses.
     */
    public boolean isHostAllowed(String hostOnly, String serverBindHost) {
        if (isBlank(hostOnly)) {
            return true;
        }
        String normalized = hostOnly.trim().toLowerCase(Locale.ROOT);
        if (isLoopbackHost(normalized)) {
            return true;
        }
        if (!isBlank(serverBindHost)
                && !"0.0.0.0".equals(serverBindHost.trim())
                && normalized.equalsIgnoreCase(serverBindHost.trim())) {
            return true;
        }
        synchronized (lock) {
            if (!enabled) {
                return false;
            }
            String pubHost = extractHostFromUrlOrEntry(publicUrl);
            if (!isBlank(pubHost) && normalized.equalsIgnoreCase(pubHost)) {
                return true;
            }
            if (!allowedHosts.isEmpty()) {
                return matchesAllowlist(normalized, allowedHosts);
            }
            // When remote access is enabled without an explicit host allowlist, allow local LAN IPv4s
            for (String lanIp : detectLanIpAddresses()) {
                if (normalized.equalsIgnoreCase(lanIp)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * CORS origin allowlist check. Loopback & Tauri desktop origins are always permitted;
     * remote origins are permitted when {@code enabled == true} and their host passes {@link #isHostAllowed}.
     */
    public boolean isOriginAllowed(String origin, String serverBindHost) {
        if (isBlank(origin)) {
            return false;
        }
        String trimmed = origin.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if ("tauri://localhost".equals(lower)
                || "http://tauri.localhost".equals(lower)
                || "https://tauri.localhost".equals(lower)) {
            return true;
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            String originHost = uri.getHost();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            if (isBlank(originHost)) {
                return false;
            }
            if (isLoopbackHost(originHost.toLowerCase(Locale.ROOT))) {
                return true;
            }
            return isHostAllowed(originHost, serverBindHost);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public List<String> detectLanUrls(int port) {
        List<String> ips = detectLanIpAddresses();
        List<String> urls = new ArrayList<String>(ips.size());
        for (String ip : ips) {
            urls.add(port > 0 ? ("http://" + ip + ":" + port) : ("http://" + ip));
        }
        return urls;
    }

    public static List<String> detectLanIpAddresses() {
        Set<String> ips = new LinkedHashSet<String>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces != null) {
                while (ifaces.hasMoreElements()) {
                    NetworkInterface iface = ifaces.nextElement();
                    if (iface == null || !iface.isUp() || iface.isLoopback()) {
                        continue;
                    }
                    Enumeration<InetAddress> addrs = iface.getInetAddresses();
                    while (addrs.hasMoreElements()) {
                        InetAddress addr = addrs.nextElement();
                        if (addr instanceof Inet4Address
                                && !addr.isLoopbackAddress()
                                && !addr.isLinkLocalAddress()
                                && !addr.isAnyLocalAddress()) {
                            String hostAddr = addr.getHostAddress();
                            if (!isBlank(hostAddr)) {
                                ips.add(hostAddr);
                            }
                        }
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        List<String> sorted = new ArrayList<String>(ips);
        Collections.sort(sorted, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                int pa = lanPriority(a);
                int pb = lanPriority(b);
                if (pa != pb) {
                    return Integer.compare(pa, pb);
                }
                return a.compareTo(b);
            }
        });
        return sorted;
    }

    /**
     * Builds a {@link ChannelPluginConfig} from daemon environment variables and optional
     * {@code ~/.ai4j/ambient-config.json} channel entries so outbound IM long-connections
     * (Feishu WebSocket, DingTalk Stream, Telegram Long Polling) can run without any public IP.
     */
    public static ChannelPluginConfig buildChannelPluginConfig(Map<String, String> env, Path ambientConfigFile) {
        ChannelPluginConfig.ChannelPluginConfigBuilder builder = ChannelPluginConfig.builder();

        FeishuChannelConfig feishu = null;
        DingTalkChannelConfig dingTalk = null;
        TelegramChannelConfig telegram = null;

        // 1. Load any persisted long-connection channel configs from ambient-config.json
        if (ambientConfigFile != null && Files.isRegularFile(ambientConfigFile)) {
            try {
                ObjectNode root = CliJson.parseObject(Files.readAllBytes(ambientConfigFile));
                ArrayNode arr = root == null ? null : CliJson.getArray(root, "channels");
                if (arr != null) {
                    for (int i = 0; i < arr.size(); i++) {
                        ObjectNode ch = CliJson.getObject(arr, i);
                        if (ch == null) {
                            continue;
                        }
                        boolean chEnabled = !ch.has("enabled") || ch.get("enabled").asBoolean(true);
                        boolean longConn = ch.has("longConnectionEnabled") && ch.get("longConnectionEnabled").asBoolean(false);
                        if (!chEnabled || !longConn) {
                            continue;
                        }
                        String type = normalizeLower(CliJson.getString(ch, "type"));
                        if ("feishu".equals(type) || "lark".equals(type)) {
                            String appId = trimToNull(CliJson.getString(ch, "appId"));
                            String appSecret = trimToNull(CliJson.getString(ch, "appSecret"));
                            if (appId != null && appSecret != null) {
                                feishu = FeishuChannelConfig.builder()
                                        .endpointId("feishu")
                                        .displayName("Feishu")
                                        .appId(appId)
                                        .appSecret(appSecret)
                                        .enabled(true)
                                        .longConnectionEnabled(true)
                                        .build();
                            }
                        } else if ("dingtalk".equals(type)) {
                            String appKey = firstNonBlank(CliJson.getString(ch, "appKey"), CliJson.getString(ch, "appId"));
                            String appSecret = trimToNull(CliJson.getString(ch, "appSecret"));
                            if (appKey != null && appSecret != null) {
                                dingTalk = DingTalkChannelConfig.builder()
                                        .endpointId("dingtalk")
                                        .displayName("DingTalk")
                                        .appKey(appKey)
                                        .appSecret(appSecret)
                                        .robotCode(trimToNull(CliJson.getString(ch, "robotCode")))
                                        .enabled(true)
                                        .longConnectionEnabled(true)
                                        .build();
                            }
                        } else if ("telegram".equals(type)) {
                            String botToken = trimToNull(CliJson.getString(ch, "botToken"));
                            if (botToken != null) {
                                telegram = TelegramChannelConfig.builder()
                                        .endpointId("telegram")
                                        .displayName("Telegram")
                                        .botToken(botToken)
                                        .enabled(true)
                                        .longConnectionEnabled(true)
                                        .build();
                            }
                        }
                    }
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }

        // 2. Environment variable overrides
        if (env != null && !env.isEmpty()) {
            String feishuAppId = trimToNull(env.get("AI4J_FEISHU_APP_ID"));
            String feishuAppSecret = trimToNull(env.get("AI4J_FEISHU_APP_SECRET"));
            boolean feishuLongConn = !"false".equalsIgnoreCase(trimToNull(env.get("AI4J_FEISHU_LONG_CONNECTION")));
            if (feishuAppId != null && feishuAppSecret != null && feishuLongConn) {
                feishu = FeishuChannelConfig.builder()
                        .endpointId("feishu")
                        .displayName("Feishu")
                        .appId(feishuAppId)
                        .appSecret(feishuAppSecret)
                        .enabled(true)
                        .longConnectionEnabled(true)
                        .build();
            }

            String dtAppKey = trimToNull(env.get("AI4J_DINGTALK_APP_KEY"));
            String dtAppSecret = trimToNull(env.get("AI4J_DINGTALK_APP_SECRET"));
            boolean dtLongConn = !"false".equalsIgnoreCase(trimToNull(env.get("AI4J_DINGTALK_LONG_CONNECTION")));
            if (dtAppKey != null && dtAppSecret != null && dtLongConn) {
                dingTalk = DingTalkChannelConfig.builder()
                        .endpointId("dingtalk")
                        .displayName("DingTalk")
                        .appKey(dtAppKey)
                        .appSecret(dtAppSecret)
                        .robotCode(trimToNull(env.get("AI4J_DINGTALK_ROBOT_CODE")))
                        .enabled(true)
                        .longConnectionEnabled(true)
                        .build();
            }

            String tgBotToken = trimToNull(env.get("AI4J_TELEGRAM_BOT_TOKEN"));
            boolean tgLongConn = !"false".equalsIgnoreCase(trimToNull(env.get("AI4J_TELEGRAM_LONG_CONNECTION")));
            if (tgBotToken != null && tgLongConn) {
                telegram = TelegramChannelConfig.builder()
                        .endpointId("telegram")
                        .displayName("Telegram")
                        .botToken(tgBotToken)
                        .enabled(true)
                        .longConnectionEnabled(true)
                        .build();
            }
        }

        if (feishu != null) {
            builder.feishu(feishu);
        }
        if (dingTalk != null) {
            builder.dingTalk(dingTalk);
        }
        if (telegram != null) {
            builder.telegram(telegram);
        }
        return builder.build();
    }

    /**
     * Always returns structured health entries for {@code feishu}, {@code dingtalk}, and
     * {@code telegram} (plus any additional custom receivers) so the UI always has clean data.
     */
    public static List<Map<String, Object>> formatChannelsHealth(ChannelLongConnectionManager manager) {
        Map<String, ChannelReceiverHealth> byId = new LinkedHashMap<String, ChannelReceiverHealth>();
        if (manager != null) {
            for (ChannelReceiverHealth health : manager.healthSnapshots()) {
                if (health != null && !isBlank(health.getChannelId())) {
                    byId.put(health.getChannelId().trim().toLowerCase(Locale.ROOT), health);
                }
            }
        }
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        rows.add(buildChannelHealthRow("feishu", "Feishu", "websocket", byId.remove("feishu")));
        rows.add(buildChannelHealthRow("dingtalk", "DingTalk", "stream", byId.remove("dingtalk")));
        rows.add(buildChannelHealthRow("telegram", "Telegram", "long-polling", byId.remove("telegram")));
        for (Map.Entry<String, ChannelReceiverHealth> extra : byId.entrySet()) {
            rows.add(buildChannelHealthRow(extra.getKey(), extra.getKey(), "custom", extra.getValue()));
        }
        return rows;
    }

    private static Map<String, Object> buildChannelHealthRow(String channelId,
                                                             String displayName,
                                                             String transport,
                                                             ChannelReceiverHealth health) {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("channelId", channelId);
        row.put("displayName", displayName);
        row.put("transport", transport);
        row.put("configured", Boolean.valueOf(health != null));
        ReceiverStatus status = health == null || health.getStatus() == null
                ? ReceiverStatus.STOPPED
                : health.getStatus();
        row.put("status", status.name());
        row.put("lastConnectedAt", Long.valueOf(health == null ? 0L : health.getLastConnectedAt()));
        row.put("lastEventAt", Long.valueOf(health == null ? 0L : health.getLastEventAt()));
        if (health != null && !isBlank(health.getLastError())) {
            row.put("lastError", health.getLastError());
        }
        row.put("reconnectAttempts", Integer.valueOf(health == null ? 0 : health.getReconnectAttempts()));
        return row;
    }

    // -------------------------------------------------------------------------
    // Persistence & Helpers
    // -------------------------------------------------------------------------

    private void loadFromDisk() {
        synchronized (lock) {
            if (Files.isRegularFile(configFile)) {
                try {
                    ObjectNode root = CliJson.parseObject(Files.readAllBytes(configFile));
                    if (root != null) {
                        if (root.has("enabled") && root.get("enabled").isBoolean()) {
                            this.enabled = root.get("enabled").asBoolean(false);
                        }
                        String rawPub = CliJson.getString(root, "publicUrl");
                        if (rawPub != null) {
                            this.publicUrl = normalizePublicUrl(rawPub);
                        }
                        ArrayNode hosts = CliJson.getArray(root, "allowedHosts");
                        if (hosts != null) {
                            this.allowedHosts.clear();
                            for (int i = 0; i < hosts.size(); i++) {
                                String entry = normalizeAllowedHostEntry(CliJson.getString(hosts, i));
                                if (!isBlank(entry) && !this.allowedHosts.contains(entry)) {
                                    this.allowedHosts.add(entry);
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            if (Files.isRegularFile(devicesFile)) {
                try {
                    ObjectNode root = CliJson.parseObject(Files.readAllBytes(devicesFile));
                    ArrayNode arr = root == null ? null : CliJson.getArray(root, "devices");
                    if (arr != null) {
                        for (int i = 0; i < arr.size(); i++) {
                            ObjectNode obj = CliJson.getObject(arr, i);
                            if (obj == null) {
                                continue;
                            }
                            String deviceId = trimToNull(CliJson.getString(obj, "deviceId"));
                            if (deviceId == null) {
                                continue;
                            }
                            PairedDeviceRecord rec = new PairedDeviceRecord();
                            rec.deviceId = deviceId;
                            rec.deviceName = firstNonBlank(CliJson.getString(obj, "deviceName"), "Mobile Device");
                            rec.userAgent = trimToNull(CliJson.getString(obj, "userAgent"));
                            rec.tokenHash = firstNonBlank(CliJson.getString(obj, "tokenHash"), "");
                            rec.pairedAtEpochMs = getLong(obj, "pairedAtEpochMs", 0L);
                            rec.lastSeenAtEpochMs = getLong(obj, "lastSeenAtEpochMs", rec.pairedAtEpochMs);
                            rec.remoteAddress = firstNonBlank(CliJson.getString(obj, "remoteAddress"), "unknown");
                            rec.revoked = obj.has("revoked") && obj.get("revoked").asBoolean(false);
                            pairedDevices.put(deviceId, rec);
                        }
                    }
                } catch (IOException | RuntimeException ignored) {
                }
            }
        }
    }

    private void saveConfigLocked() {
        try {
            Path parent = configFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("version", Integer.valueOf(1));
            root.put("enabled", Boolean.valueOf(enabled));
            root.put("publicUrl", publicUrl);
            root.put("allowedHosts", new ArrayList<String>(allowedHosts));
            Files.write(configFile, CliJson.toPrettyJsonBytes(root));
        } catch (IOException ignored) {
        }
    }

    private void saveDevicesLocked() {
        try {
            Path parent = devicesFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
            for (PairedDeviceRecord rec : pairedDevices.values()) {
                if (rec.revoked) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("deviceId", rec.deviceId);
                row.put("deviceName", rec.deviceName);
                if (!isBlank(rec.userAgent)) {
                    row.put("userAgent", rec.userAgent);
                }
                row.put("tokenHash", rec.tokenHash);
                row.put("pairedAtEpochMs", Long.valueOf(rec.pairedAtEpochMs));
                row.put("lastSeenAtEpochMs", Long.valueOf(rec.lastSeenAtEpochMs));
                row.put("remoteAddress", rec.remoteAddress);
                row.put("revoked", Boolean.FALSE);
                list.add(row);
            }
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("version", Integer.valueOf(1));
            root.put("devices", list);
            Files.write(devicesFile, CliJson.toPrettyJsonBytes(root));
        } catch (IOException ignored) {
        }
    }

    private void pruneExpiredTokensLocked() {
        long now = clockEpochMs.getAsLong();
        Iterator<Map.Entry<String, PendingPairingToken>> it = pendingTokens.entrySet().iterator();
        while (it.hasNext()) {
            PendingPairingToken p = it.next().getValue();
            if (p == null || p.consumed || now > p.expiresAtEpochMs) {
                it.remove();
            }
        }
    }

    private String resolvePreferredBaseUrlLocked(int serverPort) {
        if (!isBlank(publicUrl)) {
            return publicUrl;
        }
        List<String> lanUrls = detectLanUrls(serverPort);
        if (!lanUrls.isEmpty()) {
            return lanUrls.get(0);
        }
        return serverPort > 0 ? ("http://127.0.0.1:" + serverPort) : "http://127.0.0.1";
    }

    private static boolean matchesAllowlist(String host, List<String> allowlist) {
        for (String entry : allowlist) {
            if ("*".equals(entry)) {
                return true;
            }
            String allowedHost = extractHostFromUrlOrEntry(entry);
            if (isBlank(allowedHost)) {
                continue;
            }
            String lowerAllowed = allowedHost.toLowerCase(Locale.ROOT);
            if (lowerAllowed.startsWith("*.")) {
                String suffix = lowerAllowed.substring(1); // ".example.com"
                if (host.endsWith(suffix) && host.length() > suffix.length()) {
                    return true;
                }
            } else if (host.equalsIgnoreCase(lowerAllowed)) {
                return true;
            }
        }
        return false;
    }

    private static String extractHostFromUrlOrEntry(String raw) {
        if (isBlank(raw)) {
            return null;
        }
        String s = raw.trim();
        if (s.contains("://")) {
            try {
                URI uri = URI.create(s);
                return uri.getHost();
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        if (s.startsWith("[")) {
            int close = s.indexOf(']');
            return close > 0 ? s.substring(0, close + 1) : s;
        }
        int slash = s.indexOf('/');
        if (slash >= 0) {
            s = s.substring(0, slash);
        }
        int colon = s.indexOf(':');
        return colon > 0 ? s.substring(0, colon) : s;
    }

    private static boolean isLoopbackHost(String lowerHost) {
        return "127.0.0.1".equals(lowerHost)
                || "localhost".equals(lowerHost)
                || "::1".equals(lowerHost)
                || "[::1]".equals(lowerHost);
    }

    private static String normalizePublicUrl(String raw) {
        if (isBlank(raw)) {
            return "";
        }
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String normalizeAllowedHostEntry(String raw) {
        if (isBlank(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static int lanPriority(String ip) {
        if (ip.startsWith("192.168.")) return 0;
        if (ip.startsWith("10.")) return 1;
        if (ip.startsWith("172.")) return 2;
        return 3;
    }

    private static String generateRandomUrlSafeToken(int numBytes) {
        byte[] bytes = new byte[numBytes];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String generateRandomHex(int numBytes) {
        byte[] bytes = new byte[numBytes];
        SECURE_RANDOM.nextBytes(bytes);
        return toHex(bytes);
    }

    static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            return toHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int v = b & 0xff;
            if (v < 16) {
                sb.append('0');
            }
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    private static long getLong(ObjectNode obj, String key, long def) {
        if (obj == null || !obj.has(key)) {
            return def;
        }
        JsonNode n = obj.get(key);
        return n != null && n.isNumber() ? n.asLong(def) : def;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return null;
    }

    private static String normalizeLower(String value) {
        return isBlank(value) ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String trimToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class PendingPairingToken {
        String label;
        long expiresAtEpochMs;
        boolean consumed;
    }

    private static final class PairedDeviceRecord {
        String deviceId;
        String deviceName;
        String userAgent;
        String tokenHash;
        long pairedAtEpochMs;
        long lastSeenAtEpochMs;
        String remoteAddress;
        boolean revoked;
    }
}
