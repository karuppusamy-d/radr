# Independent fix review

The `independent-fix-review` skill ([SKILL.md](../../.agents/skills/independent-fix-review/SKILL.md)) replaces the ad hoc instruction "Ensure no new issues arise from fixes. Review using independent agents, one with only the context of the issue and what was fixed and another without any context and only with the diff." It is a repo-owned skill, not tracked in `skills-lock.json`.

### When to use it

After fixing confirmed findings from `/code-review`, `/security-review`, a PR review or a bug report, or to verify a set of fixes that is already in place.

### What it does

1. Runs a baseline of the affected module's tests, checks each finding against the code, writes a regression test per testable fix, and proves the test fails with the fix reversed in place (`git apply -R` on a patch diffed from `HEAD`, or from the last reviewed snapshot in later rounds, with `git add -N` for new files, never `git stash`). When the fixes are already in place, the baseline is taken with them reversed.
2. Runs fast checks (`flutter analyze`, `dart format`, `flutter test` for Flutter/Dart, or `./gradlew testDebugUnitTest :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :core:protocol:test` for Android/Wear OS) on the initial patch and every intermediate delta round. Heavy integration tests or full debug builds run once at the end before pushing, not on every delta round.
3. Freezes the fixes, their tests and their `docs/` updates as a snapshot commit built in a temporary index with `git commit-tree`. It moves no branch and leaves the live index alone, so unrelated staged work is never swept in.
4. Gives each reviewer its own `git archive` export of the snapshot outside the repository (no `.git`, so no history) plus a scoped diff packet and list of changed files and immediate callers, and starts two fresh reviewers at once at **low reasoning effort** (never a forked agent):
   - **Briefed reviewer** (Sol by default): gets the full diff, a 2-4 line deployment and threat context header, and a short brief of each issue, its expected behaviour, the fix and its test.
   - **Blind reviewer** (Neon by default; Opus as a second one on request): gets the diff without the findings files and a neutral request. It is not told which issue was fixed or why, but it reads changed source, tests, models and callers in its export within a targeted ~5-15 file budget.
   - Both run through the [council reviewer runtime](../../.agents/skills/council/references/reviewers.md) with matched `low` reasoning effort and scoped diff packets in both Orca and T3 Code. When a runtime is unavailable and the owner did not name the reviewers, a fresh non-fork agent of the current client takes the role and the substitution is reported; when the owner named them, the missing pass is reported instead.
5. Waits for both, verifies and deduplicates their findings against the code and deployment context, filters out theoretical or out-of-context edge cases, and fixes real ones test-first.
6. Runs a delta verification round only when a confirmed real blocker or major finding needed a runtime behaviour change (never for minor/nit-only, test-helper, or doc/wording edits), using **one fresh reviewer** on the delta by default. Caps at **two rounds by default** (Round 1 dual review + at most one delta round) and asks the owner before extending further.
7. Runs the final heavy gate once before push when needed, checks that the delivered task files match the last reviewed snapshot, deletes the exports, records deferred work in `todo/progress.md`, and reports outcomes, reviewers that ran, snapshot SHAs and checks.

The commands live in [references/verification.md](../../.agents/skills/independent-fix-review/references/verification.md).

### Rules for reviewers

Reviewers are read-only, read only their export or pasted packet, never read git history, PR text or review notes, and do not run tests, emulators or builds in the export. They describe any run they need and the implementer runs it.
