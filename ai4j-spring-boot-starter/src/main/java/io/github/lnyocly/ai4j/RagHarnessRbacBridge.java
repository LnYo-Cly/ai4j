package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Live Center RBAC bridge connecting an optional {@link HarnessAuthorizer} bean into
 * RAG search, ask, AG-UI stream, document read, versioned citation read, and experience
 * distillation endpoints.
 *
 * <p>Authenticates callers strictly via configured {@link IdentityProvider} Bearer token
 * verification ({@code Authorization: Bearer <token>}) or an explicit trusted server-side
 * {@link Supplier} of {@link AuthPrincipal}. Client-supplied principal/tenant/role headers
 * (such as {@code X-AI4J-Principal-Id}, {@code X-AI4J-Tenant-Id}, {@code X-AI4J-Roles}) are
 * NEVER trusted, and unauthenticated callers fail closed with HTTP 403
 * ({@code KNOWLEDGE_ACCESS_DENIED}).</p>
 *
 * <p>Uses reflection to read the {@code Authorization} header from Spring's
 * {@link RequestContextHolder} so this bridge remains compatible across Spring Boot 2
 * ({@code javax.servlet}) and Boot 3/4 ({@code jakarta.servlet}).</p>
 */
public final class RagHarnessRbacBridge {

    public static final String HEADER_AUTHORIZATION = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private final HarnessAuthorizer harnessAuthorizer;
    private final List<IdentityProvider> identityProviders;
    private final ExtensionRegistry extensionRegistry;
    private final Supplier<AuthPrincipal> principalSupplier;

    public RagHarnessRbacBridge(HarnessAuthorizer harnessAuthorizer) {
        this(harnessAuthorizer, null, null, null);
    }

    public RagHarnessRbacBridge(HarnessAuthorizer harnessAuthorizer,
                                Supplier<AuthPrincipal> principalSupplier) {
        this(harnessAuthorizer, null, null, principalSupplier);
    }

    public RagHarnessRbacBridge(HarnessAuthorizer harnessAuthorizer,
                                List<IdentityProvider> identityProviders) {
        this(harnessAuthorizer, identityProviders, null, null);
    }

    public RagHarnessRbacBridge(HarnessAuthorizer harnessAuthorizer,
                                List<IdentityProvider> identityProviders,
                                ExtensionRegistry extensionRegistry,
                                Supplier<AuthPrincipal> principalSupplier) {
        this.harnessAuthorizer = harnessAuthorizer;
        this.identityProviders = identityProviders == null
                ? Collections.<IdentityProvider>emptyList()
                : Collections.unmodifiableList(new ArrayList<IdentityProvider>(identityProviders));
        this.extensionRegistry = extensionRegistry;
        this.principalSupplier = principalSupplier;
    }

    public boolean isEnabled() {
        return harnessAuthorizer != null;
    }

    public boolean isAuthorized(String operation,
                                String datasetId,
                                String documentId,
                                boolean writeAction) {
        if (harnessAuthorizer == null) {
            return true;
        }
        AuthPrincipal principal = resolveVerifiedPrincipal();
        if (principal == null) {
            return false;
        }
        String targetTenant = trimToNull(principal.getTenantId());
        if (targetTenant == null) {
            return false;
        }
        String resourceId = buildResourceId(datasetId, documentId);
        AuthorizationRequest.Builder reqBuilder = AuthorizationRequest.builder()
                .principal(principal)
                .targetTenantId(targetTenant)
                .action(writeAction ? AuthAction.DISTILL_KNOWLEDGE : AuthAction.READ_LEDGER)
                .resourceType("knowledge")
                .resourceId(resourceId)
                .attribute("operation", operation == null ? "read" : operation);
        if (datasetId != null && !datasetId.trim().isEmpty()) {
            reqBuilder.attribute("datasetId", datasetId.trim());
        }
        if (documentId != null && !documentId.trim().isEmpty()) {
            reqBuilder.attribute("documentId", documentId.trim());
        }
        try {
            AuthorizationDecision decision = harnessAuthorizer.evaluate(reqBuilder.build());
            return decision != null && decision.isAllowed();
        } catch (HarnessAuthorizationException denied) {
            return false;
        }
    }

    public void enforceAuthorized(String operation,
                                  String datasetId,
                                  String documentId,
                                  boolean writeAction) {
        if (!isAuthorized(operation, datasetId, documentId, writeAction)) {
            throw new RagRestSecuritySupport.RagAccessDeniedException(
                    RagRestSecuritySupport.CODE_KNOWLEDGE_ACCESS_DENIED,
                    "Knowledge access denied");
        }
    }

    private AuthPrincipal resolveVerifiedPrincipal() {
        if (principalSupplier != null) {
            AuthPrincipal supplied = principalSupplier.get();
            if (supplied != null) {
                return supplied;
            }
        }
        String bearerToken = extractBearerToken(readRequestHeader(HEADER_AUTHORIZATION));
        if (bearerToken == null) {
            return null;
        }
        return verifyBearerToken(bearerToken);
    }

    private AuthPrincipal verifyBearerToken(String bearerToken) {
        List<IdentityProvider> providers = resolveIdentityProviders();
        if (providers.isEmpty()) {
            return null;
        }
        for (IdentityProvider provider : providers) {
            if (provider == null) {
                continue;
            }
            try {
                AuthPrincipal principal = provider.verifyToken(bearerToken);
                if (principal != null) {
                    return principal;
                }
            } catch (HarnessAuthorizationException ex) {
                if (HarnessAuthorizationException.ERROR_TOKEN_REVOKED.equals(ex.getErrorCode())
                        || HarnessAuthorizationException.ERROR_TOKEN_EXPIRED.equals(ex.getErrorCode())) {
                    return null;
                }
            } catch (RuntimeException ignored) {
                // Fail closed if a provider rejects or cannot parse the token.
            }
        }
        return null;
    }

    private List<IdentityProvider> resolveIdentityProviders() {
        List<IdentityProvider> list = new ArrayList<IdentityProvider>(identityProviders);
        if (extensionRegistry != null) {
            Optional<IdentityProvider> extProvider = extensionRegistry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER);
            if (extProvider.isPresent() && !containsProviderId(list, extProvider.get().providerId())) {
                list.add(extProvider.get());
            }
        }
        return list;
    }

    private static boolean containsProviderId(List<IdentityProvider> providers, String providerId) {
        if (providerId == null) {
            return false;
        }
        for (IdentityProvider provider : providers) {
            if (provider != null && providerId.equalsIgnoreCase(provider.providerId())) {
                return true;
            }
        }
        return false;
    }

    static String extractBearerToken(String authorizationHeader) {
        String trimmed = trimToNull(authorizationHeader);
        if (trimmed == null || trimmed.length() <= BEARER_PREFIX.length()) {
            return null;
        }
        if (!trimmed.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        return trimToNull(trimmed.substring(BEARER_PREFIX.length()));
    }

    private static String readRequestHeader(String headerName) {
        try {
            RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
            if (attrs == null) {
                return null;
            }
            Method getRequest = attrs.getClass().getMethod("getRequest");
            Object servletRequest = getRequest.invoke(attrs);
            if (servletRequest == null) {
                return null;
            }
            Method getHeader = servletRequest.getClass().getMethod("getHeader", String.class);
            Object raw = getHeader.invoke(servletRequest, headerName);
            return raw == null ? null : trimToNull(String.valueOf(raw));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String buildResourceId(String datasetId, String documentId) {
        String ds = trimToNull(datasetId);
        String doc = trimToNull(documentId);
        if (ds == null && doc == null) {
            return "knowledge";
        }
        if (doc == null) {
            return ds;
        }
        return (ds == null ? "_" : ds) + "/" + doc;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
