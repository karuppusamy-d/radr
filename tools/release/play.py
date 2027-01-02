#!/usr/bin/env python3
"""Google Play release tooling: checks a release tag and the build values before the Play workflow builds it. Runbook: docs/play-store-release.md."""

from __future__ import annotations

import argparse
import os
import sys
from urllib.parse import urlsplit

from release import INTEGRATION_BRANCH, RELEASE_BRANCH, ReleaseError, Version, git, run

STAGING = "PLAY_STAGING_PROPERTIES"
PRODUCTION = "PLAY_PRODUCTION_PROPERTIES"
URL = "RIDEHUD_BACKEND_PROXY_URL"
SWITCHES = ("RIDEHUD_GROUP_RIDES_ENABLED", "RIDEHUD_GROUP_POSITIONS_ENABLED")
# Two builds that share one of these would talk to each other's backend.
DISTINCT = (URL, "RIDEHUD_FIREBASE_PROJECT_ID", "RIDEHUD_FIREBASE_APP_ID")
# Gradle builds without any of these and falls back in silence, so each one must be set here.
NAMES = (
    *DISTINCT,
    "RIDEHUD_FIREBASE_WEB_API_KEY",
    "RIDEHUD_FIREBASE_GOOGLE_WEB_CLIENT_ID",
    "RIDEHUD_FIREBASE_AUTH_DOMAIN",
    "PLAY_PRO_SUBSCRIPTION_IDS",
    "PLAY_PRO_LIFETIME_IDS",
    *SWITCHES,
)
MAY_BE_EMPTY = ("PLAY_PRO_LIFETIME_IDS",)
CANDIDATE_FILES = ("version.properties", "CHANGELOG.md")


def version_codes(version: Version) -> tuple[int, int]:
    """Phone and watch codes; mirrors the scheme in build.gradle.kts."""
    major, minor, patch, stage = version.key()
    base = ((major * 100 + minor) * 100 + patch) * 100 + stage
    return base * 10, base * 10 + 1


def is_ancestor(commit: str, branch: str) -> bool:
    return run(["git", "merge-base", "--is-ancestor", commit, f"refs/remotes/origin/{branch}"], check=False).returncode == 0


def check_track(version: Version, track: str) -> None:
    """Testers of the internal track have staging accounts, so only candidates go there."""
    if version.rc is None and track != "closed":
        raise ReleaseError("a final goes to the closed track, from where it is promoted to production by hand")


def resolve_tag(tag: str, ref: str) -> tuple[Version, str]:
    """The version and commit of a release tag, or an error when the tag is not a release this project made."""
    if not tag.startswith("v"):
        raise ReleaseError(f"'{tag}' is not a release tag (vX.Y.Z or vX.Y.Z-rc.N)")
    version = Version.parse(tag[1:])
    if version.tag != tag:
        raise ReleaseError(f"'{tag}' is not written like a release tag; did you mean {version.tag}?")
    sha = git("rev-parse", "--verify", "--quiet", f"refs/tags/{tag}^{{commit}}", check=False)
    if not sha:
        raise ReleaseError(f"tag {tag} does not exist")
    if f"version={version}" not in git("show", f"{sha}:version.properties").splitlines():
        raise ReleaseError(f"version.properties in {tag} does not say {version}")
    if version.rc is None:
        if ref != f"refs/heads/{RELEASE_BRANCH}":
            raise ReleaseError(f"run the workflow on {RELEASE_BRANCH} for a final release")
        if not is_ancestor(sha, RELEASE_BRANCH):
            raise ReleaseError(f"{tag} is not on {RELEASE_BRANCH}")
        return version, sha
    # A candidate belongs to no branch, so its own commit may hold nothing that review has not seen.
    parents = git("show", "--no-patch", "--format=%P", sha).split()
    if len(parents) != 1 or not any(is_ancestor(parents[0], branch) for branch in (INTEGRATION_BRANCH, RELEASE_BRANCH)):
        raise ReleaseError(f"{tag} was not cut from {INTEGRATION_BRANCH} or {RELEASE_BRANCH}")
    changed = git("diff", "--name-only", "--no-renames", parents[0], sha).splitlines()
    extra = [name for name in changed if name not in CANDIDATE_FILES and not name.startswith("changelog.d/")]
    if extra:
        raise ReleaseError(f"{tag} changes more than its version and changelog: {', '.join(extra)}")
    return version, sha


def parse_properties(name: str, text: str) -> dict[str, str]:
    """Build values from one repository variable. Messages name the property and never its value, in case a secret was pasted."""
    values: dict[str, str] = {}
    problems: list[str] = []
    for number, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        key, separator, value = (part.strip() for part in line.partition("="))
        if not separator:
            problems.append(f"line {number} is not NAME=value")
        elif key not in NAMES:
            problems.append(f"line {number} sets a name that does not belong here")
        elif key in values:
            problems.append(f"{key} is there twice")
        else:
            values[key] = value
            if not value and key not in MAY_BE_EMPTY:
                problems.append(f"{key} is empty")
            if "\\" in value:
                problems.append(f"{key} has a backslash, which Gradle would read as an escape")
            if key in SWITCHES and value not in ("true", "false", ""):
                problems.append(f"{key} must be true or false")
    problems += [f"{key} is missing" for key in NAMES if key not in values]
    # The same hostname rule as tools/deploy/render_worker_config.py.
    address = urlsplit(values.get(URL, ""))
    if values.get(URL) and (address.scheme != "https" or not address.hostname):
        problems.append(f"{URL} must be an https address")
    elif values.get(URL) and ("staging" in address.hostname) != (name == STAGING):
        problems.append(f"{URL} points to the wrong backend")
    if problems:
        raise ReleaseError(f"{name}: " + "; ".join(problems))
    return values


def build_values(version: Version, staging: str, production: str) -> dict[str, str]:
    """The values for this version: staging for a candidate, production for a final."""
    final = version.rc is None
    for name, text, needed in ((STAGING, staging, True), (PRODUCTION, production, final)):
        if needed and not text.strip():
            raise ReleaseError(f"the repository variable {name} is not set")
    staging_values = parse_properties(STAGING, staging)
    if not production.strip():
        return staging_values
    production_values = parse_properties(PRODUCTION, production)
    shared = [key for key in DISTINCT if staging_values[key] == production_values[key]]
    if shared:
        raise ReleaseError(f"{STAGING} and {PRODUCTION} have the same {', '.join(shared)}")
    return production_values if final else staging_values


def cmd_resolve(args: argparse.Namespace) -> None:
    version, sha = resolve_tag(args.tag, args.ref)
    check_track(version, args.track)
    values = build_values(version, os.environ.get(STAGING, ""), os.environ.get(PRODUCTION, ""))
    phone, watch = version_codes(version)
    backend = "production" if version.rc is None else "staging"
    if args.github_output:
        with open(args.github_output, "a", encoding="utf-8") as output:
            output.write(f"version={version}\nsha={sha}\nproperties<<END_OF_PROPERTIES\n")
            output.writelines(f"{key}={value}\n" for key, value in values.items())
            output.write("END_OF_PROPERTIES\n")
    print(f"### RideHud {version}\n")
    print(f"- Commit: {sha}\n- Version codes: phone {phone}, watch {watch}\n- Backend: {backend}")
    print(f"- Group rides: {values[SWITCHES[0]]}, live positions: {values[SWITCHES[1]]}")


def parser() -> argparse.ArgumentParser:
    root = argparse.ArgumentParser(description=__doc__)
    sub = root.add_subparsers(dest="command", required=True)
    resolve = sub.add_parser("resolve", help="check a release tag and its build values, and print what will be built")
    resolve.add_argument("--tag", required=True, help="release tag, such as v0.2.0-rc.1")
    resolve.add_argument("--ref", required=True, help="ref the workflow runs on, such as refs/heads/main")
    resolve.add_argument("--track", required=True, choices=("internal", "closed"), help="testing track it is meant for")
    resolve.add_argument("--github-output", help="file that receives the outputs for later jobs")
    resolve.set_defaults(func=cmd_resolve)
    return root


def main(argv: list[str] | None = None) -> int:
    args = parser().parse_args(argv)
    try:
        args.func(args)
    except ReleaseError as exc:
        if os.environ.get("GITHUB_ACTIONS") == "true":
            message = str(exc).replace("%", "%25").replace("\r", "").replace("\n", "%0A")
            print(f"::error::{message}", file=sys.stderr)
        print(f"error: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
