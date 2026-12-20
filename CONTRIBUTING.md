# Contributing to Radr

Thanks for helping build Radr. This page covers how to propose a change and what a pull request needs before it can be merged.

## Before you start

- For anything larger than a small fix, open an issue first so the approach can be agreed before you write code.
- Read [docs/product-guidelines.md](docs/product-guidelines.md) for the Sidecar architecture and the HUD design rules (pure black OLED backgrounds, glanceable layouts, graceful handling of a dropped watch link).
- Check [todo/progress.md](todo/progress.md) for open tasks and known issues.

## Contributor License Agreement

All contributions are accepted under the [Contributor License Agreement](CLA.md). It lets the maintainer ship the official Google Play build, which links proprietary Play libraries, alongside the GPLv3 source, and covers the AGPLv3 backend in `backend/worker/`. You keep the copyright in your work. Add this line to your pull request description:

```
I agree to the Radr CLA in CLA.md
```

## Setting up

1. Follow the build steps in the [README](README.md#building).
2. Enable the shared git hooks once per clone: `git config core.hooksPath .githooks`.
3. Put any personal API keys in `local.properties`, which is git-ignored. Never commit keys, keystores or signing files.

## Making a change

- Keep each pull request to one concern, and branch from `main`.
- Use [Conventional Commits](https://www.conventionalcommits.org/) with a scope, for example `fix(wear): keep the HUD awake during a ride`. Run `git log --oneline` to see the scopes in use.
- Add or update tests for behavior changes. Unit tests must not depend on the network or a live device.
- Document a new feature under [`docs/`](docs/) and keep existing docs accurate.
- Write comments that explain why, not what, in one or two lines. Write each Markdown paragraph on a single line, without hard wrapping.

## Checks before opening a pull request

```bash
./gradlew testDebugUnitTest :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :core:protocol:test
./gradlew lint
./gradlew :app:assembleFossDebug :wear:assembleDebug
```

For changes under `tools/region-builder/`, also run its test suite inside the builder image with `tools/region-builder/build.sh --no-build --dev test` (see [docs/region-builder-pipeline.md](docs/region-builder-pipeline.md)).

## Safety

Radr is used while riding. Changes to the HUD, haptics, voice guidance or search must not add distraction while moving; the motion lockout in `RiderSafetyPolicy` exists for this reason. Explain any change to rider-facing behavior in the pull request.

## Code of conduct

Be respectful and constructive. Harassment or personal attacks are not tolerated, and the maintainer may remove comments or block contributors who engage in them.
