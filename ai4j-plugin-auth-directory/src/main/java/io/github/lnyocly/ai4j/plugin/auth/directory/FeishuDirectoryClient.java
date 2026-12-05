package io.github.lnyocly.ai4j.plugin.auth.directory;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import okhttp3.HttpUrl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Strict read-only Feishu ({@code contact/v3}) enterprise directory client.
 *
 * <p>Obtains per-tenant {@code tenant_access_token}, cursor-paginates
 * {@code /open-apis/contact/v3/departments/{id}/children} and
 * {@code /open-apis/contact/v3/users/find_by_department}, handles HTTP 429 / Feishu
 * rate-limit backoff and token expiry retry, and extracts minimal PII fields only.</p>
 */
public final class FeishuDirectoryClient implements EnterpriseDirectoryClient {

    private static final int CODE_OK = 0;
    private static final int CODE_RATE_LIMITED = 99991400;
    private static final int CODE_TOKEN_INVALID_1 = 99991663;
    private static final int CODE_TOKEN_INVALID_2 = 99991664;
    private static final int CODE_TOKEN_INVALID_3 = 99991668;
    private static final int PAGE_SIZE = 50;

    private static final DirectoryHttpTransport.RateLimitChecker RATE_LIMIT_CHECKER =
            new DirectoryHttpTransport.RateLimitChecker() {
                @Override
                public boolean isRateLimited(JsonNode root) {
                    return root != null && root.path("code").asInt(-1) == CODE_RATE_LIMITED;
                }
            };

    private final DirectoryHttpTransport transport;
    private final TenantAccessTokenCache tokenCache;
    private final LongSupplier clockMs;

    public FeishuDirectoryClient(DirectoryHttpTransport transport,
                                 TenantAccessTokenCache tokenCache) {
        this(transport, tokenCache, System::currentTimeMillis);
    }

    public FeishuDirectoryClient(DirectoryHttpTransport transport,
                                 TenantAccessTokenCache tokenCache,
                                 LongSupplier clockMs) {
        if (transport == null) {
            throw new IllegalArgumentException("transport is required");
        }
        if (tokenCache == null) {
            throw new IllegalArgumentException("tokenCache is required");
        }
        this.transport = transport;
        this.tokenCache = tokenCache;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
    }

    @Override
    public DirectoryProviderType providerType() {
        return DirectoryProviderType.FEISHU;
    }

    @Override
    public DirectorySnapshot fetchSnapshot(TenantDirectoryConfig config) {
        validateConfig(config);
        long fetchedAt = clockMs.getAsLong();

        List<DepartmentInfo> departments = fetchDepartments(config);
        Set<String> departmentIdsToScan = new LinkedHashSet<String>();
        departmentIdsToScan.add(config.getRootDepartmentId());
        for (DepartmentInfo dept : departments) {
            departmentIdsToScan.add(dept.getDepartmentId());
        }

        Map<String, MemberAccumulator> membersByPrincipal = new LinkedHashMap<String, MemberAccumulator>();
        for (String deptId : departmentIdsToScan) {
            fetchUsersForDepartment(config, deptId, membersByPrincipal);
        }

        List<DirectoryMemberRecord> members = new ArrayList<DirectoryMemberRecord>(membersByPrincipal.size());
        for (MemberAccumulator acc : membersByPrincipal.values()) {
            members.add(acc.toRecord(config, fetchedAt));
        }

        return new DirectorySnapshot(
                config.getTenantId(),
                DirectoryProviderType.FEISHU,
                departments,
                members,
                fetchedAt);
    }

    private List<DepartmentInfo> fetchDepartments(TenantDirectoryConfig config) {
        Map<String, DepartmentInfo> byId = new LinkedHashMap<String, DepartmentInfo>();
        String pageToken = null;
        int pageCount = 0;

        while (true) {
            pageCount++;
            if (pageCount > config.getMaxPages()) {
                throw new DirectorySyncException(
                        DirectorySyncException.ERROR_PAGE_LIMIT_EXCEEDED,
                        config.getTenantId(),
                        0,
                        "feishu department pagination exceeded maxPages=" + config.getMaxPages());
            }
            final String currentCursor = pageToken;
            JsonNode root = executeWithTokenRetry(config, new AuthorizedRequest() {
                @Override
                public JsonNode run(String accessToken) {
                    HttpUrl.Builder url = requireBaseUrl(config)
                            .addPathSegments("open-apis/contact/v3/departments")
                            .addPathSegment(config.getRootDepartmentId())
                            .addPathSegment("children")
                            .addQueryParameter("department_id_type", "open_department_id")
                            .addQueryParameter("fetch_child", "true")
                            .addQueryParameter("page_size", String.valueOf(PAGE_SIZE));
                    if (currentCursor != null) {
                        url.addQueryParameter("page_token", currentCursor);
                    }
                    return transport.getJson(config, url.build(), bearerHeaders(accessToken), RATE_LIMIT_CHECKER);
                }
            });

            JsonNode data = root.path("data");
            JsonNode items = data.path("items");
            if (items.isArray()) {
                for (JsonNode item : items) {
                    String deptId = firstText(item, "open_department_id", "department_id");
                    if (deptId == null) {
                        continue;
                    }
                    String parentId = textOrNull(item, "parent_department_id");
                    String name = textOrNull(item, "name");
                    DepartmentInfo.Builder builder = DepartmentInfo.builder()
                            .tenantId(config.getTenantId())
                            .departmentId(deptId)
                            .name(name)
                            .parentDepartmentId(parentId)
                            .attribute("provider", DirectoryProviderType.FEISHU.getId());
                    String rawDepartmentId = textOrNull(item, "department_id");
                    if (rawDepartmentId != null) {
                        builder.attribute("raw_department_id", rawDepartmentId);
                    }
                    byId.put(deptId, builder.build());
                }
            }

            boolean hasMore = data.path("has_more").asBoolean(false);
            String nextToken = textOrNull(data, "page_token");
            if (!hasMore || nextToken == null || nextToken.equals(pageToken)) {
                break;
            }
            pageToken = nextToken;
        }
        return new ArrayList<DepartmentInfo>(byId.values());
    }

    private void fetchUsersForDepartment(final TenantDirectoryConfig config,
                                         final String departmentId,
                                         Map<String, MemberAccumulator> membersByPrincipal) {
        String pageToken = null;
        int pageCount = 0;

        while (true) {
            pageCount++;
            if (pageCount > config.getMaxPages()) {
                throw new DirectorySyncException(
                        DirectorySyncException.ERROR_PAGE_LIMIT_EXCEEDED,
                        config.getTenantId(),
                        0,
                        "feishu user pagination exceeded maxPages=" + config.getMaxPages()
                                + " for department '" + departmentId + "'");
            }
            final String currentCursor = pageToken;
            JsonNode root = executeWithTokenRetry(config, new AuthorizedRequest() {
                @Override
                public JsonNode run(String accessToken) {
                    HttpUrl.Builder url = requireBaseUrl(config)
                            .addPathSegments("open-apis/contact/v3/users/find_by_department")
                            .addQueryParameter("department_id", departmentId)
                            .addQueryParameter("department_id_type", "open_department_id")
                            .addQueryParameter("user_id_type", "open_id")
                            .addQueryParameter("page_size", String.valueOf(PAGE_SIZE));
                    if (currentCursor != null) {
                        url.addQueryParameter("page_token", currentCursor);
                    }
                    return transport.getJson(config, url.build(), bearerHeaders(accessToken), RATE_LIMIT_CHECKER);
                }
            });

            JsonNode data = root.path("data");
            JsonNode items = data.path("items");
            if (items.isArray()) {
                for (JsonNode item : items) {
                    collectUser(config, departmentId, item, membersByPrincipal);
                }
            }

            boolean hasMore = data.path("has_more").asBoolean(false);
            String nextToken = textOrNull(data, "page_token");
            if (!hasMore || nextToken == null || nextToken.equals(pageToken)) {
                break;
            }
            pageToken = nextToken;
        }
    }

    private void collectUser(TenantDirectoryConfig config,
                             String queriedDepartmentId,
                             JsonNode item,
                             Map<String, MemberAccumulator> membersByPrincipal) {
        String openId = textOrNull(item, "open_id");
        String unionId = textOrNull(item, "union_id");
        String userId = textOrNull(item, "user_id");

        String principalId;
        String externalIdType;
        if (openId != null) {
            principalId = openId;
            externalIdType = "open_id";
        } else if (unionId != null) {
            principalId = unionId;
            externalIdType = "union_id";
        } else if (userId != null) {
            principalId = userId;
            externalIdType = "user_id";
        } else {
            return;
        }

        MemberAccumulator acc = membersByPrincipal.get(principalId);
        if (acc == null) {
            acc = new MemberAccumulator(principalId, externalIdType, principalId);
            membersByPrincipal.put(principalId, acc);
        }

        String name = textOrNull(item, "name");
        if (name != null) {
            acc.displayName = name;
        }
        if (config.isIncludeOptionalEmail()) {
            String email = firstText(item, "enterprise_email", "email");
            if (email != null) {
                acc.email = email;
            }
        }
        if (unionId != null) {
            acc.attributes.put("union_id", unionId);
        }
        if (openId != null) {
            acc.attributes.put("open_id", openId);
        }

        JsonNode deptIdsNode = item.path("department_ids");
        boolean addedFromPayload = false;
        if (deptIdsNode.isArray()) {
            for (JsonNode deptNode : deptIdsNode) {
                String d = deptNode == null || deptNode.isNull() ? null : trimToNull(deptNode.asText());
                if (d != null) {
                    acc.departmentIds.add(d);
                    addedFromPayload = true;
                }
            }
        }
        if (!addedFromPayload && queriedDepartmentId != null) {
            acc.departmentIds.add(queriedDepartmentId);
        }
    }

    private JsonNode executeWithTokenRetry(TenantDirectoryConfig config, AuthorizedRequest request) {
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = resolveToken(config);
            JsonNode root = request.run(token);
            int code = root.path("code").asInt(0);
            if (code == CODE_OK) {
                return root;
            }
            if (isTokenInvalid(code) && attempt == 0) {
                tokenCache.invalidate(config.getTenantId());
                continue;
            }
            String msg = textOrNull(root, "msg");
            throw new DirectorySyncException(
                    isTokenInvalid(code) ? DirectorySyncException.ERROR_AUTH_FAILED : DirectorySyncException.ERROR_API_ERROR,
                    config.getTenantId(),
                    200,
                    "feishu directory API error code=" + code + (msg == null ? "" : " msg=" + msg));
        }
        throw new DirectorySyncException(
                DirectorySyncException.ERROR_AUTH_FAILED,
                config.getTenantId(),
                200,
                "feishu access token refresh failed for tenant '" + config.getTenantId() + "'");
    }

    private String resolveToken(TenantDirectoryConfig config) {
        return tokenCache.getOrFetch(config, new TenantAccessTokenCache.TokenFetcher() {
            @Override
            public TenantAccessTokenCache.FetchedToken fetch(TenantDirectoryConfig cfg) {
                HttpUrl url = requireBaseUrl(cfg)
                        .addPathSegments("open-apis/auth/v3/tenant_access_token/internal")
                        .build();
                Map<String, Object> body = new LinkedHashMap<String, Object>();
                body.put("app_id", cfg.getAppIdOrCorpId());
                body.put("app_secret", cfg.resolveAppSecret());

                JsonNode root = transport.postJson(cfg, url, Collections.<String, String>emptyMap(),
                        body, RATE_LIMIT_CHECKER);
                int code = root.path("code").asInt(-1);
                if (code != CODE_OK) {
                    throw new DirectorySyncException(
                            DirectorySyncException.ERROR_AUTH_FAILED,
                            cfg.getTenantId(),
                            200,
                            "feishu tenant_access_token failed code=" + code
                                    + " msg=" + root.path("msg").asText("unknown"));
                }
                String token = textOrNull(root, "tenant_access_token");
                long expire = root.path("expire").asLong(7200L);
                return new TenantAccessTokenCache.FetchedToken(token, expire);
            }
        });
    }

    private static boolean isTokenInvalid(int code) {
        return code == CODE_TOKEN_INVALID_1 || code == CODE_TOKEN_INVALID_2 || code == CODE_TOKEN_INVALID_3;
    }

    private static Map<String, String> bearerHeaders(String token) {
        return Collections.singletonMap("Authorization", "Bearer " + token);
    }

    private static HttpUrl.Builder requireBaseUrl(TenantDirectoryConfig config) {
        HttpUrl parsed = HttpUrl.parse(config.getApiBaseUrl());
        if (parsed == null) {
            throw new IllegalArgumentException("invalid apiBaseUrl: " + config.getApiBaseUrl());
        }
        return parsed.newBuilder();
    }

    private static void validateConfig(TenantDirectoryConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("tenant directory config is required");
        }
        if (config.getProviderType() != DirectoryProviderType.FEISHU) {
            throw new IllegalArgumentException("expected FEISHU config, got " + config.getProviderType());
        }
    }

    private static String firstText(JsonNode node, String primary, String secondary) {
        String first = textOrNull(node, primary);
        return first != null ? first : textOrNull(node, secondary);
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return trimToNull(value.asText());
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private interface AuthorizedRequest {
        JsonNode run(String accessToken);
    }

    private static final class MemberAccumulator {
        private final String principalId;
        private final String externalIdType;
        private final String externalId;
        private final Set<String> departmentIds = new LinkedHashSet<String>();
        private final Map<String, Object> attributes = new LinkedHashMap<String, Object>();
        private String displayName;
        private String email;

        private MemberAccumulator(String principalId, String externalIdType, String externalId) {
            this.principalId = principalId;
            this.externalIdType = externalIdType;
            this.externalId = externalId;
        }

        private DirectoryMemberRecord toRecord(TenantDirectoryConfig config, long syncedAt) {
            String primaryDept = departmentIds.isEmpty() ? null : departmentIds.iterator().next();
            return DirectoryMemberRecord.builder()
                    .tenantId(config.getTenantId())
                    .principalId(principalId)
                    .displayName(displayName)
                    .email(email)
                    .departmentId(primaryDept)
                    .departmentIds(departmentIds)
                    .authProvider(DirectoryProviderType.FEISHU.getId())
                    .externalIdType(externalIdType)
                    .externalId(externalId)
                    .status(DirectoryMemberStatus.ACTIVE)
                    .syncedAtEpochMs(syncedAt)
                    .attributes(attributes)
                    .build();
        }
    }
}
