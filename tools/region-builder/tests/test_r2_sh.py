"""infra/r2/r2.sh against a fake curl that records its argv and stdin and answers with canned Cloudflare API envelopes: what reaches the API for check, bucket and status, that every command can run twice, and that the API token reaches curl on stdin only."""

from __future__ import annotations

import json
import os
import stat
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
R2 = ROOT / "infra" / "r2" / "r2.sh"
ACCOUNT = "0123456789abcdef0123456789abcdef"
TOKEN = "cfat_topsecretTOKENvalue0123456789abcdefgh"
S3_KEY_ID = "r2keyid_dummy_aabbccddeeff"
S3_SECRET = "r2secret_dummy_998877665544"
API = f"/accounts/{ACCOUNT}"
BUCKET = f"{API}/r2/buckets/ridehud-packs"

FAKE_CURL = r'''#!/usr/bin/env python3
import json, os, sys
args = sys.argv[1:]
method, data, url, i = "GET", None, None, 0
while i < len(args):
    a = args[i]
    if a in ("-X", "--request"):
        method = args[i + 1]; i += 2
    elif a in ("--data-raw", "--data", "-d"):
        data = args[i + 1]; i += 2
    elif a in ("-H", "--header", "--max-time", "--config", "-K"):
        i += 2
    elif a.startswith("-"):
        i += 1
    else:
        url = a; i += 1
stdin = sys.stdin.read() if "--config" in args or "-K" in args else ""
root = "https://api.cloudflare.com/client/v4"
key = method + " " + (url[len(root):] if url and url.startswith(root) else str(url))
with open(os.environ["FAKE_LOG"], "a") as f:
    f.write(json.dumps({"argv": args, "stdin": stdin, "key": key, "data": data}) + "\n")
routes = json.load(open(os.environ["FAKE_ROUTES"]))
default = {"success": False, "errors": [{"code": 7003, "message": "No route for that URI"}], "messages": [], "result": None}
sys.stdout.write(json.dumps(routes.get(key, default)))
'''

FAKE_DOCKER = r'''#!/bin/sh
echo "docker $*" >>"$FAKE_LOG.docker"
for name in R2_ACCOUNT_ID R2_ACCESS_KEY_ID R2_SECRET_ACCESS_KEY R2_BUCKET; do
    eval "echo \"$name=\${$name:-}\"" >>"$FAKE_LOG.docker-env"
done
exit "${FAKE_DOCKER_RC:-0}"
'''


def ok(result) -> dict:
    return {"success": True, "errors": [], "messages": [], "result": result}


def err(code: int, message: str) -> dict:
    return {"success": False, "errors": [{"code": code, "message": message}], "messages": [], "result": None}


DEFAULT_MULTIPART_RULE = {"id": "Default Multipart Abort Rule", "enabled": True, "conditions": {"prefix": ""},
                          "abortMultipartUploadsTransition": {"condition": {"type": "Age", "maxAge": 604800}}}
OUR_RULE = {"id": "ridehud-abort-multipart-1d", "enabled": True, "conditions": {"prefix": ""},
            "abortMultipartUploadsTransition": {"condition": {"type": "Age", "maxAge": 86400}}}
BUCKET_RESULT = {"name": "ridehud-packs", "location": "APAC", "jurisdiction": "default", "storage_class": "Standard",
                 "creation_date": "2026-12-20T00:00:00.000Z"}


def healthy() -> dict:
    """A configured account: the bucket exists, r2.dev is off and the 1-day multipart rule is set."""
    return {
        f"GET {API}/tokens/verify": ok({"id": "tok1", "status": "active"}),
        f"GET {API}/r2/buckets?per_page=1": ok({"buckets": [BUCKET_RESULT]}),
        f"GET {BUCKET}": ok(BUCKET_RESULT),
        f"GET {BUCKET}/domains/managed": ok({"bucketId": "b1", "domain": "pub-abc.r2.dev", "enabled": False}),
        f"GET {BUCKET}/domains/custom": ok({"domains": []}),
        f"GET {BUCKET}/lifecycle": ok({"rules": [DEFAULT_MULTIPART_RULE, OUR_RULE]}),
        f"GET {API}/r2/metrics": ok({"standard": {"published": {"objects": 12, "payloadSize": 2_500_000_000, "metadataSize": 4000},
                                                  "uploaded": {"objects": 0, "payloadSize": 0, "metadataSize": 0}}}),
    }


class Harness:
    def __init__(self, tmp: Path) -> None:
        self.tmp = tmp
        self.bin = tmp / "bin"
        self.bin.mkdir()
        self.log = tmp / "calls.jsonl"
        self.routes_file = tmp / "routes.json"
        for name, text in (("curl", FAKE_CURL), ("docker", FAKE_DOCKER)):
            f = self.bin / name
            f.write_text(text)
            f.chmod(f.stat().st_mode | stat.S_IXUSR)
        bash = os.environ.get("RIDEHUD_TEST_BASH")
        if bash:
            # keys runs build.sh with the bash on PATH; this makes it the bash under test
            (self.bin / "bash").symlink_to(bash)
        self.routes = healthy()

    def run(self, *argv: str, **env: str) -> subprocess.CompletedProcess[str]:
        self.routes_file.write_text(json.dumps(self.routes))
        base = {k: v for k, v in os.environ.items() if not k.startswith(("CLOUDFLARE_", "R2_"))}
        full = {**base, "PATH": f"{self.bin}:{os.environ['PATH']}", "FAKE_LOG": str(self.log),
                "FAKE_ROUTES": str(self.routes_file), "CLOUDFLARE_ACCOUNT_ID": ACCOUNT, "CLOUDFLARE_API_TOKEN": TOKEN,
                "DOCKER": str(self.bin / "docker"), "RIDEHUD_DATA_DIR": str(self.tmp / "data"),
                "RIDEHUD_IMAGE": "ridehud-region-builder:dev", **env}
        full = {k: v for k, v in full.items() if v is not None}
        return subprocess.run(["sh", str(R2), *argv], capture_output=True, text=True, check=False, env=full)

    def calls(self) -> list[dict]:
        return [json.loads(line) for line in self.log.read_text().splitlines()] if self.log.exists() else []

    def keys(self) -> list[str]:
        return [c["key"] for c in self.calls()]

    def writes(self) -> list[str]:
        return [k for k in self.keys() if not k.startswith("GET ")]

    def body(self, key: str) -> dict:
        found = [c for c in self.calls() if c["key"] == key]
        assert found, f"no call {key!r} in {self.keys()}"
        return json.loads(found[-1]["data"])


@pytest.fixture
def h(tmp_path: Path) -> Harness:
    return Harness(tmp_path)


def assert_token_on_stdin_only(h: Harness, r: subprocess.CompletedProcess[str]) -> None:
    calls = h.calls()
    assert calls, "curl was never called"
    for c in calls:
        assert TOKEN not in " ".join(c["argv"]), f"the token reached curl's argv: {c['argv']}"
        assert c["argv"][-2:-1] == ["-"] and "--config" in c["argv"], c["argv"]
        assert c["stdin"] == f'header = "Authorization: Bearer {TOKEN}"\n'
    assert TOKEN not in r.stdout + r.stderr


def test_check_verifies_an_account_token_and_lists_r2(h: Harness) -> None:
    r = h.run("check")
    assert r.returncode == 0, r.stderr
    assert h.keys() == [f"GET {API}/tokens/verify", f"GET {API}/r2/buckets?per_page=1", f"GET {BUCKET}"]
    assert "account API token, active" in r.stdout
    assert "reachable; the token can read R2" in r.stdout
    assert "exists, location APAC" in r.stdout
    assert_token_on_stdin_only(h, r)


def test_check_falls_back_to_the_user_token_endpoint(h: Harness) -> None:
    h.routes[f"GET {API}/tokens/verify"] = err(1000, "Invalid API Token")
    h.routes["GET /user/tokens/verify"] = ok({"id": "tok2", "status": "active", "expires_on": "2027-06-01T00:00:00Z"})
    r = h.run("check")
    assert r.returncode == 0, r.stderr
    assert h.keys()[:2] == [f"GET {API}/tokens/verify", "GET /user/tokens/verify"]
    assert "user API token, active, expires 2027-06-01T00:00:00Z" in r.stdout
    assert_token_on_stdin_only(h, r)


def test_check_fails_with_cloudflares_message_when_no_endpoint_verifies(h: Harness) -> None:
    h.routes[f"GET {API}/tokens/verify"] = err(1000, "Invalid API Token")
    h.routes["GET /user/tokens/verify"] = err(1000, "Invalid API Token")
    r = h.run("check")
    assert r.returncode == 1
    assert "1000 Invalid API Token" in r.stderr
    assert not any("/r2/" in k for k in h.keys())


def test_check_refuses_a_disabled_token(h: Harness) -> None:
    h.routes[f"GET {API}/tokens/verify"] = ok({"id": "tok1", "status": "disabled"})
    r = h.run("check")
    assert r.returncode == 1
    assert "disabled, not active" in r.stderr


def test_check_explains_an_account_without_r2(h: Harness) -> None:
    h.routes[f"GET {API}/r2/buckets?per_page=1"] = err(10042, "Please enable R2 through the Cloudflare Dashboard.")
    r = h.run("check")
    assert r.returncode == 1
    assert "R2 is not enabled on this account" in r.stderr


def test_check_fails_when_the_token_cannot_read_r2(h: Harness) -> None:
    h.routes[f"GET {API}/r2/buckets?per_page=1"] = err(10000, "Authentication error")
    r = h.run("check")
    assert r.returncode == 1
    assert "cannot list R2 buckets" in r.stderr and "10000 Authentication error" in r.stderr


def test_check_reports_a_missing_bucket_without_creating_it(h: Harness) -> None:
    h.routes[f"GET {BUCKET}"] = err(10006, "The specified bucket does not exist.")
    r = h.run("check")
    assert r.returncode == 0, r.stderr
    assert "missing; next: sh tools/region-builder/infra/r2/r2.sh bucket" in r.stdout
    assert h.writes() == []


def test_bucket_creates_with_the_apac_hint_turns_r2_dev_off_and_adds_the_lifecycle_rule(h: Harness) -> None:
    h.routes[f"GET {BUCKET}"] = err(10006, "The specified bucket does not exist.")
    h.routes[f"POST {API}/r2/buckets"] = ok({**BUCKET_RESULT, "location": "APAC"})
    h.routes[f"GET {BUCKET}/domains/managed"] = ok({"bucketId": "b1", "domain": "pub-abc.r2.dev", "enabled": True})
    h.routes[f"PUT {BUCKET}/domains/managed"] = ok({"bucketId": "b1", "domain": "pub-abc.r2.dev", "enabled": False})
    h.routes[f"GET {BUCKET}/lifecycle"] = ok({"rules": [DEFAULT_MULTIPART_RULE]})
    h.routes[f"PUT {BUCKET}/lifecycle"] = ok({})
    r = h.run("bucket")
    assert r.returncode == 0, r.stderr
    assert h.writes() == [f"POST {API}/r2/buckets", f"PUT {BUCKET}/domains/managed", f"PUT {BUCKET}/lifecycle"]
    assert h.body(f"POST {API}/r2/buckets") == {"name": "ridehud-packs", "locationHint": "apac"}
    assert h.body(f"PUT {BUCKET}/domains/managed") == {"enabled": False}
    # PUT replaces every rule, so the default 7-day rule must survive next to ours
    assert h.body(f"PUT {BUCKET}/lifecycle") == {"rules": [DEFAULT_MULTIPART_RULE, OUR_RULE]}
    assert "created ridehud-packs, location APAC" in r.stdout
    assert "turned off https://pub-abc.r2.dev" in r.stdout
    assert f"https://{ACCOUNT}.r2.cloudflarestorage.com" in r.stdout
    assert_token_on_stdin_only(h, r)


def test_bucket_run_again_changes_nothing(h: Harness) -> None:
    r = h.run("bucket")
    assert r.returncode == 0, r.stderr
    assert h.writes() == []
    assert "ridehud-packs exists, location apac" in r.stdout
    assert "already off" in r.stdout
    assert "a rule already aborts them within a day" in r.stdout
    assert r.stderr == ""


def test_bucket_replaces_a_stale_rule_of_ours_and_keeps_the_others(h: Harness) -> None:
    other = {"id": "logs", "enabled": True, "conditions": {"prefix": "logs/"},
             "deleteObjectsTransition": {"condition": {"type": "Age", "maxAge": 2592000}}}
    stale = {**OUR_RULE, "enabled": False}
    h.routes[f"GET {BUCKET}/lifecycle"] = ok({"rules": [other, stale]})
    h.routes[f"PUT {BUCKET}/lifecycle"] = ok({})
    r = h.run("bucket")
    assert r.returncode == 0, r.stderr
    assert h.body(f"PUT {BUCKET}/lifecycle") == {"rules": [other, OUR_RULE]}


def test_bucket_flags_choose_the_name_and_hint(h: Harness) -> None:
    other = f"{API}/r2/buckets/ridehud-packs-staging"
    h.routes[f"GET {other}"] = err(10006, "The specified bucket does not exist.")
    h.routes[f"POST {API}/r2/buckets"] = ok({**BUCKET_RESULT, "name": "ridehud-packs-staging", "location": "WEUR"})
    h.routes[f"GET {other}/domains/managed"] = ok({"bucketId": "b2", "domain": "pub-x.r2.dev", "enabled": False})
    h.routes[f"GET {other}/domains/custom"] = ok({"domains": []})
    h.routes[f"GET {other}/lifecycle"] = ok({"rules": [OUR_RULE]})
    r = h.run("bucket", "--bucket", "ridehud-packs-staging", "--location-hint", "weur")
    assert r.returncode == 0, r.stderr
    assert h.body(f"POST {API}/r2/buckets") == {"name": "ridehud-packs-staging", "locationHint": "weur"}
    assert not any("buckets/ridehud-packs/" in k or k.endswith("buckets/ridehud-packs") for k in h.keys())


def test_bucket_name_also_comes_from_r2_bucket(h: Harness) -> None:
    h.run("check", R2_BUCKET="ridehud-packs-dev")
    assert h.keys()[-1] == f"GET {API}/r2/buckets/ridehud-packs-dev"


def test_an_existing_bucket_elsewhere_is_left_where_it_is_with_a_note(h: Harness) -> None:
    h.routes[f"GET {BUCKET}"] = ok({**BUCKET_RESULT, "location": "WNAM"})
    r = h.run("bucket")
    assert r.returncode == 0, r.stderr
    assert h.writes() == []
    assert "stays in wnam" in r.stderr


def test_a_failed_create_stops_before_anything_else(h: Harness) -> None:
    h.routes[f"GET {BUCKET}"] = err(10006, "The specified bucket does not exist.")
    h.routes[f"POST {API}/r2/buckets"] = err(10000, "Authentication error")
    r = h.run("bucket")
    assert r.returncode == 1
    assert "POST /r2/buckets: 10000 Authentication error" in r.stderr
    assert h.keys()[-1] == f"POST {API}/r2/buckets"


def test_a_failed_lifecycle_read_never_overwrites_the_rules(h: Harness) -> None:
    h.routes[f"GET {BUCKET}/lifecycle"] = err(10001, "Internal error")
    r = h.run("bucket")
    assert r.returncode == 1
    assert "10001 Internal error" in r.stderr
    assert f"PUT {BUCKET}/lifecycle" not in h.keys()


def test_a_non_json_answer_is_reported_not_parsed_as_success(h: Harness) -> None:
    h.routes = {}
    (h.bin / "curl").write_text("#!/bin/sh\ncat >/dev/null\necho '<html>502 Bad Gateway</html>'\n")
    r = h.run("bucket")
    assert r.returncode == 1
    assert "no JSON from the Cloudflare API" in r.stderr


def test_custom_domains_are_reported_and_left_alone(h: Harness) -> None:
    h.routes[f"GET {BUCKET}/domains/custom"] = ok({"domains": [
        {"domain": "packs.example.com", "enabled": True, "status": {"ownership": "active", "ssl": "active"}}]})
    r = h.run("bucket")
    assert r.returncode == 0, r.stderr
    assert "packs.example.com enabled" in r.stderr
    assert h.writes() == []


def test_status_shows_location_access_lifecycle_and_metrics(h: Harness) -> None:
    h.routes[f"GET {BUCKET}/domains/custom"] = ok({"domains": [
        {"domain": "packs.example.com", "enabled": False, "status": {"ownership": "active", "ssl": "active"}}]})
    r = h.run("status")
    assert r.returncode == 0, r.stderr
    for part in ("location: APAC", "jurisdiction: default", "r2.dev: off",
                 "custom domains: packs.example.com disabled (ownership active, ssl active)",
                 "ridehud-abort-multipart-1d: enabled, prefix '': abort incomplete multipart uploads after 1 day\n",
                 "Default Multipart Abort Rule: enabled, prefix '': abort incomplete multipart uploads after 7 days",
                 "standard published: 12 objects, 2.5 GB data"):
        assert part in r.stdout, part
    assert h.writes() == []
    assert_token_on_stdin_only(h, r)


def test_status_flags_a_public_r2_dev_url_and_survives_missing_metrics(h: Harness) -> None:
    h.routes[f"GET {BUCKET}/domains/managed"] = ok({"bucketId": "b1", "domain": "pub-abc.r2.dev", "enabled": True})
    h.routes[f"GET {API}/r2/metrics"] = err(10000, "Authentication error")
    r = h.run("status")
    assert r.returncode == 0, r.stderr
    assert "r2.dev: ON at https://pub-abc.r2.dev" in r.stdout
    assert "not available: 10000 Authentication error" in r.stdout


def test_status_of_a_missing_bucket_points_at_bucket(h: Harness) -> None:
    h.routes[f"GET {BUCKET}"] = err(10006, "The specified bucket does not exist.")
    r = h.run("status")
    assert r.returncode == 1
    assert "r2.sh bucket" in r.stderr


@pytest.mark.parametrize("argv", [("--bucket", "RideHud-Packs", "check"), ("--bucket", "ab", "check"),
                                  ("--bucket", "ridehud-", "check"), ("--bucket", "a/b", "check"),
                                  ("--bucket", "x" * 64, "check"), ("--location-hint", "mars", "bucket")])
def test_bad_names_and_hints_reach_nothing(h: Harness, argv: tuple[str, ...]) -> None:
    r = h.run(*argv)
    assert r.returncode == 1
    assert h.calls() == []


@pytest.mark.parametrize("env", [{"CLOUDFLARE_API_TOKEN": None}, {"CLOUDFLARE_ACCOUNT_ID": None},
                                 {"CLOUDFLARE_ACCOUNT_ID": "not-an-account"},
                                 {"CLOUDFLARE_API_TOKEN": 'abc"\nurl = "https://evil.example'},
                                 {"CLOUDFLARE_API_TOKEN": "abc\\def"}])
def test_missing_or_unsafe_credentials_reach_nothing(h: Harness, env: dict) -> None:
    r = h.run("check", **env)
    assert r.returncode == 1
    assert h.calls() == []


def test_unknown_commands_and_flags_print_the_usage(h: Harness) -> None:
    for argv in (("launch",), ("--zone", "x", "check"), ()):
        r = h.run(*argv)
        assert r.returncode == 2, argv
        assert "check     the admin API token verifies" in r.stderr
    assert h.calls() == []


def test_keys_runs_check_r2_in_the_image_with_the_keys_in_the_environment_only(h: Harness) -> None:
    r = h.run("keys", R2_ACCESS_KEY_ID=S3_KEY_ID, R2_SECRET_ACCESS_KEY=S3_SECRET, CLOUDFLARE_API_TOKEN=None)
    assert r.returncode == 0, r.stderr
    docker = Path(f"{h.log}.docker").read_text()
    assert " build " not in docker, "keys must reuse the image (--no-build)"
    assert docker.strip().endswith("ridehud-region-builder:dev check-r2")
    for name in ("R2_ACCOUNT_ID", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY", "R2_BUCKET"):
        assert f"-e {name} " in docker
    for secret in (S3_KEY_ID, S3_SECRET):
        assert secret not in docker, "an S3 key reached docker's argv"
        assert secret not in r.stdout + r.stderr
    env = Path(f"{h.log}.docker-env").read_text().splitlines()
    assert f"R2_ACCOUNT_ID={ACCOUNT}" in env, "R2_ACCOUNT_ID defaults to CLOUDFLARE_ACCOUNT_ID"
    assert f"R2_SECRET_ACCESS_KEY={S3_SECRET}" in env
    assert "R2_BUCKET=ridehud-packs" in env
    assert h.calls() == [], "keys needs no Cloudflare API call"


def test_keys_passes_on_the_check_failure(h: Harness) -> None:
    r = h.run("keys", "--bucket", "ridehud-packs-dev", R2_ACCESS_KEY_ID=S3_KEY_ID, R2_SECRET_ACCESS_KEY=S3_SECRET,
              FAKE_DOCKER_RC="1")
    assert r.returncode == 1
    assert "R2_BUCKET=ridehud-packs-dev" in Path(f"{h.log}.docker-env").read_text()


def test_keys_needs_the_s3_keys(h: Harness) -> None:
    r = h.run("keys", R2_ACCESS_KEY_ID=S3_KEY_ID)
    assert r.returncode == 1
    assert "R2_SECRET_ACCESS_KEY" in r.stderr
    assert not Path(f"{h.log}.docker").exists()
