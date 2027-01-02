# Contributing to RideHud

Thanks for helping build RideHud. This page covers how to propose a change and what a pull request needs before it can be merged.

## Before you start

- For anything larger than a small fix, open an issue first so the approach can be agreed before you write code.
- Read [docs/product-guidelines.md](docs/product-guidelines.md) for the Sidecar architecture and the HUD design rules (pure black OLED backgrounds, glanceable layouts, graceful handling of a dropped watch link).
- Check [todo/progress.md](todo/progress.md) for open tasks and known issues.

## Contributor License Agreement

All contributions are accepted under version 1.0 of the [Contributor License Agreement](CLA.md). You keep the copyright in your work. For client apps and shared code outside `backend/worker/`, the CLA grants the Maintainer separate rights to ship official builds linking proprietary platform SDKs (such as Google Play Billing and Play Integrity) alongside `GPL-3.0-only` source releases. Contributions to `backend/worker/` stay under `AGPL-3.0-only` without separate proprietary relicensing.

When you open a pull request, the CLA bot checks the pull request opener and every commit author and co-author against the recorded signatures on the public `cla-signatures` branch (repository owner and verified GitHub bots are exempt). Signatures are matched by CLA version and document SHA-256 hash, so any edit to `CLA.md` requires re-signing. Make sure your commit email is linked to your GitHub account. If you have not yet signed the current CLA version and document text, the bot comments on the pull request and you sign once from your own GitHub account by commenting:

```text
I have read and agree to the RideHud CLA v1.0
```

Before including any third-party code or assets, clearly identify their source, copyright owner, and license in the pull request so compatibility with both open-source and official releases can be verified.

## Setting up

1. Follow the build steps in the [README](README.md#building).
2. Enable the shared git hooks once per clone: `git config core.hooksPath .githooks`.
3. Put any personal API keys in `local.properties`, which is git-ignored. Start from [`local.properties.example`](local.properties.example). Never commit keys, keystores or signing files.

## Making a change

- Keep each pull request to one concern. Branch from `development` and open the pull request against `development`; `main` only receives releases (see [docs/release-process.md](docs/release-process.md)).
- Use [Conventional Commits](https://www.conventionalcommits.org/) with a scope, for example `fix(wear): keep the HUD awake during a ride`. Run `git log --oneline` to see the scopes in use.
- Add or update tests for behavior changes. Unit tests must not depend on the network or a live device.
- Document a new feature under [`docs/`](docs/) and keep existing docs accurate.
- Add a release note: after opening the pull request, add `changelog.d/<PR number>.<type>.md` as described in [changelog.d/README.md](changelog.d/README.md). Use the `internal` type for a change riders will not notice.
- Write comments that explain why, not what, in one or two lines. Write each Markdown paragraph on a single line, without hard wrapping.

## Checks before opening a pull request

```bash
./gradlew testDebugUnitTest :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :core:protocol:test
./gradlew lint
./gradlew :app:assembleFossDebug :wear:assembleDebug
```

CI runs these and the PR checks (title, commit messages, release note and CLA) on every pull request; [docs/release-process.md](docs/release-process.md#checks-on-every-pull-request) lists them. For changes under `tools/region-builder/`, also run its test suite inside the builder image with `tools/region-builder/build.sh --no-build --dev test` (see [docs/region-builder-pipeline.md](docs/region-builder-pipeline.md)).

## Safety

RideHud is used while riding. Changes to the HUD, haptics, voice guidance or search must not add distraction while moving; the motion lockout in `RiderSafetyPolicy` exists for this reason. Explain any change to rider-facing behavior in the pull request.

## Code of conduct

Be respectful and constructive. Harassment or personal attacks are not tolerated, and the maintainer may remove comments or block contributors who engage in them.
