"""Tests for tools/release/release.py. End-to-end cases drive real git repos with a bare origin and a recording stand-in for gh."""

from __future__ import annotations

import importlib.util
import json
import os
import shutil
import subprocess
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
SCRIPT = REPO / "tools" / "release" / "release.py"
SPEC = importlib.util.spec_from_file_location("release", SCRIPT)
release = importlib.util.module_from_spec(SPEC)
sys.modules["release"] = release
SPEC.loader.exec_module(release)
Version = release.Version

FAKE_GH = textwrap.dedent(
    """
    import json, os, sys
    with open(os.environ["FAKE_GH_LOG"], "a") as log:
        log.write(json.dumps({"argv": sys.argv[1:], "stdin": sys.stdin.read()}) + "\\n")
    if os.environ.get("FAKE_GH_TOUCH"):
        with open(os.environ["FAKE_GH_TOUCH"], "a") as touched:
            touched.write("# edited while the release ran\\n")
    if os.environ.get("FAKE_GH_FAIL"):
        sys.exit("gh: HTTP 502")
    print("https://example.invalid/fake")
    """
)
HAVE_UVX = shutil.which("uvx") is not None


class VersionTest(unittest.TestCase):
    def test_parse_and_format(self):
        self.assertEqual(str(Version.parse("0.2.0-rc.3")), "0.2.0-rc.3")
        self.assertEqual(Version.parse("1.4.2").tag, "v1.4.2")
        for bad in ["1.2", "v1.2.3", "1.2.3-beta.1", "01.2.3x"]:
            with self.assertRaises(release.ReleaseError):
                Version.parse(bad)

    def test_pre_1_0_breaking_bumps_minor(self):
        self.assertEqual(Version(0, 1, 4).bump(3), Version(0, 2, 0))
        self.assertEqual(Version(0, 1, 4).bump(2), Version(0, 2, 0))
        self.assertEqual(Version(0, 1, 4).bump(1), Version(0, 1, 5))

    def test_from_1_0_semver(self):
        self.assertEqual(Version(1, 2, 3).bump(3), Version(2, 0, 0))
        self.assertEqual(Version(1, 2, 3).bump(2), Version(1, 3, 0))
        self.assertEqual(Version(1, 2, 3).bump(1), Version(1, 2, 4))

    def test_candidates_order_below_their_final(self):
        self.assertLess(Version.parse("0.2.0-rc.7").key(), Version.parse("0.2.0").key())
        self.assertLess(Version.parse("0.2.0").key(), Version.parse("0.2.1-rc.1").key())

    def test_versions_outside_the_version_code_scheme_are_refused(self):
        for bad in ["210.0.0", "1.100.0", "1.0.100", "1.0.0-rc.99"]:
            with self.assertRaises(release.ReleaseError):
                Version.parse(bad)
        Version.parse("209.99.99-rc.98")

    def test_internal_notes_never_move_the_version(self):
        internal = release.Fragment("1.internal.md", "internal", 1)
        fix = release.Fragment("2.fix.md", "fix", 2)
        self.assertIsNone(release.next_version(Version(0, 1, 0), [internal]))
        self.assertEqual(release.next_version(Version(0, 1, 0), [internal, fix]), Version(0, 1, 1))


class RepoCase(unittest.TestCase):
    """A scratch copy of the release files in a git repo whose origin is a local bare repository."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="ridehud-release-test-"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.root = self.tmp / "repo"
        self.origin = self.tmp / "origin.git"
        self.gh_log = self.tmp / "gh.log"
        empty_config = self.tmp / "gitconfig"
        empty_config.write_text("")
        self.env = {
            **os.environ,
            "RIDEHUD_RELEASE_ROOT": str(self.root),
            "RIDEHUD_GH": f"{sys.executable} {self.tmp / 'fake_gh.py'}",
            "FAKE_GH_LOG": str(self.gh_log),
            "GIT_CONFIG_GLOBAL": str(empty_config),
            "GIT_CONFIG_NOSYSTEM": "1",
            "GIT_AUTHOR_NAME": "Test",
            "GIT_AUTHOR_EMAIL": "test@example.invalid",
            "GIT_COMMITTER_NAME": "Test",
            "GIT_COMMITTER_EMAIL": "test@example.invalid",
        }
        self.env.pop("GITHUB_ACTIONS", None)
        (self.tmp / "fake_gh.py").write_text(FAKE_GH)
        for rel in ["towncrier.toml", "CHANGELOG.md", "version.properties", "changelog.d/README.md", "tools/release/changelog.md.jinja"]:
            (self.root / rel).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(REPO / rel, self.root / rel)
        self.git("init", "--quiet", "--initial-branch", "main", cwd=self.root)
        self.git("add", "--all")
        self.git("commit", "--quiet", "--message", "chore: initial")
        self.git("init", "--quiet", "--bare", str(self.origin), cwd=self.tmp)
        self.git("remote", "add", "origin", str(self.origin))
        self.git("push", "--quiet", "--set-upstream", "origin", "main")
        self.git("switch", "--quiet", "--create", "development")
        self.git("push", "--quiet", "--set-upstream", "origin", "development")

    def git(self, *args, cwd=None):
        return subprocess.run(["git", *args], cwd=cwd or self.root, env=self.env, text=True, capture_output=True, check=True).stdout.strip()

    def release(self, *args, ok=True):
        result = subprocess.run([sys.executable, str(SCRIPT), *args], cwd=self.root, env=self.env, text=True, capture_output=True)
        if ok and result.returncode != 0:
            self.fail(f"release.py {' '.join(args)} failed:\n{result.stdout}\n{result.stderr}")
        if not ok and result.returncode == 0:
            self.fail(f"release.py {' '.join(args)} unexpectedly passed:\n{result.stdout}")
        return result

    def note(self, name, text, message=None):
        (self.root / "changelog.d" / name).write_text(text)
        self.git("add", "--all")
        self.git("commit", "--quiet", "--message", message or f"feat: {name}")
        self.git("push", "--quiet")

    def gh_calls(self):
        if not self.gh_log.exists():
            return []
        return [json.loads(line) for line in self.gh_log.read_text().splitlines()]

    def version(self):
        return (self.root / "version.properties").read_text()


class NoteCheckTest(RepoCase):
    def test_a_pull_request_without_a_note_fails_with_the_fix(self):
        self.git("switch", "--quiet", "--create", "feat/x")
        (self.root / "code.txt").write_text("x")
        self.git("add", "--all")
        self.git("commit", "--quiet", "--message", "feat: x")
        result = self.release("check-notes", "--base", "development", ok=False)
        self.assertIn("adds no release note", result.stderr)
        self.assertIn("changelog.d/42.fix.md", result.stderr)
        self.release("check-notes", "--base", "development", "--allow-none")

    def test_a_valid_note_passes(self):
        self.git("switch", "--quiet", "--create", "feat/x")
        (self.root / "changelog.d" / "7.feature.md").write_text("**Riders can do a thing**\n\nDetails.\n")
        self.git("add", "--all")
        self.git("commit", "--quiet", "--message", "feat: x")
        self.assertIn("1 added", self.release("check-notes", "--base", "development").stdout)

    def test_renaming_an_existing_note_is_not_a_new_note(self):
        self.note("7.feature.md", "**Riders can do a thing**\n")
        self.git("switch", "--quiet", "--create", "feat/y")
        self.git("mv", "changelog.d/7.feature.md", "changelog.d/8.feature.md")
        self.git("commit", "--quiet", "--message", "feat: y")
        self.assertIn("adds no release note", self.release("check-notes", "--base", "development", ok=False).stderr)

    def test_invalid_notes_are_all_reported(self):
        notes = self.root / "changelog.d"
        (notes / "7.feature.md").write_text("no bold title\n")
        (notes / "8.chore.md").write_text("**Unknown type**\n")
        (notes / "9.fix.md").write_bytes(b"**Caf\xc3\xa9 fix**\n")
        (notes / "10.fix.md").write_text("  \n")
        result = self.release("status", ok=False)
        for expected in ["7.feature.md: start with a bold title", "8.chore.md: name it", "9.fix.md: use ASCII only", "10.fix.md: the note is empty"]:
            self.assertIn(expected, result.stderr)


@unittest.skipUnless(HAVE_UVX, "uvx is needed to run towncrier")
class FlowTest(RepoCase):
    def test_candidates_are_tagged_off_branch_and_numbered(self):
        self.note("12.feature.md", "**The watch stays awake for the whole ride**\n")
        self.note("13.internal.md", "Add CI.\n")
        head = self.git("rev-parse", "HEAD")

        self.assertIn("Would tag v0.2.0-rc.1", self.release("candidate", "--dry-run").stdout)
        self.release("candidate")
        self.release("candidate")

        self.assertEqual(self.git("rev-parse", "HEAD"), head)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "development")
        self.assertIn("version=0.1.0", self.version())
        self.assertTrue((self.root / "changelog.d" / "12.feature.md").exists())
        remote_tags = self.git("ls-remote", "--tags", "origin")
        self.assertIn("refs/tags/v0.2.0-rc.1", remote_tags)
        self.assertIn("refs/tags/v0.2.0-rc.2", remote_tags)
        self.assertEqual(self.git("branch", "--all", "--contains", "v0.2.0-rc.1"), "")
        self.assertEqual(self.git("show", "v0.2.0-rc.2:version.properties").splitlines()[-1], "version=0.2.0-rc.2")

        calls = self.gh_calls()
        self.assertEqual(len(calls), 2)
        self.assertIn("--prerelease", calls[0]["argv"])
        self.assertIn("--verify-tag", calls[0]["argv"])
        self.assertIn("The watch stays awake", calls[0]["stdin"])
        self.assertNotIn("Add CI", calls[0]["stdin"])

    def test_an_explicit_candidate_version_must_be_ahead(self):
        self.note("12.fix.md", "**A fix**\n")
        self.release("candidate", "--rc-version", "0.1.0-rc.1", ok=False)
        self.release("candidate", "--rc-version", "1.0.0", ok=False)
        self.release("candidate", "--rc-version", "1.0.0-rc.0")
        self.assertIn("refs/tags/v1.0.0-rc.0", self.git("ls-remote", "--tags", "origin"))

    def test_an_explicit_candidate_version_still_validates_notes(self):
        self.note("12.fix.md", "A fix without a bold title\n")
        self.assertIn("12.fix.md", self.release("candidate", "--rc-version", "1.0.0-rc.1", ok=False).stderr)
        self.assertEqual(self.git("tag", "--list"), "")
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "development")

    def test_a_rejected_tag_push_can_be_retried(self):
        self.note("12.fix.md", "**A fix**\n")
        hook = self.origin / "hooks" / "pre-receive"
        hook.write_text("#!/bin/sh\nexit 1\n")
        hook.chmod(0o755)
        self.release("candidate", ok=False)
        self.assertEqual(self.git("tag", "--list"), "")
        hook.unlink()
        self.release("candidate")
        self.assertIn("refs/tags/v0.1.1-rc.1", self.git("ls-remote", "--tags", "origin"))

    def test_a_failed_candidate_release_prints_a_prerelease_recovery(self):
        self.note("12.fix.md", "**A fix**\n")
        self.env["FAKE_GH_FAIL"] = "1"
        stderr = self.release("candidate", ok=False).stderr
        self.assertIn("is pushed but its GitHub Release was not created", stderr)
        self.assertIn("--prerelease", stderr.strip().splitlines()[-1])
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "development")

    def test_a_blocked_switch_back_keeps_the_recovery_command(self):
        self.note("12.fix.md", "**A fix**\n")
        self.env["FAKE_GH_FAIL"] = "1"
        self.env["FAKE_GH_TOUCH"] = str(self.root / "version.properties")
        stderr = self.release("candidate", ok=False).stderr
        self.assertIn("stayed on the detached release commit", stderr)
        self.assertIn("--prerelease", stderr.strip().splitlines()[-1])
        self.assertIn("edited while the release ran", self.version())

    def test_publish_runs_only_on_main(self):
        self.assertIn("final releases are tagged on main", self.release("publish", ok=False).stderr)
        self.assertIn("unrecognized arguments: --allow-branch", self.release("publish", "--allow-branch", ok=False).stderr)

    def test_no_candidate_for_a_released_version(self):
        self.git("tag", "v0.2.0")
        self.git("push", "--quiet", "origin", "v0.2.0")
        self.note("12.feature.md", "**A feature**\n")
        self.assertIn("not newer than the latest release 0.2.0", self.release("candidate", ok=False).stderr)
        self.assertIn("not newer than the latest release 0.2.0", self.release("candidate", "--rc-version", "0.2.0-rc.5", ok=False).stderr)

    def test_a_bump_past_the_version_code_scheme_is_refused_before_any_change(self):
        (self.root / "version.properties").write_text("version=0.2.99\n")
        self.note("12.fix.md", "**A fix**\n")
        self.assertIn("0.2.100 does not fit", self.release("prepare", "--no-pr", ok=False).stderr)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "development")
        self.assertEqual(self.git("status", "--porcelain"), "")

    def test_a_late_internal_note_does_not_block_the_prepared_release(self):
        self.note("12.fix.md", "**A fix**\n")
        self.release("bump")
        self.git("push", "--quiet")
        self.note("13.internal.md", "Tidy the docs.\n", message="docs: tidy")
        self.release("check-release", "--title", "chore(release): 0.1.1")

    def test_only_internal_notes_cut_nothing(self):
        self.note("13.internal.md", "Add CI.\n")
        self.assertIn("nothing to release", self.release("prepare", "--no-pr", ok=False).stderr)
        self.assertIn("no candidate to cut", self.release("candidate", ok=False).stderr)

    def test_prepare_promote_and_publish(self):
        self.note("12.feature.md", "**The watch stays awake for the whole ride**\n")
        self.note("14.fix.md", "**Rerouting no longer loops**\n")

        self.release("prepare", "--no-pr")
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "release/v0.2.0")
        self.assertIn("version=0.2.0", self.version())
        self.assertEqual(sorted(p.name for p in (self.root / "changelog.d").iterdir()), ["README.md"])
        self.assertIn("## 0.2.0 - ", (self.root / "CHANGELOG.md").read_text())
        self.release("check-release", "--title", "chore(release): 0.2.0")
        self.assertIn("title it 'chore(release): 0.2.0'", self.release("check-release", "--title", "feat: x", ok=False).stderr)

        # Merge the prepared branch into development, then development into main, as the two pull requests would.
        self.git("switch", "--quiet", "development")
        self.git("merge", "--quiet", "--no-ff", "--message", "Merge release/v0.2.0", "release/v0.2.0")
        self.git("push", "--quiet")
        self.release("promote")
        self.assertEqual(self.gh_calls()[-1]["argv"][:6], ["pr", "create", "--base", "main", "--head", "development"])
        self.git("switch", "--quiet", "main")
        self.git("merge", "--quiet", "--no-ff", "--message", "Merge development", "development")

        self.assertIn("differs from origin/main", self.release("publish", ok=False).stderr)
        self.git("push", "--quiet")
        sbom = self.tmp / "ridehud-android.cdx.json"
        sbom.write_text(json.dumps({"metadata": {"component": {"name": "RideHud", "version": "0.1.0"}}, "components": [{"name": "x"}]}))
        self.release("publish", "--asset", str(sbom))

        self.assertIn("refs/tags/v0.2.0", self.git("ls-remote", "--tags", "origin"))
        call = self.gh_calls()[-1]
        self.assertIn("--latest", call["argv"])
        staged = next(arg for arg in call["argv"] if arg.endswith("ridehud-android-0.2.0.cdx.json"))
        self.assertEqual(json.loads(Path(staged).read_text())["metadata"]["component"]["version"], "0.2.0")
        self.assertIn("Rerouting no longer loops", call["stdin"])
        self.assertIn("already exists", self.release("publish", ok=False).stderr)

    def test_publish_refuses_pending_notes_and_empty_sboms(self):
        self.note("12.fix.md", "**A fix**\n")
        self.git("switch", "--quiet", "main")
        self.git("merge", "--quiet", "--no-ff", "--message", "Merge development", "development")
        self.git("push", "--quiet")
        self.assertIn("still pending", self.release("publish", ok=False).stderr)
        self.git("switch", "--quiet", "development")
        self.release("bump")
        self.git("push", "--quiet")
        self.git("switch", "--quiet", "main")
        self.git("merge", "--quiet", "--no-ff", "--message", "Merge development", "development")
        self.git("push", "--quiet")
        empty = self.tmp / "empty.cdx.json"
        empty.write_text(json.dumps({"components": []}))
        self.assertIn("lists no components", self.release("publish", "--asset", str(empty), ok=False).stderr)
        self.assertNotIn("v0.1.1", self.git("ls-remote", "--tags", "origin"))


if __name__ == "__main__":
    unittest.main()
