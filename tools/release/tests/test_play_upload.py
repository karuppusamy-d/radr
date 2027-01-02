"""Tests for tools/release/play_upload.py and sign-bundles.sh. Google Play is a fake server on this machine."""

from __future__ import annotations

import base64
import contextlib
import hashlib
import importlib.util
import io
import json
import os
import re
import shutil
import subprocess
import tempfile
import threading
import unittest
import zipfile
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest import mock
from urllib.parse import unquote, urlsplit

from test_play import play
from test_release import REPO, Version, release

with mock.patch.dict("sys.modules", play=play):
    SPEC = importlib.util.spec_from_file_location("play_upload", REPO / "tools" / "release" / "play_upload.py")
    upload = importlib.util.module_from_spec(SPEC)
    SPEC.loader.exec_module(upload)

CHANGELOG = f"# Changelog\n\n{release.START}\n## 0.2.0-rc.1 - 2027-01-02\n\n### New features\n\n- **Ride together**\n\n  Text. ([#1](x))\n- **See more**\n\n## 0.1.0 - 2026-12-01\n\n- **Old**\n"
TRACKS = "internal=internal wear:internal\nclosed=friends wear:friends\n"
PHONE, WATCH = 200010, 200011


class FakePlay(BaseHTTPRequestHandler):
    """Keeps what is live apart from what an edit changes, as Google does."""

    def log_message(self, *_):
        pass

    def answer(self, code, body=None):
        data = json.dumps(body or {}).encode()
        self.send_response(code)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def handle_call(self):
        state = self.server.state
        url = urlsplit(self.path)
        path = re.sub(r"^(/upload)?/androidpublisher/v3/applications/net\.techbuz\.ridehud/edits", "", url.path)
        # A request without a length is how the real server refuses a chunked or unsized body.
        if self.command in ("POST", "PUT") and self.headers.get("Content-Length") is None:
            return self.answer(411)
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        call = f"{self.command} {unquote(path)}" + (f"?{url.query}" if url.query else "")
        state["calls"].append(call)
        if self.headers["Authorization"] != "Bearer token":
            return self.answer(401, {"error": {"message": "bad token"}})
        for pattern, code in state["fail"].items():
            if re.search(pattern, call):
                if code == "after":
                    state["live"] = state["edit"]
                    return self.answer(503, {"error": {"message": "try later"}})
                return self.answer(code, {"error": {"message": "refused by the test"}})
        if call == "POST ":
            state["edit"] = json.loads(json.dumps(state["live"]))
            return self.answer(200, {"id": "7"})
        edit = state["edit"]
        if call == "GET /7/tracks":
            return self.answer(200, {"tracks": [{"track": name, "releases": releases} for name, releases in edit["tracks"].items()]})
        if call == "GET /7/bundles":
            return self.answer(200, {"bundles": [{"versionCode": code} for code in edit["bundles"]]} if edit["bundles"] else {})
        if call == "GET /7/details":
            return self.answer(200, {"defaultLanguage": "en-GB"})
        if call == "POST /7/bundles?uploadType=media":
            code = state["codes"].get(body, 0)
            edit["bundles"].append(code)
            return self.answer(200, {"versionCode": code, "sha256": state["sha256"] or hashlib.sha256(body).hexdigest()})
        if call.startswith("PUT /7/tracks/"):
            sent = json.loads(body)
            edit["tracks"][sent["track"]] = sent["releases"]
            return self.answer(200, sent)
        if call == "POST /7:validate":
            return self.answer(200)
        if call == "POST /7:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW":
            state["live"] = edit
            return self.answer(200)
        if call == "DELETE /7":
            return self.answer(204)
        return self.answer(404, {"error": {"message": f"unexpected {call}"}})

    do_GET = do_POST = do_PUT = do_DELETE = handle_call


class UploadTest(unittest.TestCase):
    def setUp(self):
        self.server = HTTPServer(("127.0.0.1", 0), FakePlay)
        self.addCleanup(self.server.server_close)
        # shutdown() waits for the next poll, which by default takes half a second.
        threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()
        self.addCleanup(self.server.shutdown)
        empty = {"bundles": [], "tracks": {name: [] for name in ("production", "internal", "wear:internal", "friends", "wear:friends")}}
        self.state = self.server.state = {"calls": [], "fail": {}, "live": empty, "edit": None, "codes": {b"phone": PHONE, b"watch": WATCH}, "sha256": None}
        self.folder = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder)
        for kind in ("phone", "watch"):
            (self.folder / f"ridehud-{kind}-0.2.0-rc.1.aab").write_bytes(kind.encode())

    def put(self, track, code, status="completed"):
        self.state["live"]["tracks"][track] = [{"versionCodes": [str(code)], "status": status}]
        self.state["live"]["bundles"].append(code)

    def run_upload(self, *flags, track="internal", status="completed", tracks=TRACKS, token="token", ok=True):
        out, err = io.StringIO(), io.StringIO()
        environ = {"PLAY_TOKEN": token, "PLAY_TRACKS": tracks, "GITHUB_ACTIONS": "false"}
        arguments = ["--version", "0.2.0-rc.1", "--sha", "abc", "--bundles", str(self.folder), "--track", track, "--status", status, *flags]
        with (
            mock.patch.object(upload, "API", f"http://127.0.0.1:{self.server.server_port}"),
            mock.patch.object(upload, "git", return_value=CHANGELOG),
            mock.patch.dict(os.environ, environ),
            contextlib.redirect_stdout(out),
            contextlib.redirect_stderr(err),
        ):
            code = upload.main(arguments)
        self.assertEqual(code == 0, ok, out.getvalue() + err.getvalue())
        return out.getvalue() if ok else err.getvalue()

    def live(self, track):
        return [(one["versionCodes"], one["status"]) for one in self.state["live"]["tracks"][track]]

    def called(self, pattern):
        return [call for call in self.state["calls"] if re.search(pattern, call)]

    def test_both_apps_go_live_in_one_commit(self):
        self.put("internal", 101010)
        self.assertIn("Released 0.2.0-rc.1", self.run_upload())
        self.assertEqual(self.live("internal"), [([str(PHONE)], "completed")])
        self.assertEqual(self.live("wear:internal"), [([str(WATCH)], "completed")])
        self.assertEqual(len(self.called(":commit")), 1)
        self.assertEqual(self.called("DELETE"), [])
        sent = self.state["live"]["tracks"]["internal"][0]
        self.assertEqual(sent["name"], "0.2.0-rc.1")
        self.assertEqual(sent["releaseNotes"], [{"language": "en-GB", "text": "- Ride together\n- See more"}])

    def test_a_dry_run_checks_everything_and_releases_nothing(self):
        before = json.dumps(self.state["live"])
        self.assertIn("Nothing was released", self.run_upload("--dry-run"))
        self.assertEqual(len(self.called("uploadType")), 2)
        self.assertEqual(len(self.called(":validate")), 1)
        self.assertEqual(self.called(":commit"), [])
        self.assertEqual(self.called("DELETE"), ["DELETE /7"])
        self.assertEqual(json.dumps(self.state["live"]), before)

    def test_the_first_dry_run_prints_the_track_names(self):
        printed = self.run_upload("--dry-run", tracks="")
        self.assertIn("| wear:friends | empty |", printed)
        self.assertEqual(self.called("uploadType"), [])
        self.assertEqual(self.called("DELETE"), ["DELETE /7"])
        self.assertIn("PLAY_TRACKS has no line for internal", self.run_upload(tracks="", ok=False))

    def test_the_wrong_bundle_or_a_damaged_one_is_not_released(self):
        self.state["codes"][b"watch"] = PHONE
        self.assertIn("has version code 200010, not 200011", self.run_upload(ok=False))
        self.state["codes"][b"watch"] = WATCH
        self.state["sha256"] = "0"
        self.assertIn("did not arrive", self.run_upload(ok=False))
        self.assertEqual(self.called(":commit"), [])
        self.assertEqual(len(self.called("DELETE")), 2)

    def test_running_it_again_changes_nothing(self):
        self.put("internal", PHONE)
        self.put("wear:internal", WATCH)
        self.assertIn("Nothing to do", self.run_upload())
        self.assertEqual(self.called("PUT|uploadType|:commit"), [])

    def test_a_version_on_play_moves_without_a_second_upload(self):
        self.put("internal", PHONE)
        self.put("wear:internal", WATCH)
        self.run_upload(track="closed")
        self.assertEqual(self.called("uploadType"), [])
        self.assertEqual(self.live("friends") + self.live("wear:friends"), [([str(PHONE)], "completed"), ([str(WATCH)], "completed")])

    def test_a_draft_is_released_but_a_release_never_becomes_a_draft(self):
        self.put("internal", PHONE, "draft")
        self.put("wear:internal", WATCH, "draft")
        self.run_upload()
        self.assertEqual(self.live("internal"), [([str(PHONE)], "completed")])
        self.assertIn("cannot become a draft", self.run_upload(status="draft", ok=False))

    def test_half_a_version_on_play_stops(self):
        self.put("internal", PHONE)
        self.assertIn("has only one of 200010 (phone) and 200011 (watch)", self.run_upload(ok=False))
        self.assertEqual(self.called("uploadType|:commit"), [])

    def test_an_older_version_does_not_replace_a_newer_one(self):
        self.put("wear:internal", 200021)
        self.assertIn("wear:internal already has the newer version 200021", self.run_upload(ok=False))
        self.assertEqual(self.called("uploadType|:commit"), [])

    def test_a_commit_without_an_answer_is_looked_up(self):
        self.state["fail"] = {":commit": "after"}
        self.assertIn("Released 0.2.0-rc.1", self.run_upload())
        self.state["live"]["tracks"].update({"internal": [], "wear:internal": []})
        self.state["live"]["bundles"].clear()
        self.state["fail"] = {":commit": 503}
        self.assertIn("look in Play Console", self.run_upload(ok=False))

    def test_a_refusal_shows_googles_reason_and_drops_the_edit(self):
        self.state["fail"] = {":commit": 403}
        message = self.run_upload(ok=False)
        self.assertIn("(403): refused by the test", message)
        self.assertEqual(self.called("DELETE"), ["DELETE /7"])
        self.assertEqual(self.live("internal"), [])
        self.assertIn("bad token", self.run_upload(token="other", ok=False))

    def test_unclear_or_production_tracks_are_refused(self):
        for text, reason in {
            "internal=internal": "is not clear",
            "beta=beta wear:beta": "is not clear",
            "internal=a wear:a\ninternal=b wear:b": "is not clear",
            "internal=wear:internal internal": "needs a phone track",
            "closed=production wear:friends": "by hand",
            "closed=friends wear:production": "by hand",
        }.items():
            with self.subTest(text=text), self.assertRaisesRegex(release.ReleaseError, reason):
                upload.parse_tracks(text)
        self.assertIn("no track missing", self.run_upload(tracks="internal=missing wear:internal", ok=False))
        self.assertEqual(self.called("uploadType|:commit"), [])


class NotesTest(unittest.TestCase):
    def notes(self, *titles):
        body = "".join(f"- **{title}**\n\n  Text.\n" for title in titles)
        return upload.play_notes(f"{release.START}\n## 0.2.0 - 2027-01-02\n\n{body}\n## 0.1.0 - 2026-12-01\n\n- **Old**\n", Version.parse("0.2.0"))

    def test_only_the_titles_of_this_version(self):
        self.assertEqual(self.notes("One", "Two"), "- One\n- Two")
        self.assertEqual(self.notes(), upload.NO_NOTES)
        with self.assertRaisesRegex(release.ReleaseError, "no section for 0.3.0"):
            upload.play_notes(CHANGELOG, Version.parse("0.3.0"))

    def test_long_notes_end_at_a_whole_line(self):
        text = self.notes(*[f"Title {number} {'x' * 40}" for number in range(44)])
        self.assertLessEqual(len(text), 500)
        lines = text.split("\n")
        self.assertEqual(lines[-1], f"- And {44 - len(lines) + 1} more")
        self.assertTrue(all(line.endswith("x" * 40) for line in lines[:-1]))
        self.assertEqual(self.notes("y" * 499), upload.NO_NOTES)


@unittest.skipUnless(shutil.which("jarsigner") and shutil.which("keytool"), "needs a JDK")
class SignTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp())
        cls.addClassCleanup(shutil.rmtree, cls.tmp)
        store = cls.tmp / "test.jks"
        subprocess.run(["keytool", "-genkeypair", "-keystore", store, "-storetype", "PKCS12", "-alias", "upload", "-keyalg", "EC", "-dname", "CN=Test", "-storepass", "test-password"], check=True, capture_output=True)
        listed = subprocess.run(["keytool", "-list", "-v", "-keystore", store, "-storepass", "test-password"], check=True, capture_output=True, text=True).stdout
        cls.good = {"KEYSTORE": base64.encodebytes(store.read_bytes()).decode(), "KEYSTORE_PASSWORD": "test-password", "CERT_SHA256": re.search(r"SHA256: (\S+)", listed)[1]}

    def sign(self, **changes):
        folder = Path(tempfile.mkdtemp(dir=self.tmp))
        for kind in ("phone", "watch"):
            with zipfile.ZipFile(folder / f"ridehud-{kind}-0.2.0-unsigned.aab", "w") as bundle:
                bundle.writestr("base/manifest", kind)
        scratch = folder / "scratch"
        scratch.mkdir()
        environ = {**os.environ, **self.good, **changes, "TMPDIR": str(scratch)}
        result = subprocess.run([REPO / "tools/release/sign-bundles.sh", folder, "0.2.0"], env=environ, capture_output=True, text=True)
        self.assertEqual(list(scratch.glob("**/*.jks")), [], "the key was left behind")
        return folder, result

    def test_both_bundles_are_signed_with_the_expected_key(self):
        folder, result = self.sign()
        self.assertEqual(result.returncode, 0, result.stderr)
        for kind in ("phone", "watch"):
            self.assertIn("META-INF/UPLOAD.EC", zipfile.ZipFile(folder / f"ridehud-{kind}-0.2.0.aab").namelist())

    def test_another_key_a_wrong_password_and_a_missing_secret_stop(self):
        self.assertIn("signed with another key", self.sign(CERT_SHA256="AA:BB")[1].stderr)
        for changes in ({"KEYSTORE_PASSWORD": "wrong"}, {"KEYSTORE": ""}, {"CERT_SHA256": ""}):
            with self.subTest(changes=changes):
                self.assertNotEqual(self.sign(**changes)[1].returncode, 0)


if __name__ == "__main__":
    unittest.main()
