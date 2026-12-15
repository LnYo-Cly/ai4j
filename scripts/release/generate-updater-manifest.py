#!/usr/bin/env python3
"""
Tauri v2 seamless updater helper for AI4J Studio releases.

Subcommands:
  prepare-config     Enable createUpdaterArtifacts + plugins.updater.active in tauri.conf.json
                     during CI when TAURI_SIGNING_PRIVATE_KEY and a pubkey are available.
  generate-manifest  Assemble a unified multi-platform Tauri v2 `latest.json` from staged
                     release artifacts and their `.sig` files.
"""

import argparse
import datetime
import json
import os
import pathlib
import sys
import urllib.parse


def normalize_version(tag: str) -> str:
    trimmed = tag.strip()
    for prefix in ("studio-v", "studio-", "v"):
        if trimmed.startswith(prefix):
            return trimmed[len(prefix):]
    return trimmed


def cmd_prepare_config(args: argparse.Namespace) -> int:
    conf_path = pathlib.Path(args.tauri_conf)
    data = json.loads(conf_path.read_text(encoding="utf-8"))

    private_key = os.environ.get("TAURI_SIGNING_PRIVATE_KEY", "").strip()
    env_pubkey = os.environ.get("TAURI_UPDATER_PUBKEY", "").strip()
    updater_cfg = data.setdefault("plugins", {}).setdefault("updater", {})
    existing_pubkey = str(updater_cfg.get("pubkey", "")).strip()
    effective_pubkey = env_pubkey or existing_pubkey

    if not private_key or not effective_pubkey:
        print(
            "[updater] Signing key or pubkey not configured; keeping updater artifacts disabled "
            "(fallback SHA-256 downloader remains active)."
        )
        return 0

    data.setdefault("bundle", {})["createUpdaterArtifacts"] = True
    updater_cfg["active"] = True
    updater_cfg["pubkey"] = effective_pubkey
    conf_path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"[updater] Enabled Tauri v2 signed updater artifacts in {conf_path}")
    return 0


def classify_platform_artifact(filename: str):
    lower = filename.lower()
    if lower.endswith(".app.tar.gz"):
        if "x64" in lower or "x86_64" in lower or "intel" in lower:
            return ["darwin-x86_64"]
        # Default macOS build in release-studio.yml is Apple Silicon (macos-latest / aarch64)
        return ["darwin-aarch64"]
    if lower.endswith("-update.tar.gz"):
        if "arm64" in lower or "aarch64" in lower:
            return ["windows-aarch64-seamless"]
        return ["windows-x86_64-seamless"]
    if lower.endswith("-setup.exe"):
        if "arm64" in lower or "aarch64" in lower:
            return ["windows-aarch64"]
        return ["windows-x86_64"]
    if lower.endswith(".msi"):
        if "arm64" in lower or "aarch64" in lower:
            return ["windows-aarch64"]
        return ["windows-x86_64"]
    if lower.endswith(".appimage"):
        if "aarch64" in lower or "arm64" in lower:
            return ["linux-aarch64"]
        return ["linux-x86_64"]
    return []


def normalize_github_release_asset_name(asset_name: str) -> str:
    """Mirror GitHub Releases asset normalization (spaces become dots)."""
    return asset_name.strip().replace(" ", ".")


def cmd_generate_manifest(args: argparse.Namespace) -> int:
    artifacts_dir = pathlib.Path(args.artifacts_dir)
    out_path = pathlib.Path(args.output)
    tag = args.tag.strip()
    version = normalize_version(tag)
    repo = args.repo.strip()
    notes = ""
    if args.notes_file:
        nf = pathlib.Path(args.notes_file)
        if nf.is_file():
            notes = nf.read_text(encoding="utf-8").strip()

    platforms = {}
    if artifacts_dir.is_dir():
        for sig_file in sorted(artifacts_dir.glob("*.sig")):
            asset_name = sig_file.name[:-4]
            asset_path = artifacts_dir / asset_name
            if not asset_path.is_file():
                continue
            sig_text = sig_file.read_text(encoding="utf-8").strip()
            if not sig_text:
                continue
            target_keys = classify_platform_artifact(asset_name)
            if not target_keys:
                continue
            github_asset_name = normalize_github_release_asset_name(asset_name)
            encoded_name = urllib.parse.quote(github_asset_name, safe="._-~")
            download_url = f"https://github.com/{repo}/releases/download/{tag}/{encoded_name}"
            for key in target_keys:
                # Prefer NSIS -setup.exe over .msi if both are present
                if key in platforms and asset_name.lower().endswith(".msi"):
                    continue
                platforms[key] = {
                    "signature": sig_text,
                    "url": download_url,
                }

    if not platforms:
        print("[updater] No signed updater artifacts (*.sig) found; skipping latest.json generation.")
        return 0

    pub_date = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    manifest = {
        "version": version,
        "notes": notes,
        "pub_date": pub_date,
        "platforms": platforms,
    }
    out_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"[updater] Wrote {out_path} for v{version} covering platforms: {', '.join(sorted(platforms))}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Tauri v2 updater config and manifest helper")
    sub = parser.add_subparsers(dest="command", required=True)

    p_prep = sub.add_parser("prepare-config")
    p_prep.add_argument("--tauri-conf", default="ai4j-desktop/src-tauri/tauri.conf.json")

    p_gen = sub.add_parser("generate-manifest")
    p_gen.add_argument("--artifacts-dir", required=True)
    p_gen.add_argument("--tag", required=True)
    p_gen.add_argument("--repo", default="LnYo-Cly/ai4j")
    p_gen.add_argument("--notes-file", default="")
    p_gen.add_argument("--output", required=True)

    args = parser.parse_args()
    if args.command == "prepare-config":
        return cmd_prepare_config(args)
    return cmd_generate_manifest(args)


if __name__ == "__main__":
    sys.exit(main())
