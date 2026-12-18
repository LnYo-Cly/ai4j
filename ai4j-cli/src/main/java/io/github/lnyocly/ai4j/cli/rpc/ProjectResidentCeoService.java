package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoAction;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoActionContext;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoAuthorizationDecision;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoAuthorizationPolicy;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoPolicyMode;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoProfile;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoProposal;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoRotationResult;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoSenderTrust;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoSessionRotator;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoSessionState;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoSingleFlightLock;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoTrustedSender;
import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessJson;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Project-isolated Resident CEO state service keyed by {@code (projectId, personId)}.
 *
 * <p>Each profile is stored under {@code ~/.ai4j/resident-ceo/<project>/<owner>/profile.json}
 * alongside its session state and Tier 1 proposals in {@code state.json}, guarded by a
 * per-profile file lock ({@code profile.lock}) and the in-process
 * {@link ResidentCeoSingleFlightLock}. Switching projects or workspaces therefore never
 * overwrites another project's Resident CEO profile, session or proposals.</p>
 */
final class ProjectResidentCeoService {

    static final String ERROR_PROPOSAL_NOT_FOUND = "RESIDENT_CEO_PROPOSAL_NOT_FOUND";
    static final String ERROR_PROPOSAL_DECIDED = "RESIDENT_CEO_PROPOSAL_ALREADY_DECIDED";
    static final String ERROR_REASON_REQUIRED = "RESIDENT_CEO_REJECT_REASON_REQUIRED";
    static final String ERROR_TIER2_FORBIDDEN = "RESIDENT_CEO_TIER2_PERMANENTLY_DENIED";
    static final String ERROR_INVALID_POLICY = "RESIDENT_CEO_INVALID_POLICY";
    static final String ERROR_PROJECT_REQUIRED = "RESIDENT_CEO_PROJECT_REQUIRED";

    private final Path storageRoot;
    private final ResidentCeoAuthorizationPolicy authorizationPolicy = new ResidentCeoAuthorizationPolicy();
    private final ResidentCeoSingleFlightLock singleFlight = new ResidentCeoSingleFlightLock();
    private final ResidentCeoSessionRotator sessionRotator = new ResidentCeoSessionRotator();
    private final ConcurrentHashMap<String, ProfileState> states = new ConcurrentHashMap<String, ProfileState>();

    ProjectResidentCeoService(Path storageRoot) {
        this.storageRoot = (storageRoot == null
                ? Paths.get(System.getProperty("user.home", "."), ".ai4j", "resident-ceo")
                : storageRoot).toAbsolutePath().normalize();
    }

    Path storageRoot() {
        return storageRoot;
    }

    Path profileDir(String projectId, String ownerId) {
        return storageRoot.resolve(sanitizeSegment(projectId, "project"))
                .resolve(sanitizeSegment(ownerId, "owner"));
    }

    synchronized ProfileState stateFor(String projectId, String ownerId) {
        String project = AmbientSupport.requireNonBlank(projectId, "projectId");
        String owner = AmbientSupport.trimToNull(ownerId) == null ? "owner" : ownerId.trim();
        String key = project + ":" + owner;
        ProfileState existing = states.get(key);
        if (existing != null) {
            return existing;
        }
        ProfileState loaded = loadFromDisk(project, owner);
        states.put(key, loaded);
        return loaded;
    }

    Map<String, Object> profileView(String projectId, String ownerId) {
        ProfileState state = stateFor(projectId, ownerId);
        synchronized (state) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            Map<String, Object> profileView = new LinkedHashMap<String, Object>();
            profileView.put("projectId", state.profile.getProjectId());
            profileView.put("personId", state.profile.getPersonId());
            profileView.put("readOnly", Boolean.valueOf(state.profile.isReadOnly()));
            profileView.put("mcpDisabled", Boolean.valueOf(state.profile.isMcpDisabled()));
            profileView.put("policy", state.profile.getPolicy().wireValue());
            List<Map<String, Object>> senders = new ArrayList<Map<String, Object>>();
            if (state.profile.getTrustedSenders() != null) {
                for (ResidentCeoTrustedSender sender : state.profile.getTrustedSenders()) {
                    if (sender == null) {
                        continue;
                    }
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("actorId", sender.getActorId());
                    row.put("displayName", sender.getDisplayName());
                    row.put("trustLevel", sender.getTrustLevel() == null ? null : sender.getTrustLevel().wireValue());
                    senders.add(row);
                }
            }
            profileView.put("trustedSenders", senders);
            profileView.put("maxIdleMs", Long.valueOf(state.profile.getMaxIdleMs()));
            profileView.put("maxInputTokens", Long.valueOf(state.profile.getMaxInputTokens()));
            profileView.put("maxTurns", Integer.valueOf(state.profile.getMaxTurns()));
            out.put("profile", profileView);
            out.put("session", state.session);
            out.put("pendingProposals", Integer.valueOf(countPending(state.proposals)));
            out.put("lastWakeReceipt", state.lastWakeReceipt);
            out.put("storageDir", state.dir.toString());
            return out;
        }
    }

    Map<String, Object> updateProfile(String projectId,
                                      String ownerId,
                                      String policyWire,
                                      List<Map<String, Object>> trustedSenderMaps) {
        ProfileState state = stateFor(projectId, ownerId);
        synchronized (state) {
            ResidentCeoProfile updatedProfile = state.profile;
            if (policyWire != null) {
                ResidentCeoPolicyMode mode = ResidentCeoPolicyMode.fromWire(policyWire);
                if (mode == null) {
                    throw new IllegalArgumentException(
                            ERROR_INVALID_POLICY + ": unknown policy mode '" + policyWire + "'");
                }
                updatedProfile = updatedProfile.toBuilder().policy(mode).build();
            }
            if (trustedSenderMaps != null) {
                List<ResidentCeoTrustedSender> senders = new ArrayList<ResidentCeoTrustedSender>();
                for (Map<String, Object> raw : trustedSenderMaps) {
                    if (raw == null) {
                        continue;
                    }
                    String actorId = firstNonBlank(raw.get("actorId"), raw.get("id"));
                    if (actorId == null) {
                        throw new IllegalArgumentException(ERROR_INVALID_POLICY + ": trusted sender actorId is required");
                    }
                    String trustRaw = str(raw.get("trustLevel"));
                    ResidentCeoSenderTrust trust = trustRaw == null
                            ? ResidentCeoSenderTrust.MANUAL
                            : ResidentCeoSenderTrust.fromWire(trustRaw);
                    if (trust == null) {
                        throw new IllegalArgumentException(ERROR_INVALID_POLICY + ": unknown trust level '" + trustRaw + "'");
                    }
                    senders.add(ResidentCeoTrustedSender.builder()
                            .actorId(actorId)
                            .displayName(str(raw.get("displayName")))
                            .trustLevel(trust)
                            .build());
                }
                updatedProfile = updatedProfile.toBuilder().trustedSenders(senders).build();
            }
            updatedProfile = updatedProfile.toBuilder().readOnly(true).mcpDisabled(true).build();
            state.profile = updatedProfile;
            persist(state);
            return profileView(projectId, ownerId);
        }
    }

    Map<String, Object> resetSession(String projectId, String ownerId, String reason) {
        ProfileState state = stateFor(projectId, ownerId);
        synchronized (state) {
            return singleFlight.runExclusive(state.profile, new ResidentCeoSingleFlightLock.ResidentCeoWork<Map<String, Object>>() {
                @Override
                public Map<String, Object> run() {
                    ResidentCeoRotationResult result = sessionRotator.rotateNow(
                            state.profile, state.session, System.currentTimeMillis(),
                            reason == null || reason.trim().isEmpty() ? "manual_reset" : reason.trim());
                    if (result.getNextState() != null) {
                        state.session = result.getNextState();
                    }
                    state.lastWakeReceipt = receipt(result);
                    persist(state);
                    return receipt(result);
                }
            });
        }
    }

    List<ResidentCeoProposal> proposals(String projectId, String ownerId) {
        ProfileState state = stateFor(projectId, ownerId);
        synchronized (state) {
            return new ArrayList<ResidentCeoProposal>(state.proposals);
        }
    }

    /**
     * Evaluates a Tier 1 (or any) action through {@link ResidentCeoAuthorizationPolicy}. When
     * the policy returns a pending-approval proposal it is stored durably inside the exact
     * project/owner profile; Tier 2 actions are denied fail-closed with no proposal stored.
     */
    ResidentCeoAuthorizationDecision evaluateAction(String projectId,
                                                    String ownerId,
                                                    ResidentCeoAction action,
                                                    ResidentCeoActionContext context) {
        ProfileState state = stateFor(projectId, ownerId);
        synchronized (state) {
            ResidentCeoAuthorizationDecision decision = authorizationPolicy.evaluate(action, state.profile, context);
            if (decision.isRequiresApproval() && decision.getProposal() != null) {
                state.proposals.add(decision.getProposal());
                persist(state);
            }
            return decision;
        }
    }

    Map<String, Object> approveProposal(String projectId,
                                        String ownerId,
                                        String proposalId,
                                        String actorId,
                                        String targetNodeId,
                                        String agentId,
                                        boolean trustSender) {
        ProfileState state = stateFor(projectId, ownerId);
        synchronized (state) {
            ResidentCeoProposal proposal = findProposal(state, proposalId);
            if (proposal == null) {
                throw new IllegalArgumentException(ERROR_PROPOSAL_NOT_FOUND + ": " + proposalId);
            }
            if (!ResidentCeoProposal.STATUS_PENDING_APPROVAL.equals(proposal.getStatus())) {
                throw new IllegalStateException(ERROR_PROPOSAL_DECIDED
                        + ": proposal " + proposalId + " is already " + proposal.getStatus());
            }
            ResidentCeoAction action = proposal.getAction();
            if (action != null && action.isTier2()) {
                throw new SecurityException(ERROR_TIER2_FORBIDDEN + ": " + action.wireValue()
                        + " can never be approved for a Resident CEO");
            }
            ResidentCeoActionContext effectiveContext = ResidentCeoActionContext.builder()
                    .callerActorId(actorId)
                    .senderActorId(proposal.getRequesterActorId())
                    .leaseOwnerPersonId(state.profile.getPersonId())
                    .highConfidenceSurfaceOverlap(false)
                    .targetRef(targetNodeId != null ? targetNodeId : proposal.getTargetRef())
                    .summary(proposal.getSummary())
                    .build();
            ResidentCeoAuthorizationDecision recheck = authorizationPolicy.evaluate(action, state.profile, effectiveContext);
            if (!recheck.isAllowed() && action != null && action.isTier2()) {
                throw new SecurityException(ERROR_TIER2_FORBIDDEN + ": " + recheck.getMessage());
            }
            long now = System.currentTimeMillis();
            proposal.setStatus(ResidentCeoProposal.STATUS_APPROVED);
            proposal.setDecidedByActorId(actorId);
            proposal.setDecidedAtEpochMs(now);
            proposal.setApprovedTargetNodeId(targetNodeId);
            proposal.setApprovedAgentId(agentId);
            if (trustSender && proposal.getRequesterActorId() != null) {
                addTrustedSender(state, proposal.getRequesterActorId(), ResidentCeoSenderTrust.AUTO_DELEGATE);
            }
            persist(state);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("proposal", proposal);
            out.put("approved", Boolean.TRUE);
            out.put("policy", state.profile.getPolicy().wireValue());
            return out;
        }
    }

    Map<String, Object> rejectProposal(String projectId,
                                       String ownerId,
                                       String proposalId,
                                       String actorId,
                                       String reason) {
        if (reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException(ERROR_REASON_REQUIRED + ": a non-empty reason is required");
        }
        ProfileState state = stateFor(projectId, ownerId);
        synchronized (state) {
            ResidentCeoProposal proposal = findProposal(state, proposalId);
            if (proposal == null) {
                throw new IllegalArgumentException(ERROR_PROPOSAL_NOT_FOUND + ": " + proposalId);
            }
            if (!ResidentCeoProposal.STATUS_PENDING_APPROVAL.equals(proposal.getStatus())) {
                throw new IllegalStateException(ERROR_PROPOSAL_DECIDED
                        + ": proposal " + proposalId + " is already " + proposal.getStatus());
            }
            proposal.setStatus(ResidentCeoProposal.STATUS_REJECTED);
            proposal.setRejectionReason(reason.trim());
            proposal.setDecidedByActorId(actorId);
            proposal.setDecidedAtEpochMs(System.currentTimeMillis());
            persist(state);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("proposal", proposal);
            out.put("rejected", Boolean.TRUE);
            return out;
        }
    }

    private static void addTrustedSender(ProfileState state, String actorId, ResidentCeoSenderTrust trust) {
        List<ResidentCeoTrustedSender> senders = new ArrayList<ResidentCeoTrustedSender>();
        boolean replaced = false;
        if (state.profile.getTrustedSenders() != null) {
            for (ResidentCeoTrustedSender existing : state.profile.getTrustedSenders()) {
                if (existing != null && actorId.equals(existing.getActorId())) {
                    senders.add(existing.toBuilder().trustLevel(trust).build());
                    replaced = true;
                } else if (existing != null) {
                    senders.add(existing);
                }
            }
        }
        if (!replaced) {
            senders.add(ResidentCeoTrustedSender.builder().actorId(actorId).trustLevel(trust).build());
        }
        state.profile = state.profile.toBuilder().trustedSenders(senders).build();
    }

    private static ResidentCeoProposal findProposal(ProfileState state, String proposalId) {
        if (proposalId == null) {
            return null;
        }
        for (ResidentCeoProposal proposal : state.proposals) {
            if (proposal != null && proposalId.equals(proposal.getProposalId())) {
                return proposal;
            }
        }
        return null;
    }

    private static int countPending(List<ResidentCeoProposal> proposals) {
        int count = 0;
        for (ResidentCeoProposal proposal : proposals) {
            if (proposal != null && ResidentCeoProposal.STATUS_PENDING_APPROVAL.equals(proposal.getStatus())) {
                count++;
            }
        }
        return count;
    }

    private static Map<String, Object> receipt(ResidentCeoRotationResult result) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("rotated", Boolean.valueOf(result.isRotated()));
        out.put("reason", result.getReason());
        out.put("previousSessionId", result.getPreviousSessionId());
        out.put("nextSessionId", result.getNextSessionId());
        out.put("coldStartSummary", result.getColdStartSummary());
        return out;
    }

    // ---- Disk persistence (per-profile directory + file lock) ----

    private ProfileState loadFromDisk(String projectId, String ownerId) {
        Path dir = profileDir(projectId, ownerId);
        Path profileFile = dir.resolve("profile.json");
        Path stateFile = dir.resolve("state.json");
        ResidentCeoProfile profile = defaultProfile(projectId, ownerId);
        ResidentCeoSessionState session = null;
        List<ResidentCeoProposal> proposals = new ArrayList<ResidentCeoProposal>();
        if (Files.isRegularFile(profileFile)) {
            try {
                String text = new String(Files.readAllBytes(profileFile), StandardCharsets.UTF_8);
                ResidentCeoProfile loaded = HarnessJson.fromJson(text, ResidentCeoProfile.class);
                if (loaded != null) {
                    profile = loaded.toBuilder()
                            .projectId(projectId)
                            .personId(ownerId)
                            .readOnly(true)
                            .mcpDisabled(true)
                            .build();
                }
            } catch (IOException ignored) {
                profile = defaultProfile(projectId, ownerId);
            }
        }
        if (Files.isRegularFile(stateFile)) {
            try {
                String text = new String(Files.readAllBytes(stateFile), StandardCharsets.UTF_8);
                ObjectNode root = CliJson.parseObjectOrNull(text);
                if (root != null) {
                    if (root.has("session") && root.get("session").isObject()) {
                        session = HarnessJson.fromJson(root.get("session").toString(), ResidentCeoSessionState.class);
                    }
                    JsonNode props = root.get("proposals");
                    if (props != null && props.isArray()) {
                        for (int i = 0; i < props.size(); i++) {
                            ResidentCeoProposal proposal = HarnessJson.fromJson(
                                    props.get(i).toString(), ResidentCeoProposal.class);
                            if (proposal != null) {
                                proposals.add(proposal);
                            }
                        }
                    }
                }
            } catch (IOException ignored) {
                // corrupt state falls back to fresh session with no proposals
            }
        }
        if (session == null) {
            session = ResidentCeoSessionState.builder()
                    .sessionId("session-" + AmbientSupport.sha256Hex(profile.key()).substring(0, 12) + "-0")
                    .lastActivityEpochMs(System.currentTimeMillis())
                    .build();
        }
        return new ProfileState(dir, profileFile, stateFile, profile, session, proposals);
    }

    private void persist(ProfileState state) {
        try {
            Files.createDirectories(state.dir);
            Path lockFile = state.dir.resolve("profile.lock");
            try (FileChannel channel = FileChannel.open(lockFile,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                FileLock lock = channel.lock();
                try {
                    Files.write(state.profileFile,
                            CliJson.toJson(state.profile).getBytes(StandardCharsets.UTF_8));
                    ObjectNode root = CliJson.newObject();
                    root.put("sessionId", state.session.getSessionId());
                    root.set("session", CliJson.valueToTree(state.session));
                    ArrayNode arr = root.putArray("proposals");
                    for (ResidentCeoProposal proposal : state.proposals) {
                        arr.add(CliJson.valueToTree(proposal));
                    }
                    Files.write(state.stateFile, CliJson.toJson(root).getBytes(StandardCharsets.UTF_8));
                } finally {
                    lock.release();
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to persist Resident CEO profile under " + state.dir, ex);
        }
    }

    private static ResidentCeoProfile defaultProfile(String projectId, String ownerId) {
        return ResidentCeoProfile.builder()
                .projectId(projectId)
                .personId(ownerId)
                .readOnly(true)
                .mcpDisabled(true)
                .policy(ResidentCeoPolicyMode.ADVISORY_ONLY)
                .build();
    }

    private static String sanitizeSegment(String raw, String fallback) {
        String trimmed = AmbientSupport.trimToNull(raw);
        if (trimmed == null) {
            return fallback;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String out = sb.toString();
        if (out.isEmpty() || ".".equals(out) || "..".equals(out)) {
            return AmbientSupport.sha256Hex(trimmed).substring(0, 16);
        }
        return out;
    }

    private static String str(Object value) {
        return value == null ? null : AmbientSupport.trimToNull(String.valueOf(value));
    }

    private static String firstNonBlank(Object a, Object b) {
        String first = str(a);
        return first != null ? first : str(b);
    }

    /** Per-(projectId, personId) in-memory state mirroring one persisted profile directory. */
    static final class ProfileState {
        final Path dir;
        final Path profileFile;
        final Path stateFile;
        ResidentCeoProfile profile;
        ResidentCeoSessionState session;
        final List<ResidentCeoProposal> proposals;
        Map<String, Object> lastWakeReceipt;

        ProfileState(Path dir,
                     Path profileFile,
                     Path stateFile,
                     ResidentCeoProfile profile,
                     ResidentCeoSessionState session,
                     List<ResidentCeoProposal> proposals) {
            this.dir = dir;
            this.profileFile = profileFile;
            this.stateFile = stateFile;
            this.profile = profile;
            this.session = session;
            this.proposals = proposals;
        }
    }
}
