package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ArchiveIndexRecord;
import io.github.lnyocly.ai4j.harness.ArchiveRestoreResult;
import io.github.lnyocly.ai4j.harness.ArchiveState;
import io.github.lnyocly.ai4j.harness.ColdArchiveOptions;
import io.github.lnyocly.ai4j.harness.ColdArchiveResult;
import io.github.lnyocly.ai4j.harness.DistillationOptions;
import io.github.lnyocly.ai4j.harness.DistillationResult;
import io.github.lnyocly.ai4j.harness.HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.HarnessColdArchiveService;
import io.github.lnyocly.ai4j.harness.HarnessDistillationService;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.WatermarkRecord;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import org.springframework.http.ResponseEntity;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Handles watermark knowledge distillation, two-phase cold archive, manifest restore,
 * and archive index listing on behalf of {@link HarnessCenterController}.
 *
 * <p>Strictly restricted to {@code TENANT_ADMIN} and {@code WORK_OWNER} via
 * {@link AuthAction#DISTILL_KNOWLEDGE}, {@link AuthAction#ARCHIVE_LEDGER},
 * {@link AuthAction#RESTORE_ARCHIVE}, and {@link AuthAction#READ_ARCHIVES}
 * (zero {@code javax.servlet}/{@code jakarta.servlet}/{@code javax.annotation} imports).</p>
 */
final class HarnessCenterArchiveHandler {

    private static final long MILLIS_PER_DAY = 86_400_000L;

    private final HarnessCenterSupport support;
    private final JdbcHarnessWatermarkStore injectedWatermarkStore;
    private final HarnessDistillationService injectedDistillationService;
    private final HarnessColdArchiveService injectedColdArchiveService;
    private volatile JdbcHarnessWatermarkStore fallbackWatermarkStore;

    HarnessCenterArchiveHandler(HarnessCenterSupport support,
                                JdbcHarnessWatermarkStore watermarkStore,
                                HarnessDistillationService distillationService,
                                HarnessColdArchiveService coldArchiveService) {
        this.support = support;
        this.injectedWatermarkStore = watermarkStore;
        this.injectedDistillationService = distillationService;
        this.injectedColdArchiveService = coldArchiveService;
    }

    ResponseEntity<Map<String, Object>> distill(String authorization,
                                                String idemHeader,
                                                String tenantHeader,
                                                final Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        final String idempotencyKey = resolveOptionalIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));

        final HarnessCenterSupport.IdempotentAction action = new HarnessCenterSupport.IdempotentAction() {
            @Override
            public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                HarnessDistillationService service = requireDistillationService();
                DistillationOptions.DistillationOptionsBuilder builder = DistillationOptions.builder()
                        .actor(principal.toHarnessActor());
                String pipelineName = HarnessCenterSupport.trimToNull(
                        HarnessCenterSupport.asString(payload.get("pipelineName")));
                if (pipelineName != null) {
                    builder.pipelineName(pipelineName);
                }
                String scopeKey = HarnessCenterSupport.trimToNull(
                        HarnessCenterSupport.asString(payload.get("scopeKey")));
                if (scopeKey != null) {
                    builder.scopeKey(scopeKey);
                }
                if (payload.containsKey("maxItems") && payload.get("maxItems") != null) {
                    long parsedMax = parseStrictLong(payload.get("maxItems"), "maxItems", true);
                    if (parsedMax <= 0L || parsedMax > Integer.MAX_VALUE) {
                        throw new HarnessValidationException("maxItems must be a positive integer");
                    }
                    builder.maxItems((int) parsedMax);
                }
                if (payload.containsKey("includeWorks")) {
                    builder.includeWorks(HarnessCenterSupport.asBoolean(payload.get("includeWorks"), true));
                }
                if (payload.containsKey("includeTasks")) {
                    builder.includeTasks(HarnessCenterSupport.asBoolean(payload.get("includeTasks"), true));
                }
                if (payload.containsKey("dryRun")) {
                    builder.dryRun(HarnessCenterSupport.asBoolean(payload.get("dryRun"), false));
                }
                DistillationResult result = service.distill(builder.build());
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("distillation", result);
                out.put("tenantId", result.getTenantId());
                out.put("harnessId", result.getHarnessId());
                out.put("previousWatermarkSeq", Long.valueOf(result.getPreviousWatermarkSeq()));
                out.put("newWatermarkSeq", Long.valueOf(result.getNewWatermarkSeq()));
                out.put("distilledWorks", Integer.valueOf(result.getDistilledWorks()));
                out.put("distilledTasks", Integer.valueOf(result.getDistilledTasks()));
                out.put("createdFactIds", result.getCreatedFactIds());
                return new HarnessCenterSupport.MutationResult(result.getPipelineName(), out);
            }
        };

        return executeMutation(authorization, requestedTenant, AuthAction.DISTILL_KNOWLEDGE,
                "distillation", null, "harness:distill", idempotencyKey, action);
    }

    ResponseEntity<Map<String, Object>> archive(String authorization,
                                                String idemHeader,
                                                String tenantHeader,
                                                final Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        final String idempotencyKey = resolveOptionalIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));

        final HarnessCenterSupport.IdempotentAction action = new HarnessCenterSupport.IdempotentAction() {
            @Override
            public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                HarnessColdArchiveService service = requireColdArchiveService();
                ColdArchiveOptions.ColdArchiveOptionsBuilder builder = ColdArchiveOptions.builder()
                        .actor(principal.toHarnessActor());
                if (payload.containsKey("archivedBeforeEpochMs") && payload.get("archivedBeforeEpochMs") != null) {
                    builder.archivedBeforeEpochMs(Long.valueOf(
                            parseStrictLong(payload.get("archivedBeforeEpochMs"), "archivedBeforeEpochMs", true)));
                } else if (payload.containsKey("olderThanMs") && payload.get("olderThanMs") != null) {
                    builder.olderThanMs(Long.valueOf(
                            parseStrictLong(payload.get("olderThanMs"), "olderThanMs", true)));
                } else if (payload.containsKey("olderThanDays") && payload.get("olderThanDays") != null) {
                    long days = parseStrictLong(payload.get("olderThanDays"), "olderThanDays", true);
                    if (days > Long.MAX_VALUE / MILLIS_PER_DAY) {
                        throw new HarnessValidationException("olderThanDays is out of range: " + days);
                    }
                    builder.olderThanMs(Long.valueOf(days * MILLIS_PER_DAY));
                }
                List<String> entityIds = HarnessCenterSupport.asStringList(payload.get("entityIds"));
                if (!entityIds.isEmpty()) {
                    builder.entityIds(entityIds);
                }
                String scopeKey = HarnessCenterSupport.trimToNull(
                        HarnessCenterSupport.asString(payload.get("scopeKey")));
                if (scopeKey != null) {
                    builder.scopeKey(scopeKey);
                }
                String manifestSha = HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(payload.get("manifestSha256")),
                        HarnessCenterSupport.asString(payload.get("manifest")));
                if (manifestSha != null) {
                    builder.manifestSha256(manifestSha);
                }
                builder.purge(HarnessCenterSupport.asBoolean(payload.get("purge"), false));
                builder.dryRun(HarnessCenterSupport.asBoolean(payload.get("dryRun"), false));

                ColdArchiveResult result = service.archive(builder.build());
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("archive", result);
                out.put("tenantId", result.getTenantId());
                out.put("harnessId", result.getHarnessId());
                out.put("manifestSha256", result.getManifestSha256());
                out.put("bundleSha256", result.getBundleSha256());
                out.put("purged", Boolean.valueOf(result.isPurged()));
                out.put("archivedEntities", Integer.valueOf(result.getArchivedEntities()));
                out.put("purgedEntities", Integer.valueOf(result.getPurgedEntities()));
                return new HarnessCenterSupport.MutationResult(
                        result.getManifestSha256() == null ? "archive" : result.getManifestSha256(), out);
            }
        };

        return executeMutation(authorization, requestedTenant, AuthAction.ARCHIVE_LEDGER,
                "archive", null, "harness:archive", idempotencyKey, action);
    }

    ResponseEntity<Map<String, Object>> restore(String authorization,
                                                String idemHeader,
                                                String tenantHeader,
                                                final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("archive restore payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String manifestSha = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("manifestSha256")),
                HarnessCenterSupport.asString(body.get("manifest")));
        if (manifestSha == null) {
            throw new HarnessValidationException("manifestSha256 is required");
        }
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        final String idempotencyKey = resolveOptionalIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));

        final HarnessCenterSupport.IdempotentAction action = new HarnessCenterSupport.IdempotentAction() {
            @Override
            public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                HarnessColdArchiveService service = requireColdArchiveService();
                ArchiveRestoreResult result = service.restore(manifestSha, principal.toHarnessActor());
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("restore", result);
                out.put("tenantId", result.getTenantId());
                out.put("harnessId", result.getHarnessId());
                out.put("manifestSha256", result.getManifestSha256());
                out.put("restoredEntities", Integer.valueOf(result.getRestoredEntities()));
                out.put("restoredEvents", Integer.valueOf(result.getRestoredEvents()));
                out.put("restoredRelations", Integer.valueOf(result.getRestoredRelations()));
                out.put("unarchivedIndexRows", Integer.valueOf(result.getUnarchivedIndexRows()));
                out.put("alreadyRestored", Boolean.valueOf(result.isAlreadyRestored()));
                return new HarnessCenterSupport.MutationResult(result.getManifestSha256(), out);
            }
        };

        return executeMutation(authorization, requestedTenant, AuthAction.RESTORE_ARCHIVE,
                "archive", manifestSha, "harness:archive:restore:" + manifestSha, idempotencyKey, action);
    }

    Map<String, Object> listArchives(String authorization,
                                     String tenantHeader,
                                     String tenantParam,
                                     String state) {
        final ArchiveState parsedState = HarnessCenterSupport.parseEnum(
                ArchiveState.class, state, "archive state");
        return support.executeAsUser(authorization,
                HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_ARCHIVES, "archive", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        JdbcHarnessWatermarkStore wmStore = requireWatermarkStore();
                        List<ArchiveIndexRecord> archives = wmStore.listArchiveIndex(parsedState);
                        List<WatermarkRecord> watermarks = wmStore.listWatermarks();
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("tenantId", principal.getTenantId());
                        out.put("harnessId", wmStore.getHarnessId());
                        out.put("count", Integer.valueOf(archives.size()));
                        out.put("archives", archives);
                        out.put("watermarks", watermarks);
                        return out;
                    }
                });
    }

    private ResponseEntity<Map<String, Object>> executeMutation(String authorization,
                                                                String requestedTenant,
                                                                AuthAction action,
                                                                String resourceType,
                                                                String resourceId,
                                                                final String operation,
                                                                final String idempotencyKey,
                                                                final HarnessCenterSupport.IdempotentAction mutation) {
        if (idempotencyKey != null) {
            return support.executeIdempotentWrite(authorization, requestedTenant, action,
                    resourceType, resourceId, null, null, operation, idempotencyKey, mutation);
        }
        return support.executeAsUser(authorization, requestedTenant, action,
                resourceType, resourceId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        long seqBefore = support.currentHeadSeq();
                        HarnessCenterSupport.MutationResult result = mutation.run(principal);
                        support.publishNewTenantEvents(principal.getTenantId(), seqBefore);
                        return ResponseEntity.ok(result.body);
                    }
                });
    }

    private String resolveOptionalIdempotencyKey(String headerKey, String bodyKey) {
        String h = HarnessCenterSupport.trimToNull(headerKey);
        String b = HarnessCenterSupport.trimToNull(bodyKey);
        if (h == null && b == null) {
            return null;
        }
        return support.requireIdempotencyKey(h, b);
    }

    private JdbcHarnessWatermarkStore requireWatermarkStore() {
        if (injectedWatermarkStore != null) {
            return injectedWatermarkStore;
        }
        if (injectedDistillationService != null) {
            return injectedDistillationService.getWatermarkStore();
        }
        if (injectedColdArchiveService != null) {
            return injectedColdArchiveService.getWatermarkStore();
        }
        if (fallbackWatermarkStore != null) {
            return fallbackWatermarkStore;
        }
        JdbcHarnessStore jdbcStore = requireJdbcStore();
        synchronized (this) {
            if (fallbackWatermarkStore == null) {
                fallbackWatermarkStore = new JdbcHarnessWatermarkStore(
                        jdbcStore, support.properties.isAutoInitializeSchema());
            }
            return fallbackWatermarkStore;
        }
    }

    private static long parseStrictLong(Object raw, String fieldName, boolean requireNonNegative) {
        final long parsed;
        if (raw instanceof Byte || raw instanceof Short || raw instanceof Integer || raw instanceof Long) {
            parsed = ((Number) raw).longValue();
        } else if (raw instanceof java.math.BigInteger) {
            try {
                parsed = ((java.math.BigInteger) raw).longValueExact();
            } catch (ArithmeticException ex) {
                throw new HarnessValidationException(fieldName + " is out of range");
            }
        } else if (raw instanceof String) {
            String trimmed = ((String) raw).trim();
            if (trimmed.isEmpty()) {
                throw new HarnessValidationException(fieldName + " must be a valid integer");
            }
            try {
                parsed = Long.parseLong(trimmed);
            } catch (NumberFormatException ex) {
                throw new HarnessValidationException(fieldName + " must be a valid integer: " + raw);
            }
        } else {
            throw new HarnessValidationException(fieldName + " must be a valid integer");
        }
        if (requireNonNegative && parsed < 0L) {
            throw new HarnessValidationException(fieldName + " must be non-negative: " + parsed);
        }
        return parsed;
    }

    private HarnessDistillationService requireDistillationService() {
        if (injectedDistillationService != null) {
            return injectedDistillationService;
        }
        return new HarnessDistillationService(requireJdbcStore(), requireWatermarkStore());
    }

    private HarnessColdArchiveService requireColdArchiveService() {
        if (injectedColdArchiveService != null) {
            return injectedColdArchiveService;
        }
        JdbcHarnessStore jdbcStore = requireJdbcStore();
        HarnessBlobStore blobStore = support.gateway.getBlobStore();
        if (blobStore == null) {
            throw new HarnessValidationException(
                    "HarnessBlobStore is required for cold archive and restore operations");
        }
        return new HarnessColdArchiveService(jdbcStore, requireWatermarkStore(), blobStore, null);
    }

    private JdbcHarnessStore requireJdbcStore() {
        if (support.gateway.getStore() instanceof JdbcHarnessStore) {
            return (JdbcHarnessStore) support.gateway.getStore();
        }
        throw new HarnessValidationException(
                "JdbcHarnessStore is required for watermark distillation and cold archive operations");
    }
}
