"""Unit tests for tools/deploy/render_worker_config.py."""

from __future__ import annotations

import contextlib
import io
import json
import stat
import sys
import tempfile
import unittest
from pathlib import Path

DEPLOY_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(DEPLOY_DIR))

import render_worker_config as rwc  # noqa: E402


SAMPLE_KV = "0123456789abcdef0123456789abcdef"
SAMPLE_ACCT = "abcdef0123456789abcdef0123456789"


def _staging_env(**overrides: str) -> dict[str, str]:
    env = {
        "WORKER_NAME": "staging",
        "R2_BUCKET_NAME": "ridehud-packs-staging",
        "R2_PREFIX": "staging",
        "ENTITLEMENT_KV_ID": SAMPLE_KV,
        "WORKER_CUSTOM_DOMAIN": "staging-api.example.com",
        "R2_ACCOUNT_ID": SAMPLE_ACCT,
        "R2_ACCESS_KEY_ID": "ro-key-id",
        "R2_SECRET_ACCESS_KEY": "ro-secret-val",
        "FIREBASE_PROJECT_ID": "ridehud-staging-test",
        "FIREBASE_PROJECT_NUMBER": "123456789012",
        "FIREBASE_APP_ID": "1:123456789012:android:0a1b2c3d4e5f",
        "STADIA_MAPS_API_KEY": "stadia-test-key",
    }
    env.update(overrides)
    return env


class RenderWorkerConfigTests(unittest.TestCase):
    def test_renders_isolated_staging_config_with_custom_domain(self) -> None:
        cfg, host = rwc.render_config(
            environment="staging",
            env=_staging_env(),
        )
        self.assertEqual(cfg["name"], "staging")
        self.assertEqual(host, "staging-api.example.com")
        self.assertFalse(cfg["workers_dev"])
        self.assertFalse(cfg["preview_urls"])
        self.assertEqual(cfg["routes"], [{"pattern": "staging-api.example.com", "custom_domain": True}])
        self.assertEqual(cfg["r2_buckets"], [{"binding": "REGION_BUCKET", "bucket_name": "ridehud-packs-staging"}])
        self.assertEqual(cfg["kv_namespaces"], [{"binding": "ENTITLEMENT_KV", "id": SAMPLE_KV}])
        self.assertEqual(cfg["vars"]["R2_BUCKET_NAME"], "ridehud-packs-staging")
        self.assertEqual(cfg["vars"]["R2_PREFIX"], "staging")
        self.assertEqual(cfg["vars"]["ENABLE_STADIA_TRAFFIC"], "false")
        self.assertEqual(cfg["migrations"], [
            {"tag": "v1", "new_sqlite_classes": ["SubjectQuota"]},
            {"tag": "v2", "new_sqlite_classes": ["RideRoom"]},
        ])

    def test_renders_zone_route_config(self) -> None:
        env = _staging_env(
            WORKER_CUSTOM_DOMAIN="",
            WORKER_ROUTE_PATTERN="staging-api.example.com/*",
            WORKER_ROUTE_ZONE_NAME="example.com",
        )
        cfg, host = rwc.render_config(environment="staging", env=env)
        self.assertEqual(host, "staging-api.example.com")
        self.assertEqual(cfg["routes"], [{"pattern": "staging-api.example.com/*", "zone_name": "example.com"}])

    def test_each_environment_can_use_workers_dev_without_a_domain(self) -> None:
        env = _staging_env(WORKER_CUSTOM_DOMAIN="", WORKERS_DEV_SUBDOMAIN="RideHud-App")
        production = {**env, "WORKER_NAME": "production", "R2_BUCKET_NAME": "ridehud-packs", "R2_PREFIX": ""}
        for environment, values in (("staging", env), ("production", production)):
            with self.subTest(environment=environment):
                cfg, host = rwc.render_config(environment=environment, env=values, git_ref="refs/heads/main")
                self.assertEqual(host, f"{environment}.ridehud-app.workers.dev")
                self.assertIs(cfg["workers_dev"], True)
                self.assertEqual(cfg["routes"], [])
                self.assertFalse(cfg["preview_urls"])

    def test_workers_dev_name_must_be_a_single_label(self) -> None:
        for name in ("ridehud.workers.dev", "https://ridehud", "-ridehud", "ridehud_app"):
            env = _staging_env(WORKER_CUSTOM_DOMAIN="", WORKERS_DEV_SUBDOMAIN=name)
            with self.subTest(name=name), self.assertRaisesRegex(rwc.ConfigError, "only the account's name"):
                rwc.render_config(environment="staging", env=env)

    def test_exactly_one_address_is_required(self) -> None:
        for overrides in ({"WORKER_CUSTOM_DOMAIN": ""}, {"WORKERS_DEV_SUBDOMAIN": "ridehud"}):
            with self.subTest(overrides=overrides), self.assertRaisesRegex(rwc.ConfigError, "exactly one of"):
                rwc.render_config(environment="staging", env=_staging_env(**overrides))

    def test_templates_keep_staging_and_production_apart(self) -> None:
        staging, production = rwc.load_template("staging"), rwc.load_template("production")
        for template in (staging, production):
            self.assertEqual(template["r2_buckets"][0]["bucket_name"], template["vars"]["R2_BUCKET_NAME"])
            self.assertFalse(template["workers_dev"])
        self.assertNotEqual(staging["name"], production["name"])
        self.assertNotEqual(staging["vars"]["R2_BUCKET_NAME"], production["vars"]["R2_BUCKET_NAME"])
        self.assertEqual(staging["vars"]["R2_PREFIX"], "staging")
        self.assertEqual(production["vars"]["R2_PREFIX"], "")

    def test_both_templates_bind_the_same_durable_objects(self) -> None:
        # The templates are separate files, so a binding missing from one would fail only in that environment.
        staging, production = rwc.load_template("staging"), rwc.load_template("production")
        self.assertEqual(staging["durable_objects"], production["durable_objects"])
        self.assertEqual(staging["migrations"], production["migrations"])
        classes = [name for migration in staging["migrations"] for name in migration["new_sqlite_classes"]]
        self.assertEqual(classes, [binding["class_name"] for binding in staging["durable_objects"]["bindings"]])

    def test_stored_logs_leave_out_the_request_address(self) -> None:
        # Left out, Cloudflare stores the full address of every request, and a search has its words and position in there.
        for environment in ("staging", "production"):
            self.assertEqual(rwc.load_template(environment).get("observability"), {
                "enabled": True,
                "redact_query_string": True,
                "logs": {"enabled": True, "invocation_logs": False},
                "traces": {"enabled": False},
            })
        cfg, _ = rwc.render_config(environment="staging", env=_staging_env())
        self.assertEqual(cfg["observability"], rwc.load_template("staging")["observability"])

    def test_group_rides_stay_off_unless_the_environment_turns_them_on(self) -> None:
        for environment in ("staging", "production"):
            self.assertEqual(rwc.load_template(environment)["vars"]["RIDES_ENABLED"], "false")
        for value, expected in (("", "false"), ("true", "true")):
            cfg, _ = rwc.render_config(environment="staging", env=_staging_env(RIDES_ENABLED=value))
            self.assertEqual(cfg["vars"]["RIDES_ENABLED"], expected)
        with self.assertRaisesRegex(rwc.ConfigError, "RIDES_ENABLED must be"):
            rwc.render_config(environment="staging", env=_staging_env(RIDES_ENABLED="True"))

    def test_testers_reach_the_staging_worker_only_as_hashes(self) -> None:
        env = _staging_env(FIREBASE_PROJECT_ID="project", TESTER_ACCOUNTS=" RiderA,\nRiderB, RiderA ,")
        cfg, _ = rwc.render_config(environment="staging", env=env)
        hashes = cfg["vars"]["TESTER_SUBJECT_HASHES"].split(",")
        self.assertEqual(len(hashes), 2)
        # The same rider and hash as in backend/worker/test/billing.integration.test.ts.
        self.assertIn("b692542bba8480e0114ab80f837c408b0d6b3e3e6a386c757245a895e290591a", hashes)
        self.assertNotIn("Rider", json.dumps([cfg, rwc.build_secrets_payload(env)]))

    def test_an_empty_tester_list_removes_everyone(self) -> None:
        for value in ("", " , "):
            cfg, _ = rwc.render_config(environment="staging", env=_staging_env(TESTER_ACCOUNTS=value))
            self.assertNotIn("TESTER_SUBJECT_HASHES", cfg["vars"])
        for environment in ("staging", "production"):
            self.assertNotIn("TESTER_SUBJECT_HASHES", rwc.load_template(environment)["vars"])

    def test_tester_list_refuses_emails_without_repeating_them(self) -> None:
        with self.assertRaises(rwc.ConfigError) as caught:
            rwc.render_config(environment="staging", env=_staging_env(TESTER_ACCOUNTS="RiderA,rider@example.com"))
        self.assertIn("not email addresses", str(caught.exception))
        self.assertNotIn("rider@example.com", str(caught.exception))

    def test_testers_need_the_project_id_and_not_its_number(self) -> None:
        # Without synced secrets nothing else checks it, and wrong hashes would match nobody without a word.
        with self.assertRaisesRegex(rwc.ConfigError, "not its number"):
            rwc.render_config(environment="staging", env=_staging_env(TESTER_ACCOUNTS="RiderA", FIREBASE_PROJECT_ID="123456789012"))

    def test_production_refuses_testers(self) -> None:
        env = _staging_env(
            WORKER_NAME="production", R2_BUCKET_NAME="ridehud-packs", R2_PREFIX="",
            WORKER_CUSTOM_DOMAIN="api.example.com", TESTER_ACCOUNTS="RiderA",
        )
        with self.assertRaisesRegex(rwc.ConfigError, "only allowed in staging"):
            rwc.render_config(environment="production", env=env, git_ref="refs/heads/main")

    def test_a_review_account_reaches_both_environments_as_a_hash(self) -> None:
        rider = "b692542bba8480e0114ab80f837c408b0d6b3e3e6a386c757245a895e290591a"
        production = _staging_env(
            WORKER_NAME="production", R2_BUCKET_NAME="ridehud-packs", R2_PREFIX="",
            WORKER_CUSTOM_DOMAIN="api.example.com", FIREBASE_PROJECT_ID="project", REVIEW_ACCOUNTS="RiderA",
        )
        cfg, _ = rwc.render_config(environment="production", env=production, git_ref="refs/heads/main")
        self.assertEqual(cfg["vars"]["TESTER_SUBJECT_HASHES"], rider)
        staging = _staging_env(FIREBASE_PROJECT_ID="project", TESTER_ACCOUNTS="RiderA,RiderB", REVIEW_ACCOUNTS="RiderA")
        cfg, _ = rwc.render_config(environment="staging", env=staging)
        self.assertEqual(len(cfg["vars"]["TESTER_SUBJECT_HASHES"].split(",")), 2)

    def test_the_review_list_stays_too_short_to_give_pro_away(self) -> None:
        with self.assertRaisesRegex(rwc.ConfigError, "at most 2"):
            rwc.render_config(environment="staging", env=_staging_env(REVIEW_ACCOUNTS="RiderA,RiderB,RiderC"))

    def test_resource_names_default_to_the_template_and_must_match_it(self) -> None:
        cfg, _ = rwc.render_config(environment="staging", env=_staging_env(WORKER_NAME="", R2_BUCKET_NAME="", R2_PREFIX=""))
        self.assertEqual(cfg["name"], "staging")
        self.assertEqual(cfg["vars"]["R2_PREFIX"], "staging")
        for key, value in (("WORKER_NAME", "production"), ("R2_BUCKET_NAME", "ridehud-packs"), ("R2_PREFIX", "other")):
            with self.subTest(key=key), self.assertRaisesRegex(rwc.ConfigError, f"staging {key} must be"):
                rwc.render_config(environment="staging", env=_staging_env(**{key: value}))

    def test_route_must_cover_every_path_inside_its_zone(self) -> None:
        for pattern, message in (
            ("staging-api.example.com", "every path"),
            ("staging-api.example.com/v1/*", "every path"),
            ("staging-api.example.org/*", "outside zone"),
            ("*.example.com/*", "invalid hostname"),
        ):
            env = _staging_env(WORKER_CUSTOM_DOMAIN="", WORKER_ROUTE_PATTERN=pattern, WORKER_ROUTE_ZONE_NAME="example.com")
            with self.subTest(pattern=pattern), self.assertRaisesRegex(rwc.ConfigError, message):
                rwc.render_config(environment="staging", env=env)

    def test_hostname_must_match_the_environment(self) -> None:
        route = {"WORKER_CUSTOM_DOMAIN": "", "WORKER_ROUTE_ZONE_NAME": "example.com"}
        for overrides in ({"WORKER_CUSTOM_DOMAIN": "api.example.com"}, {**route, "WORKER_ROUTE_PATTERN": "api.example.com/*"}):
            with self.subTest(overrides=overrides), self.assertRaisesRegex(rwc.ConfigError, "must contain 'staging'"):
                rwc.render_config(environment="staging", env=_staging_env(**overrides))
        production = _staging_env(WORKER_NAME="production", R2_BUCKET_NAME="ridehud-packs", R2_PREFIX="")
        with self.assertRaisesRegex(rwc.ConfigError, "must not contain 'staging'"):
            rwc.render_config(environment="production", env=production, git_ref="refs/heads/main")

    def test_catalog_keys_stay_where_the_publisher_writes_them(self) -> None:
        cfg, _ = rwc.render_config(environment="staging", env=_staging_env(R2_CATALOG_KEY="staging/catalog/v1/catalog.json"))
        self.assertEqual(cfg["vars"]["R2_CATALOG_KEY"], "catalog/v1/catalog.json")

    def test_production_requires_main_branch_and_rejects_staging_resources(self) -> None:
        prod_env = _staging_env(
            WORKER_NAME="production",
            R2_BUCKET_NAME="ridehud-packs",
            R2_PREFIX="",
            WORKER_CUSTOM_DOMAIN="api.example.com",
        )
        with self.assertRaisesRegex(rwc.ConfigError, "refs/heads/main"):
            rwc.render_config(environment="production", env=prod_env, git_ref="refs/heads/development")
        with self.assertRaisesRegex(rwc.ConfigError, "refs/heads/main"):
            rwc.render_config(environment="production", env=prod_env)

        cfg, host = rwc.render_config(environment="production", env=prod_env, git_ref="refs/heads/main")
        self.assertEqual(cfg["name"], "production")
        self.assertEqual(cfg["observability"], rwc.load_template("production")["observability"])
        self.assertEqual(cfg["vars"]["R2_PREFIX"], "")
        self.assertEqual(host, "api.example.com")

        with self.assertRaisesRegex(rwc.ConfigError, "production R2_BUCKET_NAME must be"):
            rwc.render_config(
                environment="production",
                env={**prod_env, "R2_BUCKET_NAME": "ridehud-packs-staging"},
                git_ref="refs/heads/main",
            )

    def test_rejects_placeholder_kv_and_ambiguous_routes(self) -> None:
        with self.assertRaisesRegex(rwc.ConfigError, "ENTITLEMENT_KV_ID"):
            rwc.render_config(
                environment="staging",
                env=_staging_env(ENTITLEMENT_KV_ID="REPLACE_WITH_ENTITLEMENT_KV_ID"),
            )
        with self.assertRaisesRegex(rwc.ConfigError, "exactly one of"):
            rwc.render_config(
                environment="staging",
                env=_staging_env(WORKER_ROUTE_PATTERN="staging-api.example.com/*", WORKER_ROUTE_ZONE_NAME="example.com"),
            )

    def test_app_check_payload_carries_every_firebase_identifier(self) -> None:
        self.assertEqual(
            set(rwc.build_secrets_payload(_staging_env())),
            {
                "R2_ACCOUNT_ID", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY", "STADIA_MAPS_API_KEY",
                "FIREBASE_PROJECT_ID", "FIREBASE_PROJECT_NUMBER", "FIREBASE_APP_ID",
            },
        )

    def test_play_integrity_still_needs_the_rider_project(self) -> None:
        env = _staging_env(
            FIREBASE_PROJECT_NUMBER="", FIREBASE_APP_ID="",
            GOOGLE_SERVICE_ACCOUNT_EMAIL="svc@example.iam.gserviceaccount.com",
            GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY="test-pem",
        )
        self.assertNotIn("FIREBASE_APP_ID", rwc.build_secrets_payload(env))
        with self.assertRaisesRegex(rwc.ConfigError, "FIREBASE_PROJECT_ID"):
            rwc.build_secrets_payload({**env, "FIREBASE_PROJECT_ID": ""})

    def test_rejects_incomplete_or_mismatched_identity(self) -> None:
        for overrides, message in (
            ({"FIREBASE_PROJECT_ID": ""}, "missing required variable: FIREBASE_PROJECT_ID"),
            ({"FIREBASE_PROJECT_ID": "123456789012"}, "not its number"),
            ({"FIREBASE_APP_ID": ""}, "set together for App Check"),
            ({"FIREBASE_PROJECT_NUMBER": ""}, "set together for App Check"),
            ({"FIREBASE_APP_ID": "net.techbuz.ridehud"}, "must look like"),
            ({"FIREBASE_APP_ID": "1:999:android:0a1b"}, "different project"),
            ({"FIREBASE_PROJECT_NUMBER": "", "FIREBASE_APP_ID": ""}, "attestation provider"),
            ({"GOOGLE_SERVICE_ACCOUNT_EMAIL": "svc@example.iam.gserviceaccount.com"}, "set together"),
        ):
            with self.subTest(overrides=overrides), self.assertRaisesRegex(rwc.ConfigError, message):
                rwc.build_secrets_payload(_staging_env(**overrides))

    def test_play_products_need_a_service_account_and_disjoint_ids(self) -> None:
        with self.assertRaisesRegex(rwc.ConfigError, "verify receipts"):
            rwc.build_secrets_payload(_staging_env(PLAY_PRO_LIFETIME_IDS="life"))
        env = _staging_env(
            GOOGLE_SERVICE_ACCOUNT_EMAIL="svc@example.iam.gserviceaccount.com",
            GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY="test-pem",
            PLAY_PRO_SUBSCRIPTION_IDS="monthly, yearly",
            PLAY_PRO_LIFETIME_IDS="life",
        )
        self.assertEqual(rwc.build_secrets_payload(env)["PLAY_PRO_LIFETIME_IDS"], "life")
        with self.assertRaisesRegex(rwc.ConfigError, "must not share"):
            rwc.build_secrets_payload({**env, "PLAY_PRO_LIFETIME_IDS": "life,yearly"})

    def test_main_writes_0600_secrets_and_redacts_stdout(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            cfg_out = tmp_path / "wrangler.json"
            sec_out = tmp_path / "secrets.json"
            gh_out = tmp_path / "github_output.txt"

            env = _staging_env(TESTER_ACCOUNTS="RiderA,RiderB")
            old_env = dict(rwc.os.environ)
            rwc.os.environ.clear()
            rwc.os.environ.update(env)
            stdout = io.StringIO()
            try:
                with contextlib.redirect_stdout(stdout):
                    rc = rwc.main([
                        "--environment", "staging",
                        "--output-config", str(cfg_out),
                        "--output-secrets", str(sec_out),
                        "--github-output", str(gh_out),
                    ])
            finally:
                rwc.os.environ.clear()
                rwc.os.environ.update(old_env)

            self.assertEqual(rc, 0)
            for secret in ("ro-key-id", "ro-secret-val", "stadia-test-key", SAMPLE_ACCT, "RiderA"):
                self.assertNotIn(secret, stdout.getvalue() + cfg_out.read_text(encoding="utf-8"))
            self.assertEqual(json.loads(stdout.getvalue())["testers"], 2)
            self.assertEqual(stat.S_IMODE(sec_out.stat().st_mode), 0o600)
            self.assertEqual(json.loads(cfg_out.read_text(encoding="utf-8"))["name"], "staging")
            self.assertEqual(json.loads(sec_out.read_text(encoding="utf-8"))["STADIA_MAPS_API_KEY"], "stadia-test-key")
            gh_text = gh_out.read_text(encoding="utf-8")
            self.assertIn("worker_name=staging\n", gh_text)
            self.assertIn("smoke_base_url=https://staging-api.example.com\n", gh_text)


if __name__ == "__main__":
    unittest.main()
