package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.TenantContext;

import javax.sql.DataSource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Storage factory and pure document/catalog utilities extracted from
 * {@link HarnessControlPlaneService} to keep the legacy service under its line-count ratchet.
 */
final class HarnessControlPlaneStoreSupport {

    private HarnessControlPlaneStoreSupport() {
    }

    static String deriveHarnessId(String scopeKey) {
        return LocalSqliteStoreBootstrap.deriveWorkspaceId(scopeKey);
    }

    static LocalSqliteStoreBootstrap.BootstrapResult resolveBootstrap(Path storeDir,
                                                                      String scopeKey,
                                                                      HarnessStore customStore) {
        return LocalSqliteStoreBootstrap.openLocalStore(storeDir, scopeKey, customStore);
    }

    static HarnessStore resolveStore(Path storeDir, String scopeKey, HarnessStore customStore) {
        return resolveBootstrap(storeDir, scopeKey, customStore).harnessStore();
    }

    static JdbcHarnessStore createJdbcStore(Path workspacePath, DataSource dataSource, String tenantId) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource must not be null");
        }
        Path normalized = workspacePath.toAbsolutePath().normalize();
        String scope = normalized.toString().replace('\\', '/');
        String harnessId = deriveHarnessId(scope);
        String effectiveTenant = TenantContext.normalizeTenantId(
                (tenantId == null || tenantId.trim().isEmpty()) ? TenantContext.DEFAULT_TENANT_ID : tenantId.trim());
        return JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .tenantId(effectiveTenant)
                .harnessId(harnessId)
                .requireTenantContext(false)
                .autoInitializeSchema(true)
                .build();
    }

    static boolean isSupportedDocFile(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        return lower.endsWith(".md")
                || lower.endsWith(".markdown")
                || lower.endsWith(".html")
                || lower.endsWith(".htm")
                || lower.endsWith(".json")
                || lower.endsWith(".yaml")
                || lower.endsWith(".yml")
                || lower.endsWith(".txt")
                || lower.endsWith(".log")
                || lower.endsWith(".csv")
                || lower.endsWith(".xml");
    }

    static String detectDocKind(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "html";
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "markdown";
        if (lower.endsWith(".json")) return "json";
        if (lower.endsWith(".yaml") || lower.endsWith(".yml") || lower.endsWith(".xml")) return "code";
        return "text";
    }

    static int docSortRank(String relPath) {
        String lower = relPath.toLowerCase(Locale.ROOT);
        if (lower.startsWith("artifacts/")) {
            return lower.endsWith(".html") || lower.endsWith(".htm") ? 10 : 12;
        }
        if (lower.startsWith("executions/")) return 20;
        if (lower.contains("/")) return 25;
        if ("closeout.md".equals(lower)) return 30;
        if ("review.md".equals(lower)) return 32;
        if ("task_plan.md".equals(lower)) return 34;
        if ("progress.md".equals(lower)) return 36;
        if ("facts.md".equals(lower)) return 38;
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return 28;
        return 50;
    }

    static byte[] readPrefixBytes(Path file, int maxBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(maxBytes, 4096));
        byte[] buf = new byte[4096];
        int remaining = maxBytes;
        try (InputStream in = Files.newInputStream(file)) {
            while (remaining > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, remaining));
                if (n < 0) break;
                if (n > 0) {
                    baos.write(buf, 0, n);
                    remaining -= n;
                }
            }
        }
        return baos.toByteArray();
    }

    static List<Map<String, Object>> buildBuiltinVerticalCatalog(List<String> defaultVerticals) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (String v : defaultVerticals) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", v);
            item.put("title", v);
            item.put("version", "1.0.0");
            item.put("layer", "builtin");
            item.put("isDefault", Boolean.valueOf("coding".equals(v)));
            item.put("valid", Boolean.TRUE);
            list.add(item);
        }
        return list;
    }
}
