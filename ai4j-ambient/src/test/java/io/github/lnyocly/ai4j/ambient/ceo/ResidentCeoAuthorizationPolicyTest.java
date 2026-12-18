package io.github.lnyocly.ai4j.ambient.ceo;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Verifies the project-isolated Resident CEO three-tier fail-closed authorization matrix,
 * foreign-lease steer blocking, trusted-sender auto-delegate vs. pending-approval proposal,
 * cross-project isolation, single-flight serialization, and deterministic session rotation.
 */
public class ResidentCeoAuthorizationPolicyTest {

    private final ResidentCeoAuthorizationPolicy policy = new ResidentCeoAuthorizationPolicy();

    private static ResidentCeoProfile profile(String projectId, String personId, ResidentCeoPolicyMode mode) {
        return ResidentCeoProfile.builder()
                .projectId(projectId)
                .personId(personId)
                .policy(mode)
                .trustedSenders(Collections.singletonList(ResidentCeoTrustedSender.builder()
                        .actorId("ceo:bob")
                        .displayName("Bob")
                        .trustLevel(ResidentCeoSenderTrust.AUTO_DELEGATE)
                        .build()))
                .build();
    }

    private static ResidentCeoActionContext ctx(String sender, String leaseOwner) {
        return ResidentCeoActionContext.builder()
                .senderActorId(sender)
                .leaseOwnerPersonId(leaseOwner)
                .targetRef("task-1")
                .summary("summary")
                .build();
    }

    @Test
    public void tier0ActionsAutoAllowedAndSteerRequiresSameOwner() {
        ResidentCeoProfile p = profile("proj-a", "alice", ResidentCeoPolicyMode.ADVISORY_ONLY);
        ResidentCeoActionContext sameOwner = ctx("ceo:bob", "alice");

        ResidentCeoAuthorizationDecision ask = policy.evaluate(ResidentCeoAction.PEER_ASK, p, sameOwner);
        Assert.assertTrue(ask.isAllowed());
        Assert.assertEquals(0, ask.getTier());

        ResidentCeoAuthorizationDecision reply = policy.evaluate(ResidentCeoAction.PEER_REPLY, p, sameOwner);
        Assert.assertTrue(reply.isAllowed());

        ResidentCeoAuthorizationDecision steer = policy.evaluate(ResidentCeoAction.RUNTIME_STEER, p, sameOwner);
        Assert.assertTrue(steer.isAllowed());

        ResidentCeoAuthorizationDecision foreignSteer = policy.evaluate(
                ResidentCeoAction.RUNTIME_STEER, p, ctx("ceo:bob", "bob"));
        Assert.assertFalse("Foreign owner lease steer must fail-closed", foreignSteer.isAllowed());
        Assert.assertEquals("foreign_lease_blocked", foreignSteer.getReasonCode());
    }

    @Test
    public void tier2ActionsArePermanentlyDeniedRegardlessOfPolicyOrWhitelist() {
        ResidentCeoAction[] tier2 = new ResidentCeoAction[]{
                ResidentCeoAction.MERGE_PR,
                ResidentCeoAction.TASK_COMPLETE,
                ResidentCeoAction.REVIEW_CONSENT,
                ResidentCeoAction.FORCE_TAKEOVER,
                ResidentCeoAction.MODIFY_CI_GATE
        };
        for (ResidentCeoPolicyMode mode : ResidentCeoPolicyMode.values()) {
            ResidentCeoProfile p = profile("proj-a", "alice", mode);
            ResidentCeoActionContext c = ctx("ceo:bob", "alice");
            for (ResidentCeoAction action : tier2) {
                ResidentCeoAuthorizationDecision decision = policy.evaluate(action, p, c);
                Assert.assertFalse("Tier 2 must be denied: " + action, decision.isAllowed());
                Assert.assertFalse("Tier 2 must never be approval-gated", decision.isRequiresApproval());
                Assert.assertEquals(ResidentCeoAuthorizationDecision.REASON_TIER2_DENIED, decision.getReasonCode());
            }
        }
    }

    @Test
    public void tier1UnderAdvisoryOnlyRoutesToPendingApprovalProposal() {
        ResidentCeoProfile p = profile("proj-a", "alice", ResidentCeoPolicyMode.ADVISORY_ONLY);
        ResidentCeoAuthorizationDecision decision = policy.evaluate(
                ResidentCeoAction.PROMOTE_AND_DISPATCH, p, ctx("ceo:bob", "alice"));
        Assert.assertFalse(decision.isAllowed());
        Assert.assertTrue(decision.isRequiresApproval());
        Assert.assertNotNull(decision.getProposal());
        Assert.assertEquals(ResidentCeoProposal.STATUS_PENDING_APPROVAL, decision.getProposal().getStatus());
        Assert.assertEquals("proj-a", decision.getProposal().getProjectId());
    }

    @Test
    public void tier1UnderApprovalGatedRequiresAutoDelegateWhitelistAndNoOverlap() {
        ResidentCeoProfile p = profile("proj-a", "alice", ResidentCeoPolicyMode.APPROVAL_GATED);

        ResidentCeoAuthorizationDecision trusted = policy.evaluate(
                ResidentCeoAction.PROMOTE_AND_DISPATCH, p, ctx("ceo:bob", "alice"));
        Assert.assertTrue("Trusted auto-delegate sender should auto-run without overlap", trusted.isAllowed());

        ResidentCeoAuthorizationDecision untrusted = policy.evaluate(
                ResidentCeoAction.PROMOTE_AND_DISPATCH, p, ctx("ceo:stranger", "alice"));
        Assert.assertFalse(untrusted.isAllowed());
        Assert.assertTrue(untrusted.isRequiresApproval());
        Assert.assertEquals(ResidentCeoAuthorizationDecision.REASON_PENDING_APPROVAL_UNTRUSTED,
                untrusted.getReasonCode());

        ResidentCeoActionContext overlap = ctx("ceo:bob", "alice");
        overlap.setHighConfidenceSurfaceOverlap(true);
        ResidentCeoAuthorizationDecision overlapped = policy.evaluate(
                ResidentCeoAction.PROMOTE_AND_DISPATCH, p, overlap);
        Assert.assertFalse("High-confidence overlap must block auto-dispatch", overlapped.isAllowed());
        Assert.assertTrue(overlapped.isRequiresApproval());
        Assert.assertEquals(ResidentCeoAuthorizationDecision.REASON_PENDING_APPROVAL_OVERLAP,
                overlapped.getReasonCode());
    }

    @Test
    public void sandboxViolationDenied() {
        ResidentCeoProfile p = profile("proj-a", "alice", ResidentCeoPolicyMode.APPROVAL_GATED).toBuilder()
                .readOnly(false)
                .build();
        ResidentCeoAuthorizationDecision decision = policy.evaluate(
                ResidentCeoAction.PEER_ASK, p, ctx("ceo:bob", "alice"));
        Assert.assertFalse(decision.isAllowed());
        Assert.assertEquals(ResidentCeoAuthorizationDecision.REASON_SANDBOX_VIOLATION, decision.getReasonCode());
    }

    @Test
    public void crossProjectProfilesAndHistoryAreIsolated() {
        ResidentCeoProfileRegistry registry = new ResidentCeoProfileRegistry();
        ResidentCeoProfile a = profile("proj-a", "alice", ResidentCeoPolicyMode.APPROVAL_GATED);
        ResidentCeoProfile b = profile("proj-b", "alice", ResidentCeoPolicyMode.ADVISORY_ONLY);
        registry.register(a);
        registry.register(b);

        Assert.assertEquals(2, registry.size());
        Assert.assertEquals("proj-a:alice", a.key());
        Assert.assertEquals("proj-b:alice", b.key());
        Assert.assertEquals(ResidentCeoPolicyMode.APPROVAL_GATED,
                registry.get("proj-a", "alice").getPolicy());
        Assert.assertEquals(ResidentCeoPolicyMode.ADVISORY_ONLY,
                registry.get("proj-b", "alice").getPolicy());

        registry.appendHistory(a, "a-event");
        registry.appendHistory(b, "b-event");
        Assert.assertEquals(Collections.singletonList("a-event"), registry.history(a));
        Assert.assertEquals(Collections.singletonList("b-event"), registry.history(b));

        // Trusted sender in proj-a must not leak into proj-b (different trusted set).
        ResidentCeoProfile c = ResidentCeoProfile.builder()
                .projectId("proj-c").personId("alice").policy(ResidentCeoPolicyMode.APPROVAL_GATED).build();
        ResidentCeoAuthorizationDecision decision = policy.evaluate(
                ResidentCeoAction.PROMOTE_AND_DISPATCH, c, ctx("ceo:bob", "alice"));
        Assert.assertFalse(decision.isAllowed());
        Assert.assertTrue(decision.isRequiresApproval());
    }

    @Test
    public void sessionRotationTriggersOnTurnsTokensAndIdleWithDeterministicSummary() {
        ResidentCeoSessionRotator rotator = new ResidentCeoSessionRotator();
        ResidentCeoProfile p = ResidentCeoProfile.builder()
                .projectId("proj-a").personId("alice")
                .maxTurns(3).maxInputTokens(1000L).maxIdleMs(60000L).build();

        ResidentCeoSessionState state = ResidentCeoSessionState.builder()
                .sessionId("session-0")
                .lastActivityEpochMs(1000L)
                .inputTokens(0L).turns(0)
                .openRequestIds(Collections.singletonList("peer-req-1"))
                .recentNotes(Collections.singletonList("note"))
                .build();

        // Under budget -> no rotation.
        state.recordTurn(100L, 2000L);
        Assert.assertFalse(rotator.rotateIfNeeded(p, state, 3000L).isRotated());

        // Exceed turns -> rotate.
        state.recordTurn(100L, 3000L);
        state.recordTurn(100L, 4000L);
        ResidentCeoRotationResult byTurns = rotator.rotateIfNeeded(p, state, 5000L);
        Assert.assertTrue(byTurns.isRotated());
        Assert.assertEquals(ResidentCeoSessionRotator.REASON_TURNS_EXCEEDED, byTurns.getReason());
        Assert.assertEquals(0, byTurns.getNextState().getTurns());
        Assert.assertEquals(0L, byTurns.getNextState().getInputTokens());
        Assert.assertTrue(byTurns.getColdStartSummary().contains("peer-req-1"));

        // Determinism: same inputs => identical cold-start summary.
        ResidentCeoRotationResult repeat = rotator.rotateIfNeeded(p, state, 5000L);
        Assert.assertEquals(byTurns.getColdStartSummary(), repeat.getColdStartSummary());
        Assert.assertEquals(byTurns.getNextSessionId(), repeat.getNextSessionId());

        // Token budget rotation.
        ResidentCeoSessionState tokenState = ResidentCeoSessionState.builder()
                .sessionId("session-tok").lastActivityEpochMs(1000L).inputTokens(1500L).turns(1).build();
        ResidentCeoRotationResult byTokens = rotator.rotateIfNeeded(p, tokenState, 2000L);
        Assert.assertTrue(byTokens.isRotated());
        Assert.assertEquals(ResidentCeoSessionRotator.REASON_INPUT_TOKENS_EXCEEDED, byTokens.getReason());

        // Idle budget rotation.
        ResidentCeoSessionState idleState = ResidentCeoSessionState.builder()
                .sessionId("session-idle").lastActivityEpochMs(1000L).inputTokens(10L).turns(1).build();
        ResidentCeoRotationResult byIdle = rotator.rotateIfNeeded(p, idleState, 1000L + 60000L);
        Assert.assertTrue(byIdle.isRotated());
        Assert.assertEquals(ResidentCeoSessionRotator.REASON_IDLE_EXCEEDED, byIdle.getReason());
    }

    @Test
    public void singleFlightSerializesSameProjectButNotDifferentProjects() throws Exception {
        final ResidentCeoSingleFlightLock lock = new ResidentCeoSingleFlightLock();
        final ResidentCeoProfile pa = profile("proj-a", "alice", ResidentCeoPolicyMode.ADVISORY_ONLY);
        final ResidentCeoProfile pb = profile("proj-b", "alice", ResidentCeoPolicyMode.ADVISORY_ONLY);
        final AtomicInteger concurrentSame = new AtomicInteger(0);
        final AtomicInteger maxSameConcurrency = new AtomicInteger(0);
        final CountDownLatch started = new CountDownLatch(1);
        final AtomicLong aFinishedAt = new AtomicLong(0L);
        final AtomicLong bFinishedAt = new AtomicLong(0L);

        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<Boolean> a1 = pool.submit(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    lock.runExclusive(pa, new ResidentCeoSingleFlightLock.ResidentCeoWork<Boolean>() {
                        @Override
                        public Boolean run() {
                            int now = concurrentSame.incrementAndGet();
                            maxSameConcurrency.set(Math.max(maxSameConcurrency.get(), now));
                            started.countDown();
                            try {
                                Thread.sleep(150L);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            concurrentSame.decrementAndGet();
                            aFinishedAt.set(System.nanoTime());
                            return Boolean.TRUE;
                        }
                    });
                    return Boolean.TRUE;
                }
            });
            started.await(2, TimeUnit.SECONDS);
            // Different project runs concurrently and must not be blocked by proj-a's lock.
            Future<Boolean> b = pool.submit(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    lock.runExclusive(pb, new ResidentCeoSingleFlightLock.ResidentCeoWork<Boolean>() {
                        @Override
                        public Boolean run() {
                            bFinishedAt.set(System.nanoTime());
                            return Boolean.TRUE;
                        }
                    });
                    return Boolean.TRUE;
                }
            });
            Future<Boolean> a2 = pool.submit(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    lock.runExclusive(pa, new ResidentCeoSingleFlightLock.ResidentCeoWork<Boolean>() {
                        @Override
                        public Boolean run() {
                            int now = concurrentSame.incrementAndGet();
                            maxSameConcurrency.set(Math.max(maxSameConcurrency.get(), now));
                            concurrentSame.decrementAndGet();
                            return Boolean.TRUE;
                        }
                    });
                    return Boolean.TRUE;
                }
            });
            a1.get(5, TimeUnit.SECONDS);
            a2.get(5, TimeUnit.SECONDS);
            b.get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        Assert.assertEquals("Same project must never run concurrently", 1, maxSameConcurrency.get());
        Assert.assertTrue("Different project should complete before proj-a's slow first wakeup",
                bFinishedAt.get() < aFinishedAt.get());

        // Exception inside work must release the lock.
        try {
            lock.runExclusive(pa, new ResidentCeoSingleFlightLock.ResidentCeoWork<Void>() {
                @Override
                public Void run() {
                    throw new IllegalStateException("boom");
                }
            });
            Assert.fail("Expected exception");
        } catch (IllegalStateException expected) {
            // expected
        }
        Assert.assertFalse(lock.isActive(pa));
        Assert.assertEquals(Collections.<String>emptyList(), lock.lockedKeys());
    }
}
