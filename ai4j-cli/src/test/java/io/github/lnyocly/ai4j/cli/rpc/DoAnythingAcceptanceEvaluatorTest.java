package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.HarnessAcceptanceContext;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceFinding;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceResult;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceStatus;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies the pure {@link DoAnythingAcceptanceEvaluator}: deterministic mapping
 * of {@code da run} exit codes 0/1/2/3/4/5 and recorded {@code meta.json} /
 * {@code report.json} assertion failures into {@code PASS/FAIL/ERROR} with
 * structured {@link HarnessAcceptanceFinding}s and no side effects.
 */
public class DoAnythingAcceptanceEvaluatorTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final DoAnythingAcceptanceEvaluator evaluator = new DoAnythingAcceptanceEvaluator();

    private static HarnessAcceptanceContext context(String workspace, Object exitCode, String recordDir) {
        Map<String, Object> artifacts = new LinkedHashMap<String, Object>();
        if (exitCode != null) {
            artifacts.put(DoAnythingAcceptanceEvaluator.ARTIFACT_EXIT_CODE, exitCode);
        }
        if (recordDir != null) {
            artifacts.put(DoAnythingAcceptanceEvaluator.ARTIFACT_RECORD_DIR, recordDir);
        }
        return HarnessAcceptanceContext.builder()
                .taskId("task-da")
                .executionId("exec-da")
                .workspace(workspace)
                .artifacts(artifacts)
                .build();
    }

    private static void writeCase(Path recordDir, String caseDir, String status, String reportJson) throws Exception {
        Path casePath = recordDir.resolve(caseDir);
        Files.createDirectories(casePath);
        Files.write(casePath.resolve("meta.json"),
                ("{\"schema_version\":1,\"case_name\":\"" + caseDir + "\",\"status\":\"" + status + "\"}")
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(casePath.resolve("report.json"), reportJson.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void mapsAllDaExitCodesToAcceptanceStatuses() {
        assertEquals(HarnessAcceptanceStatus.PASS, evaluator.evaluate(context(null, 0, null)).getStatus());
        assertEquals(HarnessAcceptanceStatus.FAIL, evaluator.evaluate(context(null, 1, null)).getStatus());
        assertEquals(HarnessAcceptanceStatus.ERROR, evaluator.evaluate(context(null, 2, null)).getStatus());
        assertEquals(HarnessAcceptanceStatus.ERROR, evaluator.evaluate(context(null, 3, null)).getStatus());
        assertEquals(HarnessAcceptanceStatus.ERROR, evaluator.evaluate(context(null, 4, null)).getStatus());
        assertEquals(HarnessAcceptanceStatus.ERROR, evaluator.evaluate(context(null, 5, null)).getStatus());
        assertEquals(HarnessAcceptanceStatus.ERROR, evaluator.evaluate(context(null, 42, null)).getStatus());

        HarnessAcceptanceResult pass = evaluator.evaluate(context(null, "0", null));
        assertTrue(pass.isPassed());
        assertFalse(pass.isTerminalFailure());
        assertTrue(pass.getSummary().contains("exit=0"));

        HarnessAcceptanceResult fail = evaluator.evaluate(context(null, 1, null));
        assertEquals("da-run", fail.getCheckId());
        assertTrue(fail.isTerminalFailure());
        assertFalse(fail.getFindings().isEmpty());
        HarnessAcceptanceFinding finding = fail.getFindings().get(0);
        assertEquals("da-run", finding.getRequirementId());
        assertTrue(finding.getMessage().contains("exited 1"));
        assertTrue(finding.getRepairHint().contains("assertion"));
    }

    @Test
    public void missingOrInvalidExitCodeArtifactIsError() {
        HarnessAcceptanceResult missing = evaluator.evaluate(context(null, null, null));
        assertEquals(HarnessAcceptanceStatus.ERROR, missing.getStatus());
        assertTrue(missing.getSummary().contains("exitCode"));

        HarnessAcceptanceResult invalid = evaluator.evaluate(context(null, "not-a-number", null));
        assertEquals(HarnessAcceptanceStatus.ERROR, invalid.getStatus());
    }

    @Test
    public void readsReportJsonAssertionFailuresIntoStructuredFindings() throws Exception {
        Path ws = tmp.newFolder("ws-accept-fail").toPath();
        Path recordDir = ws.resolve(".da/run-fail");
        String report = "{"
                + "\"name\":\"probe fail\",\"project\":\"demo\",\"status\":\"failed\","
                + "\"steps\":[{\"name\":\"cli.run\",\"status\":\"failed\","
                + "\"assertions\":["
                + "{\"path\":\"$.exit_code\",\"comparison\":\"equals\",\"expected\":0,\"actual\":0,\"passed\":true},"
                + "{\"path\":\"$.stdout\",\"comparison\":\"contains\",\"expected\":\"hello\",\"actual\":\"bye\",\"passed\":false,\"message\":null}"
                + "],\"error\":{\"kind\":\"assertion\",\"message\":\"1 of 2 assertions failed\"}}],"
                + "\"error\":{\"kind\":\"assertion\",\"message\":\"1 of 2 assertions failed\"}}";
        writeCase(recordDir, "0-probe-fail", "failed", report);

        HarnessAcceptanceResult result = evaluator.evaluate(
                context(ws.toString(), 1, ".da/run-fail"));

        assertEquals(HarnessAcceptanceStatus.FAIL, result.getStatus());
        assertTrue(result.getSummary().contains("1 failed"));
        assertTrue(result.getSummary().contains("1 case(s)"));
        assertEquals(1, result.getFindings().size());
        HarnessAcceptanceFinding finding = result.getFindings().get(0);
        assertEquals("probe fail", finding.getRequirementId());
        assertTrue(finding.getMessage().contains("step 1"));
        assertTrue(finding.getMessage().contains("cli.run"));
        assertTrue(finding.getMessage().contains("$.stdout"));
        assertTrue(finding.getMessage().contains("contains"));
        assertTrue(finding.getMessage().contains("hello"));
        assertTrue(finding.getMessage().contains("bye"));
        assertTrue(finding.getArtifactLocation().endsWith("report.json"));
    }

    @Test
    public void passingExitWithFailedReportIsNotAcceptedAndErroredCaseIsError() throws Exception {
        Path ws = tmp.newFolder("ws-accept-mismatch").toPath();
        Path recordDir = ws.resolve(".da/run-mismatch");
        String failedReport = "{"
                + "\"name\":\"mismatch case\",\"status\":\"failed\","
                + "\"steps\":[{\"name\":\"cli.run\",\"status\":\"failed\","
                + "\"assertions\":[{\"path\":\"$.ok\",\"comparison\":\"equals\",\"expected\":true,\"actual\":false,\"passed\":false}]}]}";
        writeCase(recordDir, "0-mismatch", "failed", failedReport);

        HarnessAcceptanceResult mismatch = evaluator.evaluate(context(ws.toString(), 0, ".da/run-mismatch"));
        assertEquals("exit 0 with a failed case must not be accepted",
                HarnessAcceptanceStatus.FAIL, mismatch.getStatus());

        Path errorDir = ws.resolve(".da/run-error");
        String errorReport = "{"
                + "\"name\":\"error case\",\"status\":\"error\","
                + "\"steps\":[{\"name\":\"cli.run\",\"status\":\"error\",\"assertions\":[],"
                + "\"error\":{\"kind\":\"environment\",\"message\":\"program not found\"}}],"
                + "\"error\":{\"kind\":\"environment\",\"message\":\"program not found\"}}";
        writeCase(errorDir, "0-error", "error", errorReport);

        HarnessAcceptanceResult errored = evaluator.evaluate(context(ws.toString(), 4, ".da/run-error"));
        assertEquals(HarnessAcceptanceStatus.ERROR, errored.getStatus());
        boolean sawEnvironment = false;
        for (HarnessAcceptanceFinding finding : errored.getFindings()) {
            if (finding.getMessage().contains("program not found")) {
                sawEnvironment = true;
            }
        }
        assertTrue("expected environment error finding: " + errored.getFindings(), sawEnvironment);
    }

    @Test
    public void passingRunWithPassingReportsIsPassAndEvaluatorIsReadOnly() throws Exception {
        Path ws = tmp.newFolder("ws-accept-pass").toPath();
        Path recordDir = ws.resolve(".da/run-pass");
        String passReport = "{"
                + "\"name\":\"probe pass\",\"project\":\"demo\",\"suite\":\"smoke\",\"layer\":\"unit\",\"status\":\"passed\","
                + "\"steps\":[{\"name\":\"cli.run\",\"status\":\"passed\","
                + "\"assertions\":[{\"path\":\"$.exit_code\",\"comparison\":\"equals\",\"expected\":0,\"actual\":0,\"passed\":true}]}]}";
        writeCase(recordDir, "0-probe-pass", "passed", passReport);
        long reportModifiedBefore = Files.getLastModifiedTime(recordDir.resolve("0-probe-pass/report.json")).toMillis();
        int filesBefore = Files.walk(recordDir).toArray().length;

        HarnessAcceptanceResult result = evaluator.evaluate(context(ws.toString(), 0, ".da/run-pass"));

        assertEquals(HarnessAcceptanceStatus.PASS, result.getStatus());
        assertTrue(result.isPassed());
        assertTrue(result.getFindings().isEmpty());
        assertTrue(result.getSummary().contains("exit=0 -> PASS"));
        assertTrue(result.getSummary().contains("0 failed"));
        assertEquals(reportModifiedBefore,
                Files.getLastModifiedTime(recordDir.resolve("0-probe-pass/report.json")).toMillis());
        assertEquals("evaluator must not create files", filesBefore, Files.walk(recordDir).toArray().length);
        assertEquals("ai4j-cli:do-anything-acceptance", evaluator.getEvaluatorId());
        assertEquals("v1", evaluator.getEvaluatorVersion());
    }

    @Test
    public void metaOnlyRecordFallsBackToMetaJsonForStatusAndFindings() throws Exception {
        Path ws = tmp.newFolder("ws-accept-meta").toPath();
        Path recordDir = ws.resolve(".da/run-meta-only");
        Path casePath = recordDir.resolve("0-meta-only");
        Files.createDirectories(casePath);
        Files.write(casePath.resolve("meta.json"),
                "{\"schema_version\":1,\"case_name\":\"meta only case\",\"status\":\"failed\"}"
                        .getBytes(StandardCharsets.UTF_8));

        HarnessAcceptanceResult result = evaluator.evaluate(context(ws.toString(), 1, ".da/run-meta-only"));

        assertEquals(HarnessAcceptanceStatus.FAIL, result.getStatus());
        assertTrue(result.getSummary().contains("1 failed"));
        assertEquals(1, result.getFindings().size());
        HarnessAcceptanceFinding finding = result.getFindings().get(0);
        assertEquals("meta only case", finding.getRequirementId());
        assertTrue(finding.getMessage().contains("meta.json"));
        assertTrue(finding.getArtifactLocation().endsWith("meta.json"));
    }

    @Test
    public void missingRecordDirStillMapsExitCodeDeterministically() {
        HarnessAcceptanceResult result = evaluator.evaluate(context(null, 2, "no/such/record/dir"));
        assertEquals(HarnessAcceptanceStatus.ERROR, result.getStatus());
        assertTrue(result.getSummary().contains("usage or configuration"));
        assertEquals(1, result.getFindings().size());
        assertTrue(result.getFindings().get(0).getMessage().contains("exited 2"));
    }
}

