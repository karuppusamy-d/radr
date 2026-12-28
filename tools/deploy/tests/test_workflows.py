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

    def test_deploy_passes_the_tester_list_as_a_secret(self) -> None:
        text = (WORKFLOWS / "deploy-worker.yml").read_text(encoding="utf-8")
        self.assertIn("          TESTER_ACCOUNTS: ${{ secrets.TESTER_ACCOUNTS }}\n", text)

    def test_live_target_is_checked_before_deploying(self) -> None:
        text = (WORKFLOWS / "deploy-worker.yml").read_text(encoding="utf-8")
        self.assertIn("check_live_target.py", text)
        self.assertLess(text.index("check_live_target.py"), text.index("args=(deploy "))

    def test_production_invite_page_is_deployed_only_from_main(self) -> None:
        text = (WORKFLOWS / "deploy-invite-page.yml").read_text(encoding="utf-8")
        self.assertIn("if: inputs.environment == 'production' && github.ref != 'refs/heads/main'\n", text)
        self.assertRegex(text, r"dry_run:\n.*\n +type: boolean\n +default: true\n")

    def test_invite_page_certificates_are_checked(self) -> None:
        text = (WORKFLOWS / "deploy-invite-page.yml").read_text(encoding="utf-8")
        step = text[text.index("- name: Check the certificate fingerprints"):text.index("- name: Checkout")]
        script = textwrap.dedent(step[step.index("run: |\n") + 7:])
        cert, other = "AB:" * 31 + "01", "CD:" * 31 + "02"
        for value, accepted in (("", True), (cert, True), (f"{cert},{other}", True), (f"{cert}, {other}", False),
                                (cert.lower(), False), ("AB:CD", False), (f"{cert};id", False)):
            with self.subTest(value=value):
                result = subprocess.run(["bash", "-e", "-c", script], env={"APP_CERT_SHA256": value}, capture_output=True)
                self.assertEqual(result.returncode == 0, accepted)


if __name__ == "__main__":
    unittest.main()
