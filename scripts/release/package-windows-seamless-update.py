#!/usr/bin/env python3
"""
Package a signed-ready Windows seamless update archive (`*-update.tar.gz`) for AI4J Studio.

Includes the built `ai4j-studio.exe`, optional companion top-level DLLs, and the full
`runtime/` directory while preserving exact integer UTC mtimes (so even-second UTC
timestamps aligned by `scripts/build-jlink-jre.ps1` remain intact for JDK 25 Leyden
AOT cache validation after extraction).
"""

import argparse
import os
import pathlib
import sys
import tarfile


def _add_regular_file(tf: tarfile.TarFile, src: pathlib.Path, arcname: str) -> int:
    st = src.stat()
    info = tarfile.TarInfo(name=arcname)
    info.size = st.st_size
    info.mtime = int(st.st_mtime)
    info.mode = 0o755 if src.suffix.lower() in (".exe", ".dll", ".bat", ".cmd") else 0o644
    info.type = tarfile.REGTYPE
    with src.open("rb") as fh:
        tf.addfile(info, fh)
    return st.st_size


def package_windows_seamless_archive(
    exe_path: pathlib.Path,
    runtime_dir: pathlib.Path,
    output_path: pathlib.Path,
    extra_files: list[pathlib.Path] | None = None,
) -> dict:
    if not exe_path.is_file():
        raise FileNotFoundError(f"Built executable not found: {exe_path}")
    if not runtime_dir.is_dir():
        raise FileNotFoundError(f"Runtime directory not found: {runtime_dir}")

    cli_jar = runtime_dir / "ai4j-cli.jar"
    if not cli_jar.is_file():
        raise FileNotFoundError(f"Expected bundled runtime/ai4j-cli.jar not found: {cli_jar}")

    output_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = output_path.with_suffix(output_path.suffix + ".tmp")
    if tmp_path.exists():
        tmp_path.unlink()

    file_count = 0
    total_raw_bytes = 0
    jar_mtime_sec = int(cli_jar.stat().st_mtime)

    try:
        with tarfile.open(tmp_path, mode="w:gz", format=tarfile.PAX_FORMAT, compresslevel=6) as tf:
            total_raw_bytes += _add_regular_file(tf, exe_path, exe_path.name)
            file_count += 1

            for extra in sorted(extra_files or [], key=lambda p: p.name.lower()):
                if extra.is_file() and extra.name.lower() != exe_path.name.lower():
                    total_raw_bytes += _add_regular_file(tf, extra, extra.name)
                    file_count += 1

            runtime_files = sorted(
                (p for p in runtime_dir.rglob("*") if p.is_file()),
                key=lambda p: p.relative_to(runtime_dir).as_posix(),
            )
            for item in runtime_files:
                if item.name in (".DS_Store", "Thumbs.db"):
                    continue
                rel_posix = item.relative_to(runtime_dir).as_posix()
                total_raw_bytes += _add_regular_file(tf, item, f"runtime/{rel_posix}")
                file_count += 1

        if output_path.exists():
            output_path.unlink()
        os.replace(tmp_path, output_path)
    except Exception:
        if tmp_path.exists():
            tmp_path.unlink()
        raise

    compressed_bytes = output_path.stat().st_size
    return {
        "output": str(output_path),
        "files": file_count,
        "raw_bytes": total_raw_bytes,
        "compressed_bytes": compressed_bytes,
        "jar_mtime_sec": jar_mtime_sec,
        "jar_mtime_even": (jar_mtime_sec % 2) == 0,
    }


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Create a signed-ready Windows seamless update .tar.gz archive for AI4J Studio."
    )
    parser.add_argument("--exe", required=True, help="Path to built ai4j-studio.exe")
    parser.add_argument("--runtime-dir", required=True, help="Path to bundled runtime/ directory")
    parser.add_argument("--output", required=True, help="Output .tar.gz path")
    parser.add_argument(
        "--extra-file",
        action="append",
        default=[],
        help="Optional top-level companion file (e.g. WebView2Loader.dll) to include",
    )
    args = parser.parse_args()

    summary = package_windows_seamless_archive(
        exe_path=pathlib.Path(args.exe),
        runtime_dir=pathlib.Path(args.runtime_dir),
        output_path=pathlib.Path(args.output),
        extra_files=[pathlib.Path(p) for p in args.extra_file],
    )
    raw_mb = summary["raw_bytes"] / (1024 * 1024)
    gz_mb = summary["compressed_bytes"] / (1024 * 1024)
    print(
        f"[updater] Packaged {summary['output']} "
        f"({summary['files']} files, {raw_mb:.1f} MB raw -> {gz_mb:.1f} MB gzip, "
        f"jar_mtime_utc={summary['jar_mtime_sec']} even={summary['jar_mtime_even']})"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
