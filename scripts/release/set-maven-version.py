#!/usr/bin/env python3
"""Update project/parent versions across the entire ai4j-sdk Maven reactor.

Unlike `mvn versions:set` (which skips modules that do not inherit the root
<parent>, such as `ai4j`, `ai4j-spring-boot-starter`, and
`ai4j-flowgram-spring-boot-starter`), this script updates root `pom.xml` and
every reactor module declared in `<modules>`, preserving XML formatting and
verifying every updated POM parses cleanly with the exact target version.
"""

from __future__ import annotations

import argparse
import re
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import List, Optional, Sequence, Tuple

SEMVER_RE = re.compile(r"^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$")


def _xml_ns(root: ET.Element) -> str:
    if root.tag.startswith("{"):
        return root.tag.split("}", 1)[0] + "}"
    return ""


def _read_root_version_and_modules(root_pom: Path) -> Tuple[str, List[str]]:
    tree = ET.parse(root_pom)
    root = tree.getroot()
    ns = _xml_ns(root)
    ver_el = root.find(f"{ns}version")
    if ver_el is None or not (ver_el.text or "").strip():
        raise ValueError(f"Missing <version> in {root_pom}")
    old_version = ver_el.text.strip()
    modules: List[str] = []
    mods_el = root.find(f"{ns}modules")
    if mods_el is not None:
        for mod in mods_el.findall(f"{ns}module"):
            name = (mod.text or "").strip()
            if name:
                modules.append(name)
    return (old_version, modules)


def _effective_pom_version(pom_path: Path) -> str:
    tree = ET.parse(pom_path)
    root = tree.getroot()
    ns = _xml_ns(root)
    ver_el = root.find(f"{ns}version")
    if ver_el is not None and (ver_el.text or "").strip():
        return ver_el.text.strip()
    parent_el = root.find(f"{ns}parent")
    if parent_el is not None:
        pver = parent_el.find(f"{ns}version")
        if pver is not None and (pver.text or "").strip():
            return pver.text.strip()
    raise ValueError(f"Could not determine effective version for {pom_path}")


def set_reactor_version(repo_root: Path, raw_version: str) -> Tuple[str, str, int]:
    new_version = raw_version.strip().lstrip("v")
    if not SEMVER_RE.match(new_version):
        raise ValueError(f"Invalid Maven version: {raw_version!r}")

    root_pom = repo_root / "pom.xml"
    old_version, modules = _read_root_version_and_modules(root_pom)
    pom_paths = [root_pom] + [repo_root / m / "pom.xml" for m in modules]

    target_tag = f"<version>{old_version}</version>"
    replacement_tag = f"<version>{new_version}</version>"

    updated = 0
    for pom_path in pom_paths:
        if not pom_path.exists():
            raise FileNotFoundError(f"Declared module POM not found: {pom_path}")
        raw = pom_path.read_text(encoding="utf-8")
        if old_version != new_version:
            if target_tag not in raw:
                eff = _effective_pom_version(pom_path)
                raise ValueError(
                    f"{pom_path} has version {eff!r}, expected {old_version!r}"
                )
            updated_text = raw.replace(target_tag, replacement_tag)
            pom_path.write_text(updated_text, encoding="utf-8", newline="")
            updated += 1

        # Verify XML validity and effective version after rewrite
        eff_after = _effective_pom_version(pom_path)
        if eff_after != new_version:
            raise ValueError(
                f"Post-update verification failed for {pom_path}: got {eff_after!r}, want {new_version!r}"
            )

    return (old_version, new_version, updated)


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Set Maven reactor version across all ai4j-sdk modules")
    parser.add_argument("--repo", default=".")
    parser.add_argument("--version", required=True, help="Target version, e.g. 2.9.0")
    args = parser.parse_args(argv)

    old_v, new_v, count = set_reactor_version(Path(args.repo).resolve(), args.version)
    print(f"Updated Maven reactor version: {old_v} -> {new_v} ({count} POM files updated)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
