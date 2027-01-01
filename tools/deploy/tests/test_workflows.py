"""Checks on the manual infrastructure workflows that actionlint does not make."""

from __future__ import annotations

import json
import re
import subprocess
import sys
import textwrap
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from render_worker_config import ADDRESS_VARS, OPTIONAL_VARS  # noqa: E402

WORKFLOWS = Path(__file__).resolve().parents[3] / ".github" / "workflows"


class InfraWorkflowTests(unittest.TestCase):
    def test_piped_steps_run_with_pipefail(self) -> None:
        # Only an explicit "shell: bash" adds pipefail; without it a failure on the left of a pipe passes.
        for name in ("build-region-packs.yml", "deploy-worker.yml", "seed-staging-packs.yml"):
            text = (WORKFLOWS / name).read_text(encoding="utf-8")
            with self.subTest(workflow=name):
                self.assertRegex(text, r"\| (tee|zstd|docker load)\b")
                self.assertRegex(text, re.compile(r"^defaults:\n  run:\n    shell: bash$", re.MULTILINE))

    def test_seed_destination_matches_the_staging_worker(self) -> None:
        worker = json.loads((WORKFLOWS.parents[1] / "backend/worker/wrangler.staging.json").read_text(encoding="utf-8"))["vars"]
        text = (WORKFLOWS / "seed-staging-packs.yml").read_text(encoding="utf-8")
        self.assertIn(f"--target-bucket {worker['R2_BUCKET_NAME']}\n", text)
        self.assertIn(f"--target-prefix {worker['R2_PREFIX']}\n", text)

    def test_build_destination_matches_the_staging_worker(self) -> None:
        worker = json.loads((WORKFLOWS.parents[1] / "backend/worker/wrangler.staging.json").read_text(encoding="utf-8"))["vars"]
        text = (WORKFLOWS / "build-region-packs.yml").read_text(encoding="utf-8")
        self.assertIn(f"          R2_BUCKET: {worker['R2_BUCKET_NAME']}\n", text)
        self.assertIn(f"          R2_PREFIX: {worker['R2_PREFIX']}\n", text)

    def test_shared_inputs_are_uploaded_only_after_every_download(self) -> None:
        # A re-run of a failed job cannot upload an artifact name that its first attempt already used.
        text = (WORKFLOWS / "build-region-packs.yml").read_text(encoding="utf-8")
        prepare = text[text.index("\n  prepare:\n"):text.index("\n  build:\n")]
        steps = re.split(r"\n      - name: ", prepare)[1:]
        self.assertIn("actions/upload-artifact@", steps[-1])
        self.assertEqual(text.count("actions/upload-artifact@"), text.count("overwrite: true"))

    def test_world_source_download_is_retried(self) -> None:
        # Planetiler gives up after about 25 seconds, and its first size check has no retry at all.
        text = (WORKFLOWS / "build-region-packs.yml").read_text(encoding="utf-8")
        step = text[text.index("- name: Download the world sources"):]
        self.assertRegex(step[:step.index("\n      - name: ")],
                         r'for attempt in 1 2 3; do\n.*fetch-sources && break\n +\[ "\$attempt" -lt 3 \] \|\| exit 1\n +sleep 60\n')

    def test_deploy_passes_every_variable(self) -> None:
        text = (WORKFLOWS / "deploy-worker.yml").read_text(encoding="utf-8")
        for key in (*ADDRESS_VARS, *OPTIONAL_VARS):
            with self.subTest(variable=key):
                self.assertIn(f"          {key}: ${{{{ vars.{key} }}}}\n", text)

    def test_deploy_passes_the_accounts_with_pro_as_secrets(self) -> None:
        text = (WORKFLOWS / "deploy-worker.yml").read_text(encoding="utf-8")
        for key in ("TESTER_ACCOUNTS", "REVIEW_ACCOUNTS"):
            self.assertIn(f"          {key}: ${{{{ secrets.{key} }}}}\n", text)

    def test_live_target_is_checked_before_deploying(self) -> None:
        text = (WORKFLOWS / "deploy-worker.yml").read_text(encoding="utf-8")
        self.assertIn("check_live_target.py", text)
        self.assertLess(text.index("check_live_target.py"), text.index("args=(deploy "))

    def test_production_invite_page_is_deployed_only_from_main(self) -> None:
        text = (WORKFLOWS / "deploy-invite-page.yml").read_text(encoding="utf-8")
        guard = text[text.index("if: inputs.environment == 'production' && github.ref != 'refs/heads/main'\n"):]
        self.assertIn("          exit 1\n", guard[:guard.index("- name:")])
        self.assertRegex(text, r"dry_run:\n.*\n +type: boolean\n +default: true\n")

    def test_invite_page_certificates_are_checked(self) -> None:
        text = (WORKFLOWS / "deploy-invite-page.yml").read_text(encoding="utf-8")
        step = text[text.index("- name: Check the certificate fingerprints"):text.index("- name: Checkout")]
        script = textwrap.dedent(step[step.index("run: |\n") + 7:])
        cert, other = "AB:" * 31 + "01", "CD:" * 31 + "02"
        for value, environment, accepted in (
            ("", "staging", True), ("", "production", False), (cert, "production", True), (f"{cert},{other}", "staging", True),
            (f"{cert}, {other}", "staging", False), (cert.lower(), "staging", False), ("AB:CD", "staging", False), (f"{cert};id", "staging", False),
        ):
            with self.subTest(value=value, environment=environment):
                env = {"APP_CERT_SHA256": value, "TARGET_ENV": environment}
                result = subprocess.run(["bash", "-e", "-c", script], env=env, capture_output=True)
                self.assertEqual(result.returncode == 0, accepted)

    def test_invite_page_deploy_keeps_the_token_from_other_steps_and_checks_the_result(self) -> None:
        text = (WORKFLOWS / "deploy-invite-page.yml").read_text(encoding="utf-8")
        steps = {step.split("\n", 1)[0]: step for step in re.split(r"\n      - name: ", text)}
        self.assertEqual([name for name, step in steps.items() if "secrets." in step], ["Deploy with Wrangler"])
        self.assertEqual(list(steps)[-2:], ["Deploy with Wrangler", "Check the live page"])
        self.assertIn("if: inputs.dry_run != true\n", steps["Check the live page"])
        self.assertIn("python3 tools/invite-page/check_live_page.py --wait ", steps["Check the live page"])


if __name__ == "__main__":
    unittest.main()
