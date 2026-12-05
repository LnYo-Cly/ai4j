package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Fail-closed explicit allowlist policy for cross-tenant {@code ai4j-a2a} peer bridging.
 *
 * <p>By default (empty policy), all cross-tenant outbound and inbound bridge requests are
 * unconditionally denied. Every route must explicitly declare {@code (sourceTenantId,
 * targetTenantId, targetAgentEndpoint, allowedScopes, tokenEnvRef)} without wildcard scopes,
 * and supports bidirectional principal mapping across tenant boundaries.</p>
 */
public final class CrossTenantA2ABridgePolicy {

    public static final String ERROR_BRIDGE_DENIED = "A2A_BRIDGE_DENIED";
    public static final String ERROR_BRIDGE_SCOPE_DENIED = "A2A_BRIDGE_SCOPE_DENIED";
    public static final String ERROR_BRIDGE_RECIPIENT_DENIED = "A2A_BRIDGE_RECIPIENT_DENIED";
    public static final String ERROR_BRIDGE_SECRET_UNAVAILABLE = "A2A_BRIDGE_SECRET_UNAVAILABLE";

    public static final long DEFAULT_TOKEN_TTL_MILLIS = 300_000L;
    public static final long MAX_TOKEN_TTL_MILLIS = 3_600_000L;

    private static final Pattern SAFE_ENV_REF = Pattern.compile("^[A-Za-z_][A-Za-z0-9_.-]{0,127}$");
    private static final Pattern SAFE_SCOPE = Pattern.compile("^[A-Za-z0-9._:/-]{1,128}$");

    private final List<RouteRule> rules;

    public CrossTenantA2ABridgePolicy(List<RouteRule> rules) {
        if (rules == null || rules.isEmpty()) {
            this.rules = Collections.emptyList();
        } else {
            List<RouteRule> copy = new ArrayList<RouteRule>(rules.size());
            for (RouteRule rule : rules) {
                if (rule != null) {
                    copy.add(rule);
                }
            }
            this.rules = Collections.unmodifiableList(copy);
        }
    }

    /** Returns an empty fail-closed policy that rejects all cross-tenant bridge traffic. */
    public static CrossTenantA2ABridgePolicy denyAll() {
        return new CrossTenantA2ABridgePolicy(Collections.<RouteRule>emptyList());
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<RouteRule> getRules() {
        return rules;
    }

    public boolean isEmpty() {
        return rules.isEmpty();
    }

    /**
     * Authorizes an outbound cross-tenant A2A bridge call against the explicit allowlist.
     * Fails closed with {@link HarnessAuthorizationException} when no matching route or scope exists.
     */
    public RouteRule authorizeOutbound(String sourceTenantId,
                                       String targetTenantId,
                                       String targetAgentEndpoint,
                                       String requestedScope) {
        String src = TenantContext.normalizeTenantId(sourceTenantId);
        String dst = TenantContext.normalizeTenantId(targetTenantId);
        if (src.equals(dst)) {
            throw new HarnessValidationException(
                    "cross-tenant A2A bridge requires distinct sourceTenantId and targetTenantId");
        }
        String endpoint = normalizeEndpoint(targetAgentEndpoint);
        String scope = requireValidScope(requestedScope);

        boolean matchedRoute = false;
        for (RouteRule rule : rules) {
            if (rule.sourceTenantId.equals(src)
                    && rule.targetTenantId.equals(dst)
                    && rule.targetAgentEndpoint.equals(endpoint)) {
                matchedRoute = true;
                if (rule.allowedScopes.contains(scope)) {
                    return rule;
                }
            }
        }
        if (matchedRoute) {
            throw new HarnessAuthorizationException(ERROR_BRIDGE_SCOPE_DENIED,
                    "scope '" + scope + "' is not allowed for A2A bridge route " + src + " -> " + dst);
        }
        throw new HarnessAuthorizationException(ERROR_BRIDGE_DENIED,
                "cross-tenant A2A bridge route is not allowlisted: " + src + " -> " + dst);
    }

    /**
     * Authorizes an inbound cross-tenant A2A bridge delivery against the explicit allowlist.
     * Fails closed with {@link HarnessAuthorizationException} when no matching route or scope exists.
     */
    public RouteRule authorizeInbound(String sourceTenantId,
                                      String targetTenantId,
                                      String requestedScope) {
        String src = TenantContext.normalizeTenantId(sourceTenantId);
        String dst = TenantContext.normalizeTenantId(targetTenantId);
        if (src.equals(dst)) {
            throw new HarnessValidationException(
                    "cross-tenant A2A bridge requires distinct sourceTenantId and targetTenantId");
        }
        String scope = requireValidScope(requestedScope);

        boolean matchedPair = false;
        for (RouteRule rule : rules) {
            if (rule.sourceTenantId.equals(src) && rule.targetTenantId.equals(dst)) {
                matchedPair = true;
                if (rule.allowedScopes.contains(scope)) {
                    return rule;
                }
            }
        }
        if (matchedPair) {
            throw new HarnessAuthorizationException(ERROR_BRIDGE_SCOPE_DENIED,
                    "inbound scope '" + scope + "' is not allowed for A2A bridge route " + src + " -> " + dst);
        }
        throw new HarnessAuthorizationException(ERROR_BRIDGE_DENIED,
                "inbound cross-tenant A2A bridge route is not allowlisted: " + src + " -> " + dst);
    }

    /** Maps a local source actor id to its outbound external actor alias for the matched route. */
    public String mapOutboundActor(RouteRule rule, String localSourceActorId) {
        String actor = HarnessSupport.requireText(localSourceActorId, "sourceActorId");
        if (rule == null) {
            return actor;
        }
        String mapped = rule.outboundActorMap.get(actor);
        return mapped != null ? mapped : actor;
    }

    /** Maps a remote source actor id into a tenant-qualified local sender identity on inbound delivery. */
    public String mapInboundActor(RouteRule rule, String remoteSourceActorId) {
        String remoteActor = HarnessSupport.requireText(remoteSourceActorId, "sourceActorId");
        if (rule == null) {
            return remoteActor;
        }
        String mapped = rule.inboundActorMap.get(remoteActor);
        if (mapped != null) {
            return mapped;
        }
        return "a2a:" + rule.sourceTenantId + "/" + remoteActor;
    }

    /** Validates that the target local recipient is permitted by the route rule (when restricted). */
    public String resolveInboundRecipient(RouteRule rule, String targetRecipientActorId) {
        String recipient = HarnessSupport.requireText(targetRecipientActorId, "targetRecipientActorId");
        if (rule != null && !rule.allowedTargetRecipients.isEmpty()
                && !rule.allowedTargetRecipients.contains(recipient)) {
            throw new HarnessAuthorizationException(ERROR_BRIDGE_RECIPIENT_DENIED,
                    "target recipient '" + recipient + "' is not permitted on A2A bridge route "
                            + rule.sourceTenantId + " -> " + rule.targetTenantId);
        }
        return recipient;
    }

    public static String normalizeEndpoint(String rawEndpoint) {
        String trimmed = HarnessSupport.requireText(rawEndpoint, "targetAgentEndpoint");
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            throw new HarnessValidationException("invalid targetAgentEndpoint URI: " + trimmed);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new HarnessValidationException("targetAgentEndpoint must use http or https scheme");
        }
        if (uri.getHost() == null || uri.getHost().trim().isEmpty()) {
            throw new HarnessValidationException("targetAgentEndpoint must include a host");
        }
        if (uri.getUserInfo() != null) {
            throw new HarnessValidationException("targetAgentEndpoint must not embed credentials");
        }
        String normalized = trimmed;
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    public static String requireValidScope(String rawScope) {
        String trimmed = HarnessSupport.requireText(rawScope, "scope");
        if ("*".equals(trimmed) || trimmed.indexOf('*') >= 0) {
            throw new HarnessValidationException("wildcard scope is forbidden in cross-tenant A2A bridge");
        }
        if (!SAFE_SCOPE.matcher(trimmed).matches()) {
            throw new HarnessValidationException("invalid A2A bridge scope: " + trimmed);
        }
        return trimmed;
    }

    public static String requireValidTokenEnvRef(String rawEnvRef) {
        String trimmed = HarnessSupport.requireText(rawEnvRef, "tokenEnvRef");
        if (!SAFE_ENV_REF.matcher(trimmed).matches()) {
            throw new HarnessValidationException("invalid tokenEnvRef name: " + trimmed);
        }
        return trimmed;
    }

    public static final class Builder {
        private final List<RouteRule> rules = new ArrayList<RouteRule>();

        public Builder allow(RouteRule rule) {
            if (rule != null) {
                this.rules.add(rule);
            }
            return this;
        }

        public Builder rules(Collection<RouteRule> rules) {
            this.rules.clear();
            if (rules != null) {
                for (RouteRule rule : rules) {
                    if (rule != null) {
                        this.rules.add(rule);
                    }
                }
            }
            return this;
        }

        public CrossTenantA2ABridgePolicy build() {
            return new CrossTenantA2ABridgePolicy(rules);
        }
    }

    /** Immutable allowlisted route between one source tenant and one target tenant A2A endpoint. */
    public static final class RouteRule {

        private final String ruleId;
        private final String sourceTenantId;
        private final String targetTenantId;
        private final String targetAgentEndpoint;
        private final Set<String> allowedScopes;
        private final String tokenEnvRef;
        private final Map<String, String> outboundActorMap;
        private final Map<String, String> inboundActorMap;
        private final Set<String> allowedTargetRecipients;
        private final long tokenTtlMillis;

        private RouteRule(RouteRuleBuilder builder) {
            this.sourceTenantId = TenantContext.normalizeTenantId(builder.sourceTenantId);
            this.targetTenantId = TenantContext.normalizeTenantId(builder.targetTenantId);
            if (this.sourceTenantId.equals(this.targetTenantId)) {
                throw new HarnessValidationException(
                        "cross-tenant A2A bridge rule requires distinct sourceTenantId and targetTenantId");
            }
            this.targetAgentEndpoint = normalizeEndpoint(builder.targetAgentEndpoint);
            this.tokenEnvRef = requireValidTokenEnvRef(builder.tokenEnvRef);
            Set<String> scopeCopy = new LinkedHashSet<String>();
            if (builder.allowedScopes != null) {
                for (String scope : builder.allowedScopes) {
                    if (scope != null && !scope.trim().isEmpty()) {
                        scopeCopy.add(requireValidScope(scope));
                    }
                }
            }
            if (scopeCopy.isEmpty()) {
                throw new HarnessValidationException("at least one explicit allowedScope is required");
            }
            this.allowedScopes = Collections.unmodifiableSet(scopeCopy);
            this.ruleId = HarnessSupport.trimToNull(builder.ruleId) == null
                    ? (this.sourceTenantId + "->" + this.targetTenantId)
                    : builder.ruleId.trim();
            this.outboundActorMap = copyStringMap(builder.outboundActorMap);
            this.inboundActorMap = copyStringMap(builder.inboundActorMap);
            this.allowedTargetRecipients = copyStringSet(builder.allowedTargetRecipients);
            long ttl = builder.tokenTtlMillis <= 0L ? DEFAULT_TOKEN_TTL_MILLIS : builder.tokenTtlMillis;
            if (ttl > MAX_TOKEN_TTL_MILLIS) {
                throw new HarnessValidationException("tokenTtlMillis exceeds maximum allowed " + MAX_TOKEN_TTL_MILLIS);
            }
            this.tokenTtlMillis = ttl;
        }

        public static RouteRuleBuilder builder() {
            return new RouteRuleBuilder();
        }

        public String getRuleId() {
            return ruleId;
        }

        public String getSourceTenantId() {
            return sourceTenantId;
        }

        public String getTargetTenantId() {
            return targetTenantId;
        }

        public String getTargetAgentEndpoint() {
            return targetAgentEndpoint;
        }

        public Set<String> getAllowedScopes() {
            return allowedScopes;
        }

        public String getTokenEnvRef() {
            return tokenEnvRef;
        }

        public Map<String, String> getOutboundActorMap() {
            return outboundActorMap;
        }

        public Map<String, String> getInboundActorMap() {
            return inboundActorMap;
        }

        public Set<String> getAllowedTargetRecipients() {
            return allowedTargetRecipients;
        }

        public long getTokenTtlMillis() {
            return tokenTtlMillis;
        }

        private static Map<String, String> copyStringMap(Map<String, String> source) {
            if (source == null || source.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, String> out = new LinkedHashMap<String, String>();
            for (Map.Entry<String, String> entry : source.entrySet()) {
                String k = HarnessSupport.trimToNull(entry.getKey());
                String v = HarnessSupport.trimToNull(entry.getValue());
                if (k != null && v != null) {
                    out.put(k, v);
                }
            }
            return Collections.unmodifiableMap(out);
        }

        private static Set<String> copyStringSet(Collection<String> source) {
            if (source == null || source.isEmpty()) {
                return Collections.emptySet();
            }
            Set<String> out = new LinkedHashSet<String>();
            for (String item : source) {
                String trimmed = HarnessSupport.trimToNull(item);
                if (trimmed != null) {
                    out.add(trimmed);
                }
            }
            return Collections.unmodifiableSet(out);
        }
    }

    public static final class RouteRuleBuilder {
        private String ruleId;
        private String sourceTenantId;
        private String targetTenantId;
        private String targetAgentEndpoint;
        private final Set<String> allowedScopes = new LinkedHashSet<String>();
        private String tokenEnvRef;
        private final Map<String, String> outboundActorMap = new LinkedHashMap<String, String>();
        private final Map<String, String> inboundActorMap = new LinkedHashMap<String, String>();
        private final Set<String> allowedTargetRecipients = new LinkedHashSet<String>();
        private long tokenTtlMillis = DEFAULT_TOKEN_TTL_MILLIS;

        public RouteRuleBuilder ruleId(String ruleId) {
            this.ruleId = ruleId;
            return this;
        }

        public RouteRuleBuilder sourceTenantId(String sourceTenantId) {
            this.sourceTenantId = sourceTenantId;
            return this;
        }

        public RouteRuleBuilder targetTenantId(String targetTenantId) {
            this.targetTenantId = targetTenantId;
            return this;
        }

        public RouteRuleBuilder targetAgentEndpoint(String targetAgentEndpoint) {
            this.targetAgentEndpoint = targetAgentEndpoint;
            return this;
        }

        public RouteRuleBuilder allowedScope(String scope) {
            if (scope != null) {
                this.allowedScopes.add(scope);
            }
            return this;
        }

        public RouteRuleBuilder allowedScopes(Collection<String> scopes) {
            this.allowedScopes.clear();
            if (scopes != null) {
                this.allowedScopes.addAll(scopes);
            }
            return this;
        }

        public RouteRuleBuilder tokenEnvRef(String tokenEnvRef) {
            this.tokenEnvRef = tokenEnvRef;
            return this;
        }

        public RouteRuleBuilder outboundActorMapping(String localActor, String externalAlias) {
            if (localActor != null && externalAlias != null) {
                this.outboundActorMap.put(localActor, externalAlias);
            }
            return this;
        }

        public RouteRuleBuilder outboundActorMap(Map<String, String> map) {
            this.outboundActorMap.clear();
            if (map != null) {
                this.outboundActorMap.putAll(map);
            }
            return this;
        }

        public RouteRuleBuilder inboundActorMapping(String remoteActor, String localActor) {
            if (remoteActor != null && localActor != null) {
                this.inboundActorMap.put(remoteActor, localActor);
            }
            return this;
        }

        public RouteRuleBuilder inboundActorMap(Map<String, String> map) {
            this.inboundActorMap.clear();
            if (map != null) {
                this.inboundActorMap.putAll(map);
            }
            return this;
        }

        public RouteRuleBuilder allowedTargetRecipient(String recipientActorId) {
            if (recipientActorId != null) {
                this.allowedTargetRecipients.add(recipientActorId);
            }
            return this;
        }

        public RouteRuleBuilder allowedTargetRecipients(Collection<String> recipients) {
            this.allowedTargetRecipients.clear();
            if (recipients != null) {
                this.allowedTargetRecipients.addAll(recipients);
            }
            return this;
        }

        public RouteRuleBuilder tokenTtlMillis(long tokenTtlMillis) {
            this.tokenTtlMillis = tokenTtlMillis;
            return this;
        }

        public RouteRule build() {
            return new RouteRule(this);
        }
    }
}
