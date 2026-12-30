package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.HarnessCenterController;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Boundary and protocol-contract checks for Hub downlink control, runtime reports,
 * shared ledger, task doc sync, and diff-control interfaces served by the pure-center hub.
 */
public class HarnessHubCollaborationProtocolBoundaryTest {

    @Test
    public void hubControllerExposesCollaborationProtocolRoutes() {
        Set<String> routes = new LinkedHashSet<String>();
        // The controller also serves public mappings inherited from HarnessCenterLedgerRoutes.
        for (Method method : HarnessCenterController.class.getMethods()) {
            RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
            if (mapping == null) {
                continue;
            }
            for (String raw : mapping.value()) {
                if (raw != null) {
                    int idx = raw.indexOf("/api/harness}");
                    routes.add(idx >= 0 ? raw.substring(idx + "/api/harness}".length()) : raw);
                }
            }
        }
        String[] required = new String[]{
                "/executions/{executionId}/cancel",
                "/edge/control",
                "/edge/control/ack",
                "/edge/report",
                "/edge/liveness",
                "/nodes/{nodeId}/liveness",
                "/escalations",
                "/facts",
                "/decisions",
                "/evidence",
                "/tasks/{taskId}/evidence",
                "/executions/{executionId}/read-set",
                "/tasks/{taskId}/docs/{docName:.+}",
                "/tasks/{taskId}/docs/{docName}/sync"
        };
        for (String suffix : required) {
            boolean found = false;
            for (String route : routes) {
                if (route.equals(suffix) || route.endsWith(suffix)) {
                    found = true;
                    break;
                }
            }
            Assert.assertTrue("Hub controller missing collaboration route: " + suffix
                    + " (available=" + routes + ")", found);
        }
    }

    @Test
    public void collaborationProtocolReusesExistingEntityTablesAndDiffLimits() throws Exception {
        Class<?> protocolSupport = Class.forName("io.github.lnyocly.ai4j.HarnessCenterProtocolSupport");
        for (String fieldName : Arrays.asList(
                "ENTITY_EDGE_CANCEL", "ENTITY_EDGE_REPORT", "ENTITY_NODE_CAPABILITY",
                "ENTITY_TASK_DOC", "ENTITY_SUBMISSION_GIT_METADATA")) {
            Field field = protocolSupport.getDeclaredField(fieldName);
            field.setAccessible(true);
            Object value = field.get(null);
            Assert.assertNotNull(fieldName + " must stay a dedicated ai4j_harness_entities extension type", value);
        }
        Class<?> diffSupport = Class.forName("io.github.lnyocly.ai4j.HarnessSubmissionDiffSupport");
        Field maxLines = diffSupport.getDeclaredField("MAX_DIFF_LINES");
        Field maxBytes = diffSupport.getDeclaredField("MAX_DIFF_BYTES");
        maxLines.setAccessible(true);
        maxBytes.setAccessible(true);
        Assert.assertEquals(2000, maxLines.getInt(null));
        Assert.assertEquals(2 * 1024 * 1024, maxBytes.getInt(null));

        // The pure-center boundary remains intact for the new collaboration handlers.
        for (String handler : Arrays.asList(
                "io.github.lnyocly.ai4j.HarnessCenterDownlinkHandler",
                "io.github.lnyocly.ai4j.HarnessCenterControlAckHandler",
                "io.github.lnyocly.ai4j.HarnessCenterEdgeTelemetryHandler",
                "io.github.lnyocly.ai4j.HarnessCenterLedgerHandler",
                "io.github.lnyocly.ai4j.HarnessCenterTaskDocHandler")) {
            Class<?> clazz = Class.forName(handler);
            Assert.assertNotNull(clazz);
        }
    }
}
