#!/usr/bin/env python3
"""Synchronize AI4J Studio manifest versions from a release tag/version.

Keeps ai4j-desktop/package.json, ai4j-desktop/src-tauri/tauri.conf.json,
ai4j-tui/package.json, and packages/ai4j-cli-npm/package.json aligned with the
authoritative studio-vX.Y.Z tag during release builds.
"""

from __future__ import annotations

import argparse
import json
import re
from pathlib import Path
from typing import Optional, Sequence

SEMVER_RE = re.compile(r"^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$")

MANIFEST_PATHS = (
    "ai4j-desktop/package.json",
    "ai4j-desktop/src-tauri/tauri.conf.json",
    "ai4j-tui/package.json",
    "packages/ai4j-cli-npm/package.json",
)


def normalize_studio_version(raw: str) -> str:
    val = raw.strip()
    if val.startswith("refs/tags/"):
        val = val[len("refs/tags/"):]
    if val.startswith("studio-v"):
        val = val[len("studio-v"):]
    elif val.startswith("v"):
        val = val[1:]
    if not SEMVER_RE.match(val):
        raise ValueError(f"Invalid Studio semver version: {raw!r}")
    return val


def sync_versions(repo_root: Path, raw_version: str) -> str:
    version = normalize_studio_version(raw_version)
    updated = 0
    for rel in MANIFEST_PATHS:
        path = repo_root / rel
        if not path.exists():
            continue
        data = json.loads(path.read_text(encoding="utf-8"))
        if data.get("version") != version:
            data["version"] = version
            path.write_text(
                json.dumps(data, ensure_ascii=False, indent=2) + "\n",
                encoding="utf-8",
            )
            print(f"updated {rel} -> {version}")
        else:
            print(f"unchanged {rel} ({version})")
        updated += 1
    if updated == 0:
        raise FileNotFoundError(f"No Studio manifest files found under {repo_root}")
    return version


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Sync Studio manifest versions from tag/version")
    parser.add_argument("--repo", default=".")
    parser.add_argument("--version", required=True, help="Tag or version, e.g. studio-v0.1.2 or 0.1.2")
    args = parser.parse_args(argv)
    sync_versions(Path(args.repo).resolve(), args.version)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
