package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.AgentBlueprintRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Declarative Agent &amp; Squad identity package registry supporting schema validation,
 * Zero-Credential enforcement, versioned installation, and active/history lookup backed
 * purely by existing {@code ai4j_harness_entities} ({@code AGENT_BLUEPRINT} and {@code SQUAD_PACKAGE}).
 */
public class IdentityPackageService {

    public static final String PACKAGE_TYPE_AGENT = "AGENT";
    public static final String PACKAGE_TYPE_SQUAD = "SQUAD";

    public static final String META_PACKAGE_SCHEMA = "packageSchema";
    public static final String META_PACKAGE_DIGEST = "packageDigest";
    public static final String META_DISPLAY_NAME = "displayName";
    public static final String META_ROLE = "role";
    public static final String META_REVIEW_ELIGIBLE = "reviewEligible";
    public static final String META_REQUIRED_TAGS = "requiredTags";

    public static final String ERROR_INVALID_AGENT_PACKAGE = "INVALID_AGENT_PACKAGE";
    public static final String ERROR_INVALID_SQUAD_PACKAGE = "INVALID_SQUAD_PACKAGE";
    public static final String ERROR_AGENT_PACKAGE_NOT_FOUND = "AGENT_PACKAGE_NOT_FOUND";
    public static final String ERROR_SQUAD_PACKAGE_NOT_FOUND = "SQUAD_PACKAGE_NOT_FOUND";

    private static final int MAX_LEADER_TURN_BUDGET = 100;
    private static final Pattern NAME_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$");

    private final HarnessCommandGateway gateway;

    public IdentityPackageService(HarnessCommandGateway gateway) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        this.gateway = gateway;
    }

    public PackageValidationResult validateAgentPackage(AgentPackageManifest manifest) {
        List<String> errors = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();
        boolean secretViolation = false;
        if (manifest == null) {
            errors.add("agent package manifest is required");
            return PackageValidationResult.builder()
                    .valid(false)
                    .packageType(PACKAGE_TYPE_AGENT)
                    .schema(AgentPackageManifest.SCHEMA_V1)
                    .errors(errors)
                    .build();
        }
        String schema = HarnessSupport.trimToNull(manifest.getSchema());
        if (schema == null) {
            schema = AgentPackageManifest.SCHEMA_V1;
            warnings.add("schema omitted; defaulting to " + AgentPackageManifest.SCHEMA_V1);
        } else if (!AgentPackageManifest.SCHEMA_V1.equals(schema)) {
            errors.add("unsupported agent package schema: " + schema + " (expected " + AgentPackageManifest.SCHEMA_V1 + ")");
        }

        String name = manifest.effectiveName();
        if (name == null) {
            errors.add("agent package name (or id) is required");
        } else if (!NAME_PATTERN.matcher(name).matches()) {
            errors.add("invalid agent package name '" + name + "': must match " + NAME_PATTERN.pattern());
        }

        String secretError = scanAgentManifestSecrets(manifest);
        if (secretError != null) {
            secretViolation = true;
            errors.add("Zero-Credential violation: " + secretError);
        }

        if (HarnessSupport.trimToNull(manifest.getRole()) == null) {
            warnings.add("role is not specified");
        }

        String digest = computeAgentDigest(manifest, schema, name);
        return PackageValidationResult.builder()
                .valid(errors.isEmpty())
                .packageType(PACKAGE_TYPE_AGENT)
                .name(name)
                .schema(schema)
                .digest(digest)
                .zeroCredentialViolation(secretViolation)
                .errors(errors)
                .warnings(warnings)
                .build();
    }

    public AgentBlueprintRecord installAgentPackage(final AgentPackageManifest manifest, HarnessActor actor) {
        final PackageValidationResult validation = validateAgentPackage(manifest);
        if (!validation.isValid()) {
            String code = validation.isZeroCredentialViolation()
                    ? HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION
                    : ERROR_INVALID_AGENT_PACKAGE;
            throw new HarnessValidationException(code, joinErrors("invalid agent package", validation.getErrors()));
        }

        final String name = validation.getName();
        final String digest = validation.getDigest();
        final String scopeKey = HarnessSupport.normalizeScope(manifest.getScopeKey());
        final String displayName = HarnessSupport.trimToNull(manifest.getDisplayName()) != null
                ? manifest.getDisplayName().trim() : name;
        final String role = HarnessSupport.trimToNull(manifest.getRole());
        final List<String> requiredTags = normalizeDistinctStrings(manifest.getRequiredTags());
        final List<String> capabilities = normalizeDistinctStrings(manifest.getCapabilities());
        final List<String> allowedTools = normalizeDistinctStrings(manifest.getAllowedTools());
        final Map<String, Object> metadata = HarnessSupport.copyMap(manifest.getMetadata());
        metadata.put(META_PACKAGE_SCHEMA, AgentPackageManifest.SCHEMA_V1);
        metadata.put(META_PACKAGE_DIGEST, digest);
        metadata.put(META_DISPLAY_NAME, displayName);
        if (role != null) {
            metadata.put(META_ROLE, role);
        }
        metadata.put(META_REVIEW_ELIGIBLE, Boolean.valueOf(manifest.isReviewEligible()));
        metadata.put(META_REQUIRED_TAGS, requiredTags);

        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, gateway.getDefaultActor());
        final HarnessStore store = gateway.getStore();

        if (store instanceof HarnessIncrementalStore) {
            return ((HarnessIncrementalStore) store).inWriteTransaction(
                    new HarnessIncrementalStore.WriteTransactionAction<AgentBlueprintRecord>() {
                        @Override
                        public AgentBlueprintRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                            long maxVersion = 0L;
                            for (HarnessEntityRecord row : ctx.listEntitiesByRef(
                                    HarnessEntityIndex.TYPE_AGENT_BLUEPRINT, name)) {
                                AgentBlueprintRecord existing = row == null ? null : row.decode(AgentBlueprintRecord.class);
                                if (existing != null && name.equals(existing.getName())) {
                                    maxVersion = Math.max(maxVersion, existing.getVersion());
                                    if (existing.isActive()) {
                                        existing.setActive(false);
                                        HarnessEntityRecord updated = HarnessEntityIndex.fromAgentBlueprint(
                                                ctx.getTenantId(), ctx.getHarnessId(), existing);
                                        updated.setEntityVersion(row.getEntityVersion() + 1L);
                                        ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                                        ctx.appendEvent("blueprint.deactivated", HarnessEntityIndex.TYPE_AGENT_BLUEPRINT,
                                                existing.getBlueprintId(), updated.getEntityVersion(),
                                                HarnessSupport.actorKey(effectiveActor, gateway.getDefaultActor()),
                                                HarnessSupport.mapOf("name", name, "version", existing.getVersion()),
                                                updated.getPayloadJson(), null);
                                    }
                                }
                            }
                            long nextVersion = maxVersion + 1L;
                            String blueprintId = name + "@v" + nextVersion;
                            AgentBlueprintRecord record = AgentBlueprintRecord.builder()
                                    .blueprintId(blueprintId)
                                    .scopeKey(scopeKey)
                                    .name(name)
                                    .version(nextVersion)
                                    .model(HarnessSupport.trimToNull(manifest.getModel()))
                                    .systemPrompt(manifest.getSystemPrompt())
                                    .description(manifest.getDescription())
                                    .active(true)
                                    .allowedTools(allowedTools)
                                    .capabilities(capabilities)
                                    .metadata(metadata)
                                    .createdBy(HarnessSupport.copyActor(effectiveActor))
                                    .createdAtEpochMs(HarnessSupport.now())
                                    .build();
                            HarnessEntityRecord inserted = HarnessEntityIndex.fromAgentBlueprint(
                                    ctx.getTenantId(), ctx.getHarnessId(), record);
                            ctx.insertEntity(inserted);
                            ctx.appendEvent("package.installed", HarnessEntityIndex.TYPE_AGENT_BLUEPRINT,
                                    blueprintId, inserted.getEntityVersion(),
                                    HarnessSupport.actorKey(effectiveActor, gateway.getDefaultActor()),
                                    agentInstalledEventPayload(record, digest, role, manifest.isReviewEligible(), requiredTags),
                                    inserted.getPayloadJson(), null);
                            return record.copy();
                        }
                    });
        }

        AgentBlueprintRecord installed = HarnessSupport.write(store, new HarnessSupport.StateCommand<AgentBlueprintRecord>() {
            @Override
            public AgentBlueprintRecord apply(HarnessState state) {
                long maxVersion = 0L;
                for (AgentBlueprintRecord existing : state.getAgentBlueprints().values()) {
                    if (existing != null && name.equals(existing.getName())) {
                        existing.setActive(false);
                        maxVersion = Math.max(maxVersion, existing.getVersion());
                    }
                }
                long nextVersion = maxVersion + 1L;
                String blueprintId = name + "@v" + nextVersion;
                AgentBlueprintRecord record = AgentBlueprintRecord.builder()
                        .blueprintId(blueprintId)
                        .scopeKey(scopeKey)
                        .name(name)
                        .version(nextVersion)
                        .model(HarnessSupport.trimToNull(manifest.getModel()))
                        .systemPrompt(manifest.getSystemPrompt())
                        .description(manifest.getDescription())
                        .active(true)
                        .allowedTools(allowedTools)
                        .capabilities(capabilities)
                        .metadata(metadata)
                        .createdBy(HarnessSupport.copyActor(effectiveActor))
                        .createdAtEpochMs(HarnessSupport.now())
                        .build();
                state.getAgentBlueprints().put(blueprintId, record);
                return record.copy();
            }
        });
        gateway.recordEvent("package.installed", installed.getBlueprintId(),
                agentInstalledEventPayload(installed, digest, role, manifest.isReviewEligible(), requiredTags),
                effectiveActor);
        return installed;
    }

    public List<AgentBlueprintRecord> listActiveAgentPackages(String scopeKey) {
        List<AgentBlueprintRecord> active = new ArrayList<AgentBlueprintRecord>();
        HarnessStore store = gateway.getStore();
        if (store instanceof HarnessIncrementalStore) {
            List<HarnessEntityRecord> rows = ((HarnessIncrementalStore) store)
                    .listEntitiesByType(HarnessEntityIndex.TYPE_AGENT_BLUEPRINT, scopeKey, "ACTIVE");
            for (HarnessEntityRecord row : rows) {
                AgentBlueprintRecord bp = row == null ? null : row.decode(AgentBlueprintRecord.class);
                if (bp != null && bp.isActive() && HarnessSupport.visibleScope(bp.getScopeKey(), scopeKey)) {
                    active.add(bp.copy());
                }
            }
        } else {
            HarnessState state = gateway.getState();
            for (AgentBlueprintRecord bp : state.getAgentBlueprints().values()) {
                if (bp != null && bp.isActive() && HarnessSupport.visibleScope(bp.getScopeKey(), scopeKey)) {
                    active.add(bp.copy());
                }
            }
        }
        Collections.sort(active, new Comparator<AgentBlueprintRecord>() {
            @Override
            public int compare(AgentBlueprintRecord left, AgentBlueprintRecord right) {
                int cmp = String.valueOf(left.getName()).compareTo(String.valueOf(right.getName()));
                return cmp != 0 ? cmp : Long.compare(right.getVersion(), left.getVersion());
            }
        });
        return active;
    }

    public AgentPackageDetail getAgentPackage(String name) {
        String key = HarnessSupport.requireText(name, "agent package name");
        List<AgentBlueprintRecord> versions = gateway.listAgentBlueprintVersions(key);
        if (versions == null || versions.isEmpty()) {
            return null;
        }
        AgentBlueprintRecord active = null;
        for (AgentBlueprintRecord bp : versions) {
            if (bp != null && bp.isActive()) {
                active = bp.copy();
            }
        }
        return AgentPackageDetail.builder()
                .name(key)
                .active(active)
                .versions(versions)
                .build();
    }

    public PackageValidationResult validateSquadPackage(SquadPackageManifest manifest) {
        List<String> errors = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();
        boolean secretViolation = false;
        if (manifest == null) {
            errors.add("squad package manifest is required");
            return PackageValidationResult.builder()
                    .valid(false)
                    .packageType(PACKAGE_TYPE_SQUAD)
                    .schema(SquadPackageManifest.SCHEMA_V1)
                    .errors(errors)
                    .build();
        }
        String schema = HarnessSupport.trimToNull(manifest.getSchema());
        if (schema == null) {
            schema = SquadPackageManifest.SCHEMA_V1;
            warnings.add("schema omitted; defaulting to " + SquadPackageManifest.SCHEMA_V1);
        } else if (!SquadPackageManifest.SCHEMA_V1.equals(schema)) {
            errors.add("unsupported squad package schema: " + schema + " (expected " + SquadPackageManifest.SCHEMA_V1 + ")");
        }

        String name = manifest.effectiveName();
        if (name == null) {
            errors.add("squad package name (or id) is required");
        } else if (!NAME_PATTERN.matcher(name).matches()) {
            errors.add("invalid squad package name '" + name + "': must match " + NAME_PATTERN.pattern());
        }

        int budget = manifest.getDefaultLeaderTurnBudget();
        if (budget <= 0 || budget > MAX_LEADER_TURN_BUDGET) {
            errors.add("defaultLeaderTurnBudget must be between 1 and " + MAX_LEADER_TURN_BUDGET + " (got " + budget + ")");
        }

        String leaderId = HarnessSupport.trimToNull(manifest.getLeaderAgentId());
        if (leaderId == null) {
            errors.add("leaderAgentId is required");
        } else if (gateway.getActiveAgentBlueprint(leaderId) == null) {
            errors.add("leaderAgentId does not reference an active installed agent package: " + leaderId);
        }

        List<String> members = normalizeDistinctStrings(manifest.getMemberAgentIds());
        for (String memberId : members) {
            if (gateway.getActiveAgentBlueprint(memberId) == null) {
                errors.add("memberAgentId does not reference an active installed agent package: " + memberId);
            }
        }
        if (members.isEmpty()) {
            warnings.add("memberAgentIds is empty; squad contains only leaderAgentId");
        }

        String secretError = scanSquadManifestSecrets(manifest);
        if (secretError != null) {
            secretViolation = true;
            errors.add("Zero-Credential violation: " + secretError);
        }

        String digest = computeSquadDigest(manifest, schema, name, leaderId, members);
        return PackageValidationResult.builder()
                .valid(errors.isEmpty())
                .packageType(PACKAGE_TYPE_SQUAD)
                .name(name)
                .schema(schema)
                .digest(digest)
                .zeroCredentialViolation(secretViolation)
                .errors(errors)
                .warnings(warnings)
                .build();
    }

    public SquadPackageRecord installSquadPackage(final SquadPackageManifest manifest, HarnessActor actor) {
        final PackageValidationResult validation = validateSquadPackage(manifest);
        if (!validation.isValid()) {
            String code = validation.isZeroCredentialViolation()
                    ? HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION
                    : ERROR_INVALID_SQUAD_PACKAGE;
            throw new HarnessValidationException(code, joinErrors("invalid squad package", validation.getErrors()));
        }

        final String name = validation.getName();
        final String digest = validation.getDigest();
        final String scopeKey = HarnessSupport.normalizeScope(manifest.getScopeKey());
        final String displayName = HarnessSupport.trimToNull(manifest.getDisplayName()) != null
                ? manifest.getDisplayName().trim() : name;
        final String leaderAgentId = manifest.getLeaderAgentId().trim();
        final List<String> memberAgentIds = normalizeDistinctStrings(manifest.getMemberAgentIds());
        final List<String> requiredTags = normalizeDistinctStrings(manifest.getRequiredTags());
        final int turnBudget = manifest.getDefaultLeaderTurnBudget();
        final String reviewPolicy = HarnessSupport.trimToNull(manifest.getReviewPolicy());
        final Map<String, Object> metadata = HarnessSupport.copyMap(manifest.getMetadata());
        metadata.put(META_PACKAGE_SCHEMA, SquadPackageManifest.SCHEMA_V1);
        metadata.put(META_PACKAGE_DIGEST, digest);

        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, gateway.getDefaultActor());
        final HarnessStore store = gateway.getStore();

        if (store instanceof HarnessIncrementalStore) {
            return ((HarnessIncrementalStore) store).inWriteTransaction(
                    new HarnessIncrementalStore.WriteTransactionAction<SquadPackageRecord>() {
                        @Override
                        public SquadPackageRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                            long maxVersion = 0L;
                            for (HarnessEntityRecord row : ctx.listEntitiesByRef(
                                    HarnessEntityIndex.TYPE_SQUAD_PACKAGE, name)) {
                                SquadPackageRecord existing = row == null ? null : row.decode(SquadPackageRecord.class);
                                if (existing != null && name.equals(existing.getName())) {
                                    maxVersion = Math.max(maxVersion, existing.getVersion());
                                    if (existing.isActive()) {
                                        existing.setActive(false);
                                        HarnessEntityRecord updated = HarnessEntityIndex.fromSquadPackage(
                                                ctx.getTenantId(), ctx.getHarnessId(), existing);
                                        updated.setEntityVersion(row.getEntityVersion() + 1L);
                                        ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                                        ctx.appendEvent("squad_package.deactivated", HarnessEntityIndex.TYPE_SQUAD_PACKAGE,
                                                existing.getSquadPackageId(), updated.getEntityVersion(),
                                                HarnessSupport.actorKey(effectiveActor, gateway.getDefaultActor()),
                                                HarnessSupport.mapOf("name", name, "version", existing.getVersion()),
                                                updated.getPayloadJson(), null);
                                    }
                                }
                            }
                            long nextVersion = maxVersion + 1L;
                            String squadPackageId = name + "@v" + nextVersion;
                            SquadPackageRecord record = SquadPackageRecord.builder()
                                    .squadPackageId(squadPackageId)
                                    .scopeKey(scopeKey)
                                    .name(name)
                                    .version(nextVersion)
                                    .schema(SquadPackageManifest.SCHEMA_V1)
                                    .displayName(displayName)
                                    .description(manifest.getDescription())
                                    .leaderAgentId(leaderAgentId)
                                    .memberAgentIds(memberAgentIds)
                                    .requiredTags(requiredTags)
                                    .defaultLeaderTurnBudget(turnBudget)
                                    .reviewPolicy(reviewPolicy)
                                    .packageDigest(digest)
                                    .active(true)
                                    .metadata(metadata)
                                    .createdBy(HarnessSupport.copyActor(effectiveActor))
                                    .createdAtEpochMs(HarnessSupport.now())
                                    .build();
                            HarnessEntityRecord inserted = HarnessEntityIndex.fromSquadPackage(
                                    ctx.getTenantId(), ctx.getHarnessId(), record);
                            ctx.insertEntity(inserted);
                            ctx.appendEvent("package.installed", HarnessEntityIndex.TYPE_SQUAD_PACKAGE,
                                    squadPackageId, inserted.getEntityVersion(),
                                    HarnessSupport.actorKey(effectiveActor, gateway.getDefaultActor()),
                                    squadInstalledEventPayload(record),
                                    inserted.getPayloadJson(), null);
                            return record.copy();
                        }
                    });
        }

        SquadPackageRecord installed = HarnessSupport.write(store, new HarnessSupport.StateCommand<SquadPackageRecord>() {
            @Override
            public SquadPackageRecord apply(HarnessState state) {
                long maxVersion = 0L;
                for (SquadPackageRecord existing : state.getSquadPackages().values()) {
                    if (existing != null && name.equals(existing.getName())) {
                        existing.setActive(false);
                        maxVersion = Math.max(maxVersion, existing.getVersion());
                    }
                }
                long nextVersion = maxVersion + 1L;
                String squadPackageId = name + "@v" + nextVersion;
                SquadPackageRecord record = SquadPackageRecord.builder()
                        .squadPackageId(squadPackageId)
                        .scopeKey(scopeKey)
                        .name(name)
                        .version(nextVersion)
                        .schema(SquadPackageManifest.SCHEMA_V1)
                        .displayName(displayName)
                        .description(manifest.getDescription())
                        .leaderAgentId(leaderAgentId)
                        .memberAgentIds(memberAgentIds)
                        .requiredTags(requiredTags)
                        .defaultLeaderTurnBudget(turnBudget)
                        .reviewPolicy(reviewPolicy)
                        .packageDigest(digest)
                        .active(true)
                        .metadata(metadata)
                        .createdBy(HarnessSupport.copyActor(effectiveActor))
                        .createdAtEpochMs(HarnessSupport.now())
                        .build();
                state.getSquadPackages().put(squadPackageId, record);
                return record.copy();
            }
        });
        gateway.recordEvent("package.installed", installed.getSquadPackageId(),
                squadInstalledEventPayload(installed), effectiveActor);
        return installed;
    }

    public List<SquadPackageRecord> listActiveSquadPackages(String scopeKey) {
        List<SquadPackageRecord> active = new ArrayList<SquadPackageRecord>();
        HarnessStore store = gateway.getStore();
        if (store instanceof HarnessIncrementalStore) {
            List<HarnessEntityRecord> rows = ((HarnessIncrementalStore) store)
                    .listEntitiesByType(HarnessEntityIndex.TYPE_SQUAD_PACKAGE, scopeKey, "ACTIVE");
            for (HarnessEntityRecord row : rows) {
                SquadPackageRecord rec = row == null ? null : row.decode(SquadPackageRecord.class);
                if (rec != null && rec.isActive() && HarnessSupport.visibleScope(rec.getScopeKey(), scopeKey)) {
                    active.add(rec.copy());
                }
            }
        } else {
            HarnessState state = gateway.getState();
            for (SquadPackageRecord rec : state.getSquadPackages().values()) {
                if (rec != null && rec.isActive() && HarnessSupport.visibleScope(rec.getScopeKey(), scopeKey)) {
                    active.add(rec.copy());
                }
            }
        }
        Collections.sort(active, new Comparator<SquadPackageRecord>() {
            @Override
            public int compare(SquadPackageRecord left, SquadPackageRecord right) {
                int cmp = String.valueOf(left.getName()).compareTo(String.valueOf(right.getName()));
                return cmp != 0 ? cmp : Long.compare(right.getVersion(), left.getVersion());
            }
        });
        return active;
    }

    public SquadPackageDetail getSquadPackage(String name) {
        String key = HarnessSupport.requireText(name, "squad package name");
        List<SquadPackageRecord> versions = listSquadPackageVersions(key);
        if (versions.isEmpty()) {
            return null;
        }
        SquadPackageRecord active = null;
        for (SquadPackageRecord rec : versions) {
            if (rec != null && rec.isActive()) {
                active = rec.copy();
            }
        }
        return SquadPackageDetail.builder()
                .name(key)
                .active(active)
                .versions(versions)
                .build();
    }

    public List<SquadPackageRecord> listSquadPackageVersions(String name) {
        String key = HarnessSupport.requireText(name, "squad package name");
        List<SquadPackageRecord> result = new ArrayList<SquadPackageRecord>();
        HarnessStore store = gateway.getStore();
        if (store instanceof HarnessIncrementalStore) {
            for (HarnessEntityRecord row : ((HarnessIncrementalStore) store)
                    .listEntitiesByRef(HarnessEntityIndex.TYPE_SQUAD_PACKAGE, key)) {
                SquadPackageRecord rec = row == null ? null : row.decode(SquadPackageRecord.class);
                if (rec != null && key.equals(rec.getName())) {
                    result.add(rec.copy());
                }
            }
        } else {
            HarnessState state = gateway.getState();
            for (SquadPackageRecord rec : state.getSquadPackages().values()) {
                if (rec != null && key.equals(rec.getName())) {
                    result.add(rec.copy());
                }
            }
        }
        Collections.sort(result, new Comparator<SquadPackageRecord>() {
            @Override
            public int compare(SquadPackageRecord left, SquadPackageRecord right) {
                return Long.compare(left.getVersion(), right.getVersion());
            }
        });
        return result;
    }

    /** Reads {@code requiredTags} stored in an Agent blueprint's metadata. */
    public static List<String> extractAgentRequiredTags(AgentBlueprintRecord blueprint) {
        if (blueprint == null || blueprint.getMetadata() == null) {
            return Collections.emptyList();
        }
        Object raw = blueprint.getMetadata().get(META_REQUIRED_TAGS);
        if (!(raw instanceof Collection)) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (Object item : (Collection<?>) raw) {
            String trimmed = item == null ? null : HarnessSupport.trimToNull(String.valueOf(item));
            if (trimmed != null) {
                out.add(trimmed);
            }
        }
        return normalizeDistinctStrings(out);
    }

    /** Returns true when an Agent blueprint is marked {@code reviewEligible=true} in metadata. */
    public static boolean isReviewEligible(AgentBlueprintRecord blueprint) {
        if (blueprint == null || blueprint.getMetadata() == null) {
            return false;
        }
        Object raw = blueprint.getMetadata().get(META_REVIEW_ELIGIBLE);
        if (raw instanceof Boolean) {
            return ((Boolean) raw).booleanValue();
        }
        return raw != null && Boolean.parseBoolean(String.valueOf(raw).trim());
    }

    static List<String> normalizeDistinctStrings(List<String> values) {
        if (values == null || values.isEmpty()) {
            return new ArrayList<String>();
        }
        Set<String> set = new LinkedHashSet<String>();
        for (String item : values) {
            String trimmed = HarnessSupport.trimToNull(item);
            if (trimmed != null) {
                set.add(trimmed);
            }
        }
        return new ArrayList<String>(set);
    }

    private static String scanAgentManifestSecrets(AgentPackageManifest m) {
        String err = PackageSecretScanner.findViolation(m.getDisplayName(), "$.displayName");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getRole(), "$.role");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getModel(), "$.model");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getSystemPrompt(), "$.systemPrompt");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getDescription(), "$.description");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getCapabilities(), "$.capabilities");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getRequiredTags(), "$.requiredTags");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getAllowedTools(), "$.allowedTools");
        if (err != null) return err;
        return PackageSecretScanner.findViolation(m.getMetadata(), "$.metadata");
    }

    private static String scanSquadManifestSecrets(SquadPackageManifest m) {
        String err = PackageSecretScanner.findViolation(m.getDisplayName(), "$.displayName");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getDescription(), "$.description");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getLeaderAgentId(), "$.leaderAgentId");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getMemberAgentIds(), "$.memberAgentIds");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getRequiredTags(), "$.requiredTags");
        if (err != null) return err;
        err = PackageSecretScanner.findViolation(m.getReviewPolicy(), "$.reviewPolicy");
        if (err != null) return err;
        return PackageSecretScanner.findViolation(m.getMetadata(), "$.metadata");
    }

    private static String computeAgentDigest(AgentPackageManifest m, String schema, String name) {
        Map<String, Object> canonical = new LinkedHashMap<String, Object>();
        canonical.put("schema", schema);
        canonical.put("name", name);
        canonical.put("displayName", HarnessSupport.trimToNull(m.getDisplayName()));
        canonical.put("role", HarnessSupport.trimToNull(m.getRole()));
        canonical.put("model", HarnessSupport.trimToNull(m.getModel()));
        canonical.put("systemPrompt", m.getSystemPrompt());
        canonical.put("description", m.getDescription());
        canonical.put("scopeKey", HarnessSupport.normalizeScope(m.getScopeKey()));
        canonical.put("reviewEligible", Boolean.valueOf(m.isReviewEligible()));
        canonical.put("capabilities", normalizeDistinctStrings(m.getCapabilities()));
        canonical.put("requiredTags", normalizeDistinctStrings(m.getRequiredTags()));
        canonical.put("allowedTools", normalizeDistinctStrings(m.getAllowedTools()));
        canonical.put("metadata", HarnessSupport.copyMap(m.getMetadata()));
        return HarnessDigests.sha256Hex(HarnessJson.toJson(canonical));
    }

    private static String computeSquadDigest(SquadPackageManifest m,
                                             String schema,
                                             String name,
                                             String leaderId,
                                             List<String> members) {
        Map<String, Object> canonical = new LinkedHashMap<String, Object>();
        canonical.put("schema", schema);
        canonical.put("name", name);
        canonical.put("displayName", HarnessSupport.trimToNull(m.getDisplayName()));
        canonical.put("description", m.getDescription());
        canonical.put("scopeKey", HarnessSupport.normalizeScope(m.getScopeKey()));
        canonical.put("leaderAgentId", leaderId);
        canonical.put("memberAgentIds", members);
        canonical.put("requiredTags", normalizeDistinctStrings(m.getRequiredTags()));
        canonical.put("defaultLeaderTurnBudget", Integer.valueOf(m.getDefaultLeaderTurnBudget()));
        canonical.put("reviewPolicy", HarnessSupport.trimToNull(m.getReviewPolicy()));
        canonical.put("metadata", HarnessSupport.copyMap(m.getMetadata()));
        return HarnessDigests.sha256Hex(HarnessJson.toJson(canonical));
    }

    private static Map<String, Object> agentInstalledEventPayload(AgentBlueprintRecord record,
                                                                  String digest,
                                                                  String role,
                                                                  boolean reviewEligible,
                                                                  List<String> requiredTags) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("packageType", PACKAGE_TYPE_AGENT);
        payload.put("name", record.getName());
        payload.put("version", Long.valueOf(record.getVersion()));
        payload.put("blueprintId", record.getBlueprintId());
        payload.put("packageDigest", digest);
        payload.put("role", role);
        payload.put("reviewEligible", Boolean.valueOf(reviewEligible));
        payload.put("requiredTags", requiredTags);
        return payload;
    }

    private static Map<String, Object> squadInstalledEventPayload(SquadPackageRecord record) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("packageType", PACKAGE_TYPE_SQUAD);
        payload.put("name", record.getName());
        payload.put("version", Long.valueOf(record.getVersion()));
        payload.put("squadPackageId", record.getSquadPackageId());
        payload.put("packageDigest", record.getPackageDigest());
        payload.put("leaderAgentId", record.getLeaderAgentId());
        payload.put("memberAgentIds", record.getMemberAgentIds());
        payload.put("requiredTags", record.getRequiredTags());
        return payload;
    }

    private static String joinErrors(String prefix, List<String> errors) {
        StringBuilder sb = new StringBuilder(prefix).append(": ");
        for (int i = 0; i < errors.size(); i++) {
            if (i > 0) {
                sb.append("; ");
            }
            sb.append(errors.get(i));
        }
        return sb.toString();
    }
}
