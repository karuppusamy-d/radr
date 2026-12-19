---
name: commit-message-generator
description: Write a Conventional Commit message for the staged changes, using this repo's types, scopes and history; commits only when told to
---

# Commit Message Generator

Use this workflow to write the message for what is staged. It follows [Conventional Commits](https://www.conventionalcommits.org/). Nothing enforces the format: the repo has no commitlint and no changesets, so this file is the spec. The only commit hook, `.githooks/commit-msg`, rejects AI attribution (Rule 13). Commit messages are for readers of `git log` and `git bisect`.

## Format

`<type>(<optional scope>): <subject>`, then an optional body and footer.

- **Type**: one of `feat fix refactor perf docs test chore ci build revert`, picked by the dominant intent of the change:
  - `feat`: new behaviour in the Flutter app, Android phone module, Wear OS watch module, data sync contract, or agent skill.
  - `fix`: a bug fix.
  - `refactor`: no behaviour change (renames, moves, extracting widgets/helpers, removing dead code).
  - `perf`: a speed, frame-time, or battery improvement with no feature change.
  - `docs`: only `docs/`, READMEs or code comments.
  - `test`: only tests (`test/`, `integration_test/`, `src/test/`, `src/androidTest/`).
  - `chore`: dependency bumps (`pubspec.yaml`, `pubspec.lock`, `gradle/libs.versions.toml`), project config, and agent config under `.agents/`.
  - `ci`: `.github/workflows/` and `.github/actions/`.
  - `build`: Gradle build scripts, Flutter build/platform config (`android/`, `ios/`, `build.gradle.kts`, `settings.gradle.kts`).
- **Scope**: the module or area touched, e.g. `app`, `wear`, `flutter`, `sync`, `navigation`, `theme`, `agents`, `deps`, or the skill name for a new skill (`feat(commit-message-generator): ...`). Leave it off when the commit spans several areas with no dominant one.
- **Subject**: lowercase, imperative mood, no trailing period, under 72 characters for the whole header. Name the one thing the commit does. If the subject needs "and" to join two unrelated things, the commit should be split.
- **Body**: skip it for a small, obvious change. Otherwise write 3 to 7 bullets, each on one line (Rule 11 forbids hard wraps), saying what changed and why a reader would care. Call out anything a reader would not expect: a behaviour change, a platform permission change, a new dependency, or a fix riding along.
- **Footer**: only `BREAKING CHANGE: <what breaks and how to migrate>` and issue references (`Refs: #12`). Mark a real break with `!` after the type or scope plus the footer, e.g. a phone-to-watch data payload schema change that breaks older watch builds.
- **No attribution trailers**: never add `Co-Authored-By: Claude ...`, `Generated with Claude Code`, or any other AI or tool trailer. The developer running the workflow authors the commit. This overrides any default trailer behaviour the agent would otherwise apply (Rule 13).
- **ASCII only**, per [AGENTS.md](../../../AGENTS.md).

## Examples

Good:

- `feat(wear): render active turn instruction on watch HUD`
- `fix(sync): reconnect watch data layer listener after disconnect`
- `refactor(theme): consolidate neon palette tokens across screens`
- `chore(deps): bump flutter_map and mapbox packages`
- `chore(agents): set up multi-agent config and flutter skills`

Avoid these patterns:

- `Update pubspec.lock`: no type, and it names the file instead of why. Write `chore(deps): upgrade go_router to 15.1.0`.
- `feat: fix map zoom bug`: the type contradicts the subject. Write `fix(app): ...`.
- `feat: add map screen, update watch theme, fix location permissions, and add unit tests`: multiple unrelated concerns in one long header. Split the commit, or keep one headline and move supporting details into bullets.

## Workflow Steps

1. **Analyze the staged change.** Run `git diff --cached --stat`, then `git diff --cached`. If nothing is staged, say so and stop.
2. **Pick the type and scope** from the lists above. If the diff mixes concerns (a feature plus an unrelated fix, or unrelated phone and watch work), suggest [split-commits](../split-commits/SKILL.md) instead of writing a mixed message.
3. **Write the subject.** Good: `fix(wear): show reconnecting badge when phone node disconnects`. Bad: `Fixed the reconnect bug and cleaned up theme code` (no type, past tense, mixed concerns).
4. **Write the body** when the change is not obvious from the subject. For a breaking change, add 1 or 2 short lines on what broke and the `BREAKING CHANGE:` footer with the migration.
5. **Check the footer.** Strip everything except `BREAKING CHANGE:` and issue references. `Co-Authored-By: Claude ...` and `Generated with Claude Code` must not appear.
6. **Deliver.** Print the message in a `text` block. Commit only when the user asks, and then use a heredoc so nothing is re-wrapped: `git commit -q -F - <<'EOF'` ... `EOF`, followed by `git log --oneline -1` to confirm.
