"""Total R2 storage check, so a publish cannot push the Cloudflare account past its free allowance."""

from __future__ import annotations

import json
import math
import os
from pathlib import Path
from typing import Any

from radr_region_builder import publish
from radr_region_builder.common import PipelineError, require_tools, run


def _bucket_bytes(bucket: str, env: dict[str, str]) -> int:
    result = run(["rclone", "--config", "/dev/null", "size", "--json", f"r2:{bucket}"], env=env, capture=True)
    try:
        size = json.loads(result.stdout)["bytes"]
    except (json.JSONDecodeError, KeyError, TypeError) as exc:
        raise PipelineError(f"unreadable rclone size output for {bucket}: {exc}") from exc
    if not isinstance(size, int) or size < 0:
        raise PipelineError(f"rclone reported no usable size for {bucket}: {size!r}")
    return size


def check_storage(packs_root: Path, *, bucket: str, limit_gb: float, also_bucket: str | None = None) -> dict[str, Any]:
    if not math.isfinite(limit_gb) or limit_gb <= 0:
        raise PipelineError("the storage limit must be a positive number of GB")
    if also_bucket == bucket:
        raise PipelineError("the other bucket must differ from the publish bucket")
    manifests = sorted(packs_root.glob("*/*/manifest.json"))
    if not manifests:
        raise PipelineError(f"no packs under {packs_root}")
    require_tools(["rclone"])
    env = publish._r2_env()
    stored = {bucket: _bucket_bytes(bucket, env)}
    if also_bucket:
        # R2 bills the whole account, but each key reads only its own bucket.
        names = ("SOURCE_R2_ACCESS_KEY_ID", "SOURCE_R2_SECRET_ACCESS_KEY")
        key, secret = (os.environ.get(name, "").strip() for name in names)
        if not key or not secret:
            raise PipelineError(f"counting {also_bucket} needs {' and '.join(names)}")
        stored[also_bucket] = _bucket_bytes(also_bucket, {**env, "RCLONE_CONFIG_R2_ACCESS_KEY_ID": key,
                                                          "RCLONE_CONFIG_R2_SECRET_ACCESS_KEY": secret})
    new = sum(f.stat().st_size for m in manifests for f in m.parent.iterdir() if f.is_file())
    total = sum(stored.values()) + new
    return {"ok": total <= limit_gb * 1e9, "stored_bytes": stored, "new_bytes": new, "total_bytes": total,
            "limit_bytes": int(limit_gb * 1e9)}
