"""Unit tests for tools/cla/cla.py."""

from __future__ import annotations

import base64
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import cla  # noqa: E402


class FakeGitHubClient:
    def __init__(self, responses: dict[tuple[str, str], object] | None = None) -> None:
        self.responses: dict[tuple[str, str], object] = dict(responses or {})
        self.calls: list[tuple[str, str, dict | None]] = []

    def request(self, method: str, path: str, body: dict | None = None, allow_404: bool = False):
        self.calls.append((method, path, body))
        key = (method, path)
        if key in self.responses:
            return self.responses[key]
        if allow_404:
            return None
        raise AssertionError(f"Unexpected GitHub API call: {method} {path}")

    def paginate(self, path: str) -> list:
        key = ("GET", path)
        if key in self.responses:
            return list(self.responses[key])  # type: ignore[arg-type]
        return []


def sample_pr(owner_id: int = 100, author_id: int = 200, author_login: str = "alice", state: str = "open") -> dict:
    return {
        "number": 42,
        "state": state,
        "head": {"sha": "abc123def456"},
        "base": {"repo": {"owner": {"id": owner_id, "login": "karuppusamy-d"}}},
        "user": {"id": author_id, "login": author_login, "type": "User"},
    }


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


class ClaToolTests(unittest.TestCase):
    def test_load_cla_metadata_from_repo_file(self) -> None:
        repo_cla = Path(__file__).resolve().parents[3] / "CLA.md"
        meta = cla.load_cla_metadata(repo_cla)
        self.assertEqual(meta.version, "1.0")
        self.assertEqual(meta.sign_phrase, "I have read and agree to the Radr CLA v1.0")
        self.assertEqual(meta.signatures_path, "signatures/v1.0/cla.json")
        self.assertEqual(len(meta.sha256), 64)

    def test_matches_sign_phrase_and_recheck(self) -> None:
        meta = cla.ClaMetadata(version="1.0", sha256="a" * 64, sign_phrase="I have read and agree to the Radr CLA v1.0")
        self.assertTrue(cla.matches_sign_phrase("  I have read and agree to the Radr CLA v1.0  ", meta))
        self.assertTrue(cla.matches_sign_phrase("i have read and agree to the radr cla v1.0.", meta))
        self.assertFalse(cla.matches_sign_phrase("I agree to the CLA", meta))
        self.assertTrue(cla.matches_recheck(" recheck \n"))
        self.assertFalse(cla.matches_recheck("please recheck"))

    def test_owner_and_bots_are_exempt(self) -> None:
        client = FakeGitHubClient()
        pr = sample_pr(owner_id=100, author_id=100, author_login="karuppusamy-d")
        commits = [
            sample_commit(sha="aaaaaaa", author_id=100, author_login="karuppusamy-d", email="owner@example.com"),
            sample_commit(sha="bbbbbbb", author_id=999, author_login="dependabot[bot]", email="49699333+dependabot[bot]@users.noreply.github.com", user_type="Bot"),
        ]
        required, unlinked_commits, unlinked_coauthors = cla.collect_pr_contributors(client, "o/r", pr, commits)
        self.assertEqual(required, [])
        self.assertEqual(unlinked_commits, [])
        self.assertEqual(unlinked_coauthors, [])

    def test_collects_commit_authors_and_noreply_coauthors(self) -> None:
        client = FakeGitHubClient(
            responses={
                ("GET", "/users/charlie"): {"id": 300, "login": "charlie", "type": "User"},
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
        self.assertEqual(unlinked_coauthors, [])

    def test_flags_unlinked_commit_and_unlinked_coauthor(self) -> None:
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
        self.assertEqual(unlinked_commits, ["deadbee (mystery@example.org)"])
        self.assertEqual(unlinked_coauthors, ["unlinked@example.org"])

    def test_evaluate_pr_matches_by_immutable_github_id_and_version(self) -> None:
        meta = cla.ClaMetadata(version="1.0", sha256="a" * 64, sign_phrase="I have read and agree to the Radr CLA v1.0")
        ledger = {
            "cla_version": "1.0",
            "signatures": [
                {"github_id": 200, "github_login": "alice-old-handle", "cla_version": "1.0"},
                {"github_id": 201, "github_login": "bob", "cla_version": "0.9"},
            ],
        }
        required = [
            cla.Contributor(github_id=200, github_login="alice-new-handle"),
            cla.Contributor(github_id=201, github_login="bob"),
        ]
        res = cla.evaluate_pr(required, [], [], ledger, meta)
        self.assertFalse(res.ok)
        self.assertEqual(res.signed, (cla.Contributor(github_id=200, github_login="alice-new-handle"),))
        self.assertEqual(res.unsigned, (cla.Contributor(github_id=201, github_login="bob"),))

    def test_record_signature_is_idempotent(self) -> None:
        meta = cla.ClaMetadata(version="1.0", sha256="b" * 64, sign_phrase="I have read and agree to the Radr CLA v1.0")
        ledger = {"cla_version": "1.0", "signatures": []}
        first = cla.record_signature(ledger, meta, 200, "alice", 42, 9001, "https://example.com/c/9001", "2026-12-21T00:00:00Z")
        second = cla.record_signature(ledger, meta, 200, "alice", 42, 9002, "https://example.com/c/9002", "2026-12-21T00:01:00Z")
        self.assertTrue(first)
        self.assertFalse(second)
        self.assertEqual(len(ledger["signatures"]), 1)
        self.assertEqual(ledger["signatures"][0]["cla_sha256"], "b" * 64)

    def test_save_signatures_bootstraps_orphan_branch_when_missing(self) -> None:
        meta = cla.ClaMetadata(version="1.0", sha256="c" * 64, sign_phrase="I have read and agree to the Radr CLA v1.0")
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
        methods_paths = [(m, p) for m, p, _ in client.calls]
        self.assertEqual(
            methods_paths,
            [
                ("GET", "/repos/o/r/git/ref/heads/cla-signatures"),
                ("POST", "/repos/o/r/git/blobs"),
                ("POST", "/repos/o/r/git/trees"),
                ("POST", "/repos/o/r/git/commits"),
                ("POST", "/repos/o/r/git/refs"),
            ],
        )
        # Verify the bootstrap commit is an orphan with no parent commits.
        self.assertEqual(client.calls[3][2]["parents"], [])

    def test_save_signatures_updates_existing_file_on_branch(self) -> None:
        meta = cla.ClaMetadata(version="1.0", sha256="c" * 64, sign_phrase="I have read and agree to the Radr CLA v1.0")
        client = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/git/ref/heads/cla-signatures"): {"ref": "refs/heads/cla-signatures"},
                ("PUT", "/repos/o/r/contents/signatures/v1.0/cla.json"): {"commit": {"sha": "commit2"}},
            }
        )
        ledger = {"cla_version": "1.0", "signatures": [{"github_id": 200}]}
        cla.save_signatures_ledger(
            client=client,
            repo="o/r",
            cla=meta,
            signatures_branch="cla-signatures",
            ledger=ledger,
            file_sha="oldsha",
            commit_message="chore(cla): record v1.0 signature",
        )
        put_call = client.calls[-1]
        self.assertEqual(put_call[0], "PUT")
        self.assertEqual(put_call[2]["sha"], "oldsha")
        self.assertEqual(put_call[2]["branch"], "cla-signatures")
        decoded = json.loads(base64.b64decode(put_call[2]["content"]).decode("utf-8"))
        self.assertEqual(decoded, ledger)

    def test_rerun_failed_pr_checks_only_reruns_failed_pr_checks(self) -> None:
        client = FakeGitHubClient(
            responses={
                ("GET", "/repos/o/r/actions/runs?head_sha=abc123&event=pull_request&per_page=20"): {
                    "workflow_runs": [
                        {"id": 10, "name": "CI", "conclusion": "failure"},
                        {"id": 11, "name": "PR checks", "conclusion": "failure"},
                    ]
                },
                ("POST", "/repos/o/r/actions/runs/11/rerun-failed-jobs"): None,
            }
        )
        self.assertTrue(cla.rerun_failed_pr_checks(client, "o/r", "abc123"))
        self.assertEqual(client.calls[-1][:2], ("POST", "/repos/o/r/actions/runs/11/rerun-failed-jobs"))

    def test_missing_version_header_fails_clearly(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bad = Path(tmp) / "CLA.md"
            bad.write_text("# CLA without version\n", encoding="utf-8")
            with self.assertRaises(ValueError):
                cla.load_cla_metadata(bad)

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
                    str(Path(__file__).resolve().parents[3] / "CLA.md"),
                    "--comment-id",
                    "9001",
                    "--comment-url",
                    "https://github.com/o/r/pull/42#issuecomment-9001",
                    "--comment-body",
                    "I have read and agree to the Radr CLA v1.0",
                    "--commenter-id",
                    "999",
                    "--commenter-login",
                    "stranger",
                ]
            )
        finally:
            cla.GitHubClient = orig_cls  # type: ignore[assignment]
        self.assertEqual(rc, 0)
        # No write calls should happen for a user who is not a contributor on PR #42.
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
                ("GET", "/repos/o/r/actions/runs?head_sha=abc123def456&event=pull_request&per_page=20"): {
                    "workflow_runs": [{"id": 77, "name": "PR checks", "conclusion": "failure"}]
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
                    str(Path(__file__).resolve().parents[3] / "CLA.md"),
                    "--comment-id",
                    "9002",
                    "--comment-url",
                    "https://github.com/o/r/pull/42#issuecomment-9002",
                    "--comment-body",
                    "I have read and agree to the Radr CLA v1.0",
                    "--commenter-id",
                    "200",
                    "--commenter-login",
                    "alice",
                ]
            )
        finally:
            cla.GitHubClient = orig_cls  # type: ignore[assignment]
        self.assertEqual(rc, 0)
        put_calls = [c for c in client.calls if c[0] == "PUT"]
        self.assertEqual(len(put_calls), 1)
        saved = json.loads(base64.b64decode(put_calls[0][2]["content"]).decode("utf-8"))
        self.assertEqual(saved["signatures"][0]["github_id"], 200)
        self.assertEqual(saved["signatures"][0]["github_login"], "alice")
        self.assertEqual(saved["signatures"][0]["pull_request"], 42)
        self.assertEqual(client.calls[-1][:2], ("POST", "/repos/o/r/actions/runs/77/rerun-failed-jobs"))


if __name__ == "__main__":
    unittest.main()
