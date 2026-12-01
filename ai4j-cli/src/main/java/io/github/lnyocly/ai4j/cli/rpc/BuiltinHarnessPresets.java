package io.github.lnyocly.ai4j.cli.rpc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Out-of-the-box domain-agnostic workflow presets for the built-in {@code ai4j-harness} engine,
 * providing ready-to-use templates and closeout guidance with zero external CLI dependency.
 */
final class BuiltinHarnessPresets {

    private static final List<PresetDef> PRESETS = Collections.unmodifiableList(Arrays.asList(
            new PresetDef(
                    "feature-delivery",
                    "Feature Delivery",
                    "End-to-end feature implementation with scope contract, targeted tests, and closeout summary.",
                    "coding",
                    "1.0.0",
                    "process-action",
                    "standard",
                    "repository-diff",
                    Arrays.asList("standard", "strict"),
                    Arrays.asList(
                            tpl("task_plan.md",
                                    "# Feature Delivery Plan\n\n"
                                            + "## Goal\n- Describe the user-visible capability and exact acceptance criteria.\n\n"
                                            + "## Scope & Boundaries\n- Target modules:\n- Out of scope:\n\n"
                                            + "## Verification Plan\n- Unit / integration tests to run:\n- Manual or visual checks:\n"),
                            tpl("closeout_checklist.md",
                                    "# Feature Closeout Checklist\n\n"
                                            + "- [ ] Code compiles cleanly against project baseline\n"
                                            + "- [ ] Targeted unit/regression tests pass with zero skipped assertions\n"
                                            + "- [ ] Key facts and architectural decisions recorded in ledger\n"
                                            + "- [ ] Residual risks or follow-ups explicitly noted\n")
                    )
            ),
            new PresetDef(
                    "bugfix-regression",
                    "Bugfix & Regression",
                    "Root-cause reproduction, minimal fix, and regression test lock-in.",
                    "coding",
                    "1.0.0",
                    "process-action",
                    "standard",
                    "repository-diff",
                    Arrays.asList("standard", "strict"),
                    Arrays.asList(
                            tpl("task_plan.md",
                                    "# Bugfix Plan\n\n"
                                            + "## Symptom & Reproduction\n- Observed behavior:\n- Expected behavior:\n- Repro steps / failing test:\n\n"
                                            + "## Root Cause\n- File / symbol and exact defect mechanism:\n\n"
                                            + "## Fix & Regression Guard\n- Minimal patch scope:\n- Regression test proving the defect cannot recur:\n")
                    )
            ),
            new PresetDef(
                    "technical-research",
                    "Technical Research & Comparison",
                    "Evidence-backed technical survey producing a readable comparison matrix and recommendation report.",
                    "research",
                    "1.0.0",
                    "template-content",
                    "standard",
                    "task-package-artifact",
                    Arrays.asList("standard", "strict"),
                    Arrays.asList(
                            tpl("research_brief.md",
                                    "# Technical Research Brief\n\n"
                                            + "## Question to Answer\n- What engineering or product decision does this research unblock?\n\n"
                                            + "## Candidates & Evaluation Axes\n| Option | Strengths | Limitations | Fit |\n|---|---|---|---|\n| A | | | |\n| B | | | |\n\n"
                                            + "## Recommendation\n- Primary choice & rationale backed by recorded Facts.\n"),
                            tpl("report_artifact.md",
                                    "# Deliverable Guide\n\n"
                                            + "Place visual summary reports (e.g. `artifacts/explainer.html` or `artifacts/matrix.md`) inside the task package directory so humans can preview them directly in the Task File Reader.\n")
                    )
            ),
            new PresetDef(
                    "architecture-rfc",
                    "Architecture RFC & Review",
                    "Design proposal with trade-offs, compatibility impact, and explicit decision sign-off.",
                    "governance",
                    "1.0.0",
                    "template-content",
                    "strict",
                    "task-package-artifact",
                    Arrays.asList("strict", "standard"),
                    Arrays.asList(
                            tpl("rfc_template.md",
                                    "# Architecture RFC\n\n"
                                            + "## Context & Problem\n- Why the current design is insufficient.\n\n"
                                            + "## Proposed Architecture\n- Module boundaries, data contracts, and migration path.\n\n"
                                            + "## Trade-offs & Alternatives Rejected\n- Document alternatives considered and why they were not chosen.\n\n"
                                            + "## Decision & Sign-off\n- Link proposed Decision records and strict owner review criteria.\n")
                    )
            ),
            new PresetDef(
                    "data-analysis-report",
                    "Data Analysis & Report",
                    "Reproducible metric analysis with evidence queries, findings, and an interactive/static HTML summary.",
                    "data",
                    "1.0.0",
                    "template-content",
                    "standard",
                    "task-package-artifact",
                    Arrays.asList("standard", "strict"),
                    Arrays.asList(
                            tpl("analysis_plan.md",
                                    "# Data Analysis Plan\n\n"
                                            + "## Metrics & Data Sources\n- Dataset / query window / sampling rules.\n\n"
                                            + "## Key Findings\n- Summarize verified numeric conclusions with reproducible evidence.\n\n"
                                            + "## Deliverable\n- Save human-readable charts or summary HTML under `artifacts/report.html`.\n")
                    )
            ),
            new PresetDef(
                    "ops-incident-runbook",
                    "Ops Incident & Postmortem",
                    "Structured incident triage, mitigation timeline, root-cause facts, and follow-up action items.",
                    "ops",
                    "1.0.0",
                    "process-action",
                    "strict",
                    "task-package-artifact",
                    Arrays.asList("strict", "standard"),
                    Arrays.asList(
                            tpl("postmortem.md",
                                    "# Incident Postmortem\n\n"
                                            + "## Impact & Timeline\n- Detection, mitigation, and full recovery timestamps.\n\n"
                                            + "## Verified Root Cause\n- Concrete logs, metrics, and code/config changes.\n\n"
                                            + "## Follow-up Action Items\n- Promote concrete remediation items to tracked Tasks.\n")
                    )
            )
    ));

    private BuiltinHarnessPresets() {
    }

    static List<Map<String, Object>> listSummaries() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(PRESETS.size());
        for (PresetDef p : PRESETS) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", p.id);
            item.put("title", p.title);
            item.put("description", p.description);
            item.put("verticalId", p.verticalId);
            item.put("version", p.version);
            item.put("kind", p.kind);
            item.put("defaultProfile", p.defaultProfile);
            item.put("outputShape", p.outputShape);
            item.put("validity", "valid");
            out.add(item);
        }
        return out;
    }

    static Map<String, Object> inspect(String presetId) {
        if (presetId == null || presetId.trim().isEmpty()) {
            return null;
        }
        String norm = presetId.trim().toLowerCase(Locale.ROOT);
        for (PresetDef p : PRESETS) {
            if (p.id.equalsIgnoreCase(norm)) {
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("kind", "preset");
                out.put("id", p.id);
                out.put("title", p.title);
                out.put("description", p.description);
                out.put("verticalId", p.verticalId);
                out.put("version", p.version);
                out.put("presetKind", p.kind);
                out.put("outputShape", p.outputShape);
                out.put("profiles", new ArrayList<String>(p.profiles));
                List<Map<String, Object>> tpls = new ArrayList<Map<String, Object>>(p.templates.size());
                for (Map<String, Object> t : p.templates) {
                    tpls.add(new LinkedHashMap<String, Object>(t));
                }
                out.put("templates", tpls);
                return out;
            }
        }
        return null;
    }

    private static Map<String, Object> tpl(String name, String content) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("name", name);
        m.put("content", content);
        return m;
    }

    private static final class PresetDef {
        final String id;
        final String title;
        final String description;
        final String verticalId;
        final String version;
        final String kind;
        final String defaultProfile;
        final String outputShape;
        final List<String> profiles;
        final List<Map<String, Object>> templates;

        PresetDef(String id,
                  String title,
                  String description,
                  String verticalId,
                  String version,
                  String kind,
                  String defaultProfile,
                  String outputShape,
                  List<String> profiles,
                  List<Map<String, Object>> templates) {
            this.id = id;
            this.title = title;
            this.description = description;
            this.verticalId = verticalId;
            this.version = version;
            this.kind = kind;
            this.defaultProfile = defaultProfile;
            this.outputShape = outputShape;
            this.profiles = profiles;
            this.templates = templates;
        }
    }
}
