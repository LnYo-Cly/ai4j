package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessEventStore;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStateMutation;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Unit tests for {@link DelegatedExecutionTokenService} across both
 * {@link FileHarnessStore} and {@link JdbcHarnessStore}.
 */
public class DelegatedExecutionTokenServiceTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-delegated-token-");
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (Exception ignored) {
                        }
                    });
        }
    }

    private FileHarnessStore newFileStore(String name) {
        return new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve(name))
                .harnessId(name)
                .build());
    }

    private static JdbcHarnessStore newJdbcStore(String name) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + name + "_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        return new JdbcHarnessStore(ds, name);
    }

    private static Set<String> actions(String... names) {
        return new LinkedHashSet<String>(Arrays.asList(names));
    }

    @Test
    public void fullLifecycleOnFileStoreAndReopenDurability() {
        Path dir = tempDir.resolve("file-lifecycle");
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(dir).harnessId("dtok-file").build());
        DelegatedExecutionTokenService service = new DelegatedExecutionTokenService(store);
        verifyCoreLifecycle(store, service);

        // Reopen store from disk and verify persisted delegation state & events survive
        FileHarnessStore reopened = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(dir).harnessId("dtok-file").build());
        DelegatedExecutionTokenService reopenedService = new DelegatedExecutionTokenService(reopened);
        Assert.assertNotNull(reopenedService.getToken("dtok-primary"));
        Assert.assertTrue(reopenedService.getToken("dtok-primary").isRevoked());
        Assert.assertEquals(1, reopenedService.listActiveDelegations(1_500L).size());

        HarnessState loaded = reopened.load();
        Assert.assertTrue(loaded.getDelegatedTokens().containsKey("dtok-primary"));
        Assert.assertTrue(loaded.getDelegatedTokens().containsKey("dtok-secondary"));
        Assert.assertTrue(reopened.rebuildEntitiesFromEvents() >= 2);
    }

    @Test
    public void fullLifecycleOnJdbcIncrementalStore() {
        JdbcHarnessStore store = newJdbcStore("dtok_jdbc");
        DelegatedExecutionTokenService service = new DelegatedExecutionTokenService(store);
        verifyCoreLifecycle(store, service);

        // Verify full state reconstruction from JDBC entities preserves delegatedTokens
        HarnessState loaded = store.load();
        Assert.assertTrue(loaded.getDelegatedTokens().containsKey("dtok-primary"));
        Assert.assertTrue(loaded.getDelegatedTokens().get("dtok-primary").isRevoked());
        Assert.assertTrue(loaded.getDelegatedTokens().containsKey("dtok-secondary"));
        Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_DELEGATED_TOKEN, "dtok-primary"));
    }

    private void verifyCoreLifecycle(HarnessEventStore store, DelegatedExecutionTokenService service) {
        HarnessActor owner = HarnessActor.owner("alice");
        HarnessActor human = HarnessActor.human("bob");
        long t0 = 1_000L;

        // 1. Issue closed-set token bound to sess-1
        DelegatedExecutionTokenSpec spec = DelegatedExecutionTokenSpec.builder()
                .tokenId("dtok-primary")
                .scopeKey("repo/app")
                .taskId("task-1")
                .executionId("exe-1")
                .runtimeSessionId("sess-1")
                .allowedActions(actions("tool.read_file", "tool.run_tests"))
                .expiresAtEpochMs(2_000L)
                .idempotencyKey("idem-1")
                .rationale("Allow bounded test execution")
                .build();
        DelegatedExecutionTokenRecord issued = service.issue(spec, owner, t0);
        Assert.assertEquals("dtok-primary", issued.getTokenId());
        Assert.assertEquals("sess-1", issued.getRuntimeSessionId());
        Assert.assertEquals(2_000L, issued.getExpiresAtEpochMs());
        Assert.assertFalse(issued.isRevoked());

        // Idempotent replay returns exact same record
        DelegatedExecutionTokenRecord replay = service.issue(spec, owner, t0 + 10L);
        Assert.assertEquals(issued.getTokenId(), replay.getTokenId());
        Assert.assertEquals(issued.getIssuedAtEpochMs(), replay.getIssuedAtEpochMs());

        // Conflicting spec on same idempotencyKey fails closed with conflict
        try {
            service.issue(spec.toBuilder().allowedActions(actions("tool.write_file")).build(), owner, t0 + 20L);
            Assert.fail("Conflicting idempotencyKey must throw HarnessConflictException");
        } catch (HarnessConflictException expected) {
            Assert.assertNotNull(expected.getMessage());
        }

        // 2. Closed-set allow/deny checks
        AuthorizationDecision allowed = service.authorize("dtok-primary", "sess-1", "tool.run_tests", 1_500L);
        Assert.assertTrue(allowed.isAllowed());
        service.assertAuthorized("dtok-primary", "sess-1", "tool.read_file", 1_500L);

        AuthorizationDecision deniedAction = service.authorize("dtok-primary", "sess-1", "tool.delete_repo", 1_500L);
        Assert.assertFalse(deniedAction.isAllowed());
        Assert.assertEquals(DelegatedExecutionTokenService.ERROR_ACTION_DENIED, deniedAction.getErrorCode());

        // 3. Wrong runtimeSessionId denied fail-closed
        AuthorizationDecision wrongSession = service.authorize("dtok-primary", "sess-other", "tool.run_tests", 1_500L);
        Assert.assertFalse(wrongSession.isAllowed());
        Assert.assertEquals(DelegatedExecutionTokenService.ERROR_SESSION_MISMATCH, wrongSession.getErrorCode());

        // 4. Expiry boundary: now == expiresAt and now > expiresAt both denied
        AuthorizationDecision atExpiry = service.authorize("dtok-primary", "sess-1", "tool.run_tests", 2_000L);
        Assert.assertFalse(atExpiry.isAllowed());
        Assert.assertEquals(DelegatedExecutionTokenService.ERROR_TOKEN_EXPIRED, atExpiry.getErrorCode());
        AuthorizationDecision afterExpiry = service.authorize("dtok-primary", "sess-1", "tool.run_tests", 2_500L);
        Assert.assertFalse(afterExpiry.isAllowed());
        Assert.assertEquals(DelegatedExecutionTokenService.ERROR_TOKEN_EXPIRED, afterExpiry.getErrorCode());

        // assertAuthorized throws HarnessAuthorizationException on deny
        try {
            service.assertAuthorized("dtok-primary", "sess-1", "tool.run_tests", 2_500L);
            Assert.fail("Expired token must throw HarnessAuthorizationException");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(DelegatedExecutionTokenService.ERROR_TOKEN_EXPIRED, expected.getErrorCode());
        }

        // 5. Issue a second token on sess-2 and verify active listing
        service.issue(DelegatedExecutionTokenSpec.builder()
                .tokenId("dtok-secondary")
                .runtimeSessionId("sess-2")
                .allowedActions(actions("tool.read_file"))
                .expiresAtEpochMs(5_000L)
                .build(), human, t0);
        Assert.assertEquals(2, service.listActiveDelegations(1_500L).size());
        Assert.assertEquals(1, service.listActiveDelegationsForSession("sess-1", 1_500L).size());
        Assert.assertEquals(1, service.listActiveDelegations(3_000L).size());
        Assert.assertEquals("dtok-secondary", service.listActiveDelegations(3_000L).get(0).getTokenId());

        // 6. Revocation denies non-privileged actors, succeeds for human/owner/system, takes effect immediately
        for (HarnessActor badRevoker : Arrays.asList(
                null,
                HarnessActor.agent("coder"),
                HarnessActor.worker("worker-1"),
                HarnessActor.unknown("mystery"),
                HarnessActor.builder().kind("bogus").id("x").build())) {
            try {
                service.revoke("dtok-primary", badRevoker, "unauthorized", 1_600L);
                Assert.fail("Unauthorized revoker must be rejected: " + badRevoker);
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(DelegatedExecutionTokenService.ERROR_REVOKER_FORBIDDEN, expected.getErrorCode());
            }
        }

        DelegatedExecutionTokenRecord revoked = service.revoke("dtok-primary", owner, "emergency stop", 1_600L);
        Assert.assertTrue(revoked.isRevoked());
        Assert.assertEquals("emergency stop", revoked.getRevokeReason());
        Assert.assertEquals(1_600L, revoked.getRevokedAtEpochMs());

        // Revocation is idempotent
        DelegatedExecutionTokenRecord revokedAgain = service.revoke("dtok-primary", human, "duplicate", 1_700L);
        Assert.assertTrue(revokedAgain.isRevoked());
        Assert.assertEquals("emergency stop", revokedAgain.getRevokeReason());

        // Subsequent authorization BEFORE original expiry is now denied as REVOKED
        AuthorizationDecision afterRevoke = service.authorize("dtok-primary", "sess-1", "tool.run_tests", 1_650L);
        Assert.assertFalse(afterRevoke.isAllowed());
        Assert.assertEquals(DelegatedExecutionTokenService.ERROR_TOKEN_REVOKED, afterRevoke.getErrorCode());

        // Active list now excludes revoked token; audit list retains it
        Assert.assertEquals(0, service.listActiveDelegationsForSession("sess-1", 1_650L).size());
        Assert.assertEquals(1, service.listAllDelegations("sess-1").size());

        // Verify issued & revoked events were persisted in event log
        List<HarnessEventRecord> events = store.listEventsSince(0L, 50);
        boolean sawIssued = false;
        boolean sawRevoked = false;
        for (HarnessEventRecord evt : events) {
            if (DelegatedExecutionTokenService.EVENT_TOKEN_ISSUED.equals(evt.getEventType())) {
                sawIssued = true;
            }
            if (DelegatedExecutionTokenService.EVENT_TOKEN_REVOKED.equals(evt.getEventType())) {
                sawRevoked = true;
            }
        }
        Assert.assertTrue("delegation.token.issued event must be recorded", sawIssued);
        Assert.assertTrue("delegation.token.revoked event must be recorded", sawRevoked);
    }

    @Test
    public void nonHumanIssuersAndInvalidSpecsAreRejectedFailClosed() {
        HarnessStore store = newFileStore("issuer-negative");
        DelegatedExecutionTokenService service = new DelegatedExecutionTokenService(store);
        long now = 10_000L;

        DelegatedExecutionTokenSpec validSpec = DelegatedExecutionTokenSpec.builder()
                .runtimeSessionId("sess-neg")
                .allowedActions(actions("tool.read_file"))
                .expiresAtEpochMs(now + 60_000L)
                .build();

        List<HarnessActor> forbiddenIssuers = Arrays.asList(
                null,
                HarnessActor.agent("agent-1"),
                HarnessActor.worker("worker-1"),
                HarnessActor.system("system-1"),
                HarnessActor.unknown("unknown-1"),
                HarnessActor.builder().kind(null).id("x").build(),
                HarnessActor.builder().kind("").id("x").build(),
                HarnessActor.builder().kind("   ").id("x").build(),
                HarnessActor.builder().kind("admin").id("x").build(),
                HarnessActor.human("   ")
        );
        for (HarnessActor issuer : forbiddenIssuers) {
            try {
                service.issue(validSpec, issuer, now);
                Assert.fail("Non-human/unverified issuer must be rejected: " + issuer);
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(DelegatedExecutionTokenService.ERROR_ISSUER_FORBIDDEN, expected.getErrorCode());
            }
        }

        // Empty allowedActions, wildcard actions, missing/past expiry, blank session all rejected
        HarnessActor owner = HarnessActor.owner("alice");
        assertValidationError(() -> service.issue(
                validSpec.toBuilder().allowedActions(Collections.<String>emptySet()).build(), owner, now));
        assertValidationError(() -> service.issue(
                validSpec.toBuilder().allowedActions(actions("*")).build(), owner, now));
        assertValidationError(() -> service.issue(
                validSpec.toBuilder().allowedActions(actions("tool.*")).build(), owner, now));
        assertValidationError(() -> service.issue(
                validSpec.toBuilder().expiresAtEpochMs(now).build(), owner, now));
        assertValidationError(() -> service.issue(
                validSpec.toBuilder().expiresAtEpochMs(now - 1L).build(), owner, now));
        assertValidationError(() -> service.issue(
                validSpec.toBuilder().expiresAtEpochMs(0L).ttlMillis(0L).build(), owner, now));
        assertValidationError(() -> service.issue(
                validSpec.toBuilder().runtimeSessionId("   ").build(), owner, now));

        // Defense-in-depth: even if persisted state was tampered with a non-human issuer, authorize fails closed
        store.update(new HarnessStateMutation() {
            @Override
            public HarnessState apply(HarnessState state) {
                state.getDelegatedTokens().put("dtok-tampered", DelegatedExecutionTokenRecord.builder()
                        .tokenId("dtok-tampered")
                        .runtimeSessionId("sess-tampered")
                        .allowedActions(actions("tool.read_file"))
                        .issuedBy(HarnessActor.agent("rogue"))
                        .issuedAtEpochMs(now)
                        .expiresAtEpochMs(now + 60_000L)
                        .build());
                return state;
            }
        });
        AuthorizationDecision tampered = service.authorize("dtok-tampered", "sess-tampered", "tool.read_file", now + 10L);
        Assert.assertFalse(tampered.isAllowed());
        Assert.assertEquals(DelegatedExecutionTokenService.ERROR_ISSUER_FORBIDDEN, tampered.getErrorCode());
    }

    private static void assertValidationError(Runnable action) {
        try {
            action.run();
            Assert.fail("Expected HarnessValidationException");
        } catch (HarnessValidationException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
    }
}
