package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.docsync.DocSyncGuard;
import io.github.lnyocly.ai4j.harness.docsync.DocSyncModels;
import io.github.lnyocly.ai4j.harness.docsync.DocSyncRecord;
import io.github.lnyocly.ai4j.harness.docsync.DocSyncService;
import io.github.lnyocly.ai4j.harness.docsync.PublicLedgerSyncService;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Native Harness HTTP routes for bidirectional Markdown derived-document sync
 * ({@code /harness/docsync/*}) and open-source public ledger export/import
 * ({@code /harness/public-ledger/*}).
 */
final class DaemonDocSyncRoutes {

    static final String PATH_DOCSYNC_STATUS = "/harness/docsync/status";
    static final String PATH_DOCSYNC_MATERIALIZE = "/harness/docsync/materialize";
    static final String PATH_DOCSYNC_SYNC = "/harness/docsync/sync";
    static final String PATH_DOCSYNC_CONFLICTS = "/harness/docsync/conflicts";
    static final String PATH_DOCSYNC_CONFLICTS_RESOLVE = "/harness/docsync/conflicts/resolve";
    static final String PATH_PUBLIC_LEDGER_EXPORT = "/harness/public-ledger/export";
    static final String PATH_PUBLIC_LEDGER_IMPORT = "/harness/public-ledger/import";

    private DaemonDocSyncRoutes() {
    }

    static boolean matches(String path) {
        return PATH_DOCSYNC_STATUS.equals(path)
                || PATH_DOCSYNC_MATERIALIZE.equals(path)
                || PATH_DOCSYNC_SYNC.equals(path)
                || PATH_DOCSYNC_CONFLICTS.equals(path)
                || PATH_DOCSYNC_CONFLICTS_RESOLVE.equals(path)
                || PATH_PUBLIC_LEDGER_EXPORT.equals(path)
                || PATH_PUBLIC_LEDGER_IMPORT.equals(path);
    }

    static DaemonNativeHaRoutes.Response handleHttp(String method,
                                                    String path,
                                                    Map<String, String> query,
                                                    ObjectNode body,
                                                    DaemonAuthContext authCtx,
                                                    HarnessControlPlaneService controlPlane) throws IOException {
        if (controlPlane == null || controlPlane.getGateway() == null) {
            return DaemonNativeHaRoutes.error(503, "Service Unavailable",
                    "CONTROL_PLANE_UNAVAILABLE", "Control plane not initialized");
        }
        HarnessCommandGateway gateway = controlPlane.getGateway();
        Path wsRoot = controlPlane.getWorkspacePath();
        DocSyncGuard guard = DaemonNativeHaRoutes.docSyncGuardForWorkspace(wsRoot);
        Path defaultDocsDir = wsRoot.resolve(".ai4j").resolve("docsync");
        Path defaultPublicDir = wsRoot.resolve(".harness-public");

        if (PATH_DOCSYNC_STATUS.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            String scope = DaemonNativeHaRoutes.firstNonBlank(
                    DaemonNativeHaRoutes.queryParam(query, "scope"),
                    DaemonNativeHaRoutes.queryParam(query, "scopeKey"));
            Path docsDir = DaemonNativeHaRoutes.resolveConfinedPath(
                    wsRoot, DaemonNativeHaRoutes.queryParam(query, "docsDir"), defaultDocsDir, "docsDir");
            DocSyncModels.DocStatusReport report = new DocSyncService(gateway, guard).docStatus(docsDir, scope);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("report", HarnessJson.convert(report, Object.class));
            out.put("enabled", Boolean.TRUE);
            out.put("docsDir", docsDir.toAbsolutePath().normalize().toString());
            out.put("pausedByGitLock", Boolean.valueOf(report.isGitLocked()));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_DOCSYNC_MATERIALIZE.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            DaemonNativeHaRoutes.requireOwner(authCtx, path);
            String scope = DaemonNativeHaRoutes.firstNonBlank(
                    DaemonNativeHaRoutes.optStr(body, "scope"),
                    DaemonNativeHaRoutes.optStr(body, "scopeKey"));
            Path docsDir = DaemonNativeHaRoutes.resolveConfinedPath(
                    wsRoot, DaemonNativeHaRoutes.optStr(body, "docsDir"), defaultDocsDir, "docsDir");
            DocSyncModels.DocMaterializeResult result = new DocSyncService(gateway, guard)
                    .docMaterialize(docsDir, scope, authCtx.getActor());
            controlPlane.notifyExternalStateChanged();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("result", HarnessJson.convert(result, Object.class));
            out.put("docsDir", docsDir.toAbsolutePath().normalize().toString());
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_DOCSYNC_SYNC.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            DaemonNativeHaRoutes.requireOwner(authCtx, path);
            String scope = DaemonNativeHaRoutes.firstNonBlank(
                    DaemonNativeHaRoutes.optStr(body, "scope"),
                    DaemonNativeHaRoutes.optStr(body, "scopeKey"));
            Path docsDir = DaemonNativeHaRoutes.resolveConfinedPath(
                    wsRoot, DaemonNativeHaRoutes.optStr(body, "docsDir"), defaultDocsDir, "docsDir");
            boolean dryRun = body != null && body.has("dryRun") && !body.get("dryRun").isNull()
                    && body.get("dryRun").asBoolean(false);
            DocSyncService docSync = new DocSyncService(gateway, guard);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("dryRun", Boolean.valueOf(dryRun));
            out.put("docsDir", docsDir.toAbsolutePath().normalize().toString());
            if (dryRun) {
                DocSyncModels.DocSyncPlan plan = docSync.docSyncDryRun(docsDir, scope);
                out.put("plan", HarnessJson.convert(plan, Object.class));
            } else {
                DocSyncModels.DocSyncResult result = docSync.docSyncSubmit(docsDir, scope, authCtx.getActor());
                controlPlane.notifyExternalStateChanged();
                out.put("result", HarnessJson.convert(result, Object.class));
            }
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_DOCSYNC_CONFLICTS.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            String scope = DaemonNativeHaRoutes.firstNonBlank(
                    DaemonNativeHaRoutes.queryParam(query, "scope"),
                    DaemonNativeHaRoutes.queryParam(query, "scopeKey"));
            List<DocSyncRecord> all = new DocSyncService(gateway, guard).listDocSyncRecords(scope);
            List<DocSyncRecord> conflicts = new ArrayList<DocSyncRecord>();
            for (DocSyncRecord rec : all) {
                if (rec != null && (rec.getStatus() == DocSyncRecord.Status.CONFLICT
                        || rec.getStatus() == DocSyncRecord.Status.FRONTMATTER_VIOLATION)) {
                    conflicts.add(rec);
                }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("conflicts", HarnessJson.convert(conflicts, Object.class));
            out.put("count", Integer.valueOf(conflicts.size()));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_DOCSYNC_CONFLICTS_RESOLVE.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            DaemonNativeHaRoutes.requireHumanSovereignOwner(authCtx, path);
            if (body == null) {
                throw new IllegalArgumentException("JSON body with docId and strategy is required");
            }
            String docId = DaemonNativeHaRoutes.optStr(body, "docId");
            if (docId == null) {
                throw new IllegalArgumentException("docId is required");
            }
            String rawStrategy = DaemonNativeHaRoutes.optStr(body, "strategy");
            if (rawStrategy == null) {
                throw new IllegalArgumentException("strategy is required (resolve | discard_local | overwrite_center)");
            }
            Path docsDir = DaemonNativeHaRoutes.resolveConfinedPath(
                    wsRoot, DaemonNativeHaRoutes.optStr(body, "docsDir"), defaultDocsDir, "docsDir");
            String normStrategy = rawStrategy.toLowerCase(Locale.ROOT).replace('-', '_');
            DocSyncService docSync = new DocSyncService(gateway, guard);
            DocSyncModels.DocConflictResolutionResult result;
            if ("resolve".equals(normStrategy) || "resolve_merged".equals(normStrategy)) {
                String resolvedBody = DaemonNativeHaRoutes.optRawStr(body, "resolvedBody");
                if (resolvedBody == null) {
                    resolvedBody = DaemonNativeHaRoutes.optRawStr(body, "resolvedBodyMarkdown");
                }
                if (resolvedBody == null) {
                    throw new IllegalArgumentException("resolvedBody is required when strategy is 'resolve'");
                }
                result = docSync.docConflictResolve(docsDir, docId, resolvedBody, authCtx.getActor());
            } else if ("discard_local".equals(normStrategy)) {
                result = docSync.docConflictDiscardLocal(docsDir, docId, authCtx.getActor());
            } else if ("overwrite_center".equals(normStrategy)) {
                result = docSync.docConflictOverwriteCenter(docsDir, docId, authCtx.getActor());
            } else {
                throw new IllegalArgumentException(
                        "Unsupported conflict resolution strategy: " + rawStrategy
                                + " (expected resolve, discard_local, or overwrite_center)");
            }
            controlPlane.notifyExternalStateChanged();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("result", HarnessJson.convert(result, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_PUBLIC_LEDGER_EXPORT.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            DaemonNativeHaRoutes.requireOwner(authCtx, path);
            String scope = DaemonNativeHaRoutes.firstNonBlank(
                    DaemonNativeHaRoutes.optStr(body, "scope"),
                    DaemonNativeHaRoutes.optStr(body, "scopeKey"));
            Path publicDir = DaemonNativeHaRoutes.resolveConfinedPath(
                    wsRoot, DaemonNativeHaRoutes.optStr(body, "publicDir"), defaultPublicDir, "publicDir");
            PublicLedgerSyncService.PublicSyncMode mode = parsePublicSyncMode(
                    DaemonNativeHaRoutes.optStr(body, "mode"));
            PublicLedgerSyncService.PublicExportResult result = new PublicLedgerSyncService(gateway, guard)
                    .exportToPublicDir(publicDir, scope, mode);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("result", HarnessJson.convert(result, Object.class));
            out.put("publicDir", publicDir.toAbsolutePath().normalize().toString());
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_PUBLIC_LEDGER_IMPORT.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            DaemonNativeHaRoutes.requireOwner(authCtx, path);
            String targetScope = DaemonNativeHaRoutes.firstNonBlank(
                    DaemonNativeHaRoutes.optStr(body, "scope"),
                    DaemonNativeHaRoutes.optStr(body, "scopeKey"),
                    controlPlane.getScopeKey());
            Path publicDir = DaemonNativeHaRoutes.resolveConfinedPath(
                    wsRoot, DaemonNativeHaRoutes.optStr(body, "publicDir"), defaultPublicDir, "publicDir");
            PublicLedgerSyncService.PublicImportResult result = new PublicLedgerSyncService(gateway, guard)
                    .importIntoStore(publicDir, authCtx.getActor(), targetScope);
            controlPlane.notifyExternalStateChanged();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("result", HarnessJson.convert(result, Object.class));
            out.put("publicDir", publicDir.toAbsolutePath().normalize().toString());
            return DaemonNativeHaRoutes.ok(out);
        }
        return DaemonNativeHaRoutes.error(404, "Not Found", "ROUTE_NOT_FOUND",
                "Unknown docsync/public-ledger route: " + method + " " + path);
    }

    private static PublicLedgerSyncService.PublicSyncMode parsePublicSyncMode(String raw) {
        String clean = DaemonNativeHaRoutes.trimToNull(raw);
        if (clean == null) {
            return PublicLedgerSyncService.PublicSyncMode.PUBLIC_EXPORT_REDACT;
        }
        try {
            return PublicLedgerSyncService.PublicSyncMode.valueOf(clean.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Unsupported public sync mode: " + clean, ex);
        }
    }
}
