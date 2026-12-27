"""Shared helpers for every pipeline stage: logging, subprocess, hashing and zstd."""

from __future__ import annotations

import hashlib
import os
import shlex
import shutil
import subprocess
import sys
import time
from pathlib import Path
from typing import Iterable, Sequence

# Contract with the phone: one zstd frame, window <= 8 MiB so low-memory decoders never need a large window.
ZSTD_LEVEL = 19
ZSTD_WINDOW_LOG = 23

BBox = tuple[float, float, float, float]


class PipelineError(RuntimeError):
    """A stage failed in a way the operator must look at."""


class VerificationError(PipelineError):
    """An artifact was built but does not meet the pack contract."""


def log(message: str) -> None:
    stamp = time.strftime("%H:%M:%S", time.gmtime())
    print(f"[{stamp}] {message}", file=sys.stderr, flush=True)


def run(cmd: Sequence[str | os.PathLike[str]], *, cwd: Path | None = None, env: dict[str, str] | None = None,
        capture: bool = False, check: bool = True, input_text: str | None = None) -> subprocess.CompletedProcess[str]:
    args = [str(c) for c in cmd]
    log("$ " + shlex.join(args))
    merged = None if env is None else {**os.environ, **env}
    started = time.monotonic()
    result = subprocess.run(args, cwd=cwd, env=merged, text=True, input=input_text,
                            stdout=subprocess.PIPE if capture else None,
                            stderr=subprocess.PIPE if capture else None)
    elapsed = time.monotonic() - started
    if check and result.returncode != 0:
        detail = (result.stderr or "").strip()[-4000:] if capture else ""
        raise PipelineError(f"command failed ({result.returncode}) after {elapsed:.0f}s: {shlex.join(args)}\n{detail}")
    if elapsed > 5:
        log(f"  done in {elapsed:.0f}s")
    return result


def require_tools(names: Iterable[str]) -> None:
    missing = [n for n in names if shutil.which(n) is None]
    if missing:
        raise PipelineError(f"missing tools on PATH: {', '.join(missing)}")


def sha256_file(path: Path, chunk: int = 4 * 1024 * 1024) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        while block := fh.read(chunk):
            digest.update(block)
    return digest.hexdigest()


def zstd_compress(src: Path, dst: Path, *, threads: int = 0) -> None:
    tmp = dst.with_name(dst.name + ".part")
    run(["zstd", "-q", "-f", f"-{ZSTD_LEVEL}", f"--zstd=wlog={ZSTD_WINDOW_LOG}", f"-T{threads}",
         "--check", str(src), "-o", str(tmp)])
    tmp.replace(dst)


def zstd_decompress(src: Path, dst: Path) -> None:
    tmp = dst.with_name(dst.name + ".part")
    run(["zstd", "-q", "-d", "-f", f"--memory={1 << ZSTD_WINDOW_LOG}", str(src), "-o", str(tmp)])
    tmp.replace(dst)


def human_bytes(n: int) -> str:
    value = float(n)
    for unit in ("B", "KiB", "MiB", "GiB"):
        if value < 1024 or unit == "GiB":
            return f"{value:.1f} {unit}" if unit != "B" else f"{int(value)} B"
        value /= 1024
    return f"{n} B"


def env_int(name: str, default: int) -> int:
    raw = os.environ.get(name, "").strip()
    return int(raw) if raw else default
