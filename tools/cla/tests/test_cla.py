"""Unit tests for tools/cla/cla.py and CLA workflow invariants."""

from __future__ import annotations

import base64
import io
import contextlib
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import cla  # noqa: E402

REPO_ROOT = Path(__file__).resolve().parents[3]
VALID_SHA256 = "a" * 64
OTHER_SHA256 = "b" * 64


class FakeGitHubClient:
    def __init__(self, responses: dict[tuple[str, str], object] | None = None) -> None:
        self.responses: dict[tuple[str, str], object] = dict(responses or {})
        self.calls: list[tuple[str, str, dict | None]] = []

    def request(self, method: str, path: str, body: dict | None = None, allow_404: bool = False):
        self.calls.append((method, path, body))
        key = (method, path)
        if key in self.responses:
            val = self.responses[key]
            if isinstance(val, list):
                if not val:
                    raise AssertionError(f"Exhausted scripted responses for {method} {path}")
                item = val.pop(0)
                if isinstance(item, Exception):
                    raise item
                return item
            if isinstance(val, Exception):
                raise val
            return val
        if allow_404:
            return None
        raise AssertionError(f"Unexpected GitHub API call: {method} {path}")

    def paginate(self, path: str) -> list:
        key = ("GET", path)
        if key in self.responses:
            return list(self.responses[key])  # type: ignore[arg-type]
        return []


def sample_pr(
    owner_id: int = 100,
    author_id: int = 200,
    author_login: str = "alice",
    state: str = "open",
    head_sha: str = "abc123def456",
    commits_count: int | None = None,
) -> dict:
    pr: dict = {
        "number": 42,
        "state": state,
        "head": {"sha": head_sha},
        "base": {"repo": {"owner": {"id": owner_id, "login": "karuppusamy-d"}}},
        "user": {"id": author_id, "login": author_login, "type": "User"},
    }
    if commits_count is not None:
        pr["commits"] = commits_count
    return pr


def sample_commit(
    sha: str = "1111111",
    author_id: int | None = 200,
    author_login: str | None = "alice",
    email: str = "alice@example.com",
    message: str = "feat(app): add helper",
    user_type: str = "User",
) -> dict:
    gh_author = None if author_id is None else {"id": author_id, "login": author_login, "type": user_type}
    return {
        "sha": sha,
        "author": gh_author,
        "commit": {"author": {"email": email}, "message": message},
    }


def make_meta(version: str = "1.0", sha256: str = VALID_SHA256) -> cla.ClaMetadata:
    return cla.ClaMetadata(version=version, sha256=sha256, sign_phrase=f"I have read and agree to the RideHud CLA v{version}")


def make_entry(
    github_id: int,
    github_login: str = "alice",
    version: str = "1.0",
    sha256: str = VALID_SHA256,
    signed_at: str = "2026-12-21T00:00:00Z",
) -> dict:
    return {
        "github_id": github_id,
        "github_login": github_login,
        "cla_version": version,
        "cla_sha256": sha256,
        "signed_at": signed_at,
    }


class ClaToolTests(unittest.TestCase):
    def test_load_cla_metadata_from_repo_file(self) -> None:
        meta = cla.load_cla_metadata(REPO_ROOT / "CLA.md")
        self.assertEqual(meta.version, "1.0")
        self.assertEqual(meta.sign_phrase, "I have read and agree to the RideHud CLA v1.0")
        self.assertEqual(meta.signatures_path, "signatures/v1.0/cla.json")
        self.assertEqual(len(meta.sha256), 64)

    def test_matches_sign_phrase_strictly_and_recheck(self) -> None:
        meta = make_meta()
        self.assertTrue(cla.matches_sign_phrase("  I have read and agree to the RideHud CLA v1.0 \n", meta))
        self.assertFalse(cla.matches_sign_phrase("I have read and agree to the RideHud CLA v1.0.", meta))
        self.assertFalse(cla.matches_sign_phrase("i have read and agree to the ridehud cla v1.0", meta))
        self.assertFalse(cla.matches_sign_phrase("I agree to the CLA", meta))
        self.assertTrue(cla.matches_recheck(" recheck \n"))
        self.assertFalse(cla.matches_recheck("please recheck"))

    def test_owner_and_verified_bots_are_exempt(self) -> None:
        client = FakeGitHubClient()
        pr = sample_pr(owner_id=100, author_id=100, author_login="karuppusamy-d")
        commits = [
            sample_commit(sha="aaaaaaa", author_id=100, author_login="karuppusamy-d", email="owner@example.com"),
            sample_commit(
                sha="bbbbbbb",
                author_id=999,
                author_login="dependabot[bot]",
                email="49699333+dependabot[bot]@users.noreply.github.com",
                user_type="Bot",
            ),
        ]
        required, unlinked_commits, unlinked_coauthors = cla.collect_pr_contributors(client, "o/r", pr, commits)
        self.assertEqual(required, [])
        self.assertEqual(unlinked_commits, [])
        self.assertEqual(unlinked_coauthors, [])

    def test_unlinked_spoofed_bot_emails_are_not_exempt_and_hide_raw_emails(self) -> None:
        client = FakeGitHubClient()
        pr = sample_pr(owner_id=100, author_id=200, author_login="alice")
        commits = [
            sample_commit(sha="aaaaaaa11", author_id=None, author_login=None, email="x[bot]@evil.test"),
            sample_commit(sha="bbbbbbb22", author_id=None, author_login=None, email="noreply@github.com"),
        ]
        required, unlinked_commits, unlinked_coauthors = cla.collect_pr_contributors(client, "o/r", pr, commits)
        self.assertEqual(required, [cla.Contributor(github_id=200, github_login="alice")])
        self.assertEqual(unlinked_commits, ["aaaaaaa", "bbbbbbb"])
        self.assertEqual(unlinked_coauthors, [])
        comment = cla.render_bot_comment(
            "o/r",
            make_meta(),
            cla.CheckResult(tuple(required), (), tuple(required), tuple(unlinked_commits), ()),
            cla_commit_sha="deadbeef",
            pr_opener_id=200,
        )
        self.assertNotIn("evil.test", comment)
        self.assertNotIn("noreply@github.com", comment)
        self.assertIn("https://github.com/o/r/blob/deadbeef/CLA.md", comment)

    def test_collects_commit_authors_and_verifies_noreply_coauthors(self) -> None:
        client = FakeGitHubClient(
            responses={
                ("GET", "/user/201"): {"id": 201, "login": "bob", "type": "User"},
                ("GET", "/users/charlie"): {"id": 300, "login": "charlie", "type": "User"},
                ("GET", "/user/404"): {"id": 404, "login": "real-owner", "type": "User"},
                ("GET", "/user/500"): {"id": 500, "login": "helper[bot]", "type": "Bot"},
            }
        )
        pr = sample_pr(owner_id=100, author_id=200, author_login="alice")
        commits = [
            sample_commit(
                sha="aaaaaaa",
                author_id=200,
                author_login="alice",
                message=(
                    "feat(wear): tune haptic pulse\n\n"
                    "Co-authored-by: Bob <201+bob@users.noreply.github.com>\n"
                    "Co-authored-by: Charlie <charlie@users.noreply.github.com>\n"
                    "Co-authored-by: Spoof <404+someone-else@users.noreply.github.com>\n"
                    "Co-authored-by: Helper <500+helper[bot]@users.noreply.github.com>\n"
                    "Co-authored-by: Bad <bad@example.com> trailing\n"
                ),
            )
        ]
        required, unlinked_commits, unlinked_coauthors = cla.collect_pr_contributors(client, "o/r", pr, commits)
        self.assertEqual(
            required,
            [
                cla.Contributor(github_id=200, github_login="alice"),
                cla.Contributor(github_id=201, github_login="bob"),
                cla.Contributor(github_id=300, github_login="charlie"),
            ],
        )
        self.assertEqual(unlinked_commits, [])
        self.assertEqual(
            unlinked_coauthors,
            [
                "aaaaaaa (malformed Co-authored-by trailer)",
                "aaaaaaa (unverified Co-authored-by noreply address)",
            ],
        )

    def test_bot_comment_only_mentions_pr_opener(self) -> None:
        result = cla.CheckResult(
            required=(cla.Contributor(200, "alice"), cla.Contributor(201, "bob")),
            signed=(),
            unsigned=(cla.Contributor(200, "alice"), cla.Contributor(201, "bob")),
            unlinked_commits=(),
            unlinked_coauthors=(),
        )
        comment = cla.render_bot_comment("o/r", make_meta(), result, cla_commit_sha="1234567", pr_opener_id=200)
        self.assertIn("@alice", comment)
        self.assertIn("`bob`", comment)
        self.assertNotIn("@bob", comment)

    def test_flags_unlinked_commit_and_unlinked_coauthor_without_leaking_emails(self) -> None:
        client = FakeGitHubClient()
        pr = sample_pr(owner_id=100, author_id=200, author_login="alice")
        commits = [
            sample_commit(
                sha="deadbeef1234",
                author_id=None,
                author_login=None,
                email="mystery@example.org",
                message="fix(app): tweak\n\nCo-authored-by: Unlinked <unlinked@example.org>\n",
            )
        ]
        required, unlinked_commits, unlinked_coauthors = cla.collect_pr_contributors(client, "o/r", pr, commits)
        self.assertEqual(required, [cla.Contributor(github_id=200, github_login="alice")])
        self.assertEqual(unlinked_commits, ["deadbee"])
        self.assertEqual(unlinked_coauthors, ["deadbee (unlinked Co-authored-by trailer)"])

    def test_evaluate_pr_enforces_github_id_version_and_sha256(self) -> None:
        meta = make_meta(version="1.0", sha256=VALID_SHA256)
        ledger = {
            "cla_version": "1.0",
            "signatures": [
                make_entry(200, "alice-old-handle", version="1.0", sha256=VALID_SHA256),
                make_entry(201, "bob", version="1.0", sha256=OTHER_SHA256),
                make_entry(202, "carol", version="0.9", sha256=VALID_SHA256),
                {"github_id": 203, "github_login": "dave", "cla_version": "1.0"},
            ],
        }
        required = [
            cla.Contributor(github_id=200, github_login="alice-new-handle"),
            cla.Contributor(github_id=201, github_login="bob"),
            cla.Contributor(github_id=202, github_login="carol"),
            cla.Contributor(github_id=203, github_login="dave"),
        ]
        res = cla.evaluate_pr(required, [], [], ledger, meta)
        self.assertFalse(res.ok)
        self.assertEqual(res.signed, (cla.Contributor(github_id=200, github_login="alice-new-handle"),))
        self.assertEqual(
            res.unsigned,
            (
                cla.Contributor(github_id=201, github_login="bob"),
                cla.Contributor(github_id=202, github_login="carol"),
                cla.Contributor(github_id=203, github_login="dave"),
            ),
        )

    def test_load_signatures_ledger_validates_schema_and_uses_blob_fallback(self) -> None:
        meta = make_meta()
        valid_ledger = {"cla_version": "1.0", "signatures": [make_entry(200)]}
        encoded = base64.b64encode(json.dumps(valid_ledger).encode("utf-8")).decode("ascii")
        # GitHub Contents API returns encoding "none" with empty content for files over 1 MB.
        blob_client = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/contents/signatures/v1.0/cla.json?ref=cla-signatures"): {
                    "sha": "blobsha1",
                    "encoding": "none",
                    "content": "",
                },
                ("GET", "/repos/o/r/git/blobs/blobsha1"): {"encoding": "base64", "content": encoded},
            }
        )
        loaded, sha = cla.load_signatures_ledger(blob_client, "o/r", meta, "cla-signatures")
        self.assertEqual(loaded, valid_ledger)
        self.assertEqual(sha, "blobsha1")

        bad_encoding_client = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/contents/signatures/v1.0/cla.json?ref=cla-signatures"): {
                    "sha": "blobsha1",
                    "encoding": "utf-8",
                    "content": "{}",
                },
            }
        )
        with self.assertRaises(ValueError):
            cla.load_signatures_ledger(bad_encoding_client, "o/r", meta, "cla-signatures")

        bad_blob_client = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/contents/signatures/v1.0/cla.json?ref=cla-signatures"): {
                    "sha": "blobsha1",
                    "encoding": "none",
                    "content": "",
                },
                ("GET", "/repos/o/r/git/blobs/blobsha1"): {"encoding": "none", "content": encoded},
            }
        )
        with self.assertRaises(ValueError):
            cla.load_signatures_ledger(bad_blob_client, "o/r", meta, "cla-signatures")

        bad_payload = base64.b64encode(json.dumps({"cla_version": "1.0", "signatures": [{"github_id": 200}]}).encode("utf-8")).decode("ascii")
        bad_client = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/contents/signatures/v1.0/cla.json?ref=cla-signatures"): {
                    "sha": "badsha",
                    "encoding": "base64",
                    "content": bad_payload,
                }
            }
        )
        with self.assertRaises(ValueError):
            cla.load_signatures_ledger(bad_client, "o/r", meta, "cla-signatures")

    def test_record_signature_deduplicates_by_sha256_and_records_evidence(self) -> None:
        meta_v1 = make_meta(version="1.0", sha256=VALID_SHA256)
        meta_v1_edited = make_meta(version="1.0", sha256=OTHER_SHA256)
        ledger: dict = {"cla_version": "1.0", "signatures": []}
        first = cla.record_signature(
            ledger,
            meta_v1,
            200,
            "alice",
            42,
            9001,
            "https://example.com/c/9001",
            signed_at="2026-12-21T00:00:00Z",
            comment_created_at="2026-12-20T23:59:55Z",
            accepted_statement=meta_v1.sign_phrase,
            cla_commit_sha="cafebabe",
            pr_head_sha="deadbeef",
            author_association="CONTRIBUTOR",
        )
        dup = cla.record_signature(ledger, meta_v1, 200, "alice", 42, 9002, "https://example.com/c/9002")
        new_digest = cla.record_signature(ledger, meta_v1_edited, 200, "alice", 42, 9003, "https://example.com/c/9003")
        self.assertTrue(first)
        self.assertFalse(dup)
        self.assertTrue(new_digest)
        entry = ledger["signatures"][0]
        self.assertEqual(entry["cla_sha256"], VALID_SHA256)
        self.assertEqual(entry["cla_commit_sha"], "cafebabe")
        self.assertEqual(entry["accepted_statement"], meta_v1.sign_phrase)
        self.assertEqual(entry["comment_created_at"], "2026-12-20T23:59:55Z")
        self.assertEqual(entry["pr_head_sha"], "deadbeef")
        self.assertEqual(entry["author_association"], "CONTRIBUTOR")

    def test_record_signature_with_retry_handles_409_and_422_conflicts(self) -> None:
        meta = make_meta()
        existing_bob = {"cla_version": "1.0", "signatures": [make_entry(201, "bob")]}
        bob_b64 = base64.b64encode(json.dumps(existing_bob).encode("utf-8")).decode("ascii")
        client_409 = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/contents/signatures/v1.0/cla.json?ref=cla-signatures"): [
                    None,
                    {"sha": "sha-after-bob", "encoding": "base64", "content": bob_b64},
                ],
                ("GET", "/repos/o/r/git/ref/heads/cla-signatures"): [
                    {"ref": "refs/heads/cla-signatures"},
                    {"ref": "refs/heads/cla-signatures"},
                ],
                ("PUT", "/repos/o/r/contents/signatures/v1.0/cla.json"): [
                    cla.GitHubApiError(409, "conflict", "https://api.github.com/put"),
                    {"commit": {"sha": "commit-ok"}},
                ],
            }
        )
        ledger, added = cla.record_signature_with_retry(
            client=client_409,
            repo="o/r",
            cla=meta,
            signatures_branch="cla-signatures",
            github_id=200,
            github_login="alice",
            pr_number=42,
            comment_id=9001,
            comment_url="https://example.com/c/9001",
        )
        self.assertTrue(added)
        self.assertEqual([e["github_id"] for e in ledger["signatures"]], [201, 200])

        client_422 = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/contents/signatures/v1.0/cla.json?ref=cla-signatures"): [
                    None,
                    {"sha": "sha-bootstrapped", "encoding": "base64", "content": bob_b64},
                ],
                ("GET", "/repos/o/r/git/ref/heads/cla-signatures"): [
                    None,
                    {"ref": "refs/heads/cla-signatures"},
                ],
                ("POST", "/repos/o/r/git/blobs"): {"sha": "blob1"},
                ("POST", "/repos/o/r/git/trees"): {"sha": "tree1"},
                ("POST", "/repos/o/r/git/commits"): {"sha": "commit1"},
                ("POST", "/repos/o/r/git/refs"): cla.GitHubApiError(422, "Reference already exists", "https://api.github.com/refs"),
                ("PUT", "/repos/o/r/contents/signatures/v1.0/cla.json"): {"commit": {"sha": "commit-ok"}},
            }
        )
        ledger_422, added_422 = cla.record_signature_with_retry(
            client=client_422,
            repo="o/r",
            cla=meta,
            signatures_branch="cla-signatures",
            github_id=200,
            github_login="alice",
            pr_number=42,
            comment_id=9002,
            comment_url="https://example.com/c/9002",
        )
        self.assertTrue(added_422)
        self.assertEqual([e["github_id"] for e in ledger_422["signatures"]], [201, 200])

    def test_save_signatures_bootstraps_orphan_branch_when_missing(self) -> None:
        meta = make_meta()
        client = FakeGitHubClient(
            responses={
                ("POST", "/repos/o/r/git/blobs"): {"sha": "blob1"},
                ("POST", "/repos/o/r/git/trees"): {"sha": "tree1"},
                ("POST", "/repos/o/r/git/commits"): {"sha": "commit1"},
                ("POST", "/repos/o/r/git/refs"): {"ref": "refs/heads/cla-signatures"},
            }
        )
        cla.save_signatures_ledger(
            client=client,
            repo="o/r",
            cla=meta,
            signatures_branch="cla-signatures",
            ledger={"cla_version": "1.0", "signatures": []},
            file_sha=None,
            commit_message="chore(cla): record v1.0 signature",
        )
        self.assertEqual(client.calls[3][2]["parents"], [])

    def test_upsert_bot_comment_ignores_human_comment_with_marker(self) -> None:
        client = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/issues/42/comments"): [
                    {
                        "id": 11,
                        "body": f"{cla.BOT_COMMENT_MARKER}\nfake prompt from human",
                        "user": {"type": "User", "login": "mallory"},
                    }
                ],
                ("POST", "/repos/o/r/issues/42/comments"): {"id": 12},
            }
        )
        cla.upsert_bot_comment(client, "o/r", 42, f"{cla.BOT_COMMENT_MARKER}\nreal prompt", create_if_missing=True)
        self.assertEqual([(m, p) for m, p, _ in client.calls], [("POST", "/repos/o/r/issues/42/comments")])

    def test_rerun_failed_pr_checks_filters_workflow_picks_newest_and_skips_in_progress(self) -> None:
        client = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/actions/workflows/pr-checks.yml/runs?head_sha=abc123&event=pull_request&per_page=20"): {
                    "workflow_runs": [
                        {"id": 10, "run_number": 1, "head_sha": "abc123", "status": "completed", "conclusion": "failure", "pull_requests": [{"number": 42}]},
                        {"id": 12, "run_number": 2, "head_sha": "abc123", "status": "in_progress", "conclusion": None, "pull_requests": [{"number": 42}]},
                    ]
                }
            }
        )
        self.assertFalse(cla.rerun_failed_pr_checks(client, "o/r", "abc123", pr_number=42))

        client_retry = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/actions/workflows/pr-checks.yml/runs?head_sha=abc123&event=pull_request&per_page=20"): {
                    "workflow_runs": [
                        {"id": 10, "run_number": 1, "head_sha": "abc123", "status": "completed", "conclusion": "failure", "pull_requests": [{"number": 42}]},
                        {"id": 15, "run_number": 2, "head_sha": "abc123", "status": "completed", "conclusion": "failure", "pull_requests": [{"number": 42}]},
                    ]
                },
                ("POST", "/repos/o/r/actions/runs/15/rerun-failed-jobs"): None,
            }
        )
        self.assertTrue(cla.rerun_failed_pr_checks(client_retry, "o/r", "abc123", pr_number=42))
        self.assertEqual(client_retry.calls[-1][:2], ("POST", "/repos/o/r/actions/runs/15/rerun-failed-jobs"))

    def test_paginate_fetches_multiple_pages(self) -> None:
        client = cla.GitHubClient(token="")
        calls: list[str] = []

        def fake_request(method: str, path: str, body: dict | None = None, allow_404: bool = False):
            calls.append(path)
            if path.endswith("page=1"):
                return [{"n": i} for i in range(100)]
            if path.endswith("page=2"):
                return [{"n": 100}, {"n": 101}]
            return []

        client.request = fake_request  # type: ignore[method-assign]
        items = client.paginate("/repos/o/r/pulls/42/commits")
        self.assertEqual(len(items), 102)
        self.assertEqual(
            calls,
            [
                "/repos/o/r/pulls/42/commits?per_page=100&page=1",
                "/repos/o/r/pulls/42/commits?per_page=100&page=2",
            ],
        )

    def test_cmd_check_fails_on_head_sha_mismatch_and_incomplete_commits(self) -> None:
        cla_file = str(REPO_ROOT / "CLA.md")
        client_mismatch = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/pulls/42"): sample_pr(head_sha="newhead999"),
            }
        )
        orig_cls = cla.GitHubClient
        cla.GitHubClient = lambda token, api_base="https://api.github.com": client_mismatch  # type: ignore[assignment]
        buf = io.StringIO()
        try:
            with contextlib.redirect_stdout(buf):
                rc = cla.main(["check", "--repo", "o/r", "--pr", "42", "--cla-file", cla_file, "--head-sha", "oldhead111"])
        finally:
            cla.GitHubClient = orig_cls  # type: ignore[assignment]
        self.assertEqual(rc, 1)
        self.assertIn("head changed", buf.getvalue())

        client_incomplete = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/pulls/42"): sample_pr(head_sha="abc123def456", commits_count=2),
                ("GET", "/repos/o/r/pulls/42/commits"): [sample_commit(sha="1111111")],
            }
        )
        cla.GitHubClient = lambda token, api_base="https://api.github.com": client_incomplete  # type: ignore[assignment]
        buf2 = io.StringIO()
        try:
            with contextlib.redirect_stdout(buf2):
                rc2 = cla.main(["check", "--repo", "o/r", "--pr", "42", "--cla-file", cla_file, "--head-sha", "abc123def456"])
        finally:
            cla.GitHubClient = orig_cls  # type: ignore[assignment]
        self.assertEqual(rc2, 1)
        self.assertIn("reports 2", buf2.getvalue())

    def test_handle_comment_rejects_non_contributor_signer(self) -> None:
        client = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/pulls/42"): sample_pr(owner_id=100, author_id=200, author_login="alice"),
                ("GET", "/repos/o/r/pulls/42/commits"): [sample_commit(author_id=200, author_login="alice")],
            }
        )
        orig_cls = cla.GitHubClient
        cla.GitHubClient = lambda token, api_base="https://api.github.com": client  # type: ignore[assignment]
        try:
            rc = cla.main(
                [
                    "handle-comment",
                    "--repo",
                    "o/r",
                    "--pr",
                    "42",
                    "--cla-file",
                    str(REPO_ROOT / "CLA.md"),
                    "--comment-id",
                    "9001",
                    "--comment-url",
                    "https://github.com/o/r/pull/42#issuecomment-9001",
                    "--comment-body",
                    "I have read and agree to the RideHud CLA v1.0",
                    "--commenter-id",
                    "999",
                    "--commenter-login",
                    "stranger",
                ]
            )
        finally:
            cla.GitHubClient = orig_cls  # type: ignore[assignment]
        self.assertEqual(rc, 0)
        write_methods = [m for m, _, _ in client.calls if m in ("POST", "PUT", "PATCH")]
        self.assertEqual(write_methods, [])

    def test_handle_comment_records_valid_contributor_and_reruns_checks(self) -> None:
        client = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/pulls/42"): sample_pr(owner_id=100, author_id=200, author_login="alice"),
                ("GET", "/repos/o/r/pulls/42/commits"): [sample_commit(author_id=200, author_login="alice")],
                ("GET", "/repos/o/r/git/ref/heads/cla-signatures"): {"ref": "refs/heads/cla-signatures"},
                ("PUT", "/repos/o/r/contents/signatures/v1.0/cla.json"): {"commit": {"sha": "newsha"}},
                ("GET", "/repos/o/r/issues/42/comments"): [],
                ("POST", "/repos/o/r/issues/42/comments"): {"id": 555},
                ("GET", "/repos/o/r/actions/workflows/pr-checks.yml/runs?head_sha=abc123def456&event=pull_request&per_page=20"): {
                    "workflow_runs": [
                        {"id": 77, "run_number": 3, "head_sha": "abc123def456", "status": "completed", "conclusion": "failure", "pull_requests": [{"number": 42}]}
                    ]
                },
                ("POST", "/repos/o/r/actions/runs/77/rerun-failed-jobs"): None,
            }
        )
        orig_cls = cla.GitHubClient
        cla.GitHubClient = lambda token, api_base="https://api.github.com": client  # type: ignore[assignment]
        try:
            rc = cla.main(
                [
                    "handle-comment",
                    "--repo",
                    "o/r",
                    "--pr",
                    "42",
                    "--cla-file",
                    str(REPO_ROOT / "CLA.md"),
                    "--cla-commit-sha",
                    "cafebabe",
                    "--comment-id",
                    "9002",
                    "--comment-url",
                    "https://github.com/o/r/pull/42#issuecomment-9002",
                    "--comment-body",
                    "I have read and agree to the RideHud CLA v1.0",
                    "--comment-created-at",
                    "2026-12-21T01:00:00Z",
                    "--commenter-id",
                    "200",
                    "--commenter-login",
                    "alice",
                    "--author-association",
                    "CONTRIBUTOR",
                ]
            )
        finally:
            cla.GitHubClient = orig_cls  # type: ignore[assignment]
        self.assertEqual(rc, 0)
        put_calls = [c for c in client.calls if c[0] == "PUT"]
        self.assertEqual(len(put_calls), 1)
        saved = json.loads(base64.b64decode(put_calls[0][2]["content"]).decode("utf-8"))
        entry = saved["signatures"][0]
        self.assertEqual(entry["github_id"], 200)
        self.assertEqual(entry["cla_commit_sha"], "cafebabe")
        self.assertEqual(entry["comment_created_at"], "2026-12-21T01:00:00Z")
        self.assertEqual(entry["pr_head_sha"], "abc123def456")
        self.assertEqual(entry["author_association"], "CONTRIBUTOR")
        self.assertEqual(client.calls[-1][:2], ("POST", "/repos/o/r/actions/runs/77/rerun-failed-jobs"))

    def test_missing_version_header_fails_clearly(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bad = Path(tmp) / "CLA.md"
            bad.write_text("# CLA without version\n", encoding="utf-8")
            with self.assertRaises(ValueError):
                cla.load_cla_metadata(bad)

    def test_workflows_enforce_trusted_verifier_and_no_sign_eviction(self) -> None:
        pr_checks = (REPO_ROOT / ".github/workflows/pr-checks.yml").read_text(encoding="utf-8")
        cla_bot = (REPO_ROOT / ".github/workflows/cla-bot.yml").read_text(encoding="utf-8")
        self.assertNotIn("python3 tools/cla/cla.py", pr_checks)
        # Prefer development so pr-checks.yml and cla-bot.yml always evaluate the same CLA.md hash.
        dev_pos = pr_checks.index('if git cat-file -e "origin/development:tools/cla/cla.py"')
        base_pos = pr_checks.index('elif git cat-file -e "$BASE_SHA:tools/cla/cla.py"')
        self.assertLess(dev_pos, base_pos)
        self.assertIn('grep -q -- "--head-sha"', pr_checks)
        self.assertIn('grep -q -- "--cla-commit-sha"', pr_checks)
        self.assertEqual(cla_bot.count("ref: development"), 2)
        sign_section = cla_bot.split("\n  sign:\n", 1)[1]
        self.assertNotIn("concurrency:", sign_section)
        self.assertIn("contains(github.event.comment.body, 'I have read and agree to the RideHud CLA')", sign_section)
        self.assertIn("contains(github.event.comment.body, 'recheck')", sign_section)
        self.assertIn("COMMENT_CREATED_AT", sign_section)


if __name__ == "__main__":
    unittest.main()
