package io.github.lnyocly.ai4j.plugin.auth.directory;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import okhttp3.HttpUrl;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Strict read-only DingTalk ({@code topapi/v2}) enterprise directory client.
 *
 * <p>Obtains per-tenant {@code access_token} via {@code /gettoken}, traverses visible
 * sub-departments via {@code /topapi/v2/department/listsub}, and cursor-paginates
 * {@code /topapi/v2/user/listsimple} extracting minimal fields ({@code userid}, {@code name},
 * {@code dept_id_list}) only.</p>
 */
public final class DingTalkDirectoryClient implements EnterpriseDirectoryClient {

    private static final int ERRCODE_OK = 0;
    private static final int ERRCODE_RATE_LIMITED = 88;
    private static final int ERRCODE_TOKEN_INVALID_1 = 40014;
    private static final int ERRCODE_TOKEN_INVALID_2 = 42001;
    private static final int ERRCODE_TOKEN_INVALID_3 = 41001;
    private static final int PAGE_SIZE = 100;

    private static final DirectoryHttpTransport.RateLimitChecker RATE_LIMIT_CHECKER =
            new DirectoryHttpTransport.RateLimitChecker() {
                @Override
                public boolean isRateLimited(JsonNode root) {
                    if (root == null) {
                        return false;
                    }
                    int errcode = root.path("errcode").asInt(0);
                    if (errcode != ERRCODE_RATE_LIMITED) {
                        return false;
                    }
                    String subCode = root.path("sub_code").asText("");
                    return "90006".equals(subCode) || "90018".equals(subCode) || "90002".equals(subCode);
                }
            };

    private final DirectoryHttpTransport transport;
    private final TenantAccessTokenCache tokenCache;
    private final LongSupplier clockMs;

    public DingTalkDirectoryClient(DirectoryHttpTransport transport,
                                   TenantAccessTokenCache tokenCache) {
        this(transport, tokenCache, System::currentTimeMillis);
    }

    public DingTalkDirectoryClient(DirectoryHttpTransport transport,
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
        return DirectoryProviderType.DINGTALK;
    }

    @Override
    public DirectorySnapshot fetchSnapshot(TenantDirectoryConfig config) {
        validateConfig(config);
        long fetchedAt = clockMs.getAsLong();

        long rootDeptId = parseDeptId(config.getRootDepartmentId(), config.getTenantId());
        Map<String, DepartmentInfo> departmentsById = new LinkedHashMap<String, DepartmentInfo>();
        Queue<Long> queue = new ArrayDeque<Long>();
        Set<Long> visited = new LinkedHashSet<Long>();

        queue.add(Long.valueOf(rootDeptId));
        visited.add(Long.valueOf(rootDeptId));

        int deptCalls = 0;
        while (!queue.isEmpty()) {
            final long parentId = queue.poll().longValue();
            deptCalls++;
            if (deptCalls > config.getMaxPages()) {
                throw new DirectorySyncException(
                        DirectorySyncException.ERROR_PAGE_LIMIT_EXCEEDED,
                        config.getTenantId(),
                        0,
                        "dingtalk department traversal exceeded maxPages=" + config.getMaxPages());
            }

            JsonNode root = executeWithTokenRetry(config, new AuthorizedRequest() {
                @Override
                public JsonNode run(String accessToken) {
                    HttpUrl url = requireBaseUrl(config)
                            .addPathSegments("topapi/v2/department/listsub")
                            .addQueryParameter("access_token", accessToken)
                            .build();
                    Map<String, Object> body = Collections.<String, Object>singletonMap("dept_id", Long.valueOf(parentId));
                    return transport.postJson(config, url, Collections.<String, String>emptyMap(), body, RATE_LIMIT_CHECKER);
                }
            });

            JsonNode result = root.path("result");
            if (result.isArray()) {
                for (JsonNode item : result) {
                    if (!item.has("dept_id") || item.path("dept_id").isNull()) {
                        continue;
                    }
                    long childId = item.path("dept_id").asLong(-1L);
                    if (childId < 0L) {
                        continue;
                    }
                    String childIdStr = String.valueOf(childId);
                    String parentIdStr = item.has("parent_id") && !item.path("parent_id").isNull()
                            ? item.path("parent_id").asText()
                            : String.valueOf(parentId);
                    String name = textOrNull(item, "name");
                    departmentsById.put(childIdStr, DepartmentInfo.builder()
                            .tenantId(config.getTenantId())
                            .departmentId(childIdStr)
                            .name(name)
                            .parentDepartmentId(parentIdStr)
                            .attribute("provider", DirectoryProviderType.DINGTALK.getId())
                            .build());
                    if (visited.add(Long.valueOf(childId))) {
                        queue.add(Long.valueOf(childId));
                    }
                }
            }
        }

        Map<String, MemberAccumulator> membersByUserId = new LinkedHashMap<String, MemberAccumulator>();
        for (Long deptId : visited) {
            fetchUsersForDepartment(config, deptId.longValue(), membersByUserId);
        }

        List<DirectoryMemberRecord> members = new ArrayList<DirectoryMemberRecord>(membersByUserId.size());
        for (MemberAccumulator acc : membersByUserId.values()) {
            members.add(acc.toRecord(config, fetchedAt));
        }

        return new DirectorySnapshot(
                config.getTenantId(),
                DirectoryProviderType.DINGTALK,
                new ArrayList<DepartmentInfo>(departmentsById.values()),
                members,
                fetchedAt);
    }

    private void fetchUsersForDepartment(final TenantDirectoryConfig config,
                                         final long deptId,
                                         Map<String, MemberAccumulator> membersByUserId) {
        long cursor = 0L;
        int pageCount = 0;

        while (true) {
            pageCount++;
            if (pageCount > config.getMaxPages()) {
                throw new DirectorySyncException(
                        DirectorySyncException.ERROR_PAGE_LIMIT_EXCEEDED,
                        config.getTenantId(),
                        0,
                        "dingtalk user pagination exceeded maxPages=" + config.getMaxPages()
                                + " for dept_id=" + deptId);
            }
            final long currentCursor = cursor;
            JsonNode root = executeWithTokenRetry(config, new AuthorizedRequest() {
                @Override
                public JsonNode run(String accessToken) {
                    HttpUrl url = requireBaseUrl(config)
                            .addPathSegments("topapi/v2/user/listsimple")
                            .addQueryParameter("access_token", accessToken)
                            .build();
                    Map<String, Object> body = new LinkedHashMap<String, Object>();
                    body.put("dept_id", Long.valueOf(deptId));
                    body.put("cursor", Long.valueOf(currentCursor));
                    body.put("size", Integer.valueOf(PAGE_SIZE));
                    return transport.postJson(config, url, Collections.<String, String>emptyMap(), body, RATE_LIMIT_CHECKER);
                }
            });

            JsonNode result = root.path("result");
            JsonNode list = result.path("list");
            if (list.isArray()) {
                for (JsonNode item : list) {
                    String userId = textOrNull(item, "userid");
                    if (userId == null) {
                        continue;
                    }
                    MemberAccumulator acc = membersByUserId.get(userId);
                    if (acc == null) {
                        acc = new MemberAccumulator(userId);
                        membersByUserId.put(userId, acc);
                    }
                    String name = textOrNull(item, "name");
                    if (name != null) {
                        acc.displayName = name;
                    }
                    JsonNode deptList = item.path("dept_id_list");
                    boolean added = false;
                    if (deptList.isArray()) {
                        for (JsonNode dNode : deptList) {
                            if (dNode != null && !dNode.isNull()) {
                                String dText = trimToNull(dNode.asText());
                                if (dText != null) {
                                    acc.departmentIds.add(dText);
                                    added = true;
                                }
                            }
                        }
                    }
                    if (!added) {
                        acc.departmentIds.add(String.valueOf(deptId));
                    }
                }
            }

            boolean hasMore = result.path("has_more").asBoolean(false);
            long nextCursor = result.path("next_cursor").asLong(-1L);
            if (!hasMore || nextCursor < 0L || nextCursor == cursor) {
                break;
            }
            cursor = nextCursor;
        }
    }

    private JsonNode executeWithTokenRetry(TenantDirectoryConfig config, AuthorizedRequest request) {
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = resolveToken(config);
            JsonNode root = request.run(token);
            int errcode = root.path("errcode").asInt(0);
            if (errcode == ERRCODE_OK) {
                return root;
            }
            if (isTokenInvalid(errcode) && attempt == 0) {
                tokenCache.invalidate(config.getTenantId());
                continue;
            }
            throw new DirectorySyncException(
                    isTokenInvalid(errcode) ? DirectorySyncException.ERROR_AUTH_FAILED : DirectorySyncException.ERROR_API_ERROR,
                    config.getTenantId(),
                    200,
                    "dingtalk directory API error errcode=" + errcode
                            + " errmsg=" + root.path("errmsg").asText("unknown"));
        }
        throw new DirectorySyncException(
                DirectorySyncException.ERROR_AUTH_FAILED,
                config.getTenantId(),
                200,
                "dingtalk access token refresh failed for tenant '" + config.getTenantId() + "'");
    }

    private String resolveToken(TenantDirectoryConfig config) {
        return tokenCache.getOrFetch(config, new TenantAccessTokenCache.TokenFetcher() {
            @Override
            public TenantAccessTokenCache.FetchedToken fetch(TenantDirectoryConfig cfg) {
                HttpUrl url = requireBaseUrl(cfg)
                        .addPathSegment("gettoken")
                        .addQueryParameter("appkey", cfg.getAppIdOrCorpId())
                        .addQueryParameter("appsecret", cfg.resolveAppSecret())
                        .build();
                JsonNode root = transport.getJson(cfg, url, Collections.<String, String>emptyMap(), RATE_LIMIT_CHECKER);
                int errcode = root.path("errcode").asInt(-1);
                if (errcode != ERRCODE_OK) {
                    throw new DirectorySyncException(
                            DirectorySyncException.ERROR_AUTH_FAILED,
                            cfg.getTenantId(),
                            200,
                            "dingtalk gettoken failed errcode=" + errcode
                                    + " errmsg=" + root.path("errmsg").asText("unknown"));
                }
                String token = textOrNull(root, "access_token");
                long expiresIn = root.path("expires_in").asLong(7200L);
                return new TenantAccessTokenCache.FetchedToken(token, expiresIn);
            }
        });
    }

    private static boolean isTokenInvalid(int errcode) {
        return errcode == ERRCODE_TOKEN_INVALID_1
                || errcode == ERRCODE_TOKEN_INVALID_2
                || errcode == ERRCODE_TOKEN_INVALID_3;
    }

    private static long parseDeptId(String raw, String tenantId) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException error) {
            throw new DirectorySyncException(
                    DirectorySyncException.ERROR_API_ERROR,
                    tenantId,
                    0,
                    "dingtalk rootDepartmentId must be numeric: " + raw,
                    error);
        }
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
        if (config.getProviderType() != DirectoryProviderType.DINGTALK) {
            throw new IllegalArgumentException("expected DINGTALK config, got " + config.getProviderType());
        }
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
        private final String userId;
        private final Set<String> departmentIds = new LinkedHashSet<String>();
        private String displayName;

        private MemberAccumulator(String userId) {
            this.userId = userId;
        }

        private DirectoryMemberRecord toRecord(TenantDirectoryConfig config, long syncedAt) {
            String primaryDept = departmentIds.isEmpty() ? null : departmentIds.iterator().next();
            return DirectoryMemberRecord.builder()
                    .tenantId(config.getTenantId())
                    .principalId(userId)
                    .displayName(displayName)
                    .departmentId(primaryDept)
                    .departmentIds(departmentIds)
                    .authProvider(DirectoryProviderType.DINGTALK.getId())
                    .externalIdType("userid")
                    .externalId(userId)
                    .status(DirectoryMemberStatus.ACTIVE)
                    .syncedAtEpochMs(syncedAt)
                    .build();
        }
    }
}
