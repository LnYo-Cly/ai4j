#!/usr/bin/env python3
"""Deterministic release planner for ai4j-sdk's two release tracks:

- studio: AI4J Studio Desktop / TUI / CLI (tags: studio-vX.Y.Z)
- sdk:    Publishable Java Maven SDK modules (tags: vX.Y.Z)

Features:
- Path-scoped commit detection (pure GUI/TUI/docs commits never trigger SDK releases;
  pure starter/web/demo/docs commits never trigger Studio releases).
- Dynamic discovery of publishable Maven modules from root pom.xml and dynamic
  compile/runtime reactor dependency closure of `ai4j-cli` for Studio builds.
- Automatic SemVer bump classification via Conventional Commits, with optional
  LLM-assisted classification and bilingual release notes when RELEASE_AI_API_KEY
  is configured (guarded against accidental major jumps; always falls back cleanly).
- Dedicated `notes` command for tagged/explicit releases (excludes the target tag
  and newer tags when selecting the previous baseline tag).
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
MINOR_MARKER_RE = re.compile(r"\[(?:minor|milestone|release\s+minor)\]", re.IGNORECASE)
MAJOR_MARKER_RE = re.compile(r"\[(?:major|release\s+major)\]", re.IGNORECASE)
CONVENTIONAL_RE = re.compile(
    r"^(?P<type>[a-zA-Z]+)(?:\((?P<scope>[^)]+)\))?(?P<bang>!)?:\s*(?P<desc>.+)$"
)
BREAKING_BODY_RE = re.compile(r"^BREAKING[ -]CHANGE:\s*", re.MULTILINE)

# Modules excluded from Maven Central deployment in root pom.xml (<excludeArtifacts>)
NON_PUBLISHABLE_MAVEN_MODULES: Set[str] = {"ai4j-flowgram-demo"}

# Fallback closure matching `ai4j-cli`'s compile/runtime reactor dependencies
# (used only when ai4j-cli/pom.xml is absent, e.g. minimal fixture repos).
FALLBACK_STUDIO_JAVA_UPSTREAM_MODULES: Set[str] = {
    "ai4j-extension-api",
    "ai4j-a2ui",
    "ai4j",
    "ai4j-mcp",
    "ai4j-rag",
    "ai4j-sandbox",
    "ai4j-agent",
    "ai4j-testing",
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
        ["git", "-c", "core.quotePath=false", "-C", str(repo), *args],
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


def parse_semver_base(version: str) -> Optional[Tuple[int, int, int]]:
    """Parse X.Y.Z base triple even if a prerelease suffix (e.g. -rc.1) is attached."""
    m = SEMVER_RE.match(version.strip())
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


def _xml_ns(root: ET.Element) -> str:
    if root.tag.startswith("{"):
        return root.tag.split("}", 1)[0] + "}"
    return ""


def read_pom_info(repo: Path) -> Tuple[str, Set[str], Set[str]]:
    """Return (root_version, publishable_sdk_modules, all_reactor_modules)."""
    pom_path = repo / "pom.xml"
    if not pom_path.exists():
        return ("0.0.0", set(), set())
    tree = ET.parse(pom_path)
    root = tree.getroot()
    ns = _xml_ns(root)
    version_el = root.find(f"{ns}version")
    version_text = (version_el.text or "").strip() if version_el is not None else "0.0.0"
    all_modules: Set[str] = set()
    sdk_modules: Set[str] = set()
    modules_el = root.find(f"{ns}modules")
    if modules_el is not None:
        for mod in modules_el.findall(f"{ns}module"):
            name = (mod.text or "").strip()
            if name:
                all_modules.add(name)
                if name not in NON_PUBLISHABLE_MAVEN_MODULES:
                    sdk_modules.add(name)
    return (version_text, sdk_modules, all_modules)


def resolve_studio_java_modules(repo: Path, all_reactor_modules: Set[str]) -> Set[str]:
    """Resolve the transitive compile/runtime reactor dependency closure of `ai4j-cli`.

    Falls back to FALLBACK_STUDIO_JAVA_UPSTREAM_MODULES only when `ai4j-cli/pom.xml`
    is missing (e.g. minimal test fixture repos).
    """
    cli_pom = repo / "ai4j-cli" / "pom.xml"
    if not cli_pom.exists():
        return set(FALLBACK_STUDIO_JAVA_UPSTREAM_MODULES)

    # Read root groupId for accurate internal dependency matching
    root_group_id = "io.github.lnyo-cly"
    root_pom = repo / "pom.xml"
    if root_pom.exists():
        r_root = ET.parse(root_pom).getroot()
        r_ns = _xml_ns(r_root)
        gid_el = r_root.find(f"{r_ns}groupId")
        if gid_el is not None and (gid_el.text or "").strip():
            root_group_id = gid_el.text.strip()

    internal_groups = {root_group_id, "${project.groupId}", "${project.parent.groupId}"}
    closure: Set[str] = {"ai4j-cli"}
    queue: List[str] = ["ai4j-cli"]

    while queue:
        mod = queue.pop()
        pom_path = repo / mod / "pom.xml"
        if not pom_path.exists():
            continue
        root = ET.parse(pom_path).getroot()
        ns = _xml_ns(root)
        deps_el = root.find(f"{ns}dependencies")
        if deps_el is None:
            continue
        for dep in deps_el.findall(f"{ns}dependency"):
            gid = (dep.findtext(f"{ns}groupId") or "").strip()
            aid = (dep.findtext(f"{ns}artifactId") or "").strip()
            scope = (dep.findtext(f"{ns}scope") or "compile").strip().lower()
            optional = (dep.findtext(f"{ns}optional") or "false").strip().lower()
            if gid not in internal_groups:
                continue
            if aid not in all_reactor_modules:
                continue
            if scope not in ("compile", "runtime"):
                continue
            if optional == "true":
                continue
            if aid not in closure:
                closure.add(aid)
                queue.append(aid)

    return closure


def is_doc_only_path(path: str) -> bool:
    lower = path.lower()
    return lower.endswith(".md") or lower.endswith(".mdx")


def path_matches_line(
    path: str,
    line: str,
    sdk_modules: Set[str],
    studio_java_modules: Optional[Set[str]] = None,
) -> bool:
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
        java_mods = studio_java_modules if studio_java_modules is not None else FALLBACK_STUDIO_JAVA_UPSTREAM_MODULES
        return top in java_mods

    raise ValueError(f"Unsupported line: {line}")


def find_latest_tag(
    tags: Iterable[str],
    line: str,
    before_version: Optional[Tuple[int, int, int]] = None,
    exclude_tag: str = "",
) -> Tuple[str, Tuple[int, int, int]]:
    prefix = "studio-v" if line == "studio" else "v"
    best_tag = ""
    best_ver: Tuple[int, int, int] = (0, 0, 0)
    for raw in tags:
        t = raw.strip()
        if not t.startswith(prefix) or (exclude_tag and t == exclude_tag):
            continue
        ver = parse_semver(t[len(prefix):])
        if ver is None:
            continue
        if before_version is not None and ver >= before_version:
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


def classify_commits_deterministic(commits: Sequence[CommitInfo]) -> Tuple[str, bool, bool, str]:
    """Return (bump, has_explicit_major, has_explicit_minor, reason).

    Pragmatic SemVer policy:
    - `major` is strictly reserved for explicit `[major]` / `[release major]` markers
      (or manual workflow_dispatch version overrides), never triggered automatically.
    - Localized breaking changes (`!:` or `BREAKING CHANGE:`) promote to `minor` and are
      surfaced prominently under `### Breaking Changes` at the top of Release Notes.
    - Explicit `[minor]` / `[milestone]` markers also promote to `minor`.
    - All other routine releases (including ordinary `feat:` commits and intermediate slices)
      default to `patch`, unless the AI classifier certifies `is_milestone=true`.
    """
    has_explicit_major = False
    has_breaking = False
    has_explicit_minor = False
    for c in commits:
        m = CONVENTIONAL_RE.match(c.subject)
        full_text = f"{c.subject}\n{c.body}"
        if MAJOR_MARKER_RE.search(full_text):
            has_explicit_major = True
        if (m and m.group("bang")) or BREAKING_BODY_RE.search(c.body):
            has_breaking = True
            has_explicit_minor = True
        if MINOR_MARKER_RE.search(full_text):
            has_explicit_minor = True

    if has_explicit_major:
        return ("major", True, has_explicit_minor, "explicit [major] marker detected")
    if has_breaking:
        return ("minor", False, True, "localized breaking change routed to minor")
    if has_explicit_minor:
        return ("minor", False, True, "explicit [minor]/[milestone] marker detected")
    return ("patch", False, False, "patch-default policy")


# Match inline code spans (`...`) OR bare @mentions (Java annotations like @Autowired,
# @path, or scoped npm packages like @ai4j/tui) outside emails so GitHub Releases
# never interprets them as @user pings or false Contributors.
INLINE_CODE_OR_MENTION_RE = re.compile(
    r"(`[^`]+`)|(?<![\w`])(@[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_.-]+)?)"
)


def sanitize_github_mentions(text: str) -> str:
    """Wrap bare @tokens (e.g. @Autowired, @path, @ai4j/tui) in inline code backticks."""
    def _replace(match: re.Match[str]) -> str:
        if match.group(1) is not None:
            return match.group(1)
        return f"`{match.group(2)}`"

    return INLINE_CODE_OR_MENTION_RE.sub(_replace, text)


def build_deterministic_notes(
    line: str,
    version: str,
    base_tag: str,
    commits: Sequence[CommitInfo],
) -> str:
    breaking: List[str] = []
    features: List[str] = []
    improvements: List[str] = []
    fixes: List[str] = []

    for c in commits:
        short = c.sha[:8]
        m = CONVENTIONAL_RE.match(c.subject)
        is_breaking = bool((m and m.group("bang")) or BREAKING_BODY_RE.search(c.body))
        if m:
            ctype = m.group("type").lower()
            scope = m.group("scope")
            desc = sanitize_github_mentions(m.group("desc").strip())
            entry = f"- **{scope}**: {desc} (`{short}`)" if scope else f"- {desc} (`{short}`)"
            if is_breaking:
                breaking.append(entry)
            elif ctype == "feat":
                features.append(entry)
            elif ctype == "fix":
                fixes.append(entry)
            else:
                improvements.append(entry)
        else:
            subject_safe = sanitize_github_mentions(c.subject)
            entry = f"- {subject_safe} (`{short}`)"
            if is_breaking:
                breaking.append(entry)
            else:
                improvements.append(entry)

    label = f"studio-v{version}" if line == "studio" else f"v{version}"
    header = f"## {label}"
    if base_tag:
        header += f" (since `{base_tag}`)"

    sections: List[str] = [header, ""]
    if breaking:
        sections.extend(["### Breaking Changes", *breaking, ""])
    if features:
        sections.extend(["### New Features", *features, ""])
    if improvements:
        sections.extend(["### Improvements", *improvements, ""])
    if fixes:
        sections.extend(["### Bug Fixes", *fixes, ""])
    if not (breaking or features or improvements or fixes):
        sections.extend(["### Changes", "- Maintenance release", ""])

    return "\n".join(sections).strip() + "\n"


DEFAULT_AI_BASE_URL = "https://api.deepseek.com/v1"
DEFAULT_AI_MODEL = "deepseek-chat"


def resolve_ai_chat_completions_url(raw_base_url: Optional[str]) -> str:
    """Normalize RELEASE_AI_BASE_URL (including empty GitHub Actions vars) to a chat completions endpoint."""
    base = (raw_base_url or "").strip().rstrip("/") or DEFAULT_AI_BASE_URL
    if base.endswith("/chat/completions"):
        return base
    return f"{base}/chat/completions"


def maybe_classify_with_ai(
    line: str,
    current_version: str,
    commits: Sequence[CommitInfo],
    deterministic_bump: str,
    has_explicit_breaking: bool,
    diff_stat: str,
    has_explicit_minor: bool = False,
) -> Optional[Tuple[str, str, Optional[str]]]:
    """Optional OpenAI-compatible LLM milestone classifier + bilingual notes generator.

    Activated only when RELEASE_AI_API_KEY is present. Defaults to `patch` unless an
    explicit marker is present or the model certifies `is_milestone=true` for a major
    user-facing milestone. Returns (bump, reason, optional_notes_markdown) or None.
    """
    api_key = (os.environ.get("RELEASE_AI_API_KEY") or "").strip()
    if not api_key:
        return None

    endpoint_url = resolve_ai_chat_completions_url(os.environ.get("RELEASE_AI_BASE_URL"))
    model = (os.environ.get("RELEASE_AI_MODEL") or "").strip() or DEFAULT_AI_MODEL
    timeout_raw = (os.environ.get("RELEASE_AI_TIMEOUT_SECONDS") or "").strip()
    timeout_s = float(timeout_raw) if timeout_raw else 25.0

    commit_lines = [
        f"- {c.sha[:8]} {c.subject}" + (f" | {c.body[:160]}" if c.body else "")
        for c in commits[:60]
    ]
    prompt = (
        "You are a conservative release manager for the ai4j-sdk project.\n"
        f"Release track: {line}\n"
        f"Current version: {current_version}\n"
        f"Commits since last release:\n{chr(10).join(commit_lines)}\n\n"
        f"Diff stat:\n{diff_stat[:2500]}\n\n"
        "Respond with strict JSON only (no markdown fences) containing:\n"
        '{\n'
        '  "bump": "patch" | "minor",\n'
        '  "is_milestone": true | false,\n'
        '  "reason": "one-line explanation",\n'
        '  "en": {"breaking": ["..."], "features": ["..."], "improvements": ["..."], "fixes": ["..."]},\n'
        '  "zh": {"breaking": ["..."], "features": ["..."], "improvements": ["..."], "fixes": ["..."]}\n'
        '}\n'
        "Version bump rules (STRICT — Pragmatic SemVer, default to 'patch'):\n"
        "- NEVER propose 'major' (major bumps are strictly manual via explicit [major] markers).\n"
        "- Default to 'patch' with is_milestone=false for 90%+ of releases: bug fixes, refactors, "
        "internal tweaks, UI polish, single new commands/settings/widgets, helper APIs, incremental "
        "slices (e.g. Slice 1/2, Part 1/2), and ordinary feat(...) commits.\n"
        "- Set is_milestone=true and bump='minor' ONLY when this release ships a truly major, "
        "complete user-facing milestone (e.g. launching a major new subsystem, protocol, or flagship "
        "end-to-end capability — NOT a routine feature PR or intermediate slice) OR contains a "
        "localized breaking API change (`!:` / `BREAKING CHANGE:`).\n"
        "- Put any breaking API/behavior changes into the 'breaking' array (empty list if none).\n"
        "- Keep bullet points concise, accurate, and grounded strictly in the listed commits. "
        "Wrap annotations or scoped package names (e.g. `@Autowired`, `@ai4j/tui`) in backticks."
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
        endpoint_url,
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
        if content.startswith("```"):
            content = re.sub(r"^```(?:json)?\s*", "", content)
            content = re.sub(r"\s*```$", "", content)
        parsed = json.loads(content)
    except (urllib.error.URLError, TimeoutError, KeyError, IndexError, ValueError, json.JSONDecodeError) as exc:
        # Never echo raw exception strings (which may include private relay URLs/hosts) into public logs.
        if isinstance(exc, urllib.error.HTTPError):
            detail = f"HTTP {exc.code}"
        else:
            detail = type(exc).__name__
        print(f"::warning::RELEASE_AI classification failed ({detail}); falling back to Conventional Commits", file=sys.stderr)
        return None

    ai_bump = str(parsed.get("bump", "")).strip().lower()
    if ai_bump not in ("patch", "minor", "major"):
        print(f"::warning::RELEASE_AI returned invalid bump '{ai_bump}'; falling back", file=sys.stderr)
        return None

    is_milestone = parsed.get("is_milestone") is True

    # Safety guardrails:
    # 1. Never downgrade an explicit breaking/[major] change.
    # 2. Never allow AI to invent a major bump without an explicit breaking marker.
    # 3. Never downgrade an explicit [minor]/[milestone] marker.
    # 4. Require explicit is_milestone=true for AI-driven minor promotion (otherwise clamp to patch).
    if has_explicit_breaking:
        ai_bump = "major"
    else:
        if ai_bump == "major":
            ai_bump = "minor" if (has_explicit_minor or is_milestone) else "patch"
        if has_explicit_minor and ai_bump == "patch":
            ai_bump = "minor"
        elif ai_bump == "minor" and not (has_explicit_minor or is_milestone):
            ai_bump = "patch"

    reason = f"ai: {str(parsed.get('reason', 'classified')).strip()}"
    notes = _render_bilingual_ai_notes(parsed)
    return (ai_bump, reason, notes)


def _render_bilingual_ai_notes(parsed: Dict[str, object]) -> Optional[str]:
    en = parsed.get("en")
    zh = parsed.get("zh")
    if not isinstance(en, dict):
        return None

    def render_section(obj: Dict[str, object], titles: Tuple[str, str, str, str]) -> List[str]:
        out: List[str] = []
        for key, heading in zip(("breaking", "features", "improvements", "fixes"), titles):
            items = obj.get(key)
            if isinstance(items, list):
                cleaned = [
                    sanitize_github_mentions(str(x).strip().lstrip("- ").strip())
                    for x in items
                    if str(x).strip()
                ]
                if cleaned:
                    out.append(f"### {heading}")
                    out.extend(f"- {item}" for item in cleaned)
                    out.append("")
        return out

    en_lines = render_section(en, ("Breaking Changes", "New Features", "Improvements", "Bug Fixes"))
    if not en_lines:
        return None

    lines = list(en_lines)
    if isinstance(zh, dict):
        zh_lines = render_section(zh, ("破坏性变更", "新功能", "改进", "错误修复"))
        if zh_lines:
            lines.append("<!-- lang:zh -->")
            lines.extend(zh_lines)

    return "\n".join(lines).strip() + "\n"


def _collect_qualifying_commits(
    repo: Path,
    line: str,
    base_sha: str,
    head_sha: str,
    sdk_modules: Set[str],
    studio_java_modules: Set[str],
) -> Tuple[List[CommitInfo], List[CommitInfo]]:
    rev_range = f"{base_sha}..{head_sha}" if base_sha else head_sha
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
        if any(path_matches_line(f, line, sdk_modules, studio_java_modules) for f in c.files):
            qualifying.append(c)
            if not SKIP_MARKER_RE.search(f"{c.subject}\n{c.body}"):
                non_skipped.append(c)
    return (qualifying, non_skipped)


def generate_notes_for_tag(
    repo: Path,
    line: str,
    target_tag: str,
    head_ref: str = "HEAD",
) -> str:
    """Generate categorized release notes for a specific target tag (even if already tagged on HEAD)."""
    prefix = "studio-v" if line == "studio" else "v"
    clean_tag = target_tag.strip()
    if clean_tag.startswith("refs/tags/"):
        clean_tag = clean_tag[len("refs/tags/"):]
    if clean_tag.startswith(prefix):
        version = clean_tag[len(prefix):]
    else:
        version = clean_tag.lstrip("v")
        clean_tag = f"{prefix}{version}"

    target_ver = parse_semver_base(version)
    if target_ver is None:
        raise ValueError(f"Invalid target tag/version for {line}: {target_tag!r}")

    _, sdk_modules, all_reactor_modules = read_pom_info(repo)
    studio_java_modules = resolve_studio_java_modules(repo, all_reactor_modules)
    head_sha = run_git(repo, ["rev-parse", head_ref]).strip()
    all_tags = [t.strip() for t in run_git(repo, ["tag", "--list"]).splitlines() if t.strip()]

    # Find highest previous tag strictly below target_ver (ignoring target_tag itself)
    prev_tag, prev_ver = find_latest_tag(
        all_tags,
        line,
        before_version=target_ver,
        exclude_tag=clean_tag,
    )
    base_sha = run_git(repo, ["merge-base", prev_tag, head_sha]).strip() if prev_tag else ""
    qualifying, non_skipped = _collect_qualifying_commits(
        repo, line, base_sha, head_sha, sdk_modules, studio_java_modules
    )
    active = non_skipped if non_skipped else qualifying

    det_bump, has_breaking, has_explicit_minor, _ = classify_commits_deterministic(active)
    diff_stat = run_git(repo, ["diff", "--stat", base_sha, head_sha]) if base_sha else ""
    ai_result = maybe_classify_with_ai(
        line=line,
        current_version=format_semver(prev_ver),
        commits=active,
        deterministic_bump=det_bump,
        has_explicit_breaking=has_breaking,
        diff_stat=diff_stat,
        has_explicit_minor=has_explicit_minor,
    )
    if ai_result is not None and ai_result[2]:
        header = f"## {clean_tag}" + (f" (since `{prev_tag}`)" if prev_tag else "")
        return f"{header}\n\n{ai_result[2]}"
    return build_deterministic_notes(line, version, prev_tag, active)


def plan_release(
    repo: Path,
    line: str,
    head_ref: str = "HEAD",
    override_version: str = "",
    force: bool = False,
) -> ReleasePlan:
    prefix = "studio-v" if line == "studio" else "v"
    pom_version_raw, sdk_modules, all_reactor_modules = read_pom_info(repo)
    studio_java_modules = resolve_studio_java_modules(repo, all_reactor_modules)
    head_sha = run_git(repo, ["rev-parse", head_ref]).strip()
    all_tags = [t.strip() for t in run_git(repo, ["tag", "--list"]).splitlines() if t.strip()]
    base_tag, base_ver = find_latest_tag(all_tags, line)

    if base_tag:
        base_sha = run_git(repo, ["merge-base", base_tag, head_sha]).strip()
    else:
        base_sha = ""

    head_msg = run_git(repo, ["show", "-s", "--format=%B", head_sha])
    head_has_skip = bool(SKIP_MARKER_RE.search(head_msg))

    qualifying, non_skipped = _collect_qualifying_commits(
        repo, line, base_sha, head_sha, sdk_modules, studio_java_modules
    )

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
    net_matches = [f for f in net_files if path_matches_line(f, line, sdk_modules, studio_java_modules)]

    override = override_version.strip()
    if override.startswith("studio-v"):
        override = override[len("studio-v"):]
    elif override.startswith("v"):
        override = override[1:]

    if override:
        if not SEMVER_RE.match(override):
            raise ValueError(f"Invalid override version: {override_version!r}")
        candidate_tag = f"{prefix}{override}"
        if candidate_tag in set(all_tags):
            raise ValueError(f"Tag {candidate_tag} already exists")
        notes = generate_notes_for_tag(repo, line, candidate_tag, head_ref=head_sha)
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
    det_bump, has_breaking, has_explicit_minor, det_reason = classify_commits_deterministic(active_commits)
    diff_stat = run_git(repo, ["diff", "--stat", base_sha, head_sha]) if base_sha else ""

    ai_result = maybe_classify_with_ai(
        line=line,
        current_version=format_semver(base_ver),
        commits=active_commits,
        deterministic_bump=det_bump,
        has_explicit_breaking=has_breaking,
        diff_stat=diff_stat,
        has_explicit_minor=has_explicit_minor,
    )
    if ai_result is not None:
        bump, bump_source, ai_notes = ai_result
    else:
        bump, bump_source, ai_notes = det_bump, det_reason, None

    if not base_tag:
        if line == "sdk":
            pom_base = parse_semver(pom_version_raw.replace("-SNAPSHOT", "")) or (0, 1, 0)
            next_ver_tuple = pom_base
        else:
            next_ver_tuple = (0, 1, 0)
    else:
        next_ver_tuple = apply_bump(base_ver, bump)
        if line == "sdk":
            pom_base = parse_semver(pom_version_raw.replace("-SNAPSHOT", ""))
            if pom_base is not None and pom_base > next_ver_tuple:
                next_ver_tuple = pom_base
                bump_source = f"{bump_source} (honored higher pom.xml baseline {format_semver(pom_base)})"

    next_ver = format_semver(next_ver_tuple)
    tag = f"{prefix}{next_ver}"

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

    p_notes = sub.add_parser("notes", help="Generate release notes for an explicit or already-created tag")
    p_notes.add_argument("--line", choices=("studio", "sdk"), required=True)
    p_notes.add_argument("--tag", required=True, help="Target tag, e.g. v2.8.2 or studio-v0.2.0")
    p_notes.add_argument("--repo", default=".")
    p_notes.add_argument("--head", default="HEAD")
    p_notes.add_argument("--notes-out", default="")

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

    if args.cmd == "notes":
        md = generate_notes_for_tag(
            repo=Path(args.repo).resolve(),
            line=args.line,
            target_tag=args.tag,
            head_ref=args.head,
        )
        if args.notes_out:
            notes_path = Path(args.notes_out)
            notes_path.parent.mkdir(parents=True, exist_ok=True)
            notes_path.write_text(md, encoding="utf-8")
        else:
            print(md, end="")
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
