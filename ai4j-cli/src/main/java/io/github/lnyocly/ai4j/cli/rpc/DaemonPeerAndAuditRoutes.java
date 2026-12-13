package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.audit.AuditManifest;
import io.github.lnyocly.ai4j.harness.audit.DeliveryCertificateRecord;
import io.github.lnyocly.ai4j.harness.audit.HarnessAuditExporter;
import io.github.lnyocly.ai4j.harness.audit.HarnessOfflineAuditVerifier;
import io.github.lnyocly.ai4j.harness.peer.ContinuationPacketRecord;
import io.github.lnyocly.ai4j.harness.peer.PeerContinuationService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Native Harness HTTP routes for peer continuation ({@code /harness/peer/*}) and
 * hash-chained audit export, delivery certificate issuance, and pure-offline verification
 * ({@code /harness/audit/*}).
 */
final class DaemonPeerAndAuditRoutes {

    static final String PATH_PEER_PACKETS = "/harness/peer/packets";
    static final String PATH_PEER_CHECKPOINT = "/harness/peer/checkpoint";
    static final String PATH_PEER_HANDOFF = "/harness/peer/handoff";
    static final String PATH_PEER_ACCEPT = "/harness/peer/accept";
    static final String PATH_PEER_TAKEOVER = "/harness/peer/takeover";
    static final String PATH_AUDIT_CERTIFICATES = "/harness/audit/certificates";
    static final String PATH_AUDIT_CERTIFICATE = "/harness/audit/certificate";
    static final String PATH_AUDIT_EXPORT = "/harness/audit/export";
    static final String PATH_AUDIT_VERIFY = "/harness/audit/verify";

    private DaemonPeerAndAuditRoutes() {
    }

    static boolean matches(String path) {
        return PATH_PEER_PACKETS.equals(path)
                || PATH_PEER_CHECKPOINT.equals(path)
                || PATH_PEER_HANDOFF.equals(path)
                || PATH_PEER_ACCEPT.equals(path)
                || PATH_PEER_TAKEOVER.equals(path)
                || PATH_AUDIT_CERTIFICATES.equals(path)
                || PATH_AUDIT_CERTIFICATE.equals(path)
                || PATH_AUDIT_EXPORT.equals(path)
                || PATH_AUDIT_VERIFY.equals(path);
    }

    static DaemonNativeHaRoutes.Response handleHttp(String method,
                                                    String path,
                                                    Map<String, String> query,
                                                    ObjectNode body,
                                                    DaemonAuthContext authCtx,
                                                    HarnessControlPlaneService controlPlane) throws IOException {
        if (controlPlane == null) {
            return DaemonNativeHaRoutes.error(503, "Service Unavailable",
                    "CONTROL_PLANE_UNAVAILABLE", "Control plane not initialized");
        }
        // Pure-offline audit verification: strictly ZERO database / gateway access.
        if (PATH_AUDIT_VERIFY.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            return handleAuditVerifyOffline(body, controlPlane.getWorkspacePath());
        }

        HarnessCommandGateway gateway = controlPlane.getGateway();
        if (gateway == null) {
            return DaemonNativeHaRoutes.error(503, "Service Unavailable",
                    "CONTROL_PLANE_UNAVAILABLE", "Harness gateway unavailable");
        }

        if (PATH_PEER_PACKETS.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            String executionId = DaemonNativeHaRoutes.queryParam(query, "executionId");
            String scope = DaemonNativeHaRoutes.firstNonBlank(
                    DaemonNativeHaRoutes.queryParam(query, "scope"),
                    DaemonNativeHaRoutes.queryParam(query, "scopeKey"));
            List<ContinuationPacketRecord> packets = listPackets(gateway, executionId, scope);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("packets", HarnessJson.convert(packets, Object.class));
            out.put("count", Integer.valueOf(packets.size()));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_PEER_CHECKPOINT.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            PeerContinuationService.CheckpointRequest req = parseCheckpointRequest(body);
            ContinuationPacketRecord packet = new PeerContinuationService(gateway).checkpoint(req, authCtx.getActor());
            controlPlane.notifyExternalStateChanged();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("packet", HarnessJson.convert(packet, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_PEER_HANDOFF.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            PeerContinuationService.HandoffRequest req = parseHandoffRequest(body);
            ContinuationPacketRecord packet = new PeerContinuationService(gateway).handoff(req, authCtx.getActor());
            controlPlane.notifyExternalStateChanged();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("packet", HarnessJson.convert(packet, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_PEER_ACCEPT.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            PeerContinuationService.AcceptHandoffRequest req = parseAcceptRequest(body);
            ContinuationPacketRecord packet = new PeerContinuationService(gateway).acceptHandoff(req, authCtx.getActor());
            controlPlane.notifyExternalStateChanged();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("packet", HarnessJson.convert(packet, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_PEER_TAKEOVER.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            DaemonNativeHaRoutes.requireHumanSovereignOwner(authCtx, path);
            PeerContinuationService.ForceTakeoverRequest req = parseTakeoverRequest(body);
            ContinuationPacketRecord packet = new PeerContinuationService(gateway).forceTakeover(req, authCtx.getActor());
            controlPlane.notifyExternalStateChanged();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("packet", HarnessJson.convert(packet, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_AUDIT_CERTIFICATES.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            String scope = DaemonNativeHaRoutes.firstNonBlank(
                    DaemonNativeHaRoutes.queryParam(query, "scope"),
                    DaemonNativeHaRoutes.queryParam(query, "scopeKey"));
            List<DeliveryCertificateRecord> certs = new HarnessAuditExporter(gateway).listCertificates(scope);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("certificates", HarnessJson.convert(certs, Object.class));
            out.put("count", Integer.valueOf(certs.size()));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_AUDIT_CERTIFICATE.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            DaemonNativeHaRoutes.requireOwner(authCtx, path);
            return handleIssueCertificate(body, authCtx, controlPlane, gateway);
        }
        if (PATH_AUDIT_EXPORT.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            DaemonNativeHaRoutes.requireOwner(authCtx, path);
            return handleAuditExport(body, authCtx, controlPlane, gateway);
        }
        return DaemonNativeHaRoutes.error(404, "Not Found", "ROUTE_NOT_FOUND",
                "Unknown peer/audit route: " + method + " " + path);
    }

    private static List<ContinuationPacketRecord> listPackets(HarnessCommandGateway gateway,
                                                              String executionId,
                                                              String scope) {
        if (executionId != null) {
            List<ContinuationPacketRecord> list = new PeerContinuationService(gateway).listPacketsForExecution(executionId);
            if (scope == null) {
                return list;
            }
            List<ContinuationPacketRecord> filtered = new ArrayList<ContinuationPacketRecord>(list.size());
            for (ContinuationPacketRecord pkt : list) {
                if (pkt != null && HarnessSupport.visibleScope(pkt.getScopeKey(), scope)) {
                    filtered.add(pkt);
                }
            }
            return filtered;
        }
        List<HarnessEntityRecord> rows = gateway.incrementalStore().listEntitiesByType(
                HarnessEntityIndex.TYPE_CONTINUATION_PACKET, scope, null);
        List<ContinuationPacketRecord> out = new ArrayList<ContinuationPacketRecord>(rows.size());
        for (HarnessEntityRecord row : rows) {
            ContinuationPacketRecord pkt = row == null ? null : row.decode(ContinuationPacketRecord.class);
            if (pkt != null && HarnessSupport.visibleScope(pkt.getScopeKey(), scope)) {
                out.add(pkt.copy());
            }
        }
        Collections.sort(out, new Comparator<ContinuationPacketRecord>() {
            @Override
            public int compare(ContinuationPacketRecord a, ContinuationPacketRecord b) {
                int tm = Long.compare(a.getUpdatedAtEpochMs(), b.getUpdatedAtEpochMs());
                if (tm != 0) return tm;
                int ep = Long.compare(a.getStewardshipEpoch(), b.getStewardshipEpoch());
                if (ep != 0) return ep;
                return String.valueOf(a.getPacketId()).compareTo(String.valueOf(b.getPacketId()));
            }
        });
        return out;
    }

    private static DaemonNativeHaRoutes.Response handleIssueCertificate(ObjectNode body,
                                                                        DaemonAuthContext authCtx,
                                                                        HarnessControlPlaneService controlPlane,
                                                                        HarnessCommandGateway gateway) throws IOException {
        if (body == null) {
            throw new IllegalArgumentException("JSON body with taskId is required");
        }
        String taskId = DaemonNativeHaRoutes.optStr(body, "taskId");
        if (taskId == null) {
            throw new IllegalArgumentException("taskId is required");
        }
        Path wsRoot = controlPlane.getWorkspacePath();
        Path manifestPath = DaemonNativeHaRoutes.resolveConfinedPath(
                wsRoot, DaemonNativeHaRoutes.optStr(body, "manifestFile"), null, "manifestFile");
        AuditManifest boundManifest = null;
        if (manifestPath != null) {
            if (!Files.isRegularFile(manifestPath)) {
                throw new IllegalArgumentException("Manifest file not found: " + manifestPath);
            }
            boundManifest = readManifestFile(manifestPath);
        }
        Path outputDir = DaemonNativeHaRoutes.resolveConfinedPath(
                wsRoot, DaemonNativeHaRoutes.optStr(body, "outputDir"), null, "outputDir");
        Path certFile = null;
        if (outputDir != null) {
            String safeToken = taskId.replaceAll("[^A-Za-z0-9._-]", "_");
            certFile = outputDir.resolve("cert_" + safeToken + ".json").normalize();
            if (!certFile.startsWith(outputDir)) {
                throw new IllegalArgumentException("Certificate output path escapes outputDir");
            }
        }
        DeliveryCertificateRecord cert = new HarnessAuditExporter(gateway)
                .issueDeliveryCertificate(taskId, boundManifest, certFile, authCtx.getActor());
        HarnessOfflineAuditVerifier.AuditVerificationResult verification =
                new HarnessOfflineAuditVerifier().verifyDeliveryCertificate(cert, boundManifest);
        controlPlane.notifyExternalStateChanged();

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("certificate", HarnessJson.convert(cert, Object.class));
        out.put("verification", HarnessJson.convert(verification, Object.class));
        if (certFile != null) {
            out.put("certificateFile", certFile.toAbsolutePath().normalize().toString());
        }
        return DaemonNativeHaRoutes.ok(out);
    }

    private static DaemonNativeHaRoutes.Response handleAuditExport(ObjectNode body,
                                                                   DaemonAuthContext authCtx,
                                                                   HarnessControlPlaneService controlPlane,
                                                                   HarnessCommandGateway gateway) throws IOException {
        Path wsRoot = controlPlane.getWorkspacePath();
        Path defaultOutputDir = wsRoot.resolve(".ai4j").resolve("audit-exports");
        Path outputDir = DaemonNativeHaRoutes.resolveConfinedPath(
                wsRoot, DaemonNativeHaRoutes.optStr(body, "outputDir"), defaultOutputDir, "outputDir");
        Long afterSeqObj = DaemonNativeHaRoutes.optLongObj(body, "afterSeq");
        long afterSeq = afterSeqObj == null ? 0L : afterSeqObj.longValue();
        if (afterSeq < 0L) {
            throw new IllegalArgumentException("afterSeq must be >= 0");
        }
        int limit = DaemonNativeHaRoutes.optInt(body, "limit", 1000);
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be > 0");
        }
        Path prevManifestPath = DaemonNativeHaRoutes.resolveConfinedPath(
                wsRoot, DaemonNativeHaRoutes.optStr(body, "previousManifestFile"), null, "previousManifestFile");
        AuditManifest previousManifest = null;
        if (prevManifestPath != null) {
            if (!Files.isRegularFile(prevManifestPath)) {
                throw new IllegalArgumentException("previousManifestFile not found: " + prevManifestPath);
            }
            previousManifest = readManifestFile(prevManifestPath);
        }
        HarnessAuditExporter.AuditExportResult exported = new HarnessAuditExporter(gateway)
                .exportSlice(outputDir, afterSeq, limit, previousManifest, authCtx.getActor());

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("manifest", HarnessJson.convert(exported.getManifest(), Object.class));
        out.put("entriesFile", exported.getEntriesPath().toAbsolutePath().normalize().toString());
        out.put("manifestFile", exported.getManifestPath().toAbsolutePath().normalize().toString());
        out.put("entryCount", Integer.valueOf(exported.getManifest().getEntryCount()));
        return DaemonNativeHaRoutes.ok(out);
    }

    private static DaemonNativeHaRoutes.Response handleAuditVerifyOffline(ObjectNode body,
                                                                          Path workspaceRoot) throws IOException {
        if (body == null) {
            throw new IllegalArgumentException(
                    "JSON body with manifestFile/entriesFile, slices, certificateFile, or certificate is required");
        }
        Path manifestPath = DaemonNativeHaRoutes.resolveConfinedPath(
                workspaceRoot, DaemonNativeHaRoutes.optStr(body, "manifestFile"), null, "manifestFile");
        Path entriesPath = DaemonNativeHaRoutes.resolveConfinedPath(
                workspaceRoot, DaemonNativeHaRoutes.optStr(body, "entriesFile"), null, "entriesFile");
        Path certFilePath = DaemonNativeHaRoutes.resolveConfinedPath(
                workspaceRoot, DaemonNativeHaRoutes.optStr(body, "certificateFile"), null, "certificateFile");

        List<HarnessOfflineAuditVerifier.SliceFiles> slices = new ArrayList<HarnessOfflineAuditVerifier.SliceFiles>();
        JsonNode slicesNode = body.get("slices");
        if (slicesNode != null && slicesNode.isArray()) {
            ArrayNode arr = (ArrayNode) slicesNode;
            for (int i = 0; i < arr.size(); i++) {
                JsonNode item = arr.get(i);
                if (item != null && item.isObject()) {
                    ObjectNode sliceObj = (ObjectNode) item;
                    Path sm = DaemonNativeHaRoutes.resolveConfinedPath(
                            workspaceRoot, DaemonNativeHaRoutes.optStr(sliceObj, "manifestFile"), null, "slices[" + i + "].manifestFile");
                    Path se = DaemonNativeHaRoutes.resolveConfinedPath(
                            workspaceRoot, DaemonNativeHaRoutes.optStr(sliceObj, "entriesFile"), null, "slices[" + i + "].entriesFile");
                    slices.add(new HarnessOfflineAuditVerifier.SliceFiles(sm, se));
                }
            }
        }
        DeliveryCertificateRecord inlineCert = null;
        JsonNode certNode = body.get("certificate");
        if (certNode != null && certNode.isObject()) {
            inlineCert = HarnessJson.fromJson(CliJson.toJson(certNode), DeliveryCertificateRecord.class);
        }

        if (slices.isEmpty() && (entriesPath != null || (manifestPath != null && certFilePath == null && inlineCert == null))) {
            Path resolvedEntries = entriesPath;
            if (resolvedEntries == null && manifestPath != null && Files.isRegularFile(manifestPath)) {
                AuditManifest parsed = tryReadManifest(manifestPath);
                if (parsed != null && DaemonNativeHaRoutes.trimToNull(parsed.getEntriesFileName()) != null) {
                    Path parent = manifestPath.getParent();
                    if (parent != null) {
                        resolvedEntries = DaemonNativeHaRoutes.resolveConfinedPath(
                                workspaceRoot, parent.resolve(parsed.getEntriesFileName()).toString(), null, "entriesFile");
                    }
                }
            }
            slices.add(new HarnessOfflineAuditVerifier.SliceFiles(manifestPath, resolvedEntries));
        }

        HarnessOfflineAuditVerifier verifier = new HarnessOfflineAuditVerifier();
        HarnessOfflineAuditVerifier.AuditVerificationResult verification;
        if (!slices.isEmpty() && certFilePath != null) {
            verification = verifier.verifyBundle(slices, certFilePath);
        } else if (!slices.isEmpty() && inlineCert != null) {
            HarnessOfflineAuditVerifier.AuditVerificationResult sliceRes = verifier.verifySlices(slices);
            Path lastManifestPath = slices.get(slices.size() - 1).getManifestPath();
            AuditManifest lastManifest = lastManifestPath != null && Files.isRegularFile(lastManifestPath)
                    ? tryReadManifest(lastManifestPath) : null;
            HarnessOfflineAuditVerifier.AuditVerificationResult certRes =
                    verifier.verifyDeliveryCertificate(inlineCert, lastManifest);
            List<String> failures = new ArrayList<String>(sliceRes.getFailures());
            failures.addAll(certRes.getFailures());
            verification = HarnessOfflineAuditVerifier.AuditVerificationResult.builder()
                    .valid(failures.isEmpty())
                    .verifiedSliceCount(failures.isEmpty() ? sliceRes.getVerifiedSliceCount() : 0)
                    .verifiedEntryCount(failures.isEmpty() ? sliceRes.getVerifiedEntryCount() : 0)
                    .certificateVerified(failures.isEmpty() && certRes.isCertificateVerified())
                    .chainTipHash(sliceRes.getChainTipHash())
                    .latestRootHash(sliceRes.getLatestRootHash())
                    .failures(failures)
                    .build();
        } else if (!slices.isEmpty()) {
            verification = verifier.verifySlices(slices);
        } else if (certFilePath != null) {
            AuditManifest bound = manifestPath == null ? null : readManifestFile(manifestPath);
            verification = verifier.verifyDeliveryCertificate(certFilePath, bound);
        } else if (inlineCert != null) {
            AuditManifest bound = manifestPath == null ? null : readManifestFile(manifestPath);
            verification = verifier.verifyDeliveryCertificate(inlineCert, bound);
        } else {
            throw new IllegalArgumentException(
                    "At least one of manifestFile/entriesFile, slices, certificateFile, or certificate is required");
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("verification", HarnessJson.convert(verification, Object.class));
        return DaemonNativeHaRoutes.ok(out);
    }

    private static AuditManifest readManifestFile(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("Manifest file not found: " + path);
        }
        String raw = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        AuditManifest manifest = HarnessJson.fromJson(raw, AuditManifest.class);
        if (manifest == null) {
            throw new IllegalArgumentException("Invalid audit manifest JSON: " + path);
        }
        return manifest;
    }

    private static AuditManifest tryReadManifest(Path path) {
        try {
            return readManifestFile(path);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static PeerContinuationService.CheckpointRequest parseCheckpointRequest(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("JSON body is required for peer checkpoint");
        }
        return PeerContinuationService.CheckpointRequest.builder()
                .packetId(DaemonNativeHaRoutes.optStr(body, "packetId"))
                .executionId(DaemonNativeHaRoutes.optStr(body, "executionId"))
                .checkpointId(DaemonNativeHaRoutes.optStr(body, "checkpointId"))
                .expectedStewardshipEpoch(DaemonNativeHaRoutes.optLongObj(body, "expectedStewardshipEpoch"))
                .nodeId(DaemonNativeHaRoutes.optStr(body, "nodeId"))
                .branchName(DaemonNativeHaRoutes.optStr(body, "branchName"))
                .baseCommitSha(DaemonNativeHaRoutes.optStr(body, "baseCommitSha"))
                .wipCommitSha(DaemonNativeHaRoutes.optStr(body, "wipCommitSha"))
                .bundlePath(DaemonNativeHaRoutes.optStr(body, "bundlePath"))
                .summary(DaemonNativeHaRoutes.optRawStr(body, "summary"))
                .receiptRefs(DaemonNativeHaRoutes.optStringList(body, "receiptRefs"))
                .evidenceIds(DaemonNativeHaRoutes.optStringList(body, "evidenceIds"))
                .artifactIds(DaemonNativeHaRoutes.optStringList(body, "artifactIds"))
                .metadata(parseMetadataMap(body.get("metadata")))
                .build();
    }

    private static PeerContinuationService.HandoffRequest parseHandoffRequest(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("JSON body is required for peer handoff");
        }
        return PeerContinuationService.HandoffRequest.builder()
                .packetId(DaemonNativeHaRoutes.optStr(body, "packetId"))
                .executionId(DaemonNativeHaRoutes.optStr(body, "executionId"))
                .checkpointId(DaemonNativeHaRoutes.optStr(body, "checkpointId"))
                .expectedStewardshipEpoch(DaemonNativeHaRoutes.optLongObj(body, "expectedStewardshipEpoch"))
                .toActor(DaemonNativeHaRoutes.parseOptionalTargetActor(body.get("toActor")))
                .fromNodeId(DaemonNativeHaRoutes.optStr(body, "fromNodeId"))
                .toNodeId(DaemonNativeHaRoutes.optStr(body, "toNodeId"))
                .branchName(DaemonNativeHaRoutes.optStr(body, "branchName"))
                .baseCommitSha(DaemonNativeHaRoutes.optStr(body, "baseCommitSha"))
                .wipCommitSha(DaemonNativeHaRoutes.optStr(body, "wipCommitSha"))
                .bundlePath(DaemonNativeHaRoutes.optStr(body, "bundlePath"))
                .materializeWorktree(parseWorktreeSpec(body.get("materializeWorktree")))
                .summary(DaemonNativeHaRoutes.optRawStr(body, "summary"))
                .reason(DaemonNativeHaRoutes.optRawStr(body, "reason"))
                .receiptRefs(DaemonNativeHaRoutes.optStringList(body, "receiptRefs"))
                .evidenceIds(DaemonNativeHaRoutes.optStringList(body, "evidenceIds"))
                .artifactIds(DaemonNativeHaRoutes.optStringList(body, "artifactIds"))
                .metadata(parseMetadataMap(body.get("metadata")))
                .build();
    }

    private static PeerContinuationService.AcceptHandoffRequest parseAcceptRequest(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("JSON body is required to accept a handoff");
        }
        Long leaseDuration = DaemonNativeHaRoutes.optLongObj(body, "leaseDurationMillis");
        return PeerContinuationService.AcceptHandoffRequest.builder()
                .packetId(DaemonNativeHaRoutes.optStr(body, "packetId"))
                .expectedStewardshipEpoch(DaemonNativeHaRoutes.optLongObj(body, "expectedStewardshipEpoch"))
                .workerId(DaemonNativeHaRoutes.optStr(body, "workerId"))
                .targetNodeId(DaemonNativeHaRoutes.optStr(body, "targetNodeId"))
                .leaseDurationMillis(leaseDuration == null ? 0L : leaseDuration.longValue())
                .materializeWorktree(parseWorktreeSpec(body.get("materializeWorktree")))
                .build();
    }

    private static PeerContinuationService.ForceTakeoverRequest parseTakeoverRequest(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("JSON body is required for force takeover");
        }
        Long leaseDuration = DaemonNativeHaRoutes.optLongObj(body, "leaseDurationMillis");
        boolean confirmed = body.has("humanConfirmed") && !body.get("humanConfirmed").isNull()
                && body.get("humanConfirmed").asBoolean(false);
        return PeerContinuationService.ForceTakeoverRequest.builder()
                .packetId(DaemonNativeHaRoutes.optStr(body, "packetId"))
                .executionId(DaemonNativeHaRoutes.optStr(body, "executionId"))
                .expectedStewardshipEpoch(DaemonNativeHaRoutes.optLongObj(body, "expectedStewardshipEpoch"))
                .humanConfirmed(confirmed)
                .reason(DaemonNativeHaRoutes.optRawStr(body, "reason"))
                .newStewardActor(DaemonNativeHaRoutes.parseOptionalTargetActor(body.get("newStewardActor")))
                .newWorkerId(DaemonNativeHaRoutes.optStr(body, "newWorkerId"))
                .targetNodeId(DaemonNativeHaRoutes.optStr(body, "targetNodeId"))
                .leaseDurationMillis(leaseDuration == null ? 0L : leaseDuration.longValue())
                .branchName(DaemonNativeHaRoutes.optStr(body, "branchName"))
                .wipCommitSha(DaemonNativeHaRoutes.optStr(body, "wipCommitSha"))
                .bundlePath(DaemonNativeHaRoutes.optStr(body, "bundlePath"))
                .materializeWorktree(parseWorktreeSpec(body.get("materializeWorktree")))
                .receiptRefs(DaemonNativeHaRoutes.optStringList(body, "receiptRefs"))
                .build();
    }

    private static ContinuationPacketRecord.WorktreeMaterializationSpec parseWorktreeSpec(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return HarnessJson.fromJson(CliJson.toJson(node), ContinuationPacketRecord.WorktreeMaterializationSpec.class);
    }

    private static Map<String, Object> parseMetadataMap(JsonNode node) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (node == null || !node.isObject()) {
            return out;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            out.put(entry.getKey(), HarnessJson.parseAny(CliJson.toJson(entry.getValue())));
        }
        return out;
    }
}
