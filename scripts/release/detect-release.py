#!/usr/bin/env python3
"""Deterministic release planner for ai4j-sdk's two release tracks:

- studio: AI4J Studio Desktop / TUI / CLI (tags: studio-vX.Y.Z)
- sdk:    Publishable Java Maven SDK modules (tags: vX.Y.Z)

Features:
- Path-scoped commit detection (pure GUI/TUI/docs commits never trigger SDK releases;
  pure starter/web/demo/docs commits never trigger Studio releases).
- Dynamic discovery of publishable Maven modules from root pom.xml.
- Automatic SemVer bump classification via Conventional Commits, with optional
  LLM-assisted classification and bilingual release notes when RELEASE_AI_API_KEY
  is configured (guarded against accidental major jumps; always falls back cleanly).
- [skip release] / [release skip] opt-out support.
- Semantic version comparison helper (`is-newest`) to prevent out-of-order Latest overwrites.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, Iterable, List, Optional, Sequence, Set, Tuple

SEMVER_RE = re.compile(r"^(\d+)\.(\d+)\.(\d+)(?:-[0-9A-Za-z.-]+)?$")
SKIP_MARKER_RE = re.compile(r"\[(?:skip\s+release|release\s+skip)\]", re.IGNORECASE)
CONVENTIONAL_RE = re.compile(
    r"^(?P<type>[a-zA-Z]+)(?:\((?P<scope>[^)]+)\))?(?P<bang>!)?:\s*(?P<desc>.+)$"
)
BREAKING_BODY_RE = re.compile(r"^BREAKING[ -]CHANGE:\s*", re.MULTILINE)

# Modules excluded from Maven Central deployment in root pom.xml (<excludeArtifacts>)
NON_PUBLISHABLE_MAVEN_MODULES: Set[str] = {"ai4j-flowgram-demo"}

# Java modules compiled into ai4j-cli.jar (`mvn -pl ai4j-cli -am`)
STUDIO_JAVA_UPSTREAM_MODULES: Set[str] = {
    "ai4j-extension-api",
    "ai4j-a2ui",
    "ai4j-plugin-ask-user",
    "ai4j",
    "ai4j-mcp",
    "ai4j-rag",
    "ai4j-sandbox",
    "ai4j-agent",
    "ai4j-a2a",
    "ai4j-harness",
    "ai4j-ambient",
    "ai4j-plugin-channel",
    "ai4j-coding",
    "ai4j-cli",
}

STUDIO_SURFACE_PREFIXES: Tuple[str, ...] = (
    "ai4j-desktop/",
    "ai4j-tui/",
    "packages/ai4j-cli-npm/",
)

STUDIO_SCRIPT_FILES: Set[str] = {
    "scripts/build-jlink-jre.sh",
    "scripts/build-jlink-jre.ps1",
    "scripts/install.sh",
    "scripts/install.ps1",
}


@dataclass(frozen=True)
class CommitInfo:
    sha: str
    subject: str
    body: str
    files: Tuple[str, ...]


@dataclass(frozen=True)
class ReleasePlan:
    line: str
    should_release: bool
    reason: str
    base_tag: str
    base_sha: str
    head_sha: str
    current_version: str
    next_version: str
    tag: str
    bump: str
    bump_source: str
    qualifying_commits: Tuple[CommitInfo, ...]
    notes_markdown: str


def run_git(repo: Path, args: Sequence[str], check: bool = True) -> str:
    proc = subprocess.run(
        ["git", "-C", str(repo), *args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if check and proc.returncode != 0:
        raise RuntimeError(f"git {' '.join(args)} failed: {proc.stderr.strip()}")
    return proc.stdout


def parse_semver(version: str) -> Optional[Tuple[int, int, int]]:
    m = re.match(r"^(\d+)\.(\d+)\.(\d+)$", version.strip())
    if not m:
        return None
    return (int(m.group(1)), int(m.group(2)), int(m.group(3)))


def format_semver(parts: Tuple[int, int, int]) -> str:
    return f"{parts[0]}.{parts[1]}.{parts[2]}"


def apply_bump(current: Tuple[int, int, int], bump: str) -> Tuple[int, int, int]:
    major, minor, patch = current
    if bump == "major":
        # SemVer 0.x rule: never auto-promote 0.x to 1.0.0; bump minor instead.
        if major == 0:
            return (0, minor + 1, 0)
        return (major + 1, 0, 0)
    if bump == "minor":
        return (major, minor + 1, 0)
    return (major, minor, patch + 1)


def read_pom_info(repo: Path) -> Tuple[str, Set[str]]:
    pom_path = repo / "pom.xml"
    if not pom_path.exists():
        return ("0.0.0", set())
    tree = ET.parse(pom_path)
    root = tree.getroot()
    ns = ""
    if root.tag.startswith("{"):
        ns = root.tag.split("}", 1)[0] + "}"
    version_el = root.find(f"{ns}version")
    version_text = (version_el.text or "").strip() if version_el is not None else "0.0.0"
    modules: Set[str] = set()
    modules_el = root.find(f"{ns}modules")
    if modules_el is not None:
        for mod in modules_el.findall(f"{ns}module"):
            name = (mod.text or "").strip()
            if name and name not in NON_PUBLISHABLE_MAVEN_MODULES:
                modules.add(name)
    return (version_text, modules)


def is_doc_only_path(path: str) -> bool:
    lower = path.lower()
    return lower.endswith(".md") or lower.endswith(".mdx")


def path_matches_line(path: str, line: str, sdk_modules: Set[str]) -> bool:
    norm = path.replace("\\", "/").lstrip("./")
    if not norm or is_doc_only_path(norm):
        return False

    if line == "sdk":
        if norm == "pom.xml":
            return True
        top = norm.split("/", 1)[0]
        return top in sdk_modules

    if line == "studio":
        if norm == "pom.xml" or norm in STUDIO_SCRIPT_FILES:
            return True
        if any(norm.startswith(prefix) for prefix in STUDIO_SURFACE_PREFIXES):
            return True
        top = norm.split("/", 1)[0]
        return top in STUDIO_JAVA_UPSTREAM_MODULES

    raise ValueError(f"Unsupported line: {line}")


def find_latest_tag(tags: Iterable[str], line: str) -> Tuple[str, Tuple[int, int, int]]:
    prefix = "studio-v" if line == "studio" else "v"
    best_tag = ""
    best_ver: Tuple[int, int, int] = (0, 0, 0)
    for raw in tags:
        t = raw.strip()
        if not t.startswith(prefix):
            continue
        ver = parse_semver(t[len(prefix):])
        if ver is None:
            continue
        if not best_tag or ver > best_ver:
            best_tag = t
            best_ver = ver
    return (best_tag, best_ver)


def parse_git_log_with_files(raw: str) -> List[CommitInfo]:
    commits: List[CommitInfo] = []
    record_sep = "\x1e"
    field_sep = "\x1f"
    for chunk in raw.split(record_sep):
        chunk = chunk.strip()
        if not chunk:
            continue
        parts = chunk.split(field_sep)
        if len(parts) < 3:
            continue
        sha = parts[0].strip()
        subject = parts[1].strip()
        rest = parts[2]
        # Body and file list are separated by a second field_sep if present.
        if len(parts) >= 4:
            body = parts[2].strip()
            file_block = parts[3]
        else:
            body = ""
            file_block = rest
        files = tuple(
            line.strip()
            for line in file_block.splitlines()
            if line.strip()
        )
        commits.append(CommitInfo(sha=sha, subject=subject, body=body, files=files))
    return commits


def classify_commits_deterministic(commits: Sequence[CommitInfo]) -> Tuple[str, bool, str]:
    """Return (bump, has_explicit_breaking, reason)."""
    has_breaking = False
    has_feat = False
    for c in commits:
        m = CONVENTIONAL_RE.match(c.subject)
        if (m and m.group("bang")) or BREAKING_BODY_RE.search(c.body):
            has_breaking = True
        if m and m.group("type").lower() == "feat":
            has_feat = True

    if has_breaking:
        return ("major", True, "conventional-commits: breaking change detected")
    if has_feat:
        return ("minor", False, "conventional-commits: feature commit(s) detected")
    return ("patch", False, "conventional-commits: fix/maintenance commit(s) only")


def build_deterministic_notes(
    line: str,
    version: str,
    base_tag: str,
    commits: Sequence[CommitInfo],
) -> str:
    features: List[str] = []
    improvements: List[str] = []
    fixes: List[str] = []

    for c in commits:
        short = c.sha[:8]
        m = CONVENTIONAL_RE.match(c.subject)
        if m:
            ctype = m.group("type").lower()
            scope = m.group("scope")
            desc = m.group("desc").strip()
            entry = f"- **{scope}**: {desc} (`{short}`)" if scope else f"- {desc} (`{short}`)"
            if ctype == "feat":
                features.append(entry)
            elif ctype == "fix":
                fixes.append(entry)
            else:
                improvements.append(entry)
        else:
            improvements.append(f"- {c.subject} (`{short}`)")

    label = f"studio-v{version}" if line == "studio" else f"v{version}"
    header = f"## {label}"
    if base_tag:
        header += f" (since `{base_tag}`)"

    sections: List[str] = [header, ""]
    if features:
        sections.extend(["### New Features", *features, ""])
    if improvements:
        sections.extend(["### Improvements", *improvements, ""])
    if fixes:
        sections.extend(["### Bug Fixes", *fixes, ""])
    if not (features or improvements or fixes):
        sections.extend(["### Changes", "- Maintenance release", ""])

    return "\n".join(sections).strip() + "\n"


def maybe_classify_with_ai(
    line: str,
    current_version: str,
    commits: Sequence[CommitInfo],
    deterministic_bump: str,
    has_explicit_breaking: bool,
    diff_stat: str,
) -> Optional[Tuple[str, str, Optional[str]]]:
    """Optional OpenAI-compatible LLM classifier + bilingual notes generator.

    Activated only when RELEASE_AI_API_KEY is present. Returns
    (bump, reason, optional_notes_markdown) or None on fallback.
    """
    api_key = os.environ.get("RELEASE_AI_API_KEY", "").strip()
    if not api_key:
        return None

    base_url = os.environ.get("RELEASE_AI_BASE_URL", "https://api.deepseek.com/v1").rstrip("/")
    model = os.environ.get("RELEASE_AI_MODEL", "deepseek-chat").strip() or "deepseek-chat"
    timeout_s = float(os.environ.get("RELEASE_AI_TIMEOUT_SECONDS", "25"))

    commit_lines = [
        f"- {c.sha[:8]} {c.subject}" + (f" | {c.body[:160]}" if c.body else "")
        for c in commits[:60]
    ]
    prompt = (
        "You are a release manager for the ai4j-sdk project.\n"
        f"Release track: {line}\n"
        f"Current version: {current_version}\n"
        f"Commits since last release:\n{chr(10).join(commit_lines)}\n\n"
        f"Diff stat:\n{diff_stat[:2500]}\n\n"
        "Respond with strict JSON only (no markdown fences) containing:\n"
        '{\n'
        '  "bump": "patch" | "minor" | "major",\n'
        '  "reason": "one-line explanation",\n'
        '  "en": {"features": ["..."], "improvements": ["..."], "fixes": ["..."]},\n'
        '  "zh": {"features": ["..."], "improvements": ["..."], "fixes": ["..."]}\n'
        '}\n'
        "Rules:\n"
        "- Use 'patch' for bug fixes, refactors, internal tweaks, small UI polish.\n"
        "- Use 'minor' for meaningful new user-facing capabilities, new modules/APIs/commands.\n"
        "- Only use 'major' if commits contain an explicit breaking API change.\n"
        "- Keep bullet points concise, accurate, and grounded strictly in the listed commits."
    )

    payload = json.dumps(
        {
            "model": model,
            "temperature": 0.1,
            "messages": [
                {"role": "system", "content": "Return valid JSON only."},
                {"role": "user", "content": prompt},
            ],
        }
    ).encode("utf-8")

    req = urllib.request.Request(
        f"{base_url}/chat/completions",
        data=payload,
        headers={
            "Authorization": f"Bearer {api_key}",
            "Content-Type": "application/json",
            "User-Agent": "ai4j-release-planner/1.0",
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout_s) as resp:
            data = json.loads(resp.read().decode("utf-8", errors="replace"))
        content = data["choices"][0]["message"]["content"].strip()
        # Strip optional markdown code fences if model ignored instruction
        if content.startswith("```"):
            content = re.sub(r"^```(?:json)?\s*", "", content)
            content = re.sub(r"\s*```$", "", content)
        parsed = json.loads(content)
    except (urllib.error.URLError, TimeoutError, KeyError, IndexError, ValueError, json.JSONDecodeError) as exc:
        print(f"::warning::RELEASE_AI classification failed ({exc}); falling back to Conventional Commits", file=sys.stderr)
        return None

    ai_bump = str(parsed.get("bump", "")).strip().lower()
    if ai_bump not in ("patch", "minor", "major"):
        print(f"::warning::RELEASE_AI returned invalid bump '{ai_bump}'; falling back", file=sys.stderr)
        return None

    # Safety guardrails:
    # 1. Never downgrade an explicit breaking change.
    # 2. Never allow AI to invent a major bump without an explicit breaking marker.
    if has_explicit_breaking:
        ai_bump = "major"
    elif ai_bump == "major":
        ai_bump = "minor" if deterministic_bump == "minor" else "patch"

    reason = f"ai({model}): {str(parsed.get('reason', 'classified')).strip()}"
    notes = _render_bilingual_ai_notes(parsed)
    return (ai_bump, reason, notes)


def _render_bilingual_ai_notes(parsed: Dict[str, object]) -> Optional[str]:
    en = parsed.get("en")
    zh = parsed.get("zh")
    if not isinstance(en, dict):
        return None

    def render_section(obj: Dict[str, object], titles: Tuple[str, str, str]) -> List[str]:
        out: List[str] = []
        for key, heading in zip(("features", "improvements", "fixes"), titles):
            items = obj.get(key)
            if isinstance(items, list):
                cleaned = [str(x).strip().lstrip("- ").strip() for x in items if str(x).strip()]
                if cleaned:
                    out.append(f"### {heading}")
                    out.extend(f"- {item}" for item in cleaned)
                    out.append("")
        return out

    en_lines = render_section(en, ("New Features", "Improvements", "Bug Fixes"))
    if not en_lines:
        return None

    lines = list(en_lines)
    if isinstance(zh, dict):
        zh_lines = render_section(zh, ("新功能", "改进", "错误修复"))
        if zh_lines:
            lines.append("<!-- lang:zh -->")
            lines.extend(zh_lines)

    return "\n".join(lines).strip() + "\n"


def plan_release(
    repo: Path,
    line: str,
    head_ref: str = "HEAD",
    override_version: str = "",
    force: bool = False,
) -> ReleasePlan:
    prefix = "studio-v" if line == "studio" else "v"
    pom_version_raw, sdk_modules = read_pom_info(repo)
    head_sha = run_git(repo, ["rev-parse", head_ref]).strip()
    all_tags = [t.strip() for t in run_git(repo, ["tag", "--list"]).splitlines() if t.strip()]
    base_tag, base_ver = find_latest_tag(all_tags, line)

    if base_tag:
        base_sha = run_git(repo, ["merge-base", base_tag, head_sha]).strip()
        rev_range = f"{base_sha}..{head_sha}"
    else:
        base_sha = ""
        rev_range = head_sha

    # Check top-level merge commit skip marker on head
    head_msg = run_git(repo, ["show", "-s", "--format=%B", head_sha])
    head_has_skip = bool(SKIP_MARKER_RE.search(head_msg))

    raw_log = run_git(
        repo,
        [
            "log",
            "--no-merges",
            "--name-only",
            "--pretty=format:%x1e%H%x1f%s%x1f%b%x1f",
            rev_range,
        ],
    )
    commits = parse_git_log_with_files(raw_log)

    qualifying: List[CommitInfo] = []
    non_skipped: List[CommitInfo] = []
    for c in commits:
        if any(path_matches_line(f, line, sdk_modules) for f in c.files):
            qualifying.append(c)
            if not SKIP_MARKER_RE.search(f"{c.subject}\n{c.body}"):
                non_skipped.append(c)

    # Also inspect net diff in case a commit touched files via merge-only conflict resolution
    if base_sha:
        net_files = [
            f.strip()
            for f in run_git(repo, ["diff", "--name-only", base_sha, head_sha]).splitlines()
            if f.strip()
        ]
    else:
        net_files = [
            f.strip()
            for f in run_git(repo, ["ls-tree", "-r", "--name-only", head_sha]).splitlines()
            if f.strip()
        ]
    net_matches = [f for f in net_files if path_matches_line(f, line, sdk_modules)]

    override = override_version.strip().lstrip("v")
    if override.startswith("studio-v"):
        override = override[len("studio-v"):]

    if override:
        if not SEMVER_RE.match(override):
            raise ValueError(f"Invalid override version: {override_version!r}")
        candidate_tag = f"{prefix}{override}"
        if candidate_tag in set(all_tags):
            raise ValueError(f"Tag {candidate_tag} already exists")
        notes = build_deterministic_notes(line, override, base_tag, qualifying)
        return ReleasePlan(
            line=line,
            should_release=True,
            reason="manual_override_version",
            base_tag=base_tag,
            base_sha=base_sha,
            head_sha=head_sha,
            current_version=format_semver(base_ver),
            next_version=override,
            tag=candidate_tag,
            bump="override",
            bump_source="manual",
            qualifying_commits=tuple(qualifying),
            notes_markdown=notes,
        )

    if not force:
        if not net_matches:
            return ReleasePlan(
                line=line,
                should_release=False,
                reason="no_matching_changes",
                base_tag=base_tag,
                base_sha=base_sha,
                head_sha=head_sha,
                current_version=format_semver(base_ver),
                next_version="",
                tag="",
                bump="none",
                bump_source="none",
                qualifying_commits=(),
                notes_markdown="",
            )
        if head_has_skip and not non_skipped:
            return ReleasePlan(
                line=line,
                should_release=False,
                reason="skip_release_marker",
                base_tag=base_tag,
                base_sha=base_sha,
                head_sha=head_sha,
                current_version=format_semver(base_ver),
                next_version="",
                tag="",
                bump="none",
                bump_source="none",
                qualifying_commits=tuple(qualifying),
                notes_markdown="",
            )
        if qualifying and not non_skipped:
            return ReleasePlan(
                line=line,
                should_release=False,
                reason="skip_release_marker",
                base_tag=base_tag,
                base_sha=base_sha,
                head_sha=head_sha,
                current_version=format_semver(base_ver),
                next_version="",
                tag="",
                bump="none",
                bump_source="none",
                qualifying_commits=tuple(qualifying),
                notes_markdown="",
            )

    active_commits = non_skipped if non_skipped else qualifying
    det_bump, has_breaking, det_reason = classify_commits_deterministic(active_commits)
    diff_stat = run_git(repo, ["diff", "--stat", base_sha, head_sha]) if base_sha else ""

    ai_result = maybe_classify_with_ai(
        line=line,
        current_version=format_semver(base_ver),
        commits=active_commits,
        deterministic_bump=det_bump,
        has_explicit_breaking=has_breaking,
        diff_stat=diff_stat,
    )
    if ai_result is not None:
        bump, bump_source, ai_notes = ai_result
    else:
        bump, bump_source, ai_notes = det_bump, det_reason, None

    if not base_tag:
        # Bootstrap fallback if no tag exists yet
        if line == "sdk":
            pom_base = parse_semver(pom_version_raw.replace("-SNAPSHOT", "")) or (0, 1, 0)
            next_ver_tuple = pom_base
        else:
            next_ver_tuple = (0, 1, 0)
    else:
        next_ver_tuple = apply_bump(base_ver, bump)
        # If developer explicitly pre-bumped pom.xml higher (e.g. 3.0.0-SNAPSHOT), honor it for SDK.
        if line == "sdk":
            pom_base = parse_semver(pom_version_raw.replace("-SNAPSHOT", ""))
            if pom_base is not None and pom_base > next_ver_tuple:
                next_ver_tuple = pom_base
                bump_source = f"{bump_source} (honored higher pom.xml baseline {format_semver(pom_base)})"

    next_ver = format_semver(next_ver_tuple)
    tag = f"{prefix}{next_ver}"

    # Ensure unique tag even if a pre-existing tag collides
    tag_set = set(all_tags)
    while tag in tag_set:
        next_ver_tuple = (next_ver_tuple[0], next_ver_tuple[1], next_ver_tuple[2] + 1)
        next_ver = format_semver(next_ver_tuple)
        tag = f"{prefix}{next_ver}"

    if ai_notes:
        header = f"## {tag}" + (f" (since `{base_tag}`)" if base_tag else "")
        notes = f"{header}\n\n{ai_notes}"
    else:
        notes = build_deterministic_notes(line, next_ver, base_tag, active_commits)

    return ReleasePlan(
        line=line,
        should_release=True,
        reason="qualifying_changes" if not force else "forced_release",
        base_tag=base_tag,
        base_sha=base_sha,
        head_sha=head_sha,
        current_version=format_semver(base_ver),
        next_version=next_ver,
        tag=tag,
        bump=bump,
        bump_source=bump_source,
        qualifying_commits=tuple(active_commits),
        notes_markdown=notes,
    )


def is_newest_tag(prefix: str, candidate_tag: str, existing_tags: Iterable[str]) -> bool:
    if not candidate_tag.startswith(prefix):
        return False
    cand_ver = parse_semver(candidate_tag[len(prefix):])
    if cand_ver is None:
        return False
    for raw in existing_tags:
        t = raw.strip()
        if not t.startswith(prefix):
            continue
        ver = parse_semver(t[len(prefix):])
        if ver is not None and ver > cand_ver:
            return False
    return True


def write_github_outputs(path: Path, values: Dict[str, str]) -> None:
    with path.open("a", encoding="utf-8") as fh:
        for k, v in values.items():
            clean_v = v.replace("\r", " ").replace("\n", " ")
            fh.write(f"{k}={clean_v}\n")


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="ai4j-sdk dual-track release planner")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_plan = sub.add_parser("plan", help="Compute whether a release is needed and its next version")
    p_plan.add_argument("--line", choices=("studio", "sdk"), required=True)
    p_plan.add_argument("--repo", default=".")
    p_plan.add_argument("--head", default="HEAD")
    p_plan.add_argument("--override-version", default="")
    p_plan.add_argument("--force", action="store_true")
    p_plan.add_argument("--notes-out", default="")
    p_plan.add_argument("--github-output", default="")
    p_plan.add_argument("--json", action="store_true")

    p_newest = sub.add_parser("is-newest", help="Check if candidate tag is highest semver for prefix")
    p_newest.add_argument("--prefix", required=True, help="Tag prefix, e.g. 'v' or 'studio-v'")
    p_newest.add_argument("--tag", required=True)
    p_newest.add_argument("--existing-tags", default="", help="Comma or newline separated existing tags; reads stdin if '-'")

    args = parser.parse_args(argv)

    if args.cmd == "is-newest":
        raw = sys.stdin.read() if args.existing_tags == "-" else args.existing_tags
        existing = [x.strip() for x in re.split(r"[\r\n,]+", raw) if x.strip()]
        result = is_newest_tag(args.prefix, args.tag, existing)
        print("true" if result else "false")
        return 0

    plan = plan_release(
        repo=Path(args.repo).resolve(),
        line=args.line,
        head_ref=args.head,
        override_version=args.override_version,
        force=args.force,
    )

    if args.notes_out and plan.notes_markdown:
        notes_path = Path(args.notes_out)
        notes_path.parent.mkdir(parents=True, exist_ok=True)
        notes_path.write_text(plan.notes_markdown, encoding="utf-8")

    outputs = {
        "should_release": "true" if plan.should_release else "false",
        "reason": plan.reason,
        "base_tag": plan.base_tag,
        "base_sha": plan.base_sha,
        "head_sha": plan.head_sha,
        "current_version": plan.current_version,
        "version": plan.next_version,
        "tag": plan.tag,
        "bump": plan.bump,
        "bump_source": plan.bump_source,
        "commit_count": str(len(plan.qualifying_commits)),
    }

    if args.github_output:
        write_github_outputs(Path(args.github_output), outputs)

    if args.json:
        print(json.dumps({**outputs, "notes_markdown": plan.notes_markdown}, ensure_ascii=False, indent=2))
    else:
        for k, v in outputs.items():
            print(f"{k}={v}")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
