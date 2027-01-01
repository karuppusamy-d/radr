# Project Context for Coding Agents

This file is the shared entry point for every coding agent in this repository: Claude Code, Codex, Antigravity (`agy`), OpenCode, Cursor, GitHub Copilot and the rest. Agent configuration lives once under [`.agents/`](.agents/), and each tool reaches it through a path it already reads; [docs/agents/README.md](docs/agents/README.md) maps which file each agent loads and how to add to them.

## Always-on rules

The operating rules are in [`.agents/rules/agent-instructions.md`](.agents/rules/agent-instructions.md). Claude Code, OpenCode and Antigravity load that file on their own; any other agent (Codex, Cursor, Copilot, ...) must read it before starting work.

## Formatting rules

- CRITICAL: Under no circumstances should you use the section sign character (U+00A7) or other decorative Unicode symbols in text or code generation.
- Use standard Markdown headers (e.g., `### Section Name`) to organize responses.
- Restrict all outputs to standard alphanumeric characters and basic ASCII symbols.

## Checking prose

Rules 10 and 11 (comment the why in one or two lines; never hard-wrap prose) and the ASCII rule above have no lint or formatter behind them. [.agents/hooks/check-prose.mjs](.agents/hooks/check-prose.mjs) checks them: Claude Code runs it as a hook after every edit, and any other agent runs it before finishing. Run it from the repository root; it reports only lines that differ from `HEAD` in files changed in the last 24 hours (the `duration_ms` window; widen it for a longer session), and prints nothing when they are clean:

```bash
echo '{"tool_name":"Bash","duration_ms":86400000}' | node .agents/hooks/check-prose.mjs
```

Fix what it names in the same pass, and never reflow text your change did not touch.

## Skills

Skills live in [`.agents/skills/<name>/SKILL.md`](.agents/skills/), with `name` (matching the folder) and `description` frontmatter. Claude Code reads them through the committed [`.claude/skills`](.claude/skills) symlink; Codex, OpenCode and Antigravity read `.agents/skills` directly. Claude Code and `agy` offer each skill as `/<name>`; in Codex, mention it as `$<name>`; in OpenCode, as `@<name>`. A skill whose frontmatter has a `compatibility` line runs only in the agent it names.

Third-party skills (Android Compose and Wear OS from `android/skills`, `mobile-android-design`, `impeccable`) are git-ignored and installed locally; [docs/agents/README.md](docs/agents/README.md#third-party-skills) lists their sources and install commands.

After fixing confirmed findings from a code or security review, load [`independent-fix-review`](.agents/skills/independent-fix-review/SKILL.md) to prove each regression test fails without its fix and to check the patch with two fresh reviewers. See [docs/agents/independent-fix-review.md](docs/agents/independent-fix-review.md).

## Repository orientation

RideHud is a rider navigation HUD app designed around the Sidecar pattern (phone as the brain, watch as the high-contrast display). See [`docs/product-guidelines.md`](docs/product-guidelines.md) for the product architecture and HUD visual design rules. Key directories:

- [`app/`](app/) - existing Android phone module (Kotlin / Jetpack Compose scaffolding)
- [`wear/`](wear/) - Wear OS watch module (Kotlin / Compose for Wear OS scaffolding)
- [`core/`](core/) - `protocol` (phone-to-watch protocol) and `hud` (watch drawing shared with the phone's theme previews)
- [`docs/`](docs/) - product guidelines, feature documentation (write here per Rule 7), and agent setup docs (`docs/agents/`)
- [`todo/progress.md`](todo/progress.md) - pending and follow-up tasks (Rule 12)
- [`.agents/`](.agents/) - agent rules, skills and hooks (source of truth)
- [`.githooks/`](.githooks/) - git hooks (`commit-msg` rejects AI attribution per Rule 13)

Common verification commands:

- Flutter / Dart (once a Flutter project is present): `flutter analyze`, `dart format --output=none --set-exit-if-changed .`, `flutter test`
- Android / Wear OS: `./gradlew testDebugUnitTest :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :core:protocol:test`, `./gradlew assembleDebug`. A bare `testDebugUnitTest` skips the flavored `:app` and the JVM-only `:core:protocol`.
- Release tooling: `python3 -m unittest discover -s tools/release/tests`. A pull request into `development` needs a release note in `changelog.d/` ([docs/release-process.md](docs/release-process.md)).
