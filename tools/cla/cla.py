#!/usr/bin/env python3
"""CLA verification and signature recording for Radr pull requests."""

from __future__ import annotations

import argparse
import base64
from dataclasses import dataclass
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import sys
from typing import Any
from urllib import error as urllib_error
from urllib import parse as urllib_parse
from urllib import request as urllib_request

BOT_COMMENT_MARKER = "<!-- radr-cla-bot -->"
DEFAULT_SIGNATURES_BRANCH = "cla-signatures"
VERSION_RE = re.compile(r"^Version\s+([0-9]+\.[0-9]+)\b", re.MULTILINE)
COAUTHOR_RE = re.compile(r"^Co-authored-by:\s*.*?<([^>\s]+)>\s*$", re.IGNORECASE | re.MULTILINE)
GITHUB_NOREPLY_RE = re.compile(
    r"^(?:(?P<id>\d+)\+)?(?P<login>[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\[bot\])?)@users\.noreply\.github\.com$",
    re.IGNORECASE,
)


@dataclass(frozen=True)
class ClaMetadata:
    version: str
    sha256: str
    sign_phrase: str

    @property
    def signatures_path(self) -> str:
        return f"signatures/v{self.version}/cla.json"


@dataclass(frozen=True)
class Contributor:
    github_id: int
    github_login: str


@dataclass(frozen=True)
class CheckResult:
    required: tuple[Contributor, ...]
    signed: tuple[Contributor, ...]
    unsigned: tuple[Contributor, ...]
    unlinked_commits: tuple[str, ...]
    unlinked_coauthors: tuple[str, ...]

    @property
    def ok(self) -> bool:
        return not (self.unsigned or self.unlinked_commits or self.unlinked_coauthors)


class GitHubApiError(RuntimeError):
    def __init__(self, status: int, message: str, url: str) -> None:
        super().__init__(f"GitHub API {status} for {url}: {message}")
        self.status = status
        self.url = url


class GitHubClient:
    """Minimal stdlib GitHub REST client so CI needs no third-party Python packages."""

    def __init__(self, token: str, api_base: str = "https://api.github.com") -> None:
        self._token = token
        self._api_base = api_base.rstrip("/")

    def request(
        self,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
        allow_404: bool = False,
    ) -> Any:
        url = path if path.startswith("http") else f"{self._api_base}{path}"
        data = None if body is None else json.dumps(body).encode("utf-8")
        headers = {
            "Accept": "application/vnd.github+json",
            "User-Agent": "radr-cla-bot",
            "X-GitHub-Api-Version": "2022-11-28",
        }
        if self._token:
            headers["Authorization"] = f"Bearer {self._token}"
        if data is not None:
            headers["Content-Type"] = "application/json"
        req = urllib_request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib_request.urlopen(req, timeout=30) as resp:
                raw = resp.read()
                if not raw:
                    return None
                return json.loads(raw.decode("utf-8"))
        except urllib_error.HTTPError as exc:
            if allow_404 and exc.code == 404:
                return None
            detail = exc.read().decode("utf-8", errors="replace")
            raise GitHubApiError(exc.code, detail, url) from exc

    def paginate(self, path: str) -> list[Any]:
        items: list[Any] = []
        page = 1
        separator = "&" if "?" in path else "?"
        while True:
            batch = self.request("GET", f"{path}{separator}per_page=100&page={page}")
            if not batch:
                break
            items.extend(batch)
            if len(batch) < 100:
                break
            page += 1
        return items


def load_cla_metadata(cla_path: Path) -> ClaMetadata:
    raw = cla_path.read_bytes()
    text = raw.decode("utf-8")
    match = VERSION_RE.search(text)
    if not match:
        raise ValueError(f"Could not find 'Version X.Y' header in {cla_path}")
    version = match.group(1)
    digest = hashlib.sha256(raw).hexdigest()
    return ClaMetadata(
        version=version,
        sha256=digest,
        sign_phrase=f"I have read and agree to the Radr CLA v{version}",
    )


def is_bot_account(login: str | None, user_type: str | None = None) -> bool:
    if user_type == "Bot":
        return True
    if not login:
        return False
    return login.lower().endswith("[bot]")


def is_bot_email(email: str) -> bool:
    lower = email.strip().lower()
    return "[bot]@" in lower or lower.startswith("noreply@github.com")


def normalize_comment(body: str) -> str:
    return " ".join(body.strip().split())


def matches_sign_phrase(body: str, cla: ClaMetadata) -> bool:
    return normalize_comment(body).rstrip(".").lower() == cla.sign_phrase.lower()


def matches_recheck(body: str) -> bool:
    return normalize_comment(body).lower() == "recheck"


def parse_coauthor_emails(message: str) -> list[str]:
    return [match.group(1).strip() for match in COAUTHOR_RE.finditer(message)]


def load_signatures_ledger(
    client: GitHubClient,
    repo: str,
    cla: ClaMetadata,
    signatures_branch: str,
) -> tuple[dict[str, Any], str | None]:
    encoded_branch = urllib_parse.quote(signatures_branch, safe="")
    resp = client.request(
        "GET",
        f"/repos/{repo}/contents/{cla.signatures_path}?ref={encoded_branch}",
        allow_404=True,
    )
    if resp is None:
        return {"cla_version": cla.version, "signatures": []}, None
    content = base64.b64decode(resp["content"]).decode("utf-8")
    ledger = json.loads(content)
    return ledger, resp.get("sha")


def save_signatures_ledger(
    client: GitHubClient,
    repo: str,
    cla: ClaMetadata,
    signatures_branch: str,
    ledger: dict[str, Any],
    file_sha: str | None,
    commit_message: str,
) -> None:
    payload_text = json.dumps(ledger, indent=2, sort_keys=False) + "\n"
    encoded_branch = urllib_parse.quote(signatures_branch, safe="")
    ref = client.request("GET", f"/repos/{repo}/git/ref/heads/{encoded_branch}", allow_404=True)
    if ref is None:
        # Bootstrap an orphan branch so signature commits never touch protected main or development.
        blob = client.request(
            "POST",
            f"/repos/{repo}/git/blobs",
            {"content": payload_text, "encoding": "utf-8"},
        )
        tree = client.request(
            "POST",
            f"/repos/{repo}/git/trees",
            {"tree": [{"path": cla.signatures_path, "mode": "100644", "type": "blob", "sha": blob["sha"]}]},
        )
        commit = client.request(
            "POST",
            f"/repos/{repo}/git/commits",
            {"message": commit_message, "tree": tree["sha"], "parents": []},
        )
        client.request(
            "POST",
            f"/repos/{repo}/git/refs",
            {"ref": f"refs/heads/{signatures_branch}", "sha": commit["sha"]},
        )
        return

    body: dict[str, Any] = {
        "message": commit_message,
        "content": base64.b64encode(payload_text.encode("utf-8")).decode("ascii"),
        "branch": signatures_branch,
    }
    if file_sha:
        body["sha"] = file_sha
    client.request("PUT", f"/repos/{repo}/contents/{cla.signatures_path}", body)


def collect_pr_contributors(
    client: GitHubClient,
    repo: str,
    pr: dict[str, Any],
    commits: list[dict[str, Any]],
) -> tuple[list[Contributor], list[str], list[str]]:
    owner = pr["base"]["repo"]["owner"]
    owner_id = int(owner["id"])
    contributors_by_id: dict[int, Contributor] = {}
    email_to_user: dict[str, Contributor | None] = {}
    unlinked_commits: list[str] = []
    unlinked_coauthors: list[str] = []

    def add_user(user: dict[str, Any] | None) -> None:
        if not user:
            return
        login = str(user.get("login", ""))
        user_type = user.get("type")
        user_id = int(user["id"])
        if user_id == owner_id or is_bot_account(login, user_type):
            return
        contributors_by_id.setdefault(user_id, Contributor(github_id=user_id, github_login=login))

    add_user(pr.get("user"))

    for commit in commits:
        sha = str(commit.get("sha", ""))[:7]
        gh_author = commit.get("author")
        raw_author = (commit.get("commit") or {}).get("author") or {}
        email = str(raw_author.get("email", "")).strip()
        if gh_author:
            add_user(gh_author)
            if email:
                uid = int(gh_author["id"])
                email_to_user[email.lower()] = (
                    None
                    if uid == owner_id or is_bot_account(gh_author.get("login"), gh_author.get("type"))
                    else Contributor(github_id=uid, github_login=str(gh_author["login"]))
                )
        elif not is_bot_email(email):
            unlinked_commits.append(f"{sha} ({email or 'missing email'})")

    # Co-authors must sign too so a contributor cannot bypass the CLA via commit trailers.
    user_lookup_cache: dict[str, dict[str, Any] | None] = {}
    seen_unlinked_coauthors: set[str] = set()
    for commit in commits:
        message = str(((commit.get("commit") or {}).get("message")) or "")
        for email in parse_coauthor_emails(message):
            lower = email.lower()
            if is_bot_email(lower):
                continue
            if lower in email_to_user:
                matched = email_to_user[lower]
                if matched is not None:
                    contributors_by_id.setdefault(matched.github_id, matched)
                continue
            noreply = GITHUB_NOREPLY_RE.match(email)
            if noreply:
                login = noreply.group("login")
                if is_bot_account(login):
                    continue
                if noreply.group("id"):
                    uid = int(noreply.group("id"))
                    if uid != owner_id:
                        contributors_by_id.setdefault(uid, Contributor(github_id=uid, github_login=login))
                    continue
                if login.lower() not in user_lookup_cache:
                    user_lookup_cache[login.lower()] = client.request(
                        "GET",
                        f"/users/{urllib_parse.quote(login, safe='')}",
                        allow_404=True,
                    )
                resolved = user_lookup_cache[login.lower()]
                if resolved:
                    add_user(resolved)
                    continue
            if lower not in seen_unlinked_coauthors:
                seen_unlinked_coauthors.add(lower)
                unlinked_coauthors.append(email)

    ordered = sorted(contributors_by_id.values(), key=lambda c: c.github_login.lower())
    return ordered, unlinked_commits, unlinked_coauthors


def evaluate_pr(
    required: list[Contributor],
    unlinked_commits: list[str],
    unlinked_coauthors: list[str],
    ledger: dict[str, Any],
    cla: ClaMetadata,
) -> CheckResult:
    signed_ids = {
        int(entry["github_id"])
        for entry in ledger.get("signatures", [])
        if str(entry.get("cla_version")) == cla.version
    }
    signed = tuple(c for c in required if c.github_id in signed_ids)
    unsigned = tuple(c for c in required if c.github_id not in signed_ids)
    return CheckResult(
        required=tuple(required),
        signed=signed,
        unsigned=unsigned,
        unlinked_commits=tuple(unlinked_commits),
        unlinked_coauthors=tuple(unlinked_coauthors),
    )


def render_bot_comment(repo: str, cla: ClaMetadata, result: CheckResult) -> str:
    cla_url = f"https://github.com/{repo}/blob/development/CLA.md"
    if result.ok:
        lines = [
            BOT_COMMENT_MARKER,
            f"All contributors on this pull request have signed the [Radr CLA v{cla.version}]({cla_url}). Thank you!",
        ]
        return "\n".join(lines)

    lines = [
        BOT_COMMENT_MARKER,
        f"Thank you for your contribution! Before this pull request can be merged, every contributor must accept the [Radr CLA v{cla.version}]({cla_url}).",
        "",
    ]
    if result.unsigned:
        mentions = ", ".join(f"@{c.github_login}" for c in result.unsigned)
        lines.extend(
            [
                f"Waiting on CLA v{cla.version} signature from: {mentions}",
                "",
                "Each contributor listed above can sign once by posting a comment on this pull request with the exact line below:",
                "",
                "```text",
                cla.sign_phrase,
                "```",
                "",
            ]
        )
    if result.unlinked_commits:
        joined = ", ".join(f"`{item}`" for item in result.unlinked_commits)
        lines.extend(
            [
                f"Commits not linked to a GitHub account: {joined}. Add that email to your GitHub account or amend the commit author, then comment `recheck`.",
                "",
            ]
        )
    if result.unlinked_coauthors:
        joined = ", ".join(f"`{email}`" for email in result.unlinked_coauthors)
        lines.extend(
            [
                f"Co-authors not linked to a GitHub account: {joined}. Use each co-author's GitHub noreply address in `Co-authored-by:` so the bot can verify their signature, then comment `recheck`.",
                "",
            ]
        )
    lines.append("After updating commits or signing, comment `recheck` if the CLA check does not re-run automatically.")
    return "\n".join(lines)


def upsert_bot_comment(client: GitHubClient, repo: str, pr_number: int, body: str, create_if_missing: bool) -> None:
    comments = client.paginate(f"/repos/{repo}/issues/{pr_number}/comments")
    existing = next(
        (c for c in comments if BOT_COMMENT_MARKER in str(c.get("body") or "")),
        None,
    )
    if existing:
        if str(existing.get("body") or "") != body:
            client.request("PATCH", f"/repos/{repo}/issues/comments/{existing['id']}", {"body": body})
    elif create_if_missing:
        client.request("POST", f"/repos/{repo}/issues/{pr_number}/comments", {"body": body})


def rerun_failed_pr_checks(client: GitHubClient, repo: str, head_sha: str) -> bool:
    encoded_sha = urllib_parse.quote(head_sha, safe="")
    runs_resp = client.request(
        "GET",
        f"/repos/{repo}/actions/runs?head_sha={encoded_sha}&event=pull_request&per_page=20",
    )
    runs = (runs_resp or {}).get("workflow_runs") or []
    for run in runs:
        if run.get("name") != "PR checks":
            continue
        if run.get("conclusion") in ("failure", "cancelled"):
            client.request("POST", f"/repos/{repo}/actions/runs/{run['id']}/rerun-failed-jobs")
            return True
    return False


def record_signature(
    ledger: dict[str, Any],
    cla: ClaMetadata,
    github_id: int,
    github_login: str,
    pr_number: int,
    comment_id: int,
    comment_url: str,
    signed_at: str | None = None,
) -> bool:
    signatures = ledger.setdefault("signatures", [])
    for entry in signatures:
        if int(entry["github_id"]) == github_id and str(entry.get("cla_version")) == cla.version:
            return False
    timestamp = signed_at or datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    signatures.append(
        {
            "github_id": github_id,
            "github_login": github_login,
            "cla_version": cla.version,
            "cla_sha256": cla.sha256,
            "signed_at": timestamp,
            "pull_request": pr_number,
            "comment_id": comment_id,
            "comment_url": comment_url,
        }
    )
    return True


def cmd_check(args: argparse.Namespace) -> int:
    cla = load_cla_metadata(Path(args.cla_file))
    client = GitHubClient(os.environ.get("GITHUB_TOKEN", ""))
    pr = client.request("GET", f"/repos/{args.repo}/pulls/{args.pr}")
    commits = client.paginate(f"/repos/{args.repo}/pulls/{args.pr}/commits")
    required, unlinked_commits, unlinked_coauthors = collect_pr_contributors(client, args.repo, pr, commits)
    ledger, _ = load_signatures_ledger(client, args.repo, cla, args.signatures_branch)
    result = evaluate_pr(required, unlinked_commits, unlinked_coauthors, ledger, cla)
    if result.ok:
        if not result.required:
            print("No external contributor signatures required for this pull request.")
        else:
            names = ", ".join(c.github_login for c in result.signed)
            print(f"CLA v{cla.version} verified for: {names}.")
        return 0
    if result.unsigned:
        names = ", ".join(f"@{c.github_login}" for c in result.unsigned)
        print(f"::error::Missing CLA v{cla.version} signature from: {names}. Comment '{cla.sign_phrase}' on this pull request.")
    if result.unlinked_commits:
        print(f"::error::Commits not linked to a GitHub account: {', '.join(result.unlinked_commits)}.")
    if result.unlinked_coauthors:
        print(f"::error::Co-authors not linked to a GitHub account: {', '.join(result.unlinked_coauthors)}.")
    return 1


def cmd_sync_pr(args: argparse.Namespace) -> int:
    cla = load_cla_metadata(Path(args.cla_file))
    client = GitHubClient(os.environ.get("GITHUB_TOKEN", ""))
    pr = client.request("GET", f"/repos/{args.repo}/pulls/{args.pr}")
    if pr.get("state") != "open":
        print("Pull request is not open; skipping CLA prompt.")
        return 0
    commits = client.paginate(f"/repos/{args.repo}/pulls/{args.pr}/commits")
    required, unlinked_commits, unlinked_coauthors = collect_pr_contributors(client, args.repo, pr, commits)
    ledger, _ = load_signatures_ledger(client, args.repo, cla, args.signatures_branch)
    result = evaluate_pr(required, unlinked_commits, unlinked_coauthors, ledger, cla)
    body = render_bot_comment(args.repo, cla, result)
    upsert_bot_comment(client, args.repo, args.pr, body, create_if_missing=not result.ok)
    print("CLA prompt synced." if not result.ok else "All contributors already signed.")
    return 0


def cmd_handle_comment(args: argparse.Namespace) -> int:
    cla = load_cla_metadata(Path(args.cla_file))
    commenter_login = args.commenter_login
    commenter_id = int(args.commenter_id)
    if is_bot_account(commenter_login, args.commenter_type):
        print("Ignoring bot comment.")
        return 0

    is_sign = matches_sign_phrase(args.comment_body, cla)
    is_recheck = matches_recheck(args.comment_body)
    if not (is_sign or is_recheck):
        print("Comment is neither a CLA signature nor a recheck request.")
        return 0

    client = GitHubClient(os.environ.get("GITHUB_TOKEN", ""))
    pr = client.request("GET", f"/repos/{args.repo}/pulls/{args.pr}")
    if pr.get("state") != "open":
        print("Pull request is closed; ignoring comment.")
        return 0

    owner_id = int(pr["base"]["repo"]["owner"]["id"])
    commits = client.paginate(f"/repos/{args.repo}/pulls/{args.pr}/commits")
    required, unlinked_commits, unlinked_coauthors = collect_pr_contributors(client, args.repo, pr, commits)
    required_ids = {c.github_id for c in required}
    ledger, file_sha = load_signatures_ledger(client, args.repo, cla, args.signatures_branch)

    if is_sign:
        # Restrict signing commits to contributors on this PR so random users cannot spam cla-signatures.
        if commenter_id not in required_ids:
            print(f"Ignoring CLA signature comment from @{commenter_login}: not a required contributor on PR #{args.pr}.")
            return 0
        added = record_signature(
            ledger=ledger,
            cla=cla,
            github_id=commenter_id,
            github_login=commenter_login,
            pr_number=args.pr,
            comment_id=int(args.comment_id),
            comment_url=args.comment_url,
        )
        if added:
            save_signatures_ledger(
                client=client,
                repo=args.repo,
                cla=cla,
                signatures_branch=args.signatures_branch,
                ledger=ledger,
                file_sha=file_sha,
                commit_message=f"chore(cla): record v{cla.version} signature for @{commenter_login} (#{args.pr})",
            )
            print(f"Recorded CLA v{cla.version} signature for @{commenter_login}.")
        else:
            print(f"@{commenter_login} had already signed CLA v{cla.version}.")
    elif is_recheck:
        allowed_assoc = args.author_association in ("OWNER", "MEMBER", "COLLABORATOR")
        if commenter_id != owner_id and commenter_id not in required_ids and not allowed_assoc:
            print(f"Ignoring recheck from @{commenter_login}: not a contributor or maintainer.")
            return 0

    result = evaluate_pr(required, unlinked_commits, unlinked_coauthors, ledger, cla)
    body = render_bot_comment(args.repo, cla, result)
    upsert_bot_comment(client, args.repo, args.pr, body, create_if_missing=True)
    reran = rerun_failed_pr_checks(client, args.repo, pr["head"]["sha"])
    print("Triggered PR checks rerun." if reran else "No failed PR checks run needed a rerun.")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Radr CLA verification and bot helper.")
    sub = parser.add_subparsers(dest="command", required=True)

    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--repo", required=True, help="owner/name")
    common.add_argument("--pr", type=int, required=True, help="Pull request number")
    common.add_argument("--cla-file", default="CLA.md", help="Path to CLA.md")
    common.add_argument("--signatures-branch", default=DEFAULT_SIGNATURES_BRANCH, help="Branch storing cla.json")

    p_check = sub.add_parser("check", parents=[common], help="Verify all PR contributors signed the CLA.")
    p_check.set_defaults(func=cmd_check)

    p_sync = sub.add_parser("sync-pr", parents=[common], help="Post or update the CLA prompt on a PR.")
    p_sync.set_defaults(func=cmd_sync_pr)

    p_comment = sub.add_parser("handle-comment", parents=[common], help="Record CLA signature or recheck from a PR comment.")
    p_comment.add_argument("--comment-id", required=True)
    p_comment.add_argument("--comment-url", required=True)
    p_comment.add_argument("--comment-body", required=True)
    p_comment.add_argument("--commenter-id", required=True)
    p_comment.add_argument("--commenter-login", required=True)
    p_comment.add_argument("--commenter-type", default="User")
    p_comment.add_argument("--author-association", default="NONE")
    p_comment.set_defaults(func=cmd_handle_comment)

    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    return int(args.func(args))


if __name__ == "__main__":
    sys.exit(main())
