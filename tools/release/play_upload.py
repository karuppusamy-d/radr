#!/usr/bin/env python3
"""Uploads the signed phone and watch bundles of a release tag to a Google Play testing track, both in one edit. Runbook: docs/play-store-release.md."""

from __future__ import annotations

import argparse
import hashlib
import http.client
import json
import os
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path
from urllib.parse import quote

from play import version_codes
from release import HEADING, START, ReleaseError, Version, git

PACKAGE = "net.techbuz.ridehud"
API = os.environ.get("RIDEHUD_PLAY_API", "https://androidpublisher.googleapis.com")
NOTES_LIMIT = 500
NO_NOTES = "Fixes and improvements."
TITLE = re.compile(r"^- \*\*(.+?)\*\*", re.M)
# An upload can take minutes, and Google asks for a long timeout.
TIMEOUT = 600
TRACKS_HELP = "one line per choice: internal=<phone track> <watch track>, and the same for closed"


class NoAnswer(ReleaseError):
    """The request may or may not have reached Google."""


class Play:
    """The few calls of the Google Play Developer API that an upload needs."""

    def __init__(self, token: str) -> None:
        self.token = token
        self.edit = ""

    def call(self, method: str, path: str, *, body: dict | None = None, file: Path | None = None) -> dict:
        prefix = "/upload" if file else ""
        request = urllib.request.Request(f"{API}{prefix}/androidpublisher/v3/applications/{PACKAGE}/edits{path}", method=method)
        request.add_header("Authorization", f"Bearer {self.token}")
        try:
            if file:
                with file.open("rb") as stream:
                    request.data = stream
                    request.add_header("Content-Type", "application/octet-stream")
                    # After the data, because setting the data removes this header.
                    request.add_header("Content-Length", str(file.stat().st_size))
                    return self.send(request)
            # Google refuses a POST without a length, so an empty body is sent as such.
            request.add_header("Content-Type", "application/json")
            request.data = json.dumps(body).encode() if body is not None else (b"" if method == "POST" else None)
            return self.send(request)
        except urllib.error.HTTPError as error:
            message = self.reason(error)
            kind = NoAnswer if error.code >= 500 else ReleaseError
            raise kind(f"Google Play refused {method} {path or '/'} ({error.code}): {message}") from error
        except (OSError, http.client.HTTPException) as error:
            raise NoAnswer(f"no answer from Google Play to {method} {path or '/'}: {error}") from error

    @staticmethod
    def send(request: urllib.request.Request) -> dict:
        with urllib.request.urlopen(request, timeout=TIMEOUT) as response:
            return json.loads(response.read() or b"{}")

    @staticmethod
    def reason(error: urllib.error.HTTPError) -> str:
        text = error.read().decode("utf-8", "replace")
        try:
            return json.loads(text)["error"]["message"]
        except (ValueError, KeyError, TypeError):
            return text[:500] or error.reason

    def open(self) -> None:
        self.edit = "/" + self.call("POST", "")["id"]

    def discard(self) -> None:
        """Nothing in an edit is live, and an abandoned one expires, so a failure here only deserves a warning."""
        if self.edit:
            try:
                self.call("DELETE", self.edit)
            except ReleaseError as error:
                print(f"warning: the edit could not be deleted and will expire: {error}", file=sys.stderr)
            self.edit = ""

    def tracks(self) -> dict[str, list[dict]]:
        return {track["track"]: track.get("releases", []) for track in self.call("GET", f"{self.edit}/tracks").get("tracks", [])}

    def bundles(self) -> set[int]:
        return {bundle["versionCode"] for bundle in self.call("GET", f"{self.edit}/bundles").get("bundles", [])}

    def language(self) -> str:
        return self.call("GET", f"{self.edit}/details")["defaultLanguage"]

    def upload(self, file: Path, code: int) -> None:
        with file.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        bundle = self.call("POST", f"{self.edit}/bundles?uploadType=media", file=file)
        if bundle.get("versionCode") != code:
            raise ReleaseError(f"{file.name} has version code {bundle.get('versionCode')}, not {code}")
        if bundle.get("sha256") != digest:
            raise ReleaseError(f"{file.name} did not arrive at Google Play intact")

    def assign(self, track: str, code: int, *, name: str, status: str, language: str, notes: str) -> None:
        release = {"name": name, "versionCodes": [str(code)], "status": status, "releaseNotes": [{"language": language, "text": notes}]}
        self.call("PUT", f"{self.edit}/tracks/{quote(track, safe='')}", body={"track": track, "releases": [release]})

    def validate(self) -> None:
        self.call("POST", f"{self.edit}:validate")

    def commit(self) -> None:
        # Without this, Google cancels a review that is already running.
        self.call("POST", f"{self.edit}:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW")


def parse_tracks(text: str) -> dict[str, tuple[str, str]]:
    """The phone and watch track of each choice, from the variable PLAY_TRACKS."""
    found: dict[str, tuple[str, str]] = {}
    for line in filter(None, (raw.strip() for raw in text.splitlines())):
        choice, separator, names = (part.strip() for part in line.partition("="))
        parts = names.split()
        if not separator or choice not in ("internal", "closed") or choice in found or len(parts) != 2:
            raise ReleaseError(f"PLAY_TRACKS: '{line}' is not clear; write {TRACKS_HELP}")
        phone, watch = parts
        if ":" in phone or not watch.startswith("wear:"):
            raise ReleaseError(f"PLAY_TRACKS: {choice} needs a phone track and then a watch track, which starts with 'wear:'")
        if "production" in (phone, watch.removeprefix("wear:")):
            raise ReleaseError("PLAY_TRACKS: production is released by hand in Play Console")
        found[choice] = (phone, watch)
    return found


def play_notes(changelog: str, version: Version) -> str:
    """The titles of the release notes, as many as Google Play has room for."""
    text = changelog.partition(START)[2]
    heading = next((match for match in HEADING.finditer(text) if match[1] == str(version)), None)
    if not heading:
        raise ReleaseError(f"CHANGELOG.md has no section for {version}")
    following = HEADING.search(text, heading.end())
    titles = TITLE.findall(text[heading.end(): following.start() if following else len(text)])
    if not titles:
        return NO_NOTES
    for count in range(len(titles), 0, -1):
        lines = [f"- {title}" for title in titles[:count]]
        if count < len(titles):
            lines.append(f"- And {len(titles) - count} more")
        if len("\n".join(lines)) <= NOTES_LIMIT:
            return "\n".join(lines)
    return NO_NOTES


def code_status(releases: list[dict], code: int) -> str | None:
    return next((release.get("status") for release in releases if str(code) in release.get("versionCodes", [])), None)


def describe(tracks: dict[str, list[dict]]) -> str:
    lines = []
    for name, releases in sorted(tracks.items()):
        held = [f"{'+'.join(release.get('versionCodes', [])) or 'no version'} {release.get('status')}" for release in releases]
        lines.append(f"| {name} | {', '.join(held) or 'empty'} |")
    return "\n".join(["| Track on Google Play | Versions |", "|---|---|", *lines])


def release_to(play: Play, version: Version, targets: tuple[str, str], status: str, files: tuple[Path, Path], notes: str, *, dry_run: bool) -> str:
    """Fills the open edit and commits it unless it is a dry run. Returns what happened."""
    tracks = play.tracks()
    codes = version_codes(version)
    missing = [name for name in targets if name not in tracks]
    if missing:
        raise ReleaseError(f"Google Play has no track {', '.join(missing)}; correct PLAY_TRACKS")
    held = [code_status(tracks[name], code) for name, code in zip(targets, codes)]
    if held == [status, status]:
        return f"{version} is already on {targets[0]} and {targets[1]} as {status}. Nothing to do."
    if status == "draft" and any(state not in (None, "draft") for state in held):
        raise ReleaseError(f"{version} is already released on this track and cannot become a draft again")
    for name, code in zip(targets, codes):
        newer = [int(other) for release in tracks[name] for other in release.get("versionCodes", []) if int(other) > code]
        if newer:
            raise ReleaseError(f"{name} already has the newer version {max(newer)}")
    known = play.bundles() | {int(code) for releases in tracks.values() for release in releases for code in release.get("versionCodes", [])}
    present = [code in known for code in codes]
    if any(present) and not all(present):
        raise ReleaseError(f"Google Play has only one of {codes[0]} (phone) and {codes[1]} (watch). Finish this version by hand in Play Console, or cut the next candidate")
    if not any(present):
        for file, code in zip(files, codes):
            print(f"Uploading {file.name} ({file.stat().st_size / 1e6:.0f} MB)", flush=True)
            play.upload(file, code)
    language = play.language()
    for name, code in zip(targets, codes):
        play.assign(name, code, name=str(version), status=status, language=language, notes=notes)
    play.validate()
    where = f"{version} ({codes[0]} on {targets[0]}, {codes[1]} on {targets[1]}) as {status}"
    if dry_run:
        return f"Dry run: Google Play accepts {where}. Nothing was released."
    try:
        play.commit()
        play.edit = ""
    except NoAnswer as error:
        play.edit = ""
        play.open()
        now = play.tracks()
        if [code_status(now.get(name, []), code) for name, code in zip(targets, codes)] != [status, status]:
            raise ReleaseError(f"{error}. The tracks do not show {version}; look in Play Console before trying again") from error
    return f"Released {where}."


def cmd_upload(args: argparse.Namespace) -> None:
    version = Version.parse(args.version)
    targets = parse_tracks(os.environ.get("PLAY_TRACKS", "")).get(args.track)
    if not targets and not args.dry_run:
        raise ReleaseError(f"PLAY_TRACKS has no line for {args.track}. A dry run prints the track names; then write {TRACKS_HELP}")
    files = tuple(Path(args.bundles) / f"ridehud-{kind}-{version}.aab" for kind in ("phone", "watch"))
    absent = [str(file) for file in files if not file.is_file()]
    if absent:
        raise ReleaseError(f"not found: {', '.join(absent)}")
    notes = play_notes(git("show", f"{args.sha}:CHANGELOG.md"), version)
    token = os.environ.get("PLAY_TOKEN", "")
    if not token:
        raise ReleaseError("PLAY_TOKEN is not set")
    play = Play(token)
    try:
        play.open()
        print(f"### Google Play\n\n{describe(play.tracks())}\n\nRelease notes:\n\n{notes}\n", flush=True)
        if targets:
            print(release_to(play, version, targets, args.status, files, notes, dry_run=args.dry_run))
        else:
            print(f"Dry run: PLAY_TRACKS has no line for {args.track} yet, so nothing was uploaded. Write {TRACKS_HELP}, with names from the table.")
    finally:
        play.discard()


def parser() -> argparse.ArgumentParser:
    root = argparse.ArgumentParser(description=__doc__)
    root.add_argument("--version", required=True, help="version to upload, such as 0.2.0-rc.1")
    root.add_argument("--sha", required=True, help="commit of the release tag, for the release notes")
    root.add_argument("--bundles", required=True, help="folder with the two signed bundles")
    root.add_argument("--track", required=True, choices=("internal", "closed"))
    root.add_argument("--status", required=True, choices=("draft", "completed"))
    root.add_argument("--dry-run", action="store_true", help="do everything except the release itself")
    root.set_defaults(func=cmd_upload)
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
