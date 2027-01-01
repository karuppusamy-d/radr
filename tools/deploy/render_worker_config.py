"""Render an ephemeral Wrangler JSON config and optional secrets payload for Worker deployment."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
import tomllib
from pathlib import Path
from typing import Any

HEX32_RE = re.compile(r"^[0-9a-f]{32}$")
HOSTNAME_RE = re.compile(r"^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$")
WORKERS_DEV_NAME_RE = re.compile(r"^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
DIGITS_RE = re.compile(r"^[0-9]+$")
FIREBASE_PROJECT_ID_RE = re.compile(r"^[a-z][a-z0-9-]{4,28}[a-z0-9]$")
FIREBASE_UID_RE = re.compile(r"^[A-Za-z0-9_-]{1,128}$")
FIREBASE_APP_ID_RE = re.compile(r"^1:([0-9]+):android:[0-9a-f]+$")

WORKER_DIR = Path(__file__).resolve().parents[2] / "backend" / "worker"
TEMPLATES = {"staging": "wrangler.staging.json", "production": "wrangler.toml"}

MAX_REVIEW_ACCOUNTS = 2
ADDRESS_VARS = ("WORKER_CUSTOM_DOMAIN", "WORKER_ROUTE_PATTERN", "WORKERS_DEV_SUBDOMAIN")
OPTIONAL_VARS = (
    "STADIA_API_BASE_URL",
    "ENABLE_STADIA_TRAFFIC",
    "R2_PRESIGN_TTL_SECONDS",
    "ANDROID_PACKAGE_NAME",
    "FIREBASE_APP_CHECK_JWKS_URL",
    "ENTITLEMENT_CACHE_TTL_SECONDS",
    "FREE_REGION_QUOTA",
    "FREE_MONTHLY_TRIAL_QUOTA",
    "FREE_RATE_LIMIT_PER_MIN",
    "PRO_RATE_LIMIT_PER_MIN",
    "RIDES_ENABLED",
)


class ConfigError(ValueError):
    """Raised when deployment variables or secrets fail safety validation."""


def _env_val(env: dict[str, str], key: str) -> str:
    return env.get(key, "").strip()


def _require_env(env: dict[str, str], key: str) -> str:
    value = _env_val(env, key)
    if not value:
        raise ConfigError(f"missing required variable: {key}")
    return value


def _build_routes(worker_name: str, env: dict[str, str]) -> tuple[list[dict[str, Any]], str]:
    """Return the routes and public hostname. No routes means the Worker is served from workers.dev."""
    if sum(bool(_env_val(env, key)) for key in ADDRESS_VARS) != 1:
        raise ConfigError(f"set exactly one of {', '.join(ADDRESS_VARS)}")

    custom_domain = _env_val(env, "WORKER_CUSTOM_DOMAIN").lower()
    route_pattern = _env_val(env, "WORKER_ROUTE_PATTERN")
    route_zone = _env_val(env, "WORKER_ROUTE_ZONE_NAME").lower()

    if custom_domain:
        if not HOSTNAME_RE.fullmatch(custom_domain):
            raise ConfigError(f"invalid WORKER_CUSTOM_DOMAIN: {custom_domain!r}")
        return [{"pattern": custom_domain, "custom_domain": True}], custom_domain

    if route_pattern:
        if not route_zone or not HOSTNAME_RE.fullmatch(route_zone):
            raise ConfigError("WORKER_ROUTE_PATTERN requires a valid WORKER_ROUTE_ZONE_NAME")
        host, _, path = route_pattern.partition("/")
        host = host.lower()
        if not HOSTNAME_RE.fullmatch(host):
            raise ConfigError(f"invalid hostname in WORKER_ROUTE_PATTERN: {route_pattern!r}")
        if path != "*":
            raise ConfigError("WORKER_ROUTE_PATTERN must cover every path, for example 'staging-api.example.com/*'")
        if host != route_zone and not host.endswith(f".{route_zone}"):
            raise ConfigError(f"WORKER_ROUTE_PATTERN host {host!r} is outside zone {route_zone!r}")
        return [{"pattern": route_pattern, "zone_name": route_zone}], host

    subdomain = _env_val(env, "WORKERS_DEV_SUBDOMAIN").lower()
    if not WORKERS_DEV_NAME_RE.fullmatch(subdomain):
        raise ConfigError("WORKERS_DEV_SUBDOMAIN must be only the account's name, for example 'ridehud' for ridehud.workers.dev")
    return [], f"{worker_name}.{subdomain}.workers.dev"


def load_template(environment: str) -> dict[str, Any]:
    if environment not in TEMPLATES:
        raise ConfigError(f"unsupported environment {environment!r}: expected staging or production")
    path = WORKER_DIR / TEMPLATES[environment]
    text = path.read_text(encoding="utf-8")
    return json.loads(text) if path.suffix == ".json" else tomllib.loads(text)


def _check_hostname(environment: str, host: str) -> None:
    # In CI, Wrangler takes over an existing custom domain or DNS record without asking.
    if environment == "staging" and "staging" not in host:
        raise ConfigError(f"staging hostname {host!r} must contain 'staging'")
    if environment == "production" and "staging" in host:
        raise ConfigError(f"production hostname {host!r} must not contain 'staging'")


def _project_id(env: dict[str, str]) -> str:
    project_id = _require_env(env, "FIREBASE_PROJECT_ID")
    if not FIREBASE_PROJECT_ID_RE.fullmatch(project_id):
        raise ConfigError("FIREBASE_PROJECT_ID must be the project ID, not its number or display name")
    return project_id


def _accounts(env: dict[str, str], key: str) -> set[str]:
    accounts = {item for item in re.split(r"[\s,]+", _env_val(env, key)) if item}
    # The value is a secret, so the message must not repeat it.
    if not all(FIREBASE_UID_RE.fullmatch(account) for account in accounts):
        raise ConfigError(f"{key} must list Firebase user UIDs separated by commas, not email addresses")
    return accounts


def _tester_hashes(environment: str, env: dict[str, str]) -> list[str]:
    testers = _accounts(env, "TESTER_ACCOUNTS")
    if testers and environment != "staging":
        raise ConfigError("TESTER_ACCOUNTS gives the subscription away and is only allowed in staging")
    # Google must be able to open the paid features in production too. The limit keeps this from becoming a tester list.
    reviewers = _accounts(env, "REVIEW_ACCOUNTS")
    if len(reviewers) > MAX_REVIEW_ACCOUNTS:
        raise ConfigError(f"REVIEW_ACCOUNTS is for Google's reviewers and may list at most {MAX_REVIEW_ACCOUNTS} accounts")
    accounts = testers | reviewers
    if not accounts:
        return []
    project_id = _project_id(env)
    # Must equal the Worker's subjectHash (attestation.ts and billing.ts).
    return sorted(hashlib.sha256(f"firebase:{project_id}:{account}".encode()).hexdigest() for account in accounts)


def render_config(*, environment: str, env: dict[str, str], git_ref: str = "") -> tuple[dict[str, Any], str]:
    config = load_template(environment)
    if environment == "production" and git_ref != "refs/heads/main":
        raise ConfigError(f"production deployments must run from refs/heads/main (got {git_ref!r})")

    # The template owns resource names; a differing GitHub variable means the wrong environment's values were entered.
    template_vars = config["vars"]
    for key, expected in (
        ("WORKER_NAME", config["name"]),
        ("R2_BUCKET_NAME", template_vars["R2_BUCKET_NAME"]),
        ("R2_PREFIX", template_vars["R2_PREFIX"]),
    ):
        value = _env_val(env, key)
        if value and value != expected:
            raise ConfigError(f"{environment} {key} must be {expected!r} from {TEMPLATES[environment]} (got {value!r})")

    kv_id = _require_env(env, "ENTITLEMENT_KV_ID").lower()
    if not HEX32_RE.fullmatch(kv_id):
        raise ConfigError("ENTITLEMENT_KV_ID must be a 32-character hex Cloudflare KV namespace ID")

    routes, smoke_host = _build_routes(config["name"], env)
    _check_hostname(environment, smoke_host)

    for key in OPTIONAL_VARS:
        value = _env_val(env, key)
        if value:
            template_vars[key] = value
    for key in ("ENABLE_STADIA_TRAFFIC", "RIDES_ENABLED"):
        if template_vars[key] not in ("true", "false"):
            raise ConfigError(f"{key} must be 'true' or 'false'")

    # A variable, because every deploy replaces it. A secret would stay on the Worker after the list is emptied.
    testers = _tester_hashes(environment, env)
    if testers:
        template_vars["TESTER_SUBJECT_HASHES"] = ",".join(testers)

    # Wrangler resolves main relative to the config file, which is rendered outside the repository.
    config["main"] = str(WORKER_DIR / config["main"])
    config["workers_dev"] = not routes
    config["preview_urls"] = False
    config["routes"] = routes
    config["kv_namespaces"] = [{"binding": "ENTITLEMENT_KV", "id": kv_id}]
    return config, smoke_host


def build_secrets_payload(env: dict[str, str]) -> dict[str, str]:
    account_id = _require_env(env, "R2_ACCOUNT_ID").lower()
    if not HEX32_RE.fullmatch(account_id):
        raise ConfigError("R2_ACCOUNT_ID must be a 32-character lowercase hex Cloudflare account ID")

    payload: dict[str, str] = {
        "R2_ACCOUNT_ID": account_id,
        "R2_ACCESS_KEY_ID": _require_env(env, "R2_ACCESS_KEY_ID"),
        "R2_SECRET_ACCESS_KEY": _require_env(env, "R2_SECRET_ACCESS_KEY"),
    }

    # Every protected request needs a rider ID token for this project, whichever app attestation is used.
    payload["FIREBASE_PROJECT_ID"] = _project_id(env)

    fb_number = _env_val(env, "FIREBASE_PROJECT_NUMBER")
    fb_app_id = _env_val(env, "FIREBASE_APP_ID")
    if bool(fb_number) != bool(fb_app_id):
        raise ConfigError("FIREBASE_PROJECT_NUMBER and FIREBASE_APP_ID must be set together for App Check")
    if fb_number:
        if not DIGITS_RE.fullmatch(fb_number):
            raise ConfigError("FIREBASE_PROJECT_NUMBER must contain digits only")
        app_match = FIREBASE_APP_ID_RE.fullmatch(fb_app_id)
        if not app_match:
            raise ConfigError("FIREBASE_APP_ID must look like 1:<project-number>:android:<hex suffix>")
        if app_match[1] != fb_number:
            raise ConfigError("FIREBASE_APP_ID belongs to a different project than FIREBASE_PROJECT_NUMBER")
        payload["FIREBASE_PROJECT_NUMBER"] = fb_number
        payload["FIREBASE_APP_ID"] = fb_app_id

    sa_email = _env_val(env, "GOOGLE_SERVICE_ACCOUNT_EMAIL")
    sa_key = _env_val(env, "GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY")
    if bool(sa_email) != bool(sa_key):
        raise ConfigError("GOOGLE_SERVICE_ACCOUNT_EMAIL and GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY must be set together")
    if sa_email:
        payload["GOOGLE_SERVICE_ACCOUNT_EMAIL"] = sa_email
        payload["GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY"] = sa_key

    if not fb_number and not sa_email:
        raise ConfigError(
            "configure at least one attestation provider: FIREBASE_PROJECT_NUMBER with FIREBASE_APP_ID, "
            "or GOOGLE_SERVICE_ACCOUNT_*"
        )

    product_ids: dict[str, set[str]] = {}
    for key in ("PLAY_PRO_SUBSCRIPTION_IDS", "PLAY_PRO_LIFETIME_IDS"):
        value = _env_val(env, key)
        product_ids[key] = {item.strip() for item in value.split(",") if item.strip()}
        if value:
            payload[key] = value
    if any(product_ids.values()) and not sa_email:
        raise ConfigError("PLAY_PRO_* product IDs need GOOGLE_SERVICE_ACCOUNT_* to verify receipts")
    if product_ids["PLAY_PRO_SUBSCRIPTION_IDS"] & product_ids["PLAY_PRO_LIFETIME_IDS"]:
        raise ConfigError("PLAY_PRO_SUBSCRIPTION_IDS and PLAY_PRO_LIFETIME_IDS must not share a product ID")

    stadia_key = _env_val(env, "STADIA_MAPS_API_KEY")
    if stadia_key:
        payload["STADIA_MAPS_API_KEY"] = stadia_key

    return payload


def _write_restricted_json(path: Path, data: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    # Create mode 0600 from the start so secrets are never world-readable on disk.
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            json.dump(data, handle, indent=2, ensure_ascii=True)
            handle.write("\n")
    except Exception:
        path.unlink(missing_ok=True)
        raise


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Render ephemeral Wrangler JSON config and secrets for CI deploy.")
    parser.add_argument("--environment", required=True, choices=("staging", "production"))
    parser.add_argument("--output-config", type=Path, required=True)
    parser.add_argument("--output-secrets", type=Path)
    parser.add_argument("--git-ref", default="")
    parser.add_argument("--github-output", type=Path)
    args = parser.parse_args(argv)

    env = dict(os.environ)
    try:
        config, smoke_host = render_config(
            environment=args.environment,
            env=env,
            git_ref=args.git_ref,
        )
        if args.output_secrets is not None:
            _write_restricted_json(args.output_secrets, build_secrets_payload(env))
    except ConfigError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1

    args.output_config.parent.mkdir(parents=True, exist_ok=True)
    args.output_config.write_text(json.dumps(config, indent=2, ensure_ascii=True) + "\n", encoding="utf-8")

    if args.github_output is not None:
        with args.github_output.open("a", encoding="utf-8") as handle:
            handle.write(f"worker_name={config['name']}\n")
            handle.write(f"smoke_base_url=https://{smoke_host}\n")

    summary = {
        "environment": args.environment,
        "template": TEMPLATES[args.environment],
        "worker_name": config["name"],
        "r2_bucket": config["vars"]["R2_BUCKET_NAME"],
        "r2_prefix": config["vars"]["R2_PREFIX"],
        "url": f"https://{smoke_host}",
        "routes": config["routes"],
        "workers_dev": config["workers_dev"],
        "preview_urls": config["preview_urls"],
        "testers": len(_tester_hashes(args.environment, env)),
    }
    print(json.dumps(summary, indent=2, ensure_ascii=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
