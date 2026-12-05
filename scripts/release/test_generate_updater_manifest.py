#!/usr/bin/env python3
"""Regression tests for scripts/release/generate-updater-manifest.py."""

import importlib.util
import json
import os
import pathlib
import tempfile
import unittest
from unittest import mock

SCRIPT_PATH = pathlib.Path(__file__).resolve().with_name("generate-updater-manifest.py")
SPEC = importlib.util.spec_from_file_location("generate_updater_manifest", SCRIPT_PATH)
MOD = importlib.util.module_from_spec(SPEC)
assert SPEC and SPEC.loader
SPEC.loader.exec_module(MOD)


class GenerateUpdaterManifestTest(unittest.TestCase):
    def test_normalizes_spaces_to_dots_for_github_release_urls(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            artifacts = root / "release-artifacts"
            artifacts.mkdir()

            # Simulate real Tauri v2 artifact names produced from productName="AI4J Studio"
            mac_bundle = artifacts / "AI4J Studio.app.tar.gz"
            mac_bundle.write_bytes(b"mac-tar")
            (artifacts / "AI4J Studio.app.tar.gz.sig").write_text("MAC_SIG_DATA\n", encoding="utf-8")

            win_nsis = artifacts / "AI4J Studio_0.8.2_x64-setup.exe"
            win_nsis.write_bytes(b"win-exe")
            (artifacts / "AI4J Studio_0.8.2_x64-setup.exe.sig").write_text("WIN_NSIS_SIG\n", encoding="utf-8")

            # Also add an MSI to ensure NSIS -setup.exe remains preferred
            win_msi = artifacts / "AI4J Studio_0.8.2_x64_en-US.msi"
            win_msi.write_bytes(b"win-msi")
            (artifacts / "AI4J Studio_0.8.2_x64_en-US.msi.sig").write_text("WIN_MSI_SIG\n", encoding="utf-8")

            linux_appimage = artifacts / "AI4J Studio_0.8.2_amd64.AppImage"
            linux_appimage.write_bytes(b"linux-appimage")
            (artifacts / "AI4J Studio_0.8.2_amd64.AppImage.sig").write_text("LINUX_SIG\n", encoding="utf-8")

            notes_file = root / "notes.md"
            notes_file.write_text("## studio-v0.8.2\n- Seamless updates", encoding="utf-8")
            out_file = root / "latest.json"

            args = mock.MagicMock(
                artifacts_dir=str(artifacts),
                tag="studio-v0.8.2",
                repo="LnYo-Cly/ai4j",
                notes_file=str(notes_file),
                output=str(out_file),
            )
            rc = MOD.cmd_generate_manifest(args)
            self.assertEqual(rc, 0)

            manifest = json.loads(out_file.read_text(encoding="utf-8"))
            self.assertEqual(manifest["version"], "0.8.2")
            platforms = manifest["platforms"]

            self.assertEqual(
                platforms["darwin-aarch64"]["url"],
                "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.8.2/AI4J.Studio.app.tar.gz",
            )
            self.assertEqual(platforms["darwin-aarch64"]["signature"], "MAC_SIG_DATA")

            self.assertEqual(
                platforms["windows-x86_64"]["url"],
                "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.8.2/AI4J.Studio_0.8.2_x64-setup.exe",
            )
            self.assertEqual(platforms["windows-x86_64"]["signature"], "WIN_NSIS_SIG")

            self.assertEqual(
                platforms["linux-x86_64"]["url"],
                "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.8.2/AI4J.Studio_0.8.2_amd64.AppImage",
            )

            for key, entry in platforms.items():
                self.assertNotIn("%20", entry["url"], f"Unexpected %20 in {key}: {entry['url']}")
                self.assertNotIn(" ", entry["url"], f"Unexpected space in {key}: {entry['url']}")

    def test_prepare_config_activates_when_private_key_and_pubkey_present(self):
        with tempfile.TemporaryDirectory() as tmp:
            conf_path = pathlib.Path(tmp) / "tauri.conf.json"
            conf_path.write_text(
                json.dumps(
                    {
                        "bundle": {"createUpdaterArtifacts": False},
                        "plugins": {"updater": {"active": False, "pubkey": "EXISTING_PUBKEY"}},
                    }
                ),
                encoding="utf-8",
            )
            args = mock.MagicMock(tauri_conf=str(conf_path))
            with mock.patch.dict(os.environ, {"TAURI_SIGNING_PRIVATE_KEY": "DUMMY_PRIV_FOR_TEST"}, clear=False):
                os.environ.pop("TAURI_UPDATER_PUBKEY", None)
                rc = MOD.cmd_prepare_config(args)
            self.assertEqual(rc, 0)
            updated = json.loads(conf_path.read_text(encoding="utf-8"))
            self.assertTrue(updated["bundle"]["createUpdaterArtifacts"])
            self.assertTrue(updated["plugins"]["updater"]["active"])
            self.assertEqual(updated["plugins"]["updater"]["pubkey"], "EXISTING_PUBKEY")


if __name__ == "__main__":
    unittest.main()
