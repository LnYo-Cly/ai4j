#!/usr/bin/env python3
"""Unit tests for scripts/release/detect-release.py and sync-studio-version.py."""

from __future__ import annotations

import importlib.util
import io
import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

RELEASE_DIR = Path(__file__).resolve().parent


def load_module(name: str, filename: str):
    spec = importlib.util.spec_from_file_location(name, RELEASE_DIR / filename)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    import sys
    sys.modules[name] = mod
    spec.loader.exec_module(mod)
    return mod


detect = load_module("detect_release", "detect-release.py")
sync_studio = load_module("sync_studio_version", "sync-studio-version.py")
set_maven = load_module("set_maven_version", "set-maven-version.py")


def git(repo: Path, *args: str) -> str:
    proc = subprocess.run(
        ["git", "-C", str(repo), *args],
        check=True,
        capture_output=True,
        text=True,
        encoding="utf-8",
    )
    return proc.stdout.strip()


def init_fixture_repo(base_dir: Path) -> Path:
    repo = base_dir / "repo"
    repo.mkdir()
    git(repo, "init", "-b", "main")
    git(repo, "config", "user.name", "Test Bot")
    git(repo, "config", "user.email", "bot@example.com")

    pom = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>io.github.lnyo-cly</groupId>
  <artifactId>ai4j-sdk</artifactId>
  <version>2.8.2-SNAPSHOT</version>
  <packaging>pom</packaging>
  <modules>
    <module>ai4j</module>
    <module>ai4j-agent</module>
    <module>ai4j-harness</module>
    <module>ai4j-cli</module>
    <module>ai4j-spring-boot-starter</module>
    <module>ai4j-flowgram-demo</module>
    <module>ai4j-bom</module>
  </modules>
</project>
"""
    (repo / "pom.xml").write_text(pom, encoding="utf-8")
    for rel, content in {
        "ai4j/src/A.java": "class A {}\n",
        "ai4j-harness/src/H.java": "class H {}\n",
        "ai4j-cli/src/C.java": "class C {}\n",
        "ai4j-spring-boot-starter/src/S.java": "class S {}\n",
        "ai4j-flowgram-demo/src/D.java": "class D {}\n",
        "ai4j-desktop/package.json": json.dumps({"name": "ai4j-desktop", "version": "0.1.1"}, indent=2) + "\n",
        "ai4j-desktop/src-tauri/tauri.conf.json": json.dumps({"productName": "AI4J Studio", "version": "0.1.1"}, indent=2) + "\n",
        "ai4j-tui/package.json": json.dumps({"name": "@ai4j/tui", "version": "0.1.1"}, indent=2) + "\n",
        "packages/ai4j-cli-npm/package.json": json.dumps({"name": "@lnyocly/ai4j", "version": "0.1.1"}, indent=2) + "\n",
        "docs-site/intro.md": "# Intro\n",
    }.items():
        p = repo / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(content, encoding="utf-8")

    git(repo, "add", ".")
    git(repo, "commit", "-m", "chore: initial fixture")
    git(repo, "tag", "v2.8.1")
    git(repo, "tag", "studio-v0.1.1")
    return repo


def commit_file(repo: Path, rel: str, content: str, message: str) -> str:
    p = repo / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(content, encoding="utf-8")
    git(repo, "add", rel)
    git(repo, "commit", "-m", message)
    return git(repo, "rev-parse", "HEAD")


class ReleasePlannerTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.repo = init_fixture_repo(Path(self._tmp.name))
        self._old_ai_key = os.environ.pop("RELEASE_AI_API_KEY", None)

    def tearDown(self) -> None:
        if self._old_ai_key is not None:
            os.environ["RELEASE_AI_API_KEY"] = self._old_ai_key
        else:
            os.environ.pop("RELEASE_AI_API_KEY", None)
        self._tmp.cleanup()

    def test_pure_desktop_change_triggers_studio_only_not_sdk(self) -> None:
        commit_file(self.repo, "ai4j-desktop/src/App.tsx", "export const v = 1;\n", "fix(desktop): prevent header flicker")

        studio = detect.plan_release(self.repo, "studio")
        sdk = detect.plan_release(self.repo, "sdk")

        self.assertTrue(studio.should_release)
        self.assertEqual(studio.next_version, "0.1.2")
        self.assertEqual(studio.tag, "studio-v0.1.2")
        self.assertEqual(studio.bump, "patch")

        self.assertFalse(sdk.should_release)
        self.assertEqual(sdk.reason, "no_matching_changes")

    def test_pure_starter_change_triggers_sdk_only_not_studio(self) -> None:
        commit_file(
            self.repo,
            "ai4j-spring-boot-starter/src/S.java",
            "class S { int x = 1; }\n",
            "fix(starter): fix auto-config condition",
        )

        sdk = detect.plan_release(self.repo, "sdk")
        studio = detect.plan_release(self.repo, "studio")

        self.assertTrue(sdk.should_release)
        self.assertEqual(sdk.next_version, "2.8.2")
        self.assertEqual(sdk.tag, "v2.8.2")
        self.assertEqual(sdk.bump, "patch")

        self.assertFalse(studio.should_release)
        self.assertEqual(studio.reason, "no_matching_changes")

    def test_docs_and_demo_changes_trigger_neither(self) -> None:
        commit_file(self.repo, "docs-site/intro.md", "# Updated\n", "docs: update intro")
        commit_file(self.repo, "ai4j-flowgram-demo/src/D.java", "class D { int v = 2; }\n", "fix(demo): tweak demo")
        commit_file(self.repo, "ai4j/README.md", "# Readme\n", "docs(ai4j): clarify readme")

        self.assertFalse(detect.plan_release(self.repo, "sdk").should_release)
        self.assertFalse(detect.plan_release(self.repo, "studio").should_release)

    def test_routine_feat_defaults_to_patch_on_both_tracks(self) -> None:
        commit_file(self.repo, "ai4j-desktop/src/Panel.tsx", "export const p = 1;\n", "feat(desktop): add usage capsule")
        commit_file(self.repo, "ai4j-harness/src/H.java", "class H { int x = 2; }\n", "feat(harness): add helper endpoint")

        sdk = detect.plan_release(self.repo, "sdk")
        studio = detect.plan_release(self.repo, "studio")

        self.assertTrue(sdk.should_release)
        self.assertEqual(sdk.bump, "patch")
        self.assertEqual(sdk.next_version, "2.8.2")

        self.assertTrue(studio.should_release)
        self.assertEqual(studio.bump, "patch")
        self.assertEqual(studio.next_version, "0.1.2")

    def test_per_commit_isolation_prevents_desktop_milestone_from_bumping_sdk_minor(self) -> None:
        commit_file(
            self.repo,
            "ai4j-desktop/src/Panel.tsx",
            "export const p = 1;\n",
            "feat(desktop): launch full canvas workbench [milestone]",
        )
        commit_file(self.repo, "ai4j-harness/src/H.java", "class H { int x = 2; }\n", "fix(harness): fix lease lock")

        sdk = detect.plan_release(self.repo, "sdk")
        studio = detect.plan_release(self.repo, "studio")

        self.assertTrue(sdk.should_release)
        self.assertEqual(sdk.bump, "patch")
        self.assertEqual(sdk.next_version, "2.8.2")
        self.assertIn("fix lease lock", sdk.notes_markdown)
        self.assertNotIn("launch full canvas workbench", sdk.notes_markdown)

        self.assertTrue(studio.should_release)
        self.assertEqual(studio.bump, "minor")
        self.assertEqual(studio.next_version, "0.2.0")
        self.assertEqual(studio.tag, "studio-v0.2.0")

    def test_localized_breaking_change_routes_to_minor_with_breaking_notes_section(self) -> None:
        commit_file(self.repo, "ai4j/src/A.java", "class A { int x = 3; }\n", "feat(ai4j)!: remove legacy v1 client")

        sdk = detect.plan_release(self.repo, "sdk")
        studio = detect.plan_release(self.repo, "studio")

        # Pragmatic SemVer: localized breaking change promotes to minor (not major) and highlights Breaking Changes
        self.assertEqual(sdk.bump, "minor")
        self.assertEqual(sdk.next_version, "2.9.0")
        self.assertIn("### Breaking Changes", sdk.notes_markdown)
        self.assertIn("remove legacy v1 client", sdk.notes_markdown)
        self.assertEqual(studio.bump, "minor")
        self.assertEqual(studio.next_version, "0.2.0")

    def test_explicit_major_marker_promotes_sdk_major_but_keeps_studio_0x_minor(self) -> None:
        commit_file(self.repo, "ai4j/src/A.java", "class A { int x = 4; }\n", "feat(ai4j): v3 architecture overhaul [major]")

        sdk = detect.plan_release(self.repo, "sdk")
        studio = detect.plan_release(self.repo, "studio")

        self.assertEqual(sdk.bump, "major")
        self.assertEqual(sdk.next_version, "3.0.0")
        self.assertEqual(studio.bump, "major")
        self.assertEqual(studio.next_version, "0.2.0")

    def test_skip_release_marker_skips_auto_but_force_overrides(self) -> None:
        commit_file(self.repo, "ai4j/src/A.java", "class A { int z = 1; }\n", "chore(ai4j): comment cleanup [skip release]")

        skipped = detect.plan_release(self.repo, "sdk")
        self.assertFalse(skipped.should_release)
        self.assertEqual(skipped.reason, "skip_release_marker")

        forced = detect.plan_release(self.repo, "sdk", force=True)
        self.assertTrue(forced.should_release)
        self.assertEqual(forced.next_version, "2.8.2")

    def test_detached_release_commit_tag_uses_merge_base(self) -> None:
        c1 = commit_file(self.repo, "ai4j/src/A.java", "class A { int step = 1; }\n", "fix(ai4j): first fix")
        # Simulate release-sdk creating detached release commit off c1 and tagging v2.8.2
        git(self.repo, "checkout", "--detach", c1)
        pom_path = self.repo / "pom.xml"
        pom_path.write_text(pom_path.read_text(encoding="utf-8").replace("2.8.2-SNAPSHOT", "2.8.2"), encoding="utf-8")
        git(self.repo, "add", "pom.xml")
        git(self.repo, "commit", "-m", "chore(release): sdk v2.8.2")
        git(self.repo, "tag", "v2.8.2")
        git(self.repo, "checkout", "main")

        # No new commits on main after c1 -> should NOT release again
        same = detect.plan_release(self.repo, "sdk")
        self.assertFalse(same.should_release)
        self.assertEqual(same.base_tag, "v2.8.2")

        # Add a new fix on main -> should release 2.8.3 with only the new commit
        commit_file(self.repo, "ai4j/src/A.java", "class A { int step = 2; }\n", "fix(ai4j): second fix")
        nxt = detect.plan_release(self.repo, "sdk")
        self.assertTrue(nxt.should_release)
        self.assertEqual(nxt.next_version, "2.8.3")
        self.assertEqual(len(nxt.qualifying_commits), 1)
        self.assertIn("second fix", nxt.notes_markdown)
        self.assertNotIn("first fix", nxt.notes_markdown)

    def test_ai_classifier_guardrails_and_bilingual_notes(self) -> None:
        commit_file(self.repo, "ai4j/src/A.java", "class A { int q = 1; }\n", "feat(ai4j): add small helper")
        os.environ["RELEASE_AI_API_KEY"] = "fake-test-token"

        def make_resp(obj: dict):
            fake_body = json.dumps({"choices": [{"message": {"content": json.dumps(obj)}}]}).encode("utf-8")

            class FakeResp:
                def __enter__(self):
                    return self

                def __exit__(self, *a):
                    return False

                def read(self):
                    return fake_body

            return FakeResp()

        # 1. Hallucinated major without breaking or is_milestone=true clamps all the way down to patch
        with mock.patch.object(
            detect.urllib.request,
            "urlopen",
            return_value=make_resp(
                {
                    "bump": "major",
                    "is_milestone": False,
                    "reason": "small helper",
                    "en": {"features": ["Added small helper"], "improvements": [], "fixes": []},
                    "zh": {"features": ["新增辅助方法"], "improvements": [], "fixes": []},
                }
            ),
        ):
            plan = detect.plan_release(self.repo, "sdk")

        self.assertEqual(plan.bump, "patch")
        self.assertEqual(plan.next_version, "2.8.2")
        self.assertIn("<!-- lang:zh -->", plan.notes_markdown)
        self.assertIn("新增辅助方法", plan.notes_markdown)

        # 2. AI returning minor WITHOUT is_milestone=true is also clamped to patch
        with mock.patch.object(
            detect.urllib.request,
            "urlopen",
            return_value=make_resp(
                {
                    "bump": "minor",
                    "is_milestone": False,
                    "reason": "routine feature",
                    "en": {"features": ["Added small helper"], "improvements": [], "fixes": []},
                    "zh": {"features": ["新增辅助方法"], "improvements": [], "fixes": []},
                }
            ),
        ):
            plan_clamped = detect.plan_release(self.repo, "sdk")
        self.assertEqual(plan_clamped.bump, "patch")
        self.assertEqual(plan_clamped.next_version, "2.8.2")

        # 3. Even if AI returns is_milestone=true with bump=minor, version bump stays strictly deterministic (patch)
        # while still rendering bilingual release notes cleanly.
        with mock.patch.object(
            detect.urllib.request,
            "urlopen",
            return_value=make_resp(
                {
                    "bump": "minor",
                    "is_milestone": True,
                    "reason": "Full Knowledge Base V1 milestone launch",
                    "en": {
                        "breaking": ["Renamed `RagConfig.topK` to `maxResults`"],
                        "features": ["Launched Knowledge Base V1"],
                        "improvements": [],
                        "fixes": [],
                    },
                    "zh": {
                        "breaking": ["将 `RagConfig.topK` 重命名为 `maxResults`"],
                        "features": ["正式发布知识库 V1"],
                        "improvements": [],
                        "fixes": [],
                    },
                }
            ),
        ):
            plan_milestone = detect.plan_release(self.repo, "sdk")
        self.assertEqual(plan_milestone.bump, "patch")
        self.assertEqual(plan_milestone.next_version, "2.8.2")
        self.assertIn("(notes: ai)", plan_milestone.bump_source)
        self.assertIn("### Breaking Changes", plan_milestone.notes_markdown)
        self.assertIn("### 破坏性变更", plan_milestone.notes_markdown)

        # 4. Notes-only JSON (without any bump/is_milestone keys) works cleanly
        with mock.patch.object(
            detect.urllib.request,
            "urlopen",
            return_value=make_resp(
                {
                    "en": {"breaking": [], "features": ["Added helper"], "improvements": [], "fixes": []},
                    "zh": {"breaking": [], "features": ["新增辅助能力"], "improvements": [], "fixes": []},
                }
            ),
        ):
            plan_notes_only = detect.plan_release(self.repo, "sdk")
        self.assertEqual(plan_notes_only.bump, "patch")
        self.assertEqual(plan_notes_only.next_version, "2.8.2")
        self.assertIn("<!-- lang:zh -->", plan_notes_only.notes_markdown)
        self.assertIn("新增辅助能力", plan_notes_only.notes_markdown)

    def test_explicit_minor_marker_cannot_be_downgraded_by_ai(self) -> None:
        commit_file(
            self.repo,
            "ai4j/src/A.java",
            "class A { int m = 1; }\n",
            "feat(ai4j): ship knowledge milestone [minor]",
        )
        os.environ["RELEASE_AI_API_KEY"] = "fake-test-token"
        fake_body = json.dumps(
            {
                "choices": [
                    {
                        "message": {
                            "content": json.dumps(
                                {
                                    "bump": "patch",
                                    "is_milestone": False,
                                    "reason": "conservative",
                                    "en": {"features": ["Shipped knowledge milestone"], "improvements": [], "fixes": []},
                                    "zh": {"features": ["发布知识库里程碑"], "improvements": [], "fixes": []},
                                }
                            )
                        }
                    }
                ]
            }
        ).encode("utf-8")

        class FakeResp:
            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

            def read(self):
                return fake_body

        with mock.patch.object(detect.urllib.request, "urlopen", return_value=FakeResp()):
            plan = detect.plan_release(self.repo, "sdk")
        self.assertEqual(plan.bump, "minor")
        self.assertEqual(plan.next_version, "2.9.0")

    def test_ai_classifier_error_falls_back_cleanly(self) -> None:
        commit_file(self.repo, "ai4j/src/A.java", "class A { int q = 2; }\n", "fix(ai4j): repair retry")
        os.environ["RELEASE_AI_API_KEY"] = "fake-test-token"

        with mock.patch.object(
            detect.urllib.request,
            "urlopen",
            side_effect=detect.urllib.error.URLError("offline"),
        ):
            plan = detect.plan_release(self.repo, "sdk")

        self.assertTrue(plan.should_release)
        self.assertEqual(plan.bump, "patch")
        self.assertEqual(plan.next_version, "2.8.2")

    def test_is_newest_tag_prevents_out_of_order_latest_override(self) -> None:
        self.assertTrue(detect.is_newest_tag("v", "v2.8.10", ["v2.8.9", "v2.8.2", "studio-v9.9.9"]))
        self.assertFalse(detect.is_newest_tag("v", "v2.8.2", ["v2.8.3", "v2.8.1"]))
        self.assertTrue(detect.is_newest_tag("studio-v", "studio-v0.1.10", ["studio-v0.1.9", "v9.0.0"]))
        self.assertFalse(detect.is_newest_tag("studio-v", "studio-v0.1.9", ["studio-v0.1.10"]))

    def test_sync_studio_version_updates_all_manifests(self) -> None:
        synced = sync_studio.sync_versions(self.repo, "studio-v0.2.3")
        self.assertEqual(synced, "0.2.3")
        for rel in sync_studio.MANIFEST_PATHS:
            data = json.loads((self.repo / rel).read_text(encoding="utf-8"))
            self.assertEqual(data["version"], "0.2.3", msg=f"Mismatch in {rel}")

        with self.assertRaises(ValueError):
            sync_studio.sync_versions(self.repo, "not-a-version")

    def test_set_maven_version_updates_both_inherited_and_standalone_poms(self) -> None:
        standalone_pom = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>io.github.lnyo-cly</groupId>
  <artifactId>ai4j</artifactId>
  <version>2.8.2-SNAPSHOT</version>
</project>
"""
        child_pom_tpl = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>io.github.lnyo-cly</groupId>
    <artifactId>ai4j-sdk</artifactId>
    <version>2.8.2-SNAPSHOT</version>
  </parent>
  <artifactId>{aid}</artifactId>
</project>
"""
        (self.repo / "ai4j" / "pom.xml").write_text(standalone_pom, encoding="utf-8")
        for mod in ("ai4j-agent", "ai4j-harness", "ai4j-cli", "ai4j-spring-boot-starter", "ai4j-flowgram-demo", "ai4j-bom"):
            p = self.repo / mod / "pom.xml"
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(child_pom_tpl.format(aid=mod), encoding="utf-8")

        old_v, new_v, count = set_maven.set_reactor_version(self.repo, "2.9.0")
        self.assertEqual(old_v, "2.8.2-SNAPSHOT")
        self.assertEqual(new_v, "2.9.0")
        self.assertEqual(count, 8)
        for rel in ("pom.xml", "ai4j/pom.xml", "ai4j-spring-boot-starter/pom.xml", "ai4j-bom/pom.xml"):
            text = (self.repo / rel).read_text(encoding="utf-8")
            self.assertIn("<version>2.9.0</version>", text, msg=f"Missing 2.9.0 in {rel}")
            self.assertNotIn("2.8.2-SNAPSHOT", text, msg=f"Leftover SNAPSHOT in {rel}")

    def test_set_maven_version_preserves_colliding_third_party_dependency_version(self) -> None:
        # N-02 regression: if old_version == 2.8.0, third-party dependency 2.8.0 must NOT be rewritten
        root_pom = (self.repo / "pom.xml").read_text(encoding="utf-8").replace("2.8.2-SNAPSHOT", "2.8.0")
        (self.repo / "pom.xml").write_text(root_pom, encoding="utf-8")
        tika_like_pom = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>io.github.lnyo-cly</groupId>
    <artifactId>ai4j-sdk</artifactId>
    <version>2.8.0</version>
  </parent>
  <artifactId>ai4j-agent</artifactId>
  <dependencies>
    <dependency>
      <groupId>org.apache.tika</groupId>
      <artifactId>tika-parsers-standard-package</artifactId>
      <version>2.8.0</version>
    </dependency>
    <dependency>
      <groupId>io.github.lnyo-cly</groupId>
      <artifactId>ai4j</artifactId>
      <version>2.8.0</version>
    </dependency>
  </dependencies>
</project>
"""
        simple_child = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>io.github.lnyo-cly</groupId>
    <artifactId>ai4j-sdk</artifactId>
    <version>2.8.0</version>
  </parent>
  <artifactId>{aid}</artifactId>
</project>
"""
        for mod in ("ai4j", "ai4j-harness", "ai4j-cli", "ai4j-spring-boot-starter", "ai4j-flowgram-demo", "ai4j-bom"):
            p = self.repo / mod / "pom.xml"
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(simple_child.format(aid=mod), encoding="utf-8")
        agent_pom = self.repo / "ai4j-agent" / "pom.xml"
        agent_pom.parent.mkdir(parents=True, exist_ok=True)
        agent_pom.write_text(tika_like_pom, encoding="utf-8")

        set_maven.set_reactor_version(self.repo, "2.9.0")
        updated = agent_pom.read_text(encoding="utf-8")
        self.assertIn("<artifactId>ai4j-sdk</artifactId>\n    <version>2.9.0</version>", updated)
        self.assertIn("<artifactId>ai4j</artifactId>\n      <version>2.9.0</version>", updated)
        self.assertIn("<artifactId>tika-parsers-standard-package</artifactId>\n      <version>2.8.0</version>", updated)

    def test_notes_for_already_tagged_head_uses_previous_tag_and_real_commits(self) -> None:
        # F-02 regression: tag push & post-tag fallback must emit notes for the current tag since previous tag
        commit_file(self.repo, "ai4j/src/A.java", "class A { int tagged = 1; }\n", "fix(ai4j): fix streaming flush")
        commit_file(self.repo, "ai4j-desktop/src/App.tsx", "export const x = 2;\n", "feat(desktop): add update pill")
        git(self.repo, "tag", "v2.8.2")
        git(self.repo, "tag", "studio-v0.2.0")

        sdk_notes = detect.generate_notes_for_tag(self.repo, "sdk", "v2.8.2", "HEAD")
        self.assertIn("## v2.8.2 (since `v2.8.1`)", sdk_notes)
        self.assertNotIn("v2.8.3", sdk_notes)
        self.assertIn("fix streaming flush", sdk_notes)
        self.assertNotIn("add update pill", sdk_notes)

        studio_notes = detect.generate_notes_for_tag(self.repo, "studio", "studio-v0.2.0", "HEAD")
        self.assertIn("## studio-v0.2.0 (since `studio-v0.1.1`)", studio_notes)
        self.assertNotIn("studio-v0.2.1", studio_notes)
        self.assertIn("add update pill", studio_notes)
        self.assertIn("fix streaming flush", studio_notes)

    def test_non_ascii_filepath_is_detected_without_git_quoting(self) -> None:
        # N-03 regression: git -c core.quotePath=false allows non-ASCII paths to match prefixes
        commit_file(self.repo, "ai4j-desktop/src/更新胶囊.tsx", "export const pill = 1;\n", "feat(desktop): add zh component")
        studio = detect.plan_release(self.repo, "studio")
        self.assertTrue(studio.should_release)
        self.assertEqual(studio.bump, "patch")
        self.assertEqual(studio.next_version, "0.1.2")

    def test_dynamic_studio_java_closure_matches_real_reactor_poms(self) -> None:
        # F-03 regression: real ai4j-cli compile/runtime closure includes ai4j-testing and excludes unrelated modules
        real_repo = RELEASE_DIR.parent.parent
        _, _, all_modules = detect.read_pom_info(real_repo)
        closure = detect.resolve_studio_java_modules(real_repo, all_modules)
        expected = {
            "ai4j-extension-api",
            "ai4j-a2ui",
            "ai4j-a2a",
            "ai4j",
            "ai4j-mcp",
            "ai4j-rag",
            "ai4j-sandbox",
            "ai4j-agent",
            "ai4j-testing",
            "ai4j-harness",
            "ai4j-ambient",
            "ai4j-plugin-channel",
            "ai4j-plugin-easytier",
            "ai4j-coding",
            "ai4j-cli",
        }
        self.assertEqual(closure, expected)
        for excluded in ("ai4j-plugin-ask-user", "ai4j-spring-boot-starter", "ai4j-web"):
            self.assertNotIn(excluded, closure)

    def test_reusable_workflows_never_check_event_name_workflow_call(self) -> None:
        # F-01 regression: in GitHub Actions reusable workflows, github.event_name is the caller's trigger,
        # never 'workflow_call'. Ensure workflows rely on explicit inputs instead.
        wf_dir = RELEASE_DIR.parent.parent / ".github" / "workflows"
        for name in ("release-sdk.yml", "release-studio.yml", "auto-release-sdk.yml", "auto-release-studio.yml"):
            text = (wf_dir / name).read_text(encoding="utf-8")
            self.assertNotIn("event_name == 'workflow_call'", text, msg=f"Forbidden workflow_call event check in {name}")
            self.assertNotIn('event_name == "workflow_call"', text, msg=f"Forbidden workflow_call event check in {name}")
            self.assertNotIn('"$EVENT_NAME" == "workflow_call"', text, msg=f"Forbidden EVENT_NAME check in {name}")

    def test_resolve_ai_base_url_handles_empty_and_custom_endpoints(self) -> None:
        self.assertEqual(
            detect.resolve_ai_chat_completions_url(None),
            "https://api.deepseek.com/v1/chat/completions",
        )
        self.assertEqual(
            detect.resolve_ai_chat_completions_url(""),
            "https://api.deepseek.com/v1/chat/completions",
        )
        self.assertEqual(
            detect.resolve_ai_chat_completions_url("   "),
            "https://api.deepseek.com/v1/chat/completions",
        )
        self.assertEqual(
            detect.resolve_ai_chat_completions_url("https://api.openai.com/v1/"),
            "https://api.openai.com/v1/chat/completions",
        )
        self.assertEqual(
            detect.resolve_ai_chat_completions_url("https://gateway.example.com/v1/chat/completions"),
            "https://gateway.example.com/v1/chat/completions",
        )

    def test_ai_classifier_empty_env_vars_use_defaults(self) -> None:
        commit_file(self.repo, "ai4j/src/A.java", "class A { int e = 1; }\n", "fix(ai4j): handle blank base url")
        captured: list[str] = []

        fake_body = json.dumps(
            {
                "choices": [
                    {
                        "message": {
                            "content": json.dumps(
                                {
                                    "bump": "patch",
                                    "reason": "bugfix",
                                    "en": {"features": [], "improvements": [], "fixes": ["Fixed blank base URL"]},
                                    "zh": {"features": [], "improvements": [], "fixes": ["修复空 Base URL"]},
                                }
                            )
                        }
                    }
                ]
            }
        ).encode("utf-8")

        class FakeResp:
            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

            def read(self):
                return fake_body

        def fake_urlopen(req, timeout=0):
            captured.append(req.full_url)
            return FakeResp()

        # Save/restore only the four RELEASE_AI_* keys (N-01: avoids Windows
        # mock.patch.dict clearing unrelated ambient empty-string env vars).
        ai_keys = (
            "RELEASE_AI_API_KEY",
            "RELEASE_AI_BASE_URL",
            "RELEASE_AI_MODEL",
            "RELEASE_AI_TIMEOUT_SECONDS",
        )
        saved = {k: os.environ.get(k) for k in ai_keys}
        try:
            os.environ["RELEASE_AI_API_KEY"] = "fake-key"
            os.environ["RELEASE_AI_BASE_URL"] = ""
            os.environ["RELEASE_AI_MODEL"] = ""
            os.environ["RELEASE_AI_TIMEOUT_SECONDS"] = ""
            with mock.patch.object(detect.urllib.request, "urlopen", side_effect=fake_urlopen):
                plan = detect.plan_release(self.repo, "sdk")
        finally:
            for k, old in saved.items():
                if old is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = old

        self.assertEqual(captured, ["https://api.deepseek.com/v1/chat/completions"])
        self.assertEqual(plan.bump, "patch")
        self.assertIn("<!-- lang:zh -->", plan.notes_markdown)

    def test_sanitize_github_mentions_wraps_annotations_and_scoped_packages_without_touching_emails(self) -> None:
        self.assertEqual(
            detect.sanitize_github_mentions(
                "add @Autowired to AiA2uiRestController and recurse array @path bindings"
            ),
            "add `@Autowired` to AiA2uiRestController and recurse array `@path` bindings",
        )
        self.assertEqual(
            detect.sanitize_github_mentions("publish @ai4j/tui and `@Bean` contact dev@example.com"),
            "publish `@ai4j/tui` and `@Bean` contact dev@example.com",
        )
        commit_file(
            self.repo,
            "ai4j/src/A.java",
            "class A { int m = 1; }\n",
            "fix(a2ui): add @Autowired and recurse @path bindings",
        )
        plan = detect.plan_release(self.repo, "sdk")
        self.assertIn("`@Autowired`", plan.notes_markdown)
        self.assertIn("`@path`", plan.notes_markdown)
        self.assertNotIn(" @Autowired ", plan.notes_markdown)
        self.assertNotIn(" @path ", plan.notes_markdown)

    def test_release_workflows_prefer_secret_backed_ai_base_url_and_model(self) -> None:
        wf_dir = RELEASE_DIR.parent.parent / ".github" / "workflows"
        for name in ("auto-release-sdk.yml", "release-sdk.yml", "auto-release-studio.yml", "release-studio.yml"):
            text = (wf_dir / name).read_text(encoding="utf-8")
            self.assertIn(
                "RELEASE_AI_BASE_URL: ${{ secrets.RELEASE_AI_BASE_URL || vars.RELEASE_AI_BASE_URL }}",
                text,
                msg=f"Missing secret-first RELEASE_AI_BASE_URL in {name}",
            )
            self.assertIn(
                "RELEASE_AI_MODEL: ${{ secrets.RELEASE_AI_MODEL || vars.RELEASE_AI_MODEL }}",
                text,
                msg=f"Missing secret-first RELEASE_AI_MODEL in {name}",
            )
        for reusable in ("release-sdk.yml", "release-studio.yml"):
            text = (wf_dir / reusable).read_text(encoding="utf-8")
            self.assertIn("RELEASE_AI_BASE_URL:\n", text.replace("\r\n", "\n"), msg=f"Missing workflow_call secret in {reusable}")
            self.assertIn("RELEASE_AI_MODEL:\n", text.replace("\r\n", "\n"), msg=f"Missing workflow_call secret in {reusable}")

    def test_ai_classifier_error_warning_does_not_leak_endpoint_url(self) -> None:
        commit_file(self.repo, "ai4j/src/A.java", "class A { int sec = 1; }\n", "fix(ai4j): keep relay secret")
        ai_keys = ("RELEASE_AI_API_KEY", "RELEASE_AI_BASE_URL", "RELEASE_AI_MODEL")
        saved = {k: os.environ.get(k) for k in ai_keys}
        stderr_buf = io.StringIO()
        try:
            os.environ["RELEASE_AI_API_KEY"] = "fake-key"
            os.environ["RELEASE_AI_BASE_URL"] = "https://private-relay.invalid/v1"
            os.environ["RELEASE_AI_MODEL"] = "private-model-id"
            with mock.patch.object(
                detect.urllib.request,
                "urlopen",
                side_effect=detect.urllib.error.URLError("failed connecting to https://private-relay.invalid/v1/chat/completions"),
            ):
                with mock.patch("sys.stderr", stderr_buf):
                    plan = detect.plan_release(self.repo, "sdk")
        finally:
            for k, old in saved.items():
                if old is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = old

        self.assertEqual(plan.bump, "patch")
        self.assertNotIn("private-relay.invalid", stderr_buf.getvalue())
        self.assertIn("URLError", stderr_buf.getvalue())

    def test_github_releases_stay_focused_on_studio_and_sdk_never_claims_latest(self) -> None:
        wf_dir = RELEASE_DIR.parent.parent / ".github" / "workflows"
        sdk_wf = (wf_dir / "release-sdk.yml").read_text(encoding="utf-8")
        auto_sdk_wf = (wf_dir / "auto-release-sdk.yml").read_text(encoding="utf-8")
        studio_wf = (wf_dir / "release-studio.yml").read_text(encoding="utf-8")

        # SDK milestones create GitHub Releases with --latest=false; routine patch versions skip GitHub Releases.
        self.assertIn("--latest=false", sdk_wf)
        self.assertNotIn('--latest="$IS_NEWEST"', sdk_wf)
        self.assertNotIn("--latest=true", sdk_wf)
        self.assertIn(r"^[0-9]+\.[0-9]+\.0$", sdk_wf)
        self.assertIn("CREATE_GH_RELEASE: ${{ inputs.create_github_release }}", sdk_wf)
        self.assertIn(
            "create_github_release: ${{ github.event_name == 'workflow_dispatch' && inputs.create_github_release }}",
            auto_sdk_wf,
        )

        # Studio Latest guard reads all studio-v* Git tags instead of gh release list -L 100.
        self.assertIn("git tag --list 'studio-v*'", studio_wf)
        self.assertNotIn("gh release list -R \"$GITHUB_REPOSITORY\" -L 100", studio_wf)


if __name__ == "__main__":
    unittest.main()
