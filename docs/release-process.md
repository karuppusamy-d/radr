# Release process

Every release of the phone and watch apps is an annotated git tag `vX.Y.Z` on `main` plus a GitHub Release. The release notes come from the pull requests that made the changes, those notes decide the version number, and the GitHub Release carries the notes and an SBOM of the Android release dependencies. A release candidate is the same thing with `-rc.N` on the tag, published as a pre-release so it can be tested before the final version exists. Building the tagged version for Google Play and uploading it is a separate step, described in [play-store-release.md](play-store-release.md).

```mermaid
flowchart LR
  A["Feature PR<br/>with a release note"] --> B["development"]
  B --> C["Candidate vX.Y.Z-rc.N<br/>pre-release"]
  C --> D{"Tested OK?"}
  D -- "no: fix PR with its note, then rc.N+1" --> A
  D -- yes --> E["prepare: PR folds notes<br/>into CHANGELOG.md"]
  E --> F["promote: release PR<br/>development to main"]
  F --> G["Release workflow on main<br/>tags vX.Y.Z and publishes"]
```

## What you need

Python 3.9 or newer, [uv](https://docs.astral.sh/uv/) (the release script runs towncrier through `uvx`), and the GitHub CLI `gh` signed in to an account that can push to the repository. Every command below runs from the repository root.

## Branches

- `development` is the default and integration branch. Feature and fix branches, named `<type>/<short-description>` (for example `fix/wear-keep-awake`), merge into it by pull request.
- `main` is the release branch. It changes only through a release pull request from `development` (or a hotfix pull request), and every final tag is cut from it.
- Both branches are protected: no force-pushes, no deletion, and the rules apply to admins too. Merged pull request branches are deleted automatically; protection keeps `main` and `development` from being deleted with them.
- Merge with a merge commit, so the commits of a feature branch keep their Conventional Commit messages in history.

## Release notes

Every pull request into `development` adds one note in [changelog.d/](../changelog.d/README.md), named `<PR number>.<type>.md`. The README there explains the types and how to write a note. A note is the release announcement for the change, so write it for riders, not for developers.

The type decides the next version: the highest pending type wins. Before 1.0 a `breaking` or `feature` note bumps the minor version and a `fix` or `security` note bumps the patch; from 1.0 the usual semantic versioning applies. An `internal` note never moves the version and never appears in the changelog. Check what the next release would be at any time:

```bash
python3 tools/release/release.py status
```

## Versions

[`version.properties`](../version.properties) holds the last released version and is the only place it is written; `tools/release/release.py` updates it. The root [`build.gradle.kts`](../build.gradle.kts) reads it for both apps:

- `versionName` is the version itself, for example `0.2.0` or `0.2.0-rc.1`.
- `versionCode` is `((major * 100 + minor) * 100 + patch) * 100 + stage`, times 10, plus a form-factor digit (0 for the phone, 1 for the watch). The stage is `N` for `-rc.N` and 99 for the final, so a candidate always installs below its final and the next version installs above both. Phone and watch share the `net.techbuz.ridehud` application ID, and the last digit keeps their codes distinct on Google Play.
- The scheme caps the major version at 209, the minor and patch versions at 99 and candidates at `-rc.98`. The release script refuses a version outside it before tagging anything.

Stay below 1.0 until 1.0.0 is declared on purpose: cut it with an explicit candidate version (`--rc-version 1.0.0-rc.1`), then edit `version.properties` and the newest CHANGELOG heading to `1.0.0` in the release preparation pull request.

## Checks on every pull request

Branch protection on `main` and `development` should require these checks (see [Repository settings](#repository-settings)).

| Workflow | Job | What it checks |
|---|---|---|
| [CI](../.github/workflows/ci.yml) | Android | Unit tests for every module and flavor, Android lint, and the `foss` phone and watch debug builds |
| CI | Backend worker | TypeScript typecheck and Vitest suite in `backend/worker/` |
| CI | Region builder | The builder's pytest suite on a plain runner; tests that need the image's `osmium` CLI are skipped, so run `tools/region-builder/build.sh --no-build --dev test` for the full suite |
| CI | Repository checks | The release, CLA and Worker deploy scripts' own tests, validity of every pending note, and a gitleaks scan of the full history (reviewed fixtures are in `.gitleaksignore`) |
| [PR checks](../.github/workflows/pr-checks.yml) | PR title | Conventional Commits, for example `fix(wear): keep the HUD awake during a ride` |
| PR checks | Commit messages | Every commit carries no AI or tool attribution (Rule 13), and every commit except merge commits and Dependabot's follows Conventional Commits; the attribution hook comes from the base branch |
| PR checks | Release note | Into `development`: the pull request adds a new, valid note; renaming an existing note does not count. Dependabot and this repository's own `release/vX.Y.Z` and `main` branches are exempt, because they fold notes rather than add them. Into `main`: only a pull request titled `chore(release): X.Y.Z` whose tree is a prepared release, with no pending user-facing notes, a matching CHANGELOG heading and a free tag; anything else is told to target `development` |
| PR checks | CLA | The pull request opener and every commit author and co-author (except the repository owner and verified GitHub bots) have signed the current `CLA.md` version and document SHA-256 on the `cla-signatures` branch; [CLA bot](../.github/workflows/cla-bot.yml) prompts unsigned contributors, records comment-based signatures, and re-runs failed `PR checks` runs |

CodeQL default setup scans the code separately on every push and pull request. It does not cover Kotlin yet: CodeQL supports Kotlin below 2.4.30 and RideHud builds with 2.5.0.

Dependabot opens one grouped pull request per ecosystem each week (GitHub Actions, Gradle, npm), skipping releases younger than a week, and a security update whenever an alert has a fix. Both target the default branch, `development`, and ship with the next release; if a vulnerability cannot wait, ship its update as a [hotfix](#hotfixes) with a `security` note.

Dependabot ignores `org.robolectric:android-all-instrumented`. Robolectric looks up one exact version of it per Android SDK, so when you update Robolectric, set `robolectricAndroid32` and `robolectricAndroidAll` in `gradle/libs.versions.toml` to the versions listed in its `DefaultSdkProvider`.

## Cutting a release candidate

A candidate is only a tag on a commit that belongs to no branch. The branch keeps its version, its CHANGELOG and every pending note, so a candidate needs no cleanup.

1. Preview it: `python3 tools/release/release.py candidate --dry-run`.
2. Cut it from the Actions tab: run the **Release** workflow on `development` with channel `candidate` (or run `python3 tools/release/release.py candidate` locally on a clean `development`). To bring it to the testers on Google Play, run [Play release](play-store-release.md#build-them-on-github) with its tag.
3. The script detaches HEAD, folds the pending notes into CHANGELOG.md, writes `X.Y.Z-rc.N` into `version.properties`, commits, pushes only the tag, publishes a GitHub pre-release with that CHANGELOG section as its notes and the SBOM attached, and returns to the starting branch.

Run locally, the script attaches no SBOM unless you pass one: generate it with `./gradlew cyclonedxBom`, copy `build/reports/cyclonedx/bom.json` to `ridehud-android.cdx.json` outside the repository, and add `--asset <path>`. The workflow does this for you.

`N` is one more than the highest existing `vX.Y.Z-rc.*` tag. If a fix lands between candidates, the next run picks it up as `rc.N+1`; if a new `feature` note lands, the derived version moves and the series restarts (for example from `0.2.1-rc.2` to `0.3.0-rc.1`). To force a version, pass `rc_version` (for example `1.0.0-rc.1`); it must be ahead of the current version. A candidate is never cut for a version that is already released: a stale branch must take `main` first.

## Cutting the final release

1. **Prepare.** On an up-to-date `development`, run `python3 tools/release/release.py prepare`. It creates `release/vX.Y.Z`, folds the pending notes into CHANGELOG.md, sets `version.properties`, pushes the branch and opens the pull request `chore(release): X.Y.Z` into `development`. Read the CHANGELOG diff, then merge it.
2. **Promote.** On `development` again, run `python3 tools/release/release.py promote`. It opens the release pull request `chore(release): X.Y.Z` from `development` into `main`. Merge it with a merge commit once its checks are green.
3. **Publish.** Run the **Release** workflow on `main` with channel `final`, first with `dry_run` ticked to read the tag and notes. It tags `vX.Y.Z` on the merge commit and publishes the GitHub Release with the SBOM. `development` already holds the release changes, so it is left as is; GitHub shows it behind `main` by the release merge commits, which is expected.

Merge nothing else into `development` between steps 1 and 3. A late `internal` note does no harm: it never reaches the CHANGELOG and waits for the next release. A late user-facing note blocks `promote`. Run `prepare` again: it moves the release to the next version, so in that preparation pull request merge the entries under the never-published `X.Y.Z` heading into the new one and delete the old heading.

`prepare` and `promote` run locally on purpose: a pull request opened with the workflow's own `GITHUB_TOKEN` does not trigger CI, so its required checks would never report.

## Hotfixes

1. Branch from `main`: `git switch -c fix/<short-description> main`.
2. Commit the fix with its note, then run `python3 tools/release/release.py bump` to fold the note and commit the new patch version on the branch.
3. Push and open a pull request into `main` titled `chore(release): X.Y.Z`. After it merges, run the **Release** workflow on `main` with channel `final`.
4. Bring the release back into `development` with a pull request from `main`, also titled `chore(release): X.Y.Z`.

## When something goes wrong

- **The tag push was rejected.** Nothing was published and the script deletes its local tag, so run it again.
- **The tag is pushed but the GitHub Release failed.** The script refuses to run again because the tag exists, and prints the `gh release create` command that finishes the job, with `--prerelease` for a candidate and `--latest` for a final. First run `gh release view vX.Y.Z`: a failed asset upload can leave a draft behind, which you delete before running the command. For a final, the run keeps its SBOM as the `sbom` artifact for a day (`gh run download <run id> --name sbom`). For a candidate, or after that day, rebuild it from the tag so it carries the tagged version (`git switch --detach vX.Y.Z`, then `./gradlew cyclonedxBom`). Attach it renamed to `ridehud-android-X.Y.Z.cdx.json`.
- **A tag was published by mistake.** Tags are never changed or reused. Cut the next number.
- **The SBOM step blocks an urgent release.** Run the workflow with `sbom` unticked. That release can never gain an SBOM later, so do this only when the release cannot wait.

## Repository settings

These live in the GitHub settings, not in the repository, and the release flow depends on them:

- Branch protection on `main` and `development`: no force-push, no deletion, enforced for admins, conversations resolved before merge, and the required checks from the table above.
- Branch protection or ruleset on `cla-signatures` (once created by the first signature): no force-push, no deletion, and restrict updates to GitHub Actions or the maintainer.
- `development` as the default branch, so new pull requests and Dependabot updates target it.
- Automatic deletion of merged pull request branches.
- Secret scanning with push protection, private vulnerability reporting, Dependabot alerts and security updates, and CodeQL default setup.

## Gotchas

- **Candidate commits belong to no branch.** GitHub says so on the tag page. That is expected.
- **A release created with `GITHUB_TOKEN` triggers no other workflow,** so everything a release needs, such as the SBOM, happens inside the Release workflow.
- **The SBOM is built in its own job, without write access.** Gradle runs plugin and build-script code, so only the finished SBOM file is handed to the job that holds the token to tag and publish.
- **The pull request checks run the pull request's own copy of `tools/release/release.py`.** Review changes to `tools/release/` and `.github/` carefully, because `pull_request` workflows execute the workflow definitions from the pull request branch.
- **The Release workflow runs from the branch you pick, using that branch's copy of the workflow.** A final run on `main` therefore needs the workflow to have reached `main`, which happens with the first release pull request.
- **Release APKs are not attached yet.** Signed `foss` builds are a pending task in [todo/progress.md](../todo/progress.md); until then a GitHub Release records the source, its notes and its SBOM.
