"""Unit tests for tools/deploy/check_live_target.py."""

from __future__ import annotations

import contextlib
import io
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import check_live_target as clt  # noqa: E402
from render_worker_config import ConfigError  # noqa: E402

STAGING_KV, PRODUCTION_KV = "a" * 32, "b" * 32
NAMESPACES = [
    {"id": STAGING_KV, "title": "ridehud-entitlement-staging"},
    {"id": PRODUCTION_KV, "title": "ridehud-entitlement-production"},
]


def _config(kv_id: str = STAGING_KV) -> dict:
    return {"kv_namespaces": [{"binding": "ENTITLEMENT_KV", "id": kv_id}]}


class CheckLiveTargetTests(unittest.TestCase):
    def _check(self, *, kv_id: str = STAGING_KV, environment: str = "staging", secrets: list[str] | None = None) -> list[tuple[str, ...]]:
        calls: list[tuple[str, ...]] = []

        def wrangler(*args: str) -> list[dict]:
            calls.append(args)
            return NAMESPACES if args[0] == "kv" else [{"name": name, "type": "secret_text"} for name in secrets or []]

        clt.check(_config(kv_id), environment=environment, secrets_synced=secrets is None, wrangler=wrangler)
        return calls

    def test_accepts_the_namespace_titled_for_the_environment(self) -> None:
        self.assertEqual(self._check(), [("kv", "namespace", "list")])
        self._check(kv_id=PRODUCTION_KV, environment="production")

    def test_rejects_another_environments_namespace(self) -> None:
        with self.assertRaisesRegex(ConfigError, "'ridehud-entitlement-production', expected 'ridehud-entitlement-staging'"):
            self._check(kv_id=PRODUCTION_KV)
        with self.assertRaisesRegex(ConfigError, "expected 'ridehud-entitlement-production'"):
            self._check(environment="production")

    def test_rejects_an_unknown_namespace(self) -> None:
        with self.assertRaisesRegex(ConfigError, "not in this Cloudflare account"):
            self._check(kv_id="c" * 32)

    def test_skipping_the_sync_needs_secrets_already_on_the_worker(self) -> None:
        for provider in clt.ATTESTATION_SECRETS:
            self._check(secrets=[*clt.REQUIRED_SECRETS, *provider])
        with self.assertRaisesRegex(ConfigError, "FIREBASE_PROJECT_ID"):
            self._check(secrets=[name for name in clt.REQUIRED_SECRETS if name != "FIREBASE_PROJECT_ID"])
        for partial in ([], ["FIREBASE_APP_ID"], ["FIREBASE_APP_ID", "GOOGLE_SERVICE_ACCOUNT_EMAIL"]):
            with self.subTest(partial=partial), self.assertRaisesRegex(ConfigError, "attestation provider"):
                self._check(secrets=[*clt.REQUIRED_SECRETS, *partial])

    def test_a_failed_wrangler_lookup_stops_the_deploy(self) -> None:
        # "secret list" fails this way when the Worker does not exist yet.
        def run(command: list[str], **_: object) -> subprocess.CompletedProcess[str]:
            failed = "secret" in command
            return subprocess.CompletedProcess(command, int(failed), stdout="" if failed else json.dumps(NAMESPACES))

        with tempfile.TemporaryDirectory() as tmp:
            config = Path(tmp) / "wrangler.json"
            config.write_text(json.dumps(_config()), encoding="utf-8")
            args = ["--environment", "staging", "--config", str(config)]
            stderr = io.StringIO()
            with mock.patch.object(clt.subprocess, "run", run), contextlib.redirect_stderr(stderr), contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(clt.main([*args, "--secrets-synced"]), 0)
                self.assertEqual(clt.main(args), 1)
            self.assertIn("wrangler secret list failed", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
