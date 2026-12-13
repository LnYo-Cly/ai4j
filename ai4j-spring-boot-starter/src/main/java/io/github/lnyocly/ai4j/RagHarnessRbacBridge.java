package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.lang.reflect.Method;
import java.util.EnumSet;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Live Center RBAC bridge connecting an optional {@link HarnessAuthorizer} bean into
 * RAG search, document read, versioned citation read, and experience distillation endpoints.
 *
 * <p>Uses reflection to read HTTP headers from Spring's {@link RequestContextHolder} so this
 * bridge remains compatible across Spring Boot 2 ({@code javax.servlet}) and Boot 3/4 ({@code jakarta.servlet}).</p>
 */
public final class RagHarnessRbacBridge {

    public static final String HEADER_PRINCIPAL_ID = "X-AI4J-Principal-Id";
    public static final String HEADER_TENANT_ID = "X-AI4J-Tenant-Id";
    public static final String HEADER_ROLES = "X-AI4J-Roles";

    private final HarnessAuthorizer harnessAuthorizer;
    private final Supplier<AuthPrincipal> principalSupplier;

    public RagHarnessRbacBridge(HarnessAuthorizer harnessAuthorizer) {
        this(harnessAuthorizer, null);
    }

    public RagHarnessRbacBridge(HarnessAuthorizer harnessAuthorizer,
                                Supplier<AuthPrincipal> principalSupplier) {
        this.harnessAuthorizer = harnessAuthorizer;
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
        AuthPrincipal principal = resolvePrincipal();
        String targetTenant = principal.getTenantId();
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

    private AuthPrincipal resolvePrincipal() {
        if (principalSupplier != null) {
            AuthPrincipal supplied = principalSupplier.get();
            if (supplied != null) {
                return supplied;
            }
        }
        String principalId = readRequestHeader(HEADER_PRINCIPAL_ID);
        String tenantId = readRequestHeader(HEADER_TENANT_ID);
        String rolesHeader = readRequestHeader(HEADER_ROLES);
        AuthPrincipal.Builder builder = AuthPrincipal.builder()
                .principalId(principalId == null ? "anonymous" : principalId)
                .tenantId(tenantId == null ? "default" : tenantId);
        EnumSet<TenantRole> parsedRoles = parseRoles(rolesHeader);
        if (!parsedRoles.isEmpty()) {
            builder.roles(parsedRoles);
        }
        return builder.build();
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

    private static EnumSet<TenantRole> parseRoles(String raw) {
        EnumSet<TenantRole> out = EnumSet.noneOf(TenantRole.class);
        if (raw == null || raw.trim().isEmpty()) {
            return out;
        }
        for (String token : raw.split(",")) {
            String trimmed = trimToNull(token);
            if (trimmed == null) {
                continue;
            }
            try {
                out.add(TenantRole.valueOf(trimmed.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                // Ignore unrecognized role tokens.
            }
        }
        return out;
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
