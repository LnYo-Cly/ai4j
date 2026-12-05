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
 * Strict read-only WeCom ({@code simplelist} + optional {@code user/list_id} fallback)
 * enterprise directory client.
 *
 * <p>Natively supports post-2022 WeCom privacy tightening where {@code department/simplelist}
 * and {@code user/simplelist} omit plaintext {@code name} fields: missing or blank names
 * gracefully fall back to {@code departmentId} / {@code userid} without interrupting sync.</p>
 */
public final class WeComDirectoryClient implements EnterpriseDirectoryClient {

    private static final int ERRCODE_OK = 0;
    private static final int ERRCODE_RATE_LIMITED = 45009;
    private static final int ERRCODE_TOKEN_INVALID_1 = 40014;
    private static final int ERRCODE_TOKEN_INVALID_2 = 42001;
    private static final int ERRCODE_TOKEN_INVALID_3 = 40001;
    private static final int ERRCODE_PRIVACY_1 = 48002;
    private static final int ERRCODE_PRIVACY_2 = 48009;
    private static final int ERRCODE_PRIVACY_3 = 60011;
    private static final int ERRCODE_PRIVACY_4 = 60020;
    private static final int LIST_ID_LIMIT = 1000;

    private static final DirectoryHttpTransport.RateLimitChecker RATE_LIMIT_CHECKER =
            new DirectoryHttpTransport.RateLimitChecker() {
                @Override
                public boolean isRateLimited(JsonNode root) {
                    return root != null && root.path("errcode").asInt(0) == ERRCODE_RATE_LIMITED;
                }
            };

    private final DirectoryHttpTransport transport;
    private final TenantAccessTokenCache tokenCache;
    private final LongSupplier clockMs;

    public WeComDirectoryClient(DirectoryHttpTransport transport,
                                TenantAccessTokenCache tokenCache) {
        this(transport, tokenCache, System::currentTimeMillis);
    }

    public WeComDirectoryClient(DirectoryHttpTransport transport,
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
        return DirectoryProviderType.WECOM;
    }

    @Override
    public DirectorySnapshot fetchSnapshot(TenantDirectoryConfig config) {
        validateConfig(config);
        long fetchedAt = clockMs.getAsLong();

        List<DepartmentInfo> departments = fetchDepartments(config);
        Map<String, MemberAccumulator> membersByUserId = new LinkedHashMap<String, MemberAccumulator>();

        boolean simpleListSucceeded = fetchUsersSimpleList(config, membersByUserId);
        if (!simpleListSucceeded && config.isWeComUseListIdFallback()) {
            fetchUsersListIdFallback(config, membersByUserId);
        }

        List<DirectoryMemberRecord> members = new ArrayList<DirectoryMemberRecord>(membersByUserId.size());
        for (MemberAccumulator acc : membersByUserId.values()) {
            members.add(acc.toRecord(config, fetchedAt));
        }

        return new DirectorySnapshot(
                config.getTenantId(),
                DirectoryProviderType.WECOM,
                departments,
                members,
                fetchedAt);
    }

    private List<DepartmentInfo> fetchDepartments(final TenantDirectoryConfig config) {
        JsonNode root = executeWithTokenRetry(config, false, new AuthorizedRequest() {
            @Override
            public JsonNode run(String accessToken) {
                HttpUrl.Builder url = requireBaseUrl(config)
                        .addPathSegments("cgi-bin/department/simplelist")
                        .addQueryParameter("access_token", accessToken);
                if (config.getRootDepartmentId() != null) {
                    url.addQueryParameter("id", config.getRootDepartmentId());
                }
                return transport.getJson(config, url.build(), Collections.<String, String>emptyMap(), RATE_LIMIT_CHECKER);
            }
        });

        JsonNode list = root.has("department_id") ? root.path("department_id") : root.path("department");
        Map<String, DepartmentInfo> byId = new LinkedHashMap<String, DepartmentInfo>();
        if (list.isArray()) {
            for (JsonNode item : list) {
                String deptId = textOrNull(item, "id");
                if (deptId == null) {
                    continue;
                }
                String parentId = textOrNull(item, "parentid");
                if ("0".equals(parentId)) {
                    parentId = null;
                }
                // Post-2022 WeCom privacy tightening: name may be omitted or blank; DepartmentInfo falls back to id.
                String name = textOrNull(item, "name");
                DepartmentInfo.Builder builder = DepartmentInfo.builder()
                        .tenantId(config.getTenantId())
                        .departmentId(deptId)
                        .name(name)
                        .parentDepartmentId(parentId)
                        .attribute("provider", DirectoryProviderType.WECOM.getId());
                if (name == null) {
                    builder.attribute("name_degraded", Boolean.TRUE);
                }
                byId.put(deptId, builder.build());
            }
        }
        return new ArrayList<DepartmentInfo>(byId.values());
    }

    private boolean fetchUsersSimpleList(final TenantDirectoryConfig config,
                                         Map<String, MemberAccumulator> membersByUserId) {
        JsonNode root = executeWithTokenRetry(config, config.isWeComUseListIdFallback(), new AuthorizedRequest() {
            @Override
            public JsonNode run(String accessToken) {
                HttpUrl url = requireBaseUrl(config)
                        .addPathSegments("cgi-bin/user/simplelist")
                        .addQueryParameter("access_token", accessToken)
                        .addQueryParameter("department_id", config.getRootDepartmentId())
                        .addQueryParameter("fetch_child", "1")
                        .build();
                return transport.getJson(config, url, Collections.<String, String>emptyMap(), RATE_LIMIT_CHECKER);
            }
        });

        int errcode = root.path("errcode").asInt(0);
        if (errcode != ERRCODE_OK) {
            return false;
        }
        JsonNode userList = root.path("userlist");
        if (userList.isArray()) {
            for (JsonNode item : userList) {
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
                } else {
                    acc.nameDegraded = true;
                }
                JsonNode deptArray = item.path("department");
                if (deptArray.isArray()) {
                    for (JsonNode d : deptArray) {
                        if (d != null && !d.isNull()) {
                            String deptId = trimToNull(d.asText());
                            if (deptId != null) {
                                acc.departmentIds.add(deptId);
                            }
                        }
                    }
                }
            }
        }
        return true;
    }

    private void fetchUsersListIdFallback(final TenantDirectoryConfig config,
                                          Map<String, MemberAccumulator> membersByUserId) {
        String cursor = null;
        int pageCount = 0;
        while (true) {
            pageCount++;
            if (pageCount > config.getMaxPages()) {
                throw new DirectorySyncException(
                        DirectorySyncException.ERROR_PAGE_LIMIT_EXCEEDED,
                        config.getTenantId(),
                        0,
                        "wecom user/list_id pagination exceeded maxPages=" + config.getMaxPages());
            }
            final String currentCursor = cursor;
            JsonNode root = executeWithTokenRetry(config, false, new AuthorizedRequest() {
                @Override
                public JsonNode run(String accessToken) {
                    HttpUrl url = requireBaseUrl(config)
                            .addPathSegments("cgi-bin/user/list_id")
                            .addQueryParameter("access_token", accessToken)
                            .build();
                    Map<String, Object> body = new LinkedHashMap<String, Object>();
                    body.put("limit", Integer.valueOf(LIST_ID_LIMIT));
                    if (currentCursor != null) {
                        body.put("cursor", currentCursor);
                    }
                    return transport.postJson(config, url, Collections.<String, String>emptyMap(), body, RATE_LIMIT_CHECKER);
                }
            });

            JsonNode deptUsers = root.path("dept_user");
            if (deptUsers.isArray()) {
                for (JsonNode item : deptUsers) {
                    String userId = textOrNull(item, "userid");
                    if (userId == null) {
                        continue;
                    }
                    MemberAccumulator acc = membersByUserId.get(userId);
                    if (acc == null) {
                        acc = new MemberAccumulator(userId);
                        membersByUserId.put(userId, acc);
                    }
                    acc.nameDegraded = true;
                    String deptId = textOrNull(item, "department");
                    if (deptId != null) {
                        acc.departmentIds.add(deptId);
                    }
                }
            }

            String nextCursor = textOrNull(root, "next_cursor");
            if (nextCursor == null || nextCursor.equals(cursor)) {
                break;
            }
            cursor = nextCursor;
        }
    }

    private JsonNode executeWithTokenRetry(TenantDirectoryConfig config,
                                           boolean allowPrivacyFallback,
                                           AuthorizedRequest request) {
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = resolveToken(config);
            JsonNode root = request.run(token);
            int errcode = root.path("errcode").asInt(0);
            if (errcode == ERRCODE_OK) {
                return root;
            }
            if (allowPrivacyFallback && isPrivacyRestricted(errcode)) {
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
                    "wecom directory API error errcode=" + errcode
                            + " errmsg=" + root.path("errmsg").asText("unknown"));
        }
        throw new DirectorySyncException(
                DirectorySyncException.ERROR_AUTH_FAILED,
                config.getTenantId(),
                200,
                "wecom access token refresh failed for tenant '" + config.getTenantId() + "'");
    }

    private String resolveToken(TenantDirectoryConfig config) {
        return tokenCache.getOrFetch(config, new TenantAccessTokenCache.TokenFetcher() {
            @Override
            public TenantAccessTokenCache.FetchedToken fetch(TenantDirectoryConfig cfg) {
                HttpUrl url = requireBaseUrl(cfg)
                        .addPathSegments("cgi-bin/gettoken")
                        .addQueryParameter("corpid", cfg.getAppIdOrCorpId())
                        .addQueryParameter("corpsecret", cfg.resolveAppSecret())
                        .build();
                JsonNode root = transport.getJson(cfg, url, Collections.<String, String>emptyMap(), RATE_LIMIT_CHECKER);
                int errcode = root.path("errcode").asInt(-1);
                if (errcode != ERRCODE_OK) {
                    throw new DirectorySyncException(
                            DirectorySyncException.ERROR_AUTH_FAILED,
                            cfg.getTenantId(),
                            200,
                            "wecom gettoken failed errcode=" + errcode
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

    private static boolean isPrivacyRestricted(int errcode) {
        return errcode == ERRCODE_PRIVACY_1
                || errcode == ERRCODE_PRIVACY_2
                || errcode == ERRCODE_PRIVACY_3
                || errcode == ERRCODE_PRIVACY_4;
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
        if (config.getProviderType() != DirectoryProviderType.WECOM) {
            throw new IllegalArgumentException("expected WECOM config, got " + config.getProviderType());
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
        private boolean nameDegraded;

        private MemberAccumulator(String userId) {
            this.userId = userId;
        }

        private DirectoryMemberRecord toRecord(TenantDirectoryConfig config, long syncedAt) {
            String primaryDept = departmentIds.isEmpty() ? null : departmentIds.iterator().next();
            DirectoryMemberRecord.Builder builder = DirectoryMemberRecord.builder()
                    .tenantId(config.getTenantId())
                    .principalId(userId)
                    .displayName(displayName)
                    .departmentId(primaryDept)
                    .departmentIds(departmentIds)
                    .authProvider(DirectoryProviderType.WECOM.getId())
                    .externalIdType("userid")
                    .externalId(userId)
                    .status(DirectoryMemberStatus.ACTIVE)
                    .syncedAtEpochMs(syncedAt);
            if (displayName == null || nameDegraded) {
                builder.attribute("name_degraded", Boolean.TRUE);
            }
            return builder.build();
        }
    }
}
