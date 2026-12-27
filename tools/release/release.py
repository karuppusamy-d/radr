#!/usr/bin/env python3
"""RideHud release tooling: release notes, version bumps, release candidates and final releases. Runbook: docs/release-process.md."""

from __future__ import annotations

import argparse
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(os.environ.get("RIDEHUD_RELEASE_ROOT") or Path(__file__).resolve().parents[2])
FRAGMENTS = "changelog.d"
CHANGELOG = "CHANGELOG.md"
VERSION_FILE = "version.properties"
START = "<!-- towncrier release notes start -->"
INTEGRATION_BRANCH = "development"
RELEASE_BRANCH = "main"
TOWNCRIER = shlex.split(os.environ.get("RIDEHUD_TOWNCRIER", "uvx --from towncrier==26.9.0 towncrier"))
GH = shlex.split(os.environ.get("RIDEHUD_GH", "gh"))

# Bump level per note type: 3 major, 2 minor, 1 patch, 0 none. Before 1.0 a breaking change bumps the minor.
TYPES = {"breaking": 3, "feature": 2, "fix": 1, "security": 1, "internal": 0}
FRAGMENT_NAME = re.compile(r"^(?:(?P<pr>[1-9]\d*)|\+(?P<slug>[a-z0-9][a-z0-9-]*))\.(?P<type>[a-z]+)(?:\.\d+)?\.md$")
VERSION = re.compile(r"^(\d+)\.(\d+)\.(\d+)(?:-rc\.(\d+))?$")
HEADING = re.compile(r"^## (\S+) - \d{4}-\d{2}-\d{2}[ \t]*$", re.M)
BOLD_TITLE = re.compile(r"^\*\*[^*\s].*\*\*$")
NOTE_HELP = "See changelog.d/README.md for how to write a note."


class ReleaseError(Exception):
    pass


@dataclass(frozen=True)
class Version:
    major: int
    minor: int
    patch: int
    rc: int | None = None

    @classmethod
    def parse(cls, text: str) -> Version:
        match = VERSION.match(text.strip())
        if not match:
            raise ReleaseError(f"'{text.strip()}' is not a version (X.Y.Z or X.Y.Z-rc.N)")
        major, minor, patch, rc = match.groups()
        version = cls(int(major), int(minor), int(patch), None if rc is None else int(rc))
        version.check_encodable()
        return version

    # Mirrors the versionCode scheme in build.gradle.kts, so no tag is ever cut for a version the app cannot build.
    def check_encodable(self) -> None:
        if self.major > 209 or self.minor > 99 or self.patch > 99 or (self.rc is not None and self.rc > 98):
            raise ReleaseError(f"{self} does not fit the Android versionCode scheme (major up to 209, minor and patch up to 99, rc up to 98)")

    @property
    def final(self) -> Version:
        return Version(self.major, self.minor, self.patch)

    @property
    def tag(self) -> str:
        return f"v{self}"

    def key(self) -> tuple[int, int, int, int]:
        return (self.major, self.minor, self.patch, 99 if self.rc is None else self.rc)

    def bump(self, level: int) -> Version:
        if level == 3 and self.major == 0:
            level = 2
        if level == 3:
            return Version(self.major + 1, 0, 0)
        if level == 2:
            return Version(self.major, self.minor + 1, 0)
        if level == 1:
            return Version(self.major, self.minor, self.patch + 1)
        raise ReleaseError(f"no version bump for level {level}")

    def __str__(self) -> str:
        base = f"{self.major}.{self.minor}.{self.patch}"
        return base if self.rc is None else f"{base}-rc.{self.rc}"


@dataclass(frozen=True)
class Fragment:
    name: str
    kind: str
    pr: int | None


def run(cmd: list[str], *, input: str | None = None, check: bool = True) -> subprocess.CompletedProcess[str]:
    try:
        result = subprocess.run(cmd, cwd=ROOT, text=True, input=input, capture_output=True)
    except FileNotFoundError as exc:
        raise ReleaseError(f"{cmd[0]} is not installed ({exc})") from exc
    if check and result.returncode != 0:
        output = (result.stderr.strip() or result.stdout.strip())[-2000:]
        raise ReleaseError(f"{shlex.join(cmd)} failed:\n{output}")
    return result


def git(*args: str, check: bool = True) -> str:
    return run(["git", *args], check=check).stdout.strip()


def read_version() -> Version:
    for line in (ROOT / VERSION_FILE).read_text(encoding="utf-8").splitlines():
        if line.startswith("version="):
            return Version.parse(line.split("=", 1)[1])
    raise ReleaseError(f"{VERSION_FILE} has no version= line")


def write_version(version: Version) -> None:
    path = ROOT / VERSION_FILE
    lines = path.read_text(encoding="utf-8").splitlines()
    path.write_text("\n".join(f"version={version}" if line.startswith("version=") else line for line in lines) + "\n", encoding="utf-8")


def fragments() -> list[Fragment]:
    """Every pending note, validated; raises with all problems at once."""
    found: list[Fragment] = []
    problems: list[str] = []
    for path in sorted((ROOT / FRAGMENTS).iterdir()):
        if path.name == "README.md":
            continue
        match = FRAGMENT_NAME.match(path.name)
        if not path.is_file() or not match or match["type"] not in TYPES:
            problems.append(f"{FRAGMENTS}/{path.name}: name it <PR number>.<type>.md or +<short-name>.<type>.md, with type one of {', '.join(TYPES)}")
            continue
        raw = path.read_bytes()
        if not raw.isascii():
            problems.append(f"{FRAGMENTS}/{path.name}: use ASCII only")
            continue
        text = raw.decode("ascii").strip()
        if not text:
            problems.append(f"{FRAGMENTS}/{path.name}: the note is empty")
            continue
        if match["type"] != "internal" and not BOLD_TITLE.match(text.splitlines()[0].strip()):
            problems.append(f"{FRAGMENTS}/{path.name}: start with a bold title line, for example **The watch stays awake for the whole ride**")
            continue
        found.append(Fragment(path.name, match["type"], int(match["pr"]) if match["pr"] else None))
    if problems:
        raise ReleaseError("\n".join(problems) + "\n" + NOTE_HELP)
    return found


def next_version(current: Version, pending: list[Fragment]) -> Version | None:
    level = max((TYPES[fragment.kind] for fragment in pending), default=0)
    if not level:
        return None
    upcoming = current.bump(level)
    upcoming.check_encodable()
    return upcoming


def changelog_sections() -> list[tuple[str, str]]:
    text = (ROOT / CHANGELOG).read_text(encoding="utf-8")
    if START not in text:
        raise ReleaseError(f"{CHANGELOG} lost its '{START}' marker")
    text = text.split(START, 1)[1]
    headings = list(HEADING.finditer(text))
    return [(match[1], text[match.end(): headings[i + 1].start() if i + 1 < len(headings) else len(text)].strip()) for i, match in enumerate(headings)]


def release_notes(version: Version) -> str:
    for name, body in changelog_sections():
        if name == str(version):
            return body or "No user-facing changes."
    raise ReleaseError(f"{CHANGELOG} has no section for {version}")


def newest_changelog_version() -> str | None:
    sections = changelog_sections()
    return sections[0][0] if sections else None


def apply_version(version: Version) -> None:
    run([*TOWNCRIER, "build", "--yes", "--version", str(version)])
    write_version(version)
    git("add", "--all", "--", FRAGMENTS, CHANGELOG, VERSION_FILE)


def draft_notes(version: Version) -> str:
    output = run([*TOWNCRIER, "build", "--draft", "--version", str(version)]).stdout
    start = output.find("## ")
    return output[start:].strip() if start >= 0 else "(no notes)"


def ensure_clean() -> None:
    if git("status", "--porcelain"):
        raise ReleaseError("the working tree has uncommitted changes; commit or stash them first")


def current_branch() -> str | None:
    return git("symbolic-ref", "--quiet", "--short", "HEAD", check=False) or None


def fetch(*refs: str) -> None:
    git("fetch", "--quiet", "--force", "--tags", "origin", *refs)


def tags() -> list[Version]:
    found = []
    for name in git("tag", "--list", "v*").splitlines():
        try:
            found.append(Version.parse(name[1:]))
        except ReleaseError:
            continue
    return found


def ensure_tag_free(tag: str) -> None:
    if git("tag", "--list", tag) or git("ls-remote", "--tags", "origin", f"refs/tags/{tag}"):
        raise ReleaseError(f"tag {tag} already exists; published tags are never reused, so cut the next version instead")


def ensure_matches_origin(branch: str) -> None:
    if git("rev-parse", "HEAD") != git("rev-parse", f"origin/{branch}"):
        raise ReleaseError(f"{branch} differs from origin/{branch}; pull or push first so the tag points at a published commit")


def stage_assets(paths: list[str], version: Version) -> list[str]:
    """Copies release assets under versioned names, refusing an empty SBOM."""
    staged = Path(tempfile.mkdtemp(prefix="ridehud-release-"))
    out = []
    for raw in paths:
        path = Path(raw)
        if not path.is_file():
            raise ReleaseError(f"release asset {raw} does not exist")
        if path.name.endswith(".cdx.json"):
            try:
                bom = json.loads(path.read_text(encoding="utf-8"))
            except ValueError as exc:
                raise ReleaseError(f"{raw} is not valid JSON: {exc}") from exc
            if not bom.get("components"):
                raise ReleaseError(f"{raw} lists no components; an empty SBOM would look clean, so refusing to publish it")
            # A candidate's SBOM is generated before its version commit exists, so stamp the released version here.
            if isinstance(bom.get("metadata", {}).get("component"), dict):
                bom["metadata"]["component"]["version"] = str(version)
            name = f"{path.name[: -len('.cdx.json')]}-{version}.cdx.json"
            (staged / name).write_text(json.dumps(bom, indent=2) + "\n", encoding="utf-8")
        else:
            name = f"{path.stem}-{version}{path.suffix}"
            shutil.copyfile(path, staged / name)
        out.append(str(staged / name))
    return out


def publish_release(version: Version, notes: str, assets: list[str], *, prerelease: bool) -> None:
    channel = "--prerelease" if prerelease else "--latest"
    git("tag", "--annotate", version.tag, "--message", f"RideHud {version}")
    try:
        git("push", "origin", f"refs/tags/{version.tag}")
    except ReleaseError:
        # A tag left behind locally would make the retry refuse with "tag already exists".
        git("tag", "--delete", version.tag)
        raise
    command = [*GH, "release", "create", version.tag, *assets, "--verify-tag", "--title", f"RideHud {version}", "--notes-file", "-", channel]
    try:
        run(command, input=notes)
    except ReleaseError as exc:
        raise ReleaseError(f"{exc}\nTag {version.tag} is pushed but its GitHub Release was not created. Finish by hand with: gh release create {version.tag} <assets> --verify-tag --title 'RideHud {version}' --notes-file <notes> {channel}") from exc
    print(f"Published {'pre-release' if prerelease else 'release'} {version.tag}.")


def check_releasable(version: Version) -> None:
    if version.rc is not None:
        raise ReleaseError(f"{VERSION_FILE} holds the candidate version {version}; branches only ever hold final versions")
    # Internal notes never reach the CHANGELOG, so one that lands after preparation waits for the next release instead of blocking this one.
    pending = [fragment for fragment in fragments() if fragment.kind != "internal"]
    if pending:
        raise ReleaseError(f"{len(pending)} release note(s) are still pending in {FRAGMENTS}/; run 'python3 tools/release/release.py prepare' on {INTEGRATION_BRANCH} first")
    newest = newest_changelog_version()
    if newest != str(version):
        raise ReleaseError(f"{VERSION_FILE} says {version} but the newest {CHANGELOG} section is {newest or 'missing'}")
    ensure_tag_free(version.tag)
    latest = latest_release()
    if latest and latest.key() >= version.key():
        raise ReleaseError(f"{version} is not newer than the latest release {latest}")


def latest_release() -> Version | None:
    return max((tag for tag in tags() if tag.rc is None), key=Version.key, default=None)


def cmd_status(_: argparse.Namespace) -> None:
    current = read_version()
    pending = fragments()
    print(f"Current version: {current}")
    print(f"Pending notes: {len(pending)}")
    for fragment in pending:
        print(f"  {FRAGMENTS}/{fragment.name} ({fragment.kind})")
    upcoming = next_version(current, pending)
    print(f"Next version: {upcoming}" if upcoming else "Next version: none (no pending note changes the version)")


def cmd_check_notes(args: argparse.Namespace) -> None:
    fragments()
    # A renamed existing note is not a new one, so renames are detected and left out.
    added = [line for line in git("diff", "--name-only", "--find-renames", "--diff-filter=A", f"{args.base}...HEAD", "--", FRAGMENTS).splitlines() if Path(line).name != "README.md"]
    if not added and not args.allow_none:
        raise ReleaseError(
            "This pull request adds no release note.\n"
            "Add changelog.d/<PR number>.<type>.md, for example changelog.d/42.fix.md for a fix, or changelog.d/42.internal.md for a chore, CI or docs change.\n"
            + NOTE_HELP
        )
    print(f"Release notes OK ({len(added)} added).")


def cmd_check_release(args: argparse.Namespace) -> None:
    version = read_version()
    check_releasable(version)
    expected = f"chore(release): {version}"
    if args.title is not None and args.title.strip() != expected:
        raise ReleaseError(f"a pull request into {RELEASE_BRANCH} releases {version}, so title it '{expected}'. Feature and fix pull requests target {INTEGRATION_BRANCH}.")
    print(f"Ready to release {version}.")


def bump_in_place() -> Version:
    """Folds the pending notes into CHANGELOG.md, sets the new version and commits both on the current branch."""
    upcoming = next_version(read_version(), fragments())
    if upcoming is None:
        raise ReleaseError("no pending release note changes the version, so there is nothing to release")
    ensure_tag_free(upcoming.tag)
    apply_version(upcoming)
    git("commit", "--message", f"chore(release): {upcoming}")
    return upcoming


def cmd_bump(args: argparse.Namespace) -> None:
    ensure_clean()
    fetch()
    print(f"Committed the {bump_in_place()} changelog and version on {current_branch() or 'a detached HEAD'}.")


def cmd_prepare(args: argparse.Namespace) -> None:
    ensure_clean()
    if current_branch() != INTEGRATION_BRANCH:
        raise ReleaseError(f"check out {INTEGRATION_BRANCH} first")
    fetch(INTEGRATION_BRANCH)
    ensure_matches_origin(INTEGRATION_BRANCH)
    current = read_version()
    upcoming = next_version(current, fragments())
    if upcoming is None:
        raise ReleaseError("no pending release note changes the version, so there is nothing to release")
    ensure_tag_free(upcoming.tag)
    branch = f"release/{upcoming.tag}"
    if git("branch", "--list", branch) or git("ls-remote", "--heads", "origin", branch):
        raise ReleaseError(f"branch {branch} already exists")
    title = f"chore(release): {upcoming}"
    if args.dry_run:
        print(f"Would create {branch} from {INTEGRATION_BRANCH}, release {current} -> {upcoming}, and open '{title}' into {INTEGRATION_BRANCH}.\n\n{draft_notes(upcoming)}")
        return
    git("switch", "--create", branch)
    bump_in_place()
    git("push", "--set-upstream", "origin", branch)
    print(f"Pushed {branch} with the {upcoming} changelog and version.")
    if args.no_pr:
        return
    body = f"Folds the pending release notes into CHANGELOG.md and sets the version to {upcoming}. After this merges, open the release pull request with `python3 tools/release/release.py promote`.\n\n{release_notes(upcoming)}\n"
    print(run([*GH, "pr", "create", "--base", INTEGRATION_BRANCH, "--head", branch, "--title", title, "--body-file", "-"], input=body).stdout.strip())


def cmd_promote(args: argparse.Namespace) -> None:
    ensure_clean()
    if current_branch() != INTEGRATION_BRANCH:
        raise ReleaseError(f"check out {INTEGRATION_BRANCH} first")
    fetch(INTEGRATION_BRANCH, RELEASE_BRANCH)
    ensure_matches_origin(INTEGRATION_BRANCH)
    version = read_version()
    check_releasable(version)
    title = f"chore(release): {version}"
    if args.dry_run:
        print(f"Would open '{title}' from {INTEGRATION_BRANCH} into {RELEASE_BRANCH}.\n\n{release_notes(version)}")
        return
    body = f"Releases {version}. Merge with a merge commit once CI is green, then run the Release workflow on {RELEASE_BRANCH} with channel final.\n\n{release_notes(version)}\n"
    print(run([*GH, "pr", "create", "--base", RELEASE_BRANCH, "--head", INTEGRATION_BRANCH, "--title", title, "--body-file", "-"], input=body).stdout.strip())


def cmd_candidate(args: argparse.Namespace) -> None:
    ensure_clean()
    start_branch, start_commit = current_branch(), git("rev-parse", "HEAD")
    fetch()
    current = read_version()
    if current.rc is not None:
        raise ReleaseError(f"{VERSION_FILE} holds the candidate version {current}; cut candidates from a branch")
    pending = fragments()
    if args.rc_version:
        target = Version.parse(args.rc_version)
        if target.rc is None:
            raise ReleaseError(f"--rc-version needs the form X.Y.Z-rc.N, not {target}")
        if target.final.key() <= current.key():
            raise ReleaseError(f"{target} is not ahead of the current version {current}")
    else:
        upcoming = next_version(current, pending)
        if upcoming is None:
            raise ReleaseError("no pending release note changes the version, so there is no candidate to cut")
        numbers = [tag.rc for tag in tags() if tag.rc is not None and tag.final == upcoming]
        target = Version(upcoming.major, upcoming.minor, upcoming.patch, max(numbers, default=0) + 1)
        target.check_encodable()
    latest = latest_release()
    if latest and latest.key() >= target.final.key():
        raise ReleaseError(f"{target.final} is not newer than the latest release {latest}; update the branch from {RELEASE_BRANCH} first")
    ensure_tag_free(target.tag)
    if args.dry_run:
        if args.asset:
            stage_assets(args.asset, target)
        print(f"Would tag {target.tag} on a detached commit from {start_branch or start_commit} and publish it as a pre-release.\n\n{draft_notes(target)}")
        return
    assets = stage_assets(args.asset or [], target)
    git("switch", "--detach")
    committed = False
    try:
        apply_version(target)
        git("commit", "--message", f"chore(release): publish {target}")
        committed = True
        publish_release(target, release_notes(target), assets, prerelease=True)
    finally:
        # Force only to drop a half-applied version; once committed the tree is clean and anything else stays.
        force = [] if committed else ["--force"]
        back = [start_branch] if start_branch else ["--detach", start_commit]
        try:
            git("switch", *force, *back)
        except ReleaseError as exc:
            # Raising here would replace a publish error and its recovery command.
            print(f"warning: stayed on the detached release commit; switch back by hand once local edits are saved ({exc})", file=sys.stderr)


def cmd_publish(args: argparse.Namespace) -> None:
    ensure_clean()
    branch = current_branch()
    if branch != RELEASE_BRANCH:
        raise ReleaseError(f"final releases are tagged on {RELEASE_BRANCH}; a hotfix reaches it through a pull request first")
    fetch(branch)
    ensure_matches_origin(branch)
    version = read_version()
    check_releasable(version)
    notes = release_notes(version)
    if args.dry_run:
        if args.asset:
            stage_assets(args.asset, version)
        print(f"Would tag {version.tag} at {git('rev-parse', '--short', 'HEAD')} on {branch} and publish it.\n\n{notes}")
        return
    publish_release(version, notes, stage_assets(args.asset or [], version), prerelease=False)


def cmd_notes(args: argparse.Namespace) -> None:
    print(release_notes(Version.parse(args.version) if args.version else read_version()))


def parser() -> argparse.ArgumentParser:
    root = argparse.ArgumentParser(description=__doc__)
    sub = root.add_subparsers(dest="command", required=True)
    sub.add_parser("status", help="show the current version, pending notes and the next version").set_defaults(func=cmd_status)
    check_notes = sub.add_parser("check-notes", help="PR check: the pull request adds a valid release note")
    check_notes.add_argument("--base", required=True, help="base ref to diff against, such as origin/development")
    check_notes.add_argument("--allow-none", action="store_true", help="validate notes without requiring a new one")
    check_notes.set_defaults(func=cmd_check_notes)
    check_release = sub.add_parser("check-release", help="PR check: the tree is a prepared, untagged release")
    check_release.add_argument("--title", help="pull request title, which must be 'chore(release): X.Y.Z'")
    check_release.set_defaults(func=cmd_check_release)
    sub.add_parser("bump", help="fold pending notes into CHANGELOG.md and commit the new version on the current branch (hotfixes)").set_defaults(func=cmd_bump)
    prepare = sub.add_parser("prepare", help=f"open the PR into {INTEGRATION_BRANCH} that folds pending notes into CHANGELOG.md and bumps the version")
    prepare.add_argument("--no-pr", action="store_true", help="push the release branch without opening a pull request")
    prepare.add_argument("--dry-run", action="store_true")
    prepare.set_defaults(func=cmd_prepare)
    promote = sub.add_parser("promote", help=f"open the release pull request from {INTEGRATION_BRANCH} into {RELEASE_BRANCH}")
    promote.add_argument("--dry-run", action="store_true")
    promote.set_defaults(func=cmd_promote)
    candidate = sub.add_parser("candidate", help="tag X.Y.Z-rc.N on a detached commit and publish a pre-release")
    candidate.add_argument("--rc-version", help="exact candidate version; default derives it from the pending notes")
    candidate.add_argument("--asset", action="append", help="file to attach, such as an SBOM; repeatable")
    candidate.add_argument("--dry-run", action="store_true")
    candidate.set_defaults(func=cmd_candidate)
    publish = sub.add_parser("publish", help=f"tag the prepared version on {RELEASE_BRANCH} and publish the GitHub Release")
    publish.add_argument("--asset", action="append", help="file to attach, such as an SBOM; repeatable")
    publish.add_argument("--dry-run", action="store_true")
    publish.set_defaults(func=cmd_publish)
    notes = sub.add_parser("notes", help="print a release's CHANGELOG section")
    notes.add_argument("--version", help="version to print; default is version.properties")
    notes.set_defaults(func=cmd_notes)
    return root


def main(argv: list[str] | None = None) -> int:
    args = parser().parse_args(argv)
    try:
        args.func(args)
    except ReleaseError as exc:
        message = str(exc)
        if os.environ.get("GITHUB_ACTIONS") == "true":
            print("::error::" + message.replace("%", "%25").replace("\r", "").replace("\n", "%0A"))
        print(f"error: {message}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
