package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Multi-center isolation, multi-repository projectId/scopeKey routing, node auto-accept toggle and
 * allowed-agent whitelist tests for Fleet Edge CH3.
 */
public class FleetEdgeMultiCenterRoutingTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void multipleCentersCoexistWithoutReplacingEachOther() throws Exception {
        Path state = tmp.newFolder("mc-state").toPath();
        CenterBindingRegistryStore store = new CenterBindingRegistryStore(state);
        FleetEdgeMultiCenterManager manager = new FleetEdgeMultiCenterManager(store, null);
        try {
            FleetEdgeWorkerRunner runnerA = manager.attach(new FleetEdgeMultiCenterManager.AttachOptions()
                    .centerId("center-a")
                    .centerUrl("http://127.0.0.1:18081")
                    .centerToken("token-a")
                    .nodeId("edge-node-1")
                    .stateRoot(state)
                    .autoStart(false));
            FleetEdgeWorkerRunner runnerB = manager.attach(new FleetEdgeMultiCenterManager.AttachOptions()
                    .centerId("center-b")
                    .centerUrl("http://127.0.0.1:18082")
                    .centerToken("token-b")
                    .nodeId("edge-node-1")
                    .stateRoot(state)
                    .autoStart(false));
            Assert.assertSame(runnerA, manager.getRunner("center-a"));
            Assert.assertSame(runnerB, manager.getRunner("center-b"));
            Map<String, Object> status = manager.statusSnapshot();
            Assert.assertEquals("multi-center", status.get("mode"));
            Assert.assertEquals(Integer.valueOf(2), status.get("centerCount"));
            @SuppressWarnings("unchecked")
            Map<String, Object> centers = (Map<String, Object>) status.get("centers");
            Assert.assertTrue(centers.containsKey("center-a"));
            Assert.assertTrue(centers.containsKey("center-b"));

            // Re-attaching the same center replaces only that center; the other center stays untouched
            FleetEdgeWorkerRunner runnerA2 = manager.attach(new FleetEdgeMultiCenterManager.AttachOptions()
                    .centerId("center-a")
                    .centerUrl("http://127.0.0.1:18091")
                    .centerToken("token-a2")
                    .nodeId("edge-node-1")
                    .stateRoot(state)
                    .autoStart(false));
            Assert.assertNotSame(runnerA, runnerA2);
            Assert.assertSame(runnerA2, manager.getRunner("center-a"));
            Assert.assertSame(runnerB, manager.getRunner("center-b"));
            Assert.assertEquals(Integer.valueOf(2), manager.statusSnapshot().get("centerCount"));
        } finally {
            manager.close();
        }
        Assert.assertFalse(manager.hasRunners());
    }

    @Test
    public void twoProjectsRouteToDistinctBoundRepositoriesWithNoDefaultFallback() throws Exception {
        Path root = tmp.newFolder("mc-routing").toPath();
        Path wsA = Files.createDirectories(root.resolve("repo-a"));
        Path wsB = Files.createDirectories(root.resolve("repo-b"));
        Path state = tmp.newFolder("mc-routing-state").toPath();
        CenterBindingRegistryStore store = new CenterBindingRegistryStore(state);
        store.bindProject("center-a", "https://a.center.test", "tenant-a", "proj-a", wsA.toString(),
                "repo-a", null, null, Collections.<String>emptyList(), null);
        store.bindProject("center-a", "https://a.center.test", "tenant-a", "proj-b", wsB.toString(),
                "repo-b", null, null, Collections.<String>emptyList(), null);
        final Map<String, String> handlers = new LinkedHashMap<String, String>();
        FleetEdgeMultiCenterManager manager = new FleetEdgeMultiCenterManager(store,
                new FleetEdgeMultiCenterManager.WorkspaceHandlerResolver() {
                    @Override
                    public FleetEdgeWorkerRunner.CancellableExecutionHandler handlerFor(final String workspacePath, boolean useWorktree) {
                        return new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                            @Override
                            public FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord execution,
                                                                                  FleetEdgeWorkerRunner.ExecutionContext context) {
                                handlers.put(execution.getExecutionId(), workspacePath);
                                return new FleetEdgeWorkerRunner.ExecutionOutput("ok-" + execution.getExecutionId(), "done", null);
                            }
                        };
                    }
                });
        try {
            String scopeA = CenterBindingRegistryStore.buildScopeKey("center-a", "tenant-a", "proj-a", wsA.toString());
            String scopeB = CenterBindingRegistryStore.buildScopeKey("center-a", "tenant-a", "proj-b", wsB.toString());
            ExecutionRecord execA = ExecutionRecord.builder()
                    .executionId("exec-a").taskId("task-a").scopeKey(scopeA).agentId("worker-a").build();
            ExecutionRecord execB = ExecutionRecord.builder()
                    .executionId("exec-b").taskId("task-b").scopeKey(scopeB).agentId("worker-b").build();
            Assert.assertEquals("ok-exec-a", manager.executeForCenter("center-a", false, execA, null).outputText);
            Assert.assertEquals("ok-exec-b", manager.executeForCenter("center-a", false, execB, null).outputText);
            Assert.assertEquals(wsA.toAbsolutePath().normalize().toString(),
                    java.nio.file.Paths.get(handlers.get("exec-a")).toAbsolutePath().normalize().toString());
            Assert.assertEquals(wsB.toAbsolutePath().normalize().toString(),
                    java.nio.file.Paths.get(handlers.get("exec-b")).toAbsolutePath().normalize().toString());

            // project-only scopeKey also routes via binding projectId
            ExecutionRecord projectOnly = ExecutionRecord.builder()
                    .executionId("exec-project").taskId("task-project").scopeKey("project:proj-b").agentId("worker-b").build();
            Assert.assertEquals("ok-exec-project", manager.executeForCenter("center-a", false, projectOnly, null).outputText);
            Assert.assertEquals(wsB.toAbsolutePath().normalize().toString(),
                    java.nio.file.Paths.get(handlers.get("exec-project")).toAbsolutePath().normalize().toString());

            // Unknown project must fail closed and never fall back to any default workspace
            ExecutionRecord unknown = ExecutionRecord.builder()
                    .executionId("exec-unknown").taskId("task-unknown").scopeKey("project:proj-missing").agentId("worker-x").build();
            try {
                manager.executeForCenter("center-a", false, unknown, null);
                Assert.fail("unbound project must be rejected");
            } catch (FleetEdgeMultiCenterManager.DispatchException ex) {
                Assert.assertEquals(FleetEdgeMultiCenterManager.ERROR_WORKSPACE_ROUTING_FAILED, ex.getErrorCode());
            }
            Assert.assertFalse(handlers.containsKey("exec-unknown"));
        } finally {
            manager.close();
        }
    }

    @Test
    public void nodeAutoAcceptToggleAndAllowedAgentWhitelistGateExecution() throws Exception {
        Path root = tmp.newFolder("mc-gate").toPath();
        Path ws = Files.createDirectories(root.resolve("repo-gate"));
        Path state = tmp.newFolder("mc-gate-state").toPath();
        CenterBindingRegistryStore store = new CenterBindingRegistryStore(state);
        store.bindProject("center-g", "https://g.center.test", "t1", "proj-g", ws.toString(),
                "repo-gate", null, null, Collections.<String>emptyList(), null);
        final AtomicInteger calls = new AtomicInteger(0);
        FleetEdgeMultiCenterManager manager = new FleetEdgeMultiCenterManager(store,
                new FleetEdgeMultiCenterManager.WorkspaceHandlerResolver() {
                    @Override
                    public FleetEdgeWorkerRunner.CancellableExecutionHandler handlerFor(String workspacePath, boolean useWorktree) {
                        return new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                            @Override
                            public FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord execution,
                                                                                  FleetEdgeWorkerRunner.ExecutionContext context) {
                                calls.incrementAndGet();
                                return new FleetEdgeWorkerRunner.ExecutionOutput("ran", "ok", null);
                            }
                        };
                    }
                });
        try {
            String scope = CenterBindingRegistryStore.buildScopeKey("center-g", "t1", "proj-g", ws.toString());
            ExecutionRecord worker = ExecutionRecord.builder()
                    .executionId("exec-w").taskId("task-w").scopeKey(scope).agentId("worker-a").build();
            manager.setNodeAutoAccept(false);
            try {
                manager.executeForCenter("center-g", false, worker, null);
                Assert.fail("disabled auto-accept must reject execution");
            } catch (FleetEdgeMultiCenterManager.DispatchException ex) {
                Assert.assertEquals(FleetEdgeMultiCenterManager.ERROR_AUTO_ACCEPT_DISABLED, ex.getErrorCode());
            }
            Assert.assertEquals(0, calls.get());

            manager.setNodeAutoAccept(true);
            manager.setAllowedAgents(Arrays.asList("reviewer-bot", "review"));
            try {
                manager.executeForCenter("center-g", false, worker, null);
                Assert.fail("disallowed worker agent must be rejected");
            } catch (FleetEdgeMultiCenterManager.DispatchException ex) {
                Assert.assertEquals(FleetEdgeMultiCenterManager.ERROR_AGENT_NOT_ALLOWED, ex.getErrorCode());
            }
            Assert.assertEquals(0, calls.get());

            ExecutionRecord reviewer = ExecutionRecord.builder()
                    .executionId("exec-r").taskId("task-r").scopeKey(scope)
                    .agentId("reviewer-bot").executionKind(ExecutionRecord.KIND_REVIEW).build();
            Assert.assertEquals("ran", manager.executeForCenter("center-g", false, reviewer, null).outputText);
            Assert.assertEquals(1, calls.get());
        } finally {
            manager.close();
        }
    }

    @Test
    public void crossCenterBindingResolutionFailsClosed() throws Exception {
        Path root = tmp.newFolder("mc-cross").toPath();
        Path wsA = Files.createDirectories(root.resolve("repo-a"));
        Path wsB = Files.createDirectories(root.resolve("repo-b"));
        Path state = tmp.newFolder("mc-cross-state").toPath();
        CenterBindingRegistryStore store = new CenterBindingRegistryStore(state);
        store.bindProject("center-a", "https://a.center.test", "tenant-a", "proj-a", wsA.toString(),
                "repo-a", null, null, Collections.<String>emptyList(), null);
        store.bindProject("center-b", "https://b.center.test", "tenant-b", "proj-b", wsB.toString(),
                "repo-b", null, null, Collections.<String>emptyList(), null);
        final List<String> handled = new java.util.ArrayList<String>();
        FleetEdgeMultiCenterManager manager = new FleetEdgeMultiCenterManager(store,
                new FleetEdgeMultiCenterManager.WorkspaceHandlerResolver() {
                    @Override
                    public FleetEdgeWorkerRunner.CancellableExecutionHandler handlerFor(String workspacePath, boolean useWorktree) {
                        return new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                            @Override
                            public FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord execution,
                                                                                  FleetEdgeWorkerRunner.ExecutionContext context) {
                                handled.add(workspacePath);
                                return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                            }
                        };
                    }
                });
        try {
            String scopeA = CenterBindingRegistryStore.buildScopeKey("center-a", "tenant-a", "proj-a", wsA.toString());
            ExecutionRecord execA = ExecutionRecord.builder()
                    .executionId("exec-a").taskId("task-a").scopeKey(scopeA).agentId("worker-a").build();
            // Claiming center-b must not resolve center-a's binding via exact scopeKey or projectId scan
            Assert.assertNull(manager.resolveBinding("center-b", execA));
            try {
                manager.executeForCenter("center-b", false, execA, null);
                Assert.fail("cross-center binding must fail closed");
            } catch (FleetEdgeMultiCenterManager.DispatchException ex) {
                Assert.assertEquals(FleetEdgeMultiCenterManager.ERROR_WORKSPACE_ROUTING_FAILED, ex.getErrorCode());
            }
            ExecutionRecord projectOnlyA = ExecutionRecord.builder()
                    .executionId("exec-proj-a").taskId("task-proj-a").scopeKey("project:proj-a").agentId("worker-a").build();
            Assert.assertNull(manager.resolveBinding("center-b", projectOnlyA));
            Assert.assertTrue(handled.isEmpty());

            // Same-center routing still works for both exact scopeKey and project-only scopeKey
            Assert.assertNotNull(manager.resolveBinding("center-a", execA));
            Assert.assertEquals("ok", manager.executeForCenter("center-a", false, execA, null).outputText);
            Assert.assertEquals("ok", manager.executeForCenter("center-a", false, projectOnlyA, null).outputText);
            Assert.assertEquals(2, handled.size());
        } finally {
            manager.close();
        }
    }

    @Test
    public void attachOptionsApplyNodePolicyAndHttpRouteUpdatesIt() throws Exception {
        Path root = tmp.newFolder("mc-policy").toPath();
        Path ws = Files.createDirectories(root.resolve("repo-policy"));
        Path state = tmp.newFolder("mc-policy-state").toPath();
        CenterBindingRegistryStore store = new CenterBindingRegistryStore(state);
        store.bindProject("center-p", "https://p.center.test", "t1", "proj-p", ws.toString(),
                "repo-policy", null, null, Collections.<String>emptyList(), null);
        FleetEdgeMultiCenterManager manager = new FleetEdgeMultiCenterManager(store, null);
        HarnessHubRoutes routes = null;
        try {
            manager.attach(new FleetEdgeMultiCenterManager.AttachOptions()
                    .centerId("center-p")
                    .centerUrl("http://127.0.0.1:18191")
                    .centerToken("tok")
                    .nodeId("edge-policy-1")
                    .stateRoot(state)
                    .autoAccept(Boolean.FALSE)
                    .allowedAgents(Arrays.asList("reviewer-bot"))
                    .autoStart(false));
            Assert.assertFalse(manager.isNodeAutoAccept());
            Assert.assertEquals(Collections.singletonList("reviewer-bot"), manager.getAllowedAgents());
            Map<String, Object> snapshot = manager.statusSnapshot();
            Assert.assertEquals(Boolean.FALSE, snapshot.get("autoAccept"));
            Assert.assertEquals(Collections.singletonList("reviewer-bot"), snapshot.get("allowedAgents"));

            HarnessHubProcessManager hubManager = new HarnessHubProcessManager(
                    Collections.<String, String>emptyMap(), tmp.newFolder("hub-policy-work").toPath(), null);
            routes = new HarnessHubRoutes(hubManager, new HarnessHubRoutes.EdgePolicyHandler() {
                @Override
                public Map<String, Object> snapshot(String centerId) {
                    return manager.statusSnapshot();
                }

                @Override
                public Map<String, Object> update(String centerId, Boolean autoAccept, List<String> allowedAgents) {
                    if (autoAccept != null) manager.setNodeAutoAccept(autoAccept.booleanValue());
                    if (allowedAgents != null) manager.setAllowedAgents(allowedAgents);
                    return manager.statusSnapshot();
                }
            });
            HarnessHubRoutes.Response getResp = routes.handleHttp("GET", HarnessHubRoutes.PATH_EDGE_POLICY, null);
            Assert.assertEquals(200, getResp.status);
            Assert.assertEquals(Boolean.FALSE, getResp.payload.get("autoAccept"));

            com.fasterxml.jackson.databind.node.ObjectNode updateBody = io.github.lnyocly.ai4j.cli.CliJson.newObject();
            updateBody.put("autoAccept", true);
            com.fasterxml.jackson.databind.node.ArrayNode agents = updateBody.putArray("allowedAgents");
            agents.add("worker-a");
            agents.add("reviewer-bot");
            HarnessHubRoutes.Response postResp = routes.handleHttp("POST", HarnessHubRoutes.PATH_EDGE_POLICY, updateBody);
            Assert.assertEquals(200, postResp.status);
            Assert.assertEquals(Boolean.TRUE, postResp.payload.get("autoAccept"));
            Assert.assertTrue(manager.isNodeAutoAccept());
            Assert.assertEquals(Arrays.asList("worker-a", "reviewer-bot"), manager.getAllowedAgents());
        } finally {
            if (routes != null) {
                routes.close();
            }
            manager.close();
        }
    }

    @Test
    public void routingFailureIsReportedWithoutTriggeringHandler() throws Exception {
        Path root = tmp.newFolder("mc-missing").toPath();
        Path ws = Files.createDirectories(root.resolve("repo-x"));
        Path state = tmp.newFolder("mc-missing-state").toPath();
        CenterBindingRegistryStore store = new CenterBindingRegistryStore(state);
        final AtomicReference<String> called = new AtomicReference<String>();
        FleetEdgeMultiCenterManager manager = new FleetEdgeMultiCenterManager(store,
                new FleetEdgeMultiCenterManager.WorkspaceHandlerResolver() {
                    @Override
                    public FleetEdgeWorkerRunner.CancellableExecutionHandler handlerFor(String workspacePath, boolean useWorktree) {
                        called.set(workspacePath);
                        return null;
                    }
                });
        try {
            ExecutionRecord exec = ExecutionRecord.builder()
                    .executionId("exec-n").taskId("task-n").scopeKey("project:none").build();
            try {
                manager.executeForCenter("center-x", false, exec, null);
                Assert.fail("missing binding must reject dispatch");
            } catch (FleetEdgeMultiCenterManager.DispatchException ex) {
                Assert.assertEquals(FleetEdgeMultiCenterManager.ERROR_WORKSPACE_ROUTING_FAILED, ex.getErrorCode());
            }
            Assert.assertNull(called.get());
            Assert.assertNull(manager.resolveBinding("center-x", exec));
        } finally {
            manager.close();
        }
    }
}
