"""Tests for tools/release/play.py and the workflow that runs it. Tags are checked in the same scratch repositories as release.py."""

from __future__ import annotations

import importlib.util
import re
import subprocess
import sys
import unittest

from test_release import REPO, RepoCase, Version, release

SCRIPT = REPO / "tools" / "release" / "play.py"
SPEC = importlib.util.spec_from_file_location("play", SCRIPT)
play = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(play)

WORKFLOW = (REPO / ".github" / "workflows" / "play-release.yml").read_text(encoding="utf-8")
STAGING = {
    "RIDEHUD_BACKEND_PROXY_URL": "https://staging-api.example.invalid",
    "RIDEHUD_FIREBASE_PROJECT_ID": "demo-staging",
    "RIDEHUD_FIREBASE_APP_ID": "1:1:android:1",
    "RIDEHUD_FIREBASE_WEB_API_KEY": "demo-key",
    "RIDEHUD_FIREBASE_GOOGLE_WEB_CLIENT_ID": "demo.example.invalid",
    "RIDEHUD_FIREBASE_AUTH_DOMAIN": "demo.example.invalid",
    "PLAY_PRO_SUBSCRIPTION_IDS": "pro",
    "PLAY_PRO_LIFETIME_IDS": "",
    "RIDEHUD_GROUP_RIDES_ENABLED": "true",
    "RIDEHUD_GROUP_POSITIONS_ENABLED": "false",
}
PRODUCTION = {
    **STAGING,
    "RIDEHUD_BACKEND_PROXY_URL": "https://api.example.invalid",
    "RIDEHUD_FIREBASE_PROJECT_ID": "demo",
    "RIDEHUD_FIREBASE_APP_ID": "1:2:android:2",
}


def text(values, **changes):
    merged = {**values, **changes}
    return "".join(f"{key}={value}\n" for key, value in merged.items() if value is not None)


class VersionCodeTest(unittest.TestCase):
    def test_codes_match_what_play_already_has_and_the_next_candidate(self):
        self.assertEqual(play.version_codes(Version.parse("0.1.1-rc.2")), (101020, 101021))
        self.assertEqual(play.version_codes(Version.parse("0.2.0-rc.1")), (200010, 200011))
        self.assertEqual(play.version_codes(Version.parse("0.2.0")), (200990, 200991))


class BuildValuesTest(unittest.TestCase):
    candidate, final = Version.parse("0.2.0-rc.1"), Version.parse("0.2.0")

    def refuse(self, message, version, staging, production=""):
        with self.assertRaises(release.ReleaseError) as caught:
            play.build_values(version, staging, production)
        self.assertIn(message, str(caught.exception))
        return str(caught.exception)

    def test_the_tag_decides_the_backend(self):
        self.assertEqual(play.build_values(self.candidate, text(STAGING), ""), STAGING)
        self.assertEqual(play.build_values(self.candidate, text(STAGING), text(PRODUCTION)), STAGING)
        self.assertEqual(play.build_values(self.final, text(STAGING), text(PRODUCTION)), PRODUCTION)

    def test_a_variable_that_is_not_set_is_named(self):
        self.refuse("PLAY_STAGING_PROPERTIES is not set", self.candidate, "")
        self.refuse("PLAY_PRODUCTION_PROPERTIES is not set", self.final, text(STAGING))

    def test_every_value_must_be_there(self):
        for name in play.NAMES:
            with self.subTest(name=name):
                self.refuse(f"{name} is missing", self.candidate, text(STAGING, **{name: None}))
                if name not in play.MAY_BE_EMPTY:
                    self.refuse(f"{name} is empty", self.candidate, text(STAGING, **{name: ""}))

    def test_each_backend_needs_its_own_address_and_firebase_project(self):
        self.refuse("points to the wrong backend", self.candidate, text(STAGING, RIDEHUD_BACKEND_PROXY_URL="https://api.example.invalid"))
        self.refuse("points to the wrong backend", self.final, text(STAGING), text(PRODUCTION, RIDEHUD_BACKEND_PROXY_URL="https://staging.example.invalid"))
        self.refuse("must be an https address", self.candidate, text(STAGING, RIDEHUD_BACKEND_PROXY_URL="staging.example.invalid"))
        for name in ("RIDEHUD_FIREBASE_PROJECT_ID", "RIDEHUD_FIREBASE_APP_ID"):
            self.refuse(f"have the same {name}", self.candidate, text(STAGING), text(PRODUCTION, **{name: STAGING[name]}))

    def test_unclear_lines_are_refused(self):
        self.refuse("must be true or false", self.candidate, text(STAGING, RIDEHUD_GROUP_RIDES_ENABLED="yes"))
        self.refuse("is there twice", self.candidate, text(STAGING) + "PLAY_PRO_SUBSCRIPTION_IDS=other\n")
        self.refuse("backslash", self.candidate, text(STAGING, PLAY_PRO_SUBSCRIPTION_IDS="a\\nb"))
        self.refuse("is not NAME=value", self.candidate, text(STAGING) + "oops\n")

    def test_a_secret_pasted_by_mistake_is_refused_and_not_printed(self):
        message = self.refuse("does not belong here", self.candidate, text(STAGING) + "RIDEHUD_UPLOAD_STORE_PASSWORD=hunter2\n")
        self.assertNotIn("hunter2", message)

    def test_comments_blank_lines_and_windows_line_ends_are_fine(self):
        self.assertEqual(play.build_values(self.candidate, "# staging\r\n\r\n" + text(STAGING).replace("\n", "\r\n"), ""), STAGING)


class ResolveTest(RepoCase):
    def tag(self, version, *, extra=None, says=None):
        """Tags a detached commit the way release.py cuts a candidate."""
        self.git("switch", "--quiet", "--detach")
        (self.root / "version.properties").write_text(f"version={says or version}\n")
        (self.root / "CHANGELOG.md").write_text(f"## {version}\n")
        if extra:
            (self.root / extra).parent.mkdir(parents=True, exist_ok=True)
            (self.root / extra).write_text("x\n")
        self.git("add", "--all")
        self.git("commit", "--quiet", "--message", f"chore(release): publish {version}")
        self.git("tag", "--annotate", f"v{version}", "--message", version)
        sha = self.git("rev-parse", "HEAD")
        self.git("switch", "--quiet", "development")
        return sha

    def resolve(self, tag, *, ref="refs/heads/development", track="internal", ok=True):
        self.output = self.tmp / "output"
        self.output.write_text("")
        env = {**self.env, "PLAY_STAGING_PROPERTIES": text(STAGING), "PLAY_PRODUCTION_PROPERTIES": text(PRODUCTION)}
        command = [sys.executable, str(SCRIPT), "resolve", "--tag", tag, "--track", track, "--ref", ref, "--github-output", str(self.output)]
        result = subprocess.run(command, cwd=self.root, env=env, text=True, capture_output=True)
        self.assertEqual(result.returncode == 0, ok, result.stdout + result.stderr)
        if not ok:
            self.assertEqual(self.output.read_text(), "")
        return result.stdout if ok else result.stderr

    def test_a_candidate_passes_on_its_commit_codes_and_staging_values(self):
        sha = self.tag("0.2.0-rc.1", extra="changelog.d/1.fix.md")
        self.assertIn("phone 200010, watch 200011", self.resolve("v0.2.0-rc.1"))
        output = self.output.read_text()
        self.assertIn(f"sha={sha}\n", output)
        self.assertIn(f"properties<<END_OF_PROPERTIES\n{text(STAGING)}END_OF_PROPERTIES\n", output)

    def test_a_candidate_with_any_other_change_is_refused(self):
        self.tag("0.2.0-rc.1", extra="tools/release/play.py")
        self.assertIn("changes more than its version and changelog: tools/release/play.py", self.resolve("v0.2.0-rc.1", ok=False))

    def test_a_candidate_from_an_unreviewed_branch_is_refused(self):
        self.git("switch", "--quiet", "--create", "feat/x")
        self.git("commit", "--quiet", "--allow-empty", "--message", "feat: x")
        self.tag("0.2.0-rc.1")
        self.assertIn("was not cut from development or main", self.resolve("v0.2.0-rc.1", ok=False))

    def test_a_candidate_may_be_cut_from_main(self):
        self.git("switch", "--quiet", "main")
        self.git("commit", "--quiet", "--allow-empty", "--message", "fix: only on main")
        self.git("push", "--quiet")
        self.tag("0.2.0-rc.1")
        self.resolve("v0.2.0-rc.1")

    def test_a_merge_cannot_bring_unreviewed_code_into_a_candidate(self):
        self.git("switch", "--quiet", "--create", "feat/x")
        self.git("commit", "--quiet", "--allow-empty", "--message", "feat: x")
        self.git("switch", "--quiet", "development")
        tree = self.tag("0.2.0-rc.1") + "^{tree}"
        merge = self.git("commit-tree", tree, "-p", "development", "-p", "feat/x", "-m", "chore(release): publish 0.2.0-rc.1")
        self.git("tag", "--force", "v0.2.0-rc.1", merge)
        self.assertIn("was not cut from development or main", self.resolve("v0.2.0-rc.1", ok=False))

    def test_only_an_existing_well_formed_tag_with_its_own_version_passes(self):
        self.tag("0.2.0-rc.1", says="0.3.0-rc.1")
        self.assertIn("does not say 0.2.0-rc.1", self.resolve("v0.2.0-rc.1", ok=False))
        self.assertIn("does not exist", self.resolve("v0.2.0-rc.2", ok=False))
        self.git("tag", "v0.2.0-rc.01", "v0.2.0-rc.1")
        self.assertIn("did you mean v0.2.0-rc.1", self.resolve("v0.2.0-rc.01", ok=False))
        for bad in ("development", "0.2.0-rc.1", "v0.2.0 ", "v0.2"):
            with self.subTest(tag=bad):
                self.resolve(bad, ok=False)

    def test_a_final_comes_from_main_and_gets_production_values(self):
        self.git("switch", "--quiet", "main")
        (self.root / "version.properties").write_text("version=0.2.0\n")
        self.git("commit", "--quiet", "--all", "--message", "chore(release): 0.2.0")
        self.git("tag", "--annotate", "v0.2.0", "--message", "0.2.0")
        self.assertIn("is not on main", self.resolve("v0.2.0", ref="refs/heads/main", track="closed", ok=False))
        self.git("push", "--quiet")
        self.assertIn("run the workflow on main", self.resolve("v0.2.0", ok=False))
        self.assertIn("goes to the closed track", self.resolve("v0.2.0", ref="refs/heads/main", ok=False))
        self.assertIn("Backend: production", self.resolve("v0.2.0", ref="refs/heads/main", track="closed"))
        self.assertIn(text(PRODUCTION), self.output.read_text())


class ExampleTest(unittest.TestCase):
    def test_the_example_has_every_build_value(self):
        example = (REPO / "local.properties.example").read_text(encoding="utf-8")
        self.assertEqual([name for name in play.NAMES if f"\n{name}=" not in example], [])


class WorkflowTest(unittest.TestCase):
    def test_the_build_cannot_leave_out_valhalla(self):
        self.assertIn("-Pridehud.valhalla.native=required ", WORKFLOW)
        pins = (REPO / "offline-valhalla/native/versions.properties").read_text(encoding="utf-8")
        abis = re.search(r"^abis=(.+)$", pins, re.M)[1].split(",")
        self.assertIn(f"for abi in {' '.join(abis)}; do\n", WORKFLOW)

    def test_gradle_gets_no_secret_and_only_the_checked_commit(self):
        before, publish = WORKFLOW.split("\n  publish:\n")
        self.assertNotIn("secrets.", before)
        self.assertNotIn(": write", before)
        self.assertNotIn("environment:", before)
        self.assertNotIn("gradle", publish)
        self.assertNotIn("          ref:", publish)
        self.assertEqual(re.findall(r"^ +\S+: write", publish, re.MULTILINE), ["      id-token: write"])
        self.assertEqual(re.findall(r"cache-mode:.*", WORKFLOW), ["cache-mode: read"])
        build = before[before.index("\n  build:\n"):]
        self.assertIn("ref: ${{ needs.resolve.outputs.sha }}\n", build)
        self.assertNotIn("inputs.tag", build)

    def test_a_failed_check_is_not_hidden_by_the_summary(self):
        self.assertEqual(WORKFLOW.count('| tee -a "$GITHUB_STEP_SUMMARY"'), 2)
        self.assertRegex(WORKFLOW, re.compile(r"^defaults:\n  run:\n    shell: bash$", re.MULTILINE))


    def test_a_run_releases_nothing_unless_it_is_asked_to(self):
        self.assertRegex(WORKFLOW, r"dry_run:\n(?: {8}.*\n)* {8}default: true\n")
        self.assertIn('if [ "$DRY_RUN" != "false" ]; then args+=(--dry-run); fi', WORKFLOW)


if __name__ == "__main__":
    unittest.main()
