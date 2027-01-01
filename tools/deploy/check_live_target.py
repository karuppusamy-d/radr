"""Check a rendered Worker config against the live Cloudflare account before deploying it."""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path
from typing import Any, Callable

from render_worker_config import WORKER_DIR, ConfigError

# Without these the Worker answers 401 or cannot sign downloads, which the smoke check does not notice.
REQUIRED_SECRETS = ("R2_ACCOUNT_ID", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY", "FIREBASE_PROJECT_ID")
ATTESTATION_SECRETS = (
    ("FIREBASE_PROJECT_NUMBER", "FIREBASE_APP_ID"),
    ("GOOGLE_SERVICE_ACCOUNT_EMAIL", "GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY"),
)


def check(
    config: dict[str, Any],
    *,
    environment: str,
    secrets_synced: bool,
    wrangler: Callable[..., list[dict[str, Any]]],
) -> None:
    # KV IDs look alike, so only the namespace title shows which environment one belongs to.
    kv_id = config["kv_namespaces"][0]["id"]
    expected = f"ridehud-entitlement-{environment}"
    titles = {namespace["id"]: namespace["title"] for namespace in wrangler("kv", "namespace", "list")}
    if kv_id not in titles:
        raise ConfigError("ENTITLEMENT_KV_ID is not in this Cloudflare account")
    if titles[kv_id] != expected:
        raise ConfigError(f"ENTITLEMENT_KV_ID is the namespace {titles[kv_id]!r}, expected {expected!r}")

    if not secrets_synced:
        present = {entry["name"] for entry in wrangler("secret", "list")}
        missing = [name for name in REQUIRED_SECRETS if name not in present]
        if missing:
            raise ConfigError(f"the Worker is missing {', '.join(missing)}; deploy with sync_secrets enabled")
        if not any(present.issuperset(pair) for pair in ATTESTATION_SECRETS):
            raise ConfigError("the Worker has no complete attestation provider; deploy with sync_secrets enabled")


def _wrangler(config_path: Path) -> Callable[..., list[dict[str, Any]]]:
    def call(*args: str) -> list[dict[str, Any]]:
        command = ["npx", "wrangler", *args, "--config", str(config_path)]
        result = subprocess.run(command, cwd=WORKER_DIR, stdout=subprocess.PIPE, text=True)
        if result.returncode != 0:
            raise ConfigError(f"wrangler {' '.join(args)} failed; see its output above")
        return json.loads(result.stdout)

    return call


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Check the live Cloudflare target of a rendered Worker config.")
    parser.add_argument("--environment", required=True, choices=("staging", "production"))
    parser.add_argument("--config", type=Path, required=True)
    parser.add_argument("--secrets-synced", action="store_true", help="This deploy uploads the Worker secrets itself.")
    args = parser.parse_args(argv)

    config_path = args.config.resolve()
    try:
        check(
            json.loads(config_path.read_text(encoding="utf-8")),
            environment=args.environment,
            secrets_synced=args.secrets_synced,
            wrangler=_wrangler(config_path),
        )
    except ConfigError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    print(f"Live target matches {args.environment}.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
