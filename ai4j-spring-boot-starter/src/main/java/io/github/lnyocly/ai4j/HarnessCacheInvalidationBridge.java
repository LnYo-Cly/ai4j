package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberStore;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberStore;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;

import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;

/**
 * Bridges cross-replica {@link HarnessCenterSseHub} remote fanout events to immediate local L1
 * cache invalidation on {@link JdbcRbacAuthorizer}, {@link JdbcProjectMemberStore}, and
 * {@link JdbcNodeOnboardingStore} so revocations and role changes propagate across replicas in
 * milliseconds instead of waiting for the 2-second L1 TTL.
 */
final class HarnessCacheInvalidationBridge {

    private HarnessCacheInvalidationBridge() {
    }

    static void attach(HarnessCenterSseHub sseHub,
                       final HarnessAuthorizer authorizer,
                       final JdbcNodeOnboardingStore nodeOnboardingStore) {
        if (sseHub == null) {
            return;
        }
        final JdbcRbacAuthorizer rbac = KernelGovernanceGuard.unwrap(authorizer, JdbcRbacAuthorizer.class);
        if (rbac == null && nodeOnboardingStore == null) {
            return;
        }
        sseHub.addRemoteEventListener(new BiConsumer<String, List<HarnessEventRecord>>() {
            @Override
            public void accept(String tenantId, List<HarnessEventRecord> events) {
                if (events == null || events.isEmpty()) {
                    return;
                }
                boolean invalidateMembersOrRbac = false;
                boolean invalidateNodes = false;
                for (HarnessEventRecord event : events) {
                    if (event == null) {
                        continue;
                    }
                    String eventType = event.getEventType() == null
                            ? "" : event.getEventType().trim().toLowerCase(Locale.ROOT);
                    String entityType = event.getEntityType() == null
                            ? "" : event.getEntityType().trim().toUpperCase(Locale.ROOT);
                    if (eventType.startsWith("project.")
                            || eventType.startsWith("member.")
                            || eventType.startsWith("auth.")
                            || eventType.startsWith("rbac.")
                            || "PROJECT_MEMBER".equals(entityType)
                            || "PROJECT_DEVICE".equals(entityType)
                            || "PROJECT_INVITE".equals(entityType)
                            || "AUTH_ROLE".equals(entityType)) {
                        invalidateMembersOrRbac = true;
                    }
                    if (eventType.startsWith("fleet.node_")
                            || eventType.startsWith("node.")
                            || "FLEET_NODE".equals(entityType)
                            || "NODE".equals(entityType)) {
                        invalidateNodes = true;
                    }
                    if (invalidateMembersOrRbac && invalidateNodes) {
                        break;
                    }
                }
                if (invalidateMembersOrRbac && rbac != null) {
                    rbac.invalidateTenantCache(tenantId);
                    ProjectMemberStore memberStore = rbac.getProjectMemberStore();
                    if (memberStore instanceof JdbcProjectMemberStore) {
                        ((JdbcProjectMemberStore) memberStore).invalidateTenantCache(tenantId);
                    }
                }
                if (invalidateNodes && nodeOnboardingStore != null) {
                    nodeOnboardingStore.invalidateTenantCache(tenantId);
                }
            }
        });
    }
}
