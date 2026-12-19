package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Verifies ACP permissionMode normalization, {@code session/set_mode} selection,
 * and fail-closed {@code session/request_permission} handling.
 */
public class AcpSessionModeAndPermissionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void normalizesPermissionModesWithoutWidening() {
        Assert.assertEquals("bypass", planFor("bypass").getPermissionMode());
        Assert.assertEquals("bypass", planFor("bypassPermissions").getPermissionMode());
        Assert.assertEquals("auto", planFor("auto").getPermissionMode());
        Assert.assertEquals("read-only", planFor("read-only").getPermissionMode());
        Assert.assertEquals("read-only", planFor("readonly").getPermissionMode());
        Assert.assertEquals("read-only", planFor("read_only").getPermissionMode());
        Assert.assertEquals("safe", planFor("safe").getPermissionMode());
        Assert.assertEquals("safe", planFor(null).getPermissionMode());
        Assert.assertEquals("safe", planFor("unknown-mode").getPermissionMode());
    }

    @Test
    public void appliesSessionModeStrictlyFromAdvertisedModes() throws Exception {
        ObjectNode sessResult = (ObjectNode) MAPPER.readTree(
                "{\"sessionId\":\"s1\",\"modes\":{\"currentModeId\":\"auto\",\"availableModes\":["
                        + "{\"id\":\"default\"},{\"id\":\"acceptEdits\"},{\"id\":\"plan\"},{\"id\":\"auto\"},{\"id\":\"bypassPermissions\"}]}}");

        // bypass -> bypassPermissions
        StringWriter sentBypass = new StringWriter();
        int nextId = RuntimeConnectivityProbeSupport.applySessionModeSelection(
                new BufferedWriter(sentBypass),
                new BufferedReader(new StringReader("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{}}\n")),
                "s1", sessResult, "bypass", 3);
        Assert.assertEquals(4, nextId);
        Assert.assertTrue(sentBypass.toString().contains("\"method\":\"session/set_mode\""));
        Assert.assertTrue(sentBypass.toString().contains("\"modeId\":\"bypassPermissions\""));

        // read-only -> plan
        StringWriter sentReadOnly = new StringWriter();
        nextId = RuntimeConnectivityProbeSupport.applySessionModeSelection(
                new BufferedWriter(sentReadOnly),
                new BufferedReader(new StringReader("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{}}\n")),
                "s1", sessResult, "read-only", 5);
        Assert.assertEquals(6, nextId);
        Assert.assertTrue(sentReadOnly.toString().contains("\"modeId\":\"plan\""));

        // auto already active -> skip RPC
        StringWriter sentAuto = new StringWriter();
        nextId = RuntimeConnectivityProbeSupport.applySessionModeSelection(
                new BufferedWriter(sentAuto),
                new BufferedReader(new StringReader("")),
                "s1", sessResult, "auto", 7);
        Assert.assertEquals(7, nextId);
        Assert.assertEquals("", sentAuto.toString());

        // safe -> untouched
        StringWriter sentSafe = new StringWriter();
        nextId = RuntimeConnectivityProbeSupport.applySessionModeSelection(
                new BufferedWriter(sentSafe),
                new BufferedReader(new StringReader("")),
                "s1", sessResult, "safe", 8);
        Assert.assertEquals(8, nextId);
        Assert.assertEquals("", sentSafe.toString());

        // unadvertised bypass -> do not send speculative RPC
        ObjectNode noBypass = (ObjectNode) MAPPER.readTree(
                "{\"sessionId\":\"s2\",\"modes\":{\"currentModeId\":\"default\",\"availableModes\":[{\"id\":\"default\"}]}}");
        StringWriter sentNone = new StringWriter();
        nextId = RuntimeConnectivityProbeSupport.applySessionModeSelection(
                new BufferedWriter(sentNone),
                new BufferedReader(new StringReader("")),
                "s2", noBypass, "bypass", 9);
        Assert.assertEquals(9, nextId);
        Assert.assertEquals("", sentNone.toString());

        // auto never widens to bypassPermissions
        ObjectNode bypassOnly = (ObjectNode) MAPPER.readTree(
                "{\"sessionId\":\"s3\",\"modes\":{\"currentModeId\":\"default\",\"availableModes\":[{\"id\":\"bypassPermissions\"}]}}");
        Assert.assertNull(RuntimeConnectivityProbeSupport.resolveAdvertisedModeId(bypassOnly.path("modes"), "auto"));
    }

    @Test
    public void buildsPermissionOutcomeFailClosedExceptExplicitBypass() throws Exception {
        ObjectNode params = (ObjectNode) MAPPER.readTree(
                "{\"options\":["
                        + "{\"optionId\":\"opt-reject\",\"kind\":\"reject_once\"},"
                        + "{\"optionId\":\"opt-always\",\"kind\":\"allow_always\"},"
                        + "{\"optionId\":\"opt-once\",\"kind\":\"allow_once\"}]}");

        Map<String, Object> bypassOut = RuntimeConnectivityProbeSupport.buildPermissionOutcome(params, "bypass");
        Assert.assertEquals("selected", bypassOut.get("outcome"));
        Assert.assertEquals("opt-once", bypassOut.get("optionId"));

        Assert.assertEquals("cancelled", RuntimeConnectivityProbeSupport.buildPermissionOutcome(params, "safe").get("outcome"));
        Assert.assertEquals("cancelled", RuntimeConnectivityProbeSupport.buildPermissionOutcome(params, "auto").get("outcome"));
        Assert.assertEquals("cancelled", RuntimeConnectivityProbeSupport.buildPermissionOutcome(params, "read-only").get("outcome"));
        Assert.assertEquals("cancelled", RuntimeConnectivityProbeSupport.buildPermissionOutcome(params, null).get("outcome"));

        ObjectNode rejectOnly = (ObjectNode) MAPPER.readTree(
                "{\"options\":[{\"optionId\":\"opt-reject\",\"kind\":\"reject_once\"}]}");
        Assert.assertEquals("cancelled", RuntimeConnectivityProbeSupport.buildPermissionOutcome(rejectOnly, "bypass").get("outcome"));
    }

    private AcpProcessIsolationSupport.AcpIsolationPlan planFor(String permissionMode) {
        Map<String, Object> rt = new LinkedHashMap<String, Object>();
        rt.put("id", "rt-perm-test");
        rt.put("runtimeType", "acp");
        rt.put("command", "claude-agent-acp");
        if (permissionMode != null) {
            rt.put("permissionMode", permissionMode);
        }
        rt.put("env", Collections.<String, String>emptyMap());
        return AcpProcessIsolationSupport.buildPlan(rt, tempFolder.getRoot().toPath());
    }
}
