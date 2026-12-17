package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.SingleOwnerAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerMessageRoutingGuard;
import io.github.lnyocly.ai4j.harness.peer.PeerSendRequest;
import io.github.lnyocly.ai4j.harness.peer.PeerSendResult;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;

/**
 * Verifies the Worker communication boundary:
 * <ul>
 *   <li>Workers cannot send direct PeerInbox messages (and WORKER_NODE auth denies SEND_PEER_MESSAGE);</li>
 *   <li>affiliated Resident CEO / parent Commander identities may inject steer into subordinate executions;</li>
 *   <li>unaffiliated supervisors and cross-subject foreign leases are rejected fail-closed.</li>
 * </ul>
 */
public class WorkerPeerAndSteerBoundaryTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-worker-boundary-");
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                            // Best-effort cleanup.
                        }
                    });
        }
    }

    private HarnessCommandGateway newGateway(String name) {
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve(name))
                .harnessId(name)
                .build());
        return new HarnessCommandGateway(store, HarnessContract.builder()
                .requiresCompletionEvidence(false)
                .build(), HarnessActor.agent("center"));
    }

    @Test
    public void workerPeerInboxMessagesAreRejectedFailClosedWhileCeoPeerMessagesRemainAllowed() {
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:worker_peer_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        h2.setUser("sa");
        h2.setPassword("");
        final JdbcPeerInboxStore store = new JdbcPeerInboxStore(
                h2, HarnessSqlDialect.H2, "center-peer", true, null, true);
        try {
            TenantContext.runWithTenant("tenant-a", new Runnable() {
                @Override
                public void run() {
                    assertWorkerSendRejected(store, "worker:impl-1", "worker:impl-2");
                    assertWorkerSendRejected(store, "worker-1", "worker-2");
                    assertWorkerSendRejected(store, "fleet-node:edge-1", "fleet-node:edge-2");
                    assertWorkerSendRejected(store, "worker:impl-1", "ceo:alice");

                    // CEO <-> CEO structured PeerRequest channel remains available.
                    PeerSendResult ceoMessage = store.send(PeerSendRequest.builder()
                            .senderActorId("ceo:alice")
                            .recipientActorId("ceo:bob")
                            .body("structured peer request")
                            .build());
                    Assert.assertNotNull(ceoMessage.getMessage().getMessageId());

                    // A Worker cannot reply through PeerInbox either.
                    try {
                        store.reply(ceoMessage.getMessage().getMessageId(), PeerSendRequest.builder()
                                .senderActorId("worker:impl-1")
                                .body("worker direct reply")
                                .build());
                        Assert.fail("worker reply via PeerInbox must be rejected");
                    } catch (HarnessValidationException expected) {
                        Assert.assertEquals(PeerMessageRoutingGuard.ERROR_WORKER_PEER_FORBIDDEN,
                                expected.getErrorCode());
                    }
                }
            });
        } finally {
            TenantContext.clear();
        }
    }

    private static void assertWorkerSendRejected(JdbcPeerInboxStore store, String sender, String recipient) {
        try {
            store.send(PeerSendRequest.builder()
                    .senderActorId(sender)
                    .recipientActorId(recipient)
                    .body("direct worker chat")
                    .build());
            Assert.fail("worker peer message must be rejected: " + sender + " -> " + recipient);
        } catch (HarnessValidationException expected) {
            Assert.assertEquals(PeerMessageRoutingGuard.ERROR_WORKER_PEER_FORBIDDEN,
                    expected.getErrorCode());
        }
    }

    @Test
    public void workerNodePeerMessagingIsRemovedFromAuthSubset() {
        Assert.assertFalse(AuthAction.SEND_PEER_MESSAGE.isWorkerNodeAllowed());
        Assert.assertTrue(AuthAction.READ_PEER_INBOX.isWorkerNodeAllowed());
        HarnessAuthorizer guarded = KernelGovernanceGuard.wrap(new SingleOwnerAuthorizer("tenant-a"));
        AuthPrincipal workerNode = AuthPrincipal.builder()
                .principalId("node:edge-1")
                .tenantId("tenant-a")
                .nodeId("edge-1")
                .role(TenantRole.WORKER_NODE)
                .build();
        AuthorizationDecision sendDenied = guarded.evaluate(AuthorizationRequest.builder()
                .principal(workerNode)
                .targetTenantId("tenant-a")
                .action(AuthAction.SEND_PEER_MESSAGE)
                .targetNodeId("edge-1")
                .build());
        Assert.assertFalse(sendDenied.isAllowed());
        Assert.assertEquals(HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                sendDenied.getErrorCode());
        Assert.assertTrue(guarded.evaluate(AuthorizationRequest.builder()
                .principal(workerNode)
                .targetTenantId("tenant-a")
                .action(AuthAction.READ_PEER_INBOX)
                .targetNodeId("edge-1")
                .build()).isAllowed());
    }

    @Test
    public void affiliatedResidentCeoAndParentCommanderMaySteerWhileForeignLeaseIsRejected() {
        HarnessCommandGateway gw = newGateway("steer-boundary");
        try {
            HarnessActor ownerAlice = HarnessActor.owner("alice");
            HarnessActor commander = HarnessActor.agent("commander-1");
            HarnessActor residentCeoAlice = HarnessActor.agent("resident-ceo:alice");
            HarnessActor residentCeoBob = HarnessActor.agent("resident-ceo:bob");

            // 1. Parent Commander (parentExecutionId lineage) may steer its subordinate execution.
            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-steer-parent")
                    .scopeKey("repo-a")
                    .title("Commander lineage task")
                    .build(), ownerAlice);
            ExecutionRecord parentExec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-steer-parent")
                    .taskId(task.getTaskId())
                    .scopeKey("repo-a")
                    .agentId("commander-1")
                    .build(), ownerAlice);
            ExecutionRecord claimedParent = gw.claimExecution(parentExec.getExecutionId(),
                    "worker-cmd-1", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimedParent.getExecutionId())
                    .leaseId(claimedParent.getLeaseId())
                    .fencingToken(claimedParent.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("commander slice done")
                    .build());
            ExecutionRecord childExec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-steer-child")
                    .taskId(task.getTaskId())
                    .scopeKey("repo-a")
                    .parentExecutionId(parentExec.getExecutionId())
                    .agentId("worker-agent")
                    .build(), ownerAlice);
            SteerRecord parentSteer = gw.steer(childExec.getExecutionId(), task.getTaskId(),
                    childExec.getVersion(), "focus on the failing edge case", commander);
            Assert.assertEquals(SteerStatus.PENDING, parentSteer.getStatus());
            Assert.assertEquals("commander-1", parentSteer.getActor().getId());

            // 2. Resident CEO bound to the owner person may steer that owner's execution (even while leased).
            TaskRecord ceoTask = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-steer-ceo")
                    .scopeKey("repo-ceo")
                    .title("Resident CEO task")
                    .build(), ownerAlice);
            ExecutionRecord ceoExec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-steer-ceo")
                    .taskId(ceoTask.getTaskId())
                    .scopeKey("repo-ceo")
                    .agentId("worker-agent")
                    .build(), ownerAlice);
            ExecutionRecord leased = gw.claimExecution(ceoExec.getExecutionId(), "worker:alice:1", 60_000L);
            SteerRecord ceoSteer = gw.steer(leased.getExecutionId(), ceoTask.getTaskId(),
                    leased.getVersion(), "align output with acceptance evidence", residentCeoAlice);
            Assert.assertEquals(SteerStatus.PENDING, ceoSteer.getStatus());

            // 3. Foreign Resident CEO crossing into another owner's leased execution is rejected.
            try {
                gw.steer(leased.getExecutionId(), ceoTask.getTaskId(),
                        gw.getExecution(leased.getExecutionId()).getVersion(),
                        "cross-subject steer", residentCeoBob);
                Assert.fail("foreign Resident CEO must be rejected by foreign lease fence");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(SteerAuthorizationPolicy.ERROR_FOREIGN_LEASE, expected.getErrorCode());
            }

            // 4. Unaffiliated supervisor identities are rejected fail-closed.
            for (HarnessActor outsider : new HarnessActor[]{
                    HarnessActor.agent("commander-outsider"),
                    HarnessActor.worker("worker:alice:1"),
                    HarnessActor.unknown("ghost")}) {
                try {
                    gw.steer(leased.getExecutionId(), ceoTask.getTaskId(),
                            gw.getExecution(leased.getExecutionId()).getVersion(),
                            "out of boundary steer", outsider);
                    Assert.fail("unaffiliated supervisor must not steer: " + outsider);
                } catch (HarnessValidationException expected) {
                    Assert.assertEquals(SteerAuthorizationPolicy.ERROR_STEER_FORBIDDEN,
                            expected.getErrorCode());
                }
            }

            // 5. Human/owner supervisors keep existing unrestricted steer authority.
            SteerRecord humanSteer = gw.steer(leased.getExecutionId(), ceoTask.getTaskId(),
                    gw.getExecution(leased.getExecutionId()).getVersion(),
                    "human override", HarnessActor.human("carol"));
            Assert.assertEquals(SteerStatus.PENDING, humanSteer.getStatus());
        } finally {
            gw.close();
        }
    }
}