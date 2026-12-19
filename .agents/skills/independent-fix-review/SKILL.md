---
name: independent-fix-review
description: Fix confirmed code or security review findings, prove each regression test catches its bug, and verify the patch with two independent reviewers in fresh contexts. One sees the issue-and-fix brief plus the diff; the other starts from the diff alone with no issue brief. Bounded rounds re-review only what changed. Use for "ensure no new issues arise from fixes", "review the fixes with independent agents", "one agent with only the context of the issue and what was fixed, another with only the diff", "blind diff review", or to verify an existing set of fixes.
---

# Independent fix review

Fixes from a review are where new bugs hide: the implementer knows what the fix is meant to do and reads the patch that way. This skill gets the patch checked by two reviewers who do not share that view, and stops before the checking turns into an endless loop.

Typical inputs are findings from `/code-review`, `/security-review`, a PR review or a bug report. Also load the skill for the area being fixed (for example `flutter-add-widget-test`, `dart-add-unit-test`, or `dart-run-static-analysis` for Flutter/Dart work). The commands for each step are in [references/verification.md](references/verification.md).

## 1. Establish the patch

- **Run a baseline first.** Before touching code, run the relevant test suite (`flutter test` / `dart test` or `./gradlew testDebugUnitTest`) for each module the fixes will touch and record any pre-existing failures, leaving out the fixes' own regression tests. When the fixes are already in place, take the baseline with them reversed, as in the revert check.
- **Check each finding against the code** and any base the user named before fixing it. Record duplicates, findings already fixed, and findings without evidence. A finding that needs a decision (an API contract, a payload format change, two fixes with different trade-offs) goes to the user as one focused question before it is fixed: name the finding, the file, the options and their cost, with the recommended option first.
- **Write or extend a focused regression test for each testable fix.** One test may cover related findings if it asserts each one's expected behaviour.
- **Prove each test catches its bug.** Reverse the source fix in place, confirm the test fails for the expected reason, restore the fix and confirm it passes (recipe in the reference). Never use `git stash`: its stack is shared with every other worktree. A test that passes without the fix proves nothing: rewrite it. When an automated test is impractical, record why and run the strongest check available instead; for security findings, exercise the corrected protective behaviour.
- **Run fast checks on the patch:** run `flutter analyze` and `flutter test` (for Flutter/Dart changes) or `./gradlew testDebugUnitTest lint` (for Android/Wear OS changes) for the affected modules. Compare failures against the baseline and report any that were already there. Defer heavy integration tests or full APK/IPA builds to step 6 once review fixes settle.

## 2. Freeze a snapshot

Reviewers must read the same bytes the checks ran on, and those bytes must not change while they read.

1. Record the base: `HEAD` before the first fix, or the fixes' parent commit when they are already committed. Call it `BASE`. When the findings were reported against an older commit, say so in the brief, but keep `BASE` at one of these so the snapshot matches what the checks ran on.
2. Freeze the task paths (fixes, their tests, and any `docs/` updates the change needs) into a snapshot commit built in a temporary index with `git commit-tree`. It never moves a branch or touches the live index, so unrelated staged work is never swept in. Call it `SNAP`. If task files also hold unrelated edits, freeze only the task hunks. The skill makes no branch commits; follow the user's instructions on commits and pushes.
   - The snapshot is the parent commit plus the task paths. If the working tree also differs elsewhere (a merge in progress, other uncommitted edits the fix runs against, unrelated hunks left out of task files), the checks ran on bytes the reviewers will not see: resolve or commit that work first. If that is not possible, the report must say the checks did not run on `SNAP` and name the difference.
3. Build the inputs, then review each for unrelated changes, credentials, environment values and private data before sending it:
   - **`full.diff`**: `BASE` to `SNAP`, covering code, tests and docs. For the briefed reviewer.
   - **`blind.diff`**: the same diff without any file that records the findings themselves (review notes, finding lists, tracking or security-report files). Keep docs that describe behaviour. Never use `git format-patch` or `git log -p`: commit messages describe the fix.
   - **Source exports**: `git archive "$SNAP"` unpacked into one scratch directory per reviewer, outside the repository, so each can follow callers, types and stored data. An export has no `.git`, so it carries no history. From the blind reviewer's copy, delete every file that records the findings, including unchanged ones.

## 3. Run the two reviewers

Start both before reading either, each a **fresh agent** with none of this conversation. **Never fork** (`subagent_type: "fork"` or equivalent): a fork inherits the whole conversation, the opposite of independent.

- **Preferred:** Sol as the briefed reviewer and Neon as the blind reviewer, each started at **low reasoning effort** by default with a scoped diff packet in its own export as described in the [council reviewer runtime](../council/references/reviewers.md). Add Opus as a second blind reviewer only when the user asks for Opus. Never run two Sol passes in place of Sol + Neon.
- **Fallback:** when the user did not name the reviewers and a runtime is unavailable, use a fresh non-fork agent of the current client for that role (in Claude Code, the `Agent` tool with `general-purpose`), and report the substitution. When the user named the reviewers, report the missing pass instead of substituting. When no pass can run for a role, continue with the other and report which one is missing.

Keep the implementation conversation, earlier review results, your own conclusions, and the other reviewer's results out of each prompt. Paste the scoped diff into the prompt when it fits (or give a single patch file path) alongside the list of changed files and immediate caller paths, so reviewers inspect only what the diff touches instead of crawling the whole repo across dozens of tool calls. A reviewer that cannot read files gets the diff plus the whole files the diff touches and the files that import them, not hand-picked excerpts, and states that limit in its report.

Rules for both reviewers, stated in each prompt:

- Read-only: no edits, no commits, no git commands that change state.
- Read only the export given (or the pasted packet), focusing on the changed files and their direct callers, types and schemas (budget ~5-15 targeted file reads; stop and note limits instead of running broad repo crawls). Do not read git history (`git log`, `git show`, `git blame`), PR or issue text, review notes, tracking files, or transcripts.
- Do not run test suites, emulators, or builds in the export: exports lack downloaded tool caches and platform build directories. If confirming a finding needs a run, describe the command and expected result; the lead runs it.
- Stay grounded in realistic inputs and the stated deployment context. Do not escalate theoretical edge cases, contrived multi-step timing races, or out-of-domain inputs as `blocker` or `major`; omit them unless the brief explicitly puts them in scope.
- Report findings in the format below.

**Briefed reviewer.** Give it `full.diff`, the export, a 2-4 line **Deployment & threat context** header (mobile/watch runtime constraints, offline/reconnection behaviour, platform permissions, trusted vs. external data), and a short brief: each confirmed issue, its expected behaviour, what was changed, and which test covers it. Ask, for each original finding, whether the fix fully gives the expected behaviour (fixed / partly / not fixed, with the reason) and whether its test would fail on the original bug; then look for regressions in callers, failure paths, lifecycle/disposal, platform channels or Wearable Data Layer payloads, and state handling.

**Blind reviewer.** Give it `blind.diff`, its export, and a neutral request: "Review this change for correctness, security and regression defects." Nothing about the issues, the branch name, the PR or earlier reviews. Blind means it does not know which issue was fixed or why; it still reads source files, tests, models and callers in the export to follow how a hunk meets existing code. It flags questions it cannot settle from the code instead of guessing.

**Finding format for both:** an id; severity (`blocker`: confirmed security hole, broken build/analysis, crash on normal paths, or data loss reachable under realistic inputs and deployment context; `major`: concrete wrong behaviour a real user or caller hits in normal or plausible failure paths; `minor`: narrow edge case or a gap in a test; `nit`: wording, style, docs); category (correctness, security, regression, test, docs); file:line or hunk; what fails, as the input or state that leads to the wrong result; confidence (confirmed in code / plausible); and at the end, what the reviewer checked and what it did not.

## 4. Resolve

Wait for **both** reviews before fixing anything from them, so one batch of fixes answers one round. Never start a new review pair while one is running.

- Check every finding against the code and the deployment context before believing it, and deduplicate across the reports. Give each a verdict: real, plausible (say what would confirm it), not a bug (with the line that shows it), out-of-context (excluded by deployment context or unrealistic input domain), or suggestion.
- Downgrade or reject findings that rely on excluded assumptions, theoretical input domains, or contrived races rather than fixing them and triggering another round. Fix real `blocker` and `major` findings test-first with the revert check of step 1, and real `minor` ones that are in scope and low-cost. Record `nit`s, suggestions and deferred findings instead of fixing them; fix a nit only when it is trivial and does not change behaviour.
- Ask the user about any finding that needs a decision, as in step 1.

## 5. Decide whether another round is needed

Another round runs **only** when this round's fixes changed runtime behaviour to resolve a confirmed real `blocker` or `major` finding. Behaviour means production code paths, a payload schema, or a security/permission boundary; `minor`/`nit` fixes, test-only helper tweaks, doc wording, comments, formatting and test names never trigger another round. Fixes for `minor` findings get the fast checks of step 1 and your own read of the delta, listed in the report as lead-verified, with no new reviewers.

A delta round reviews only what changed since the last reviewed snapshot (`BASE` becomes the last reviewed `SNAP`, the revert check diffs from it, and a new `SNAP` is frozen). Use **one fresh reviewer** by default for Round 2 delta verification (briefed on the delta fixes, using low effort and a compact diff packet; pick the model that raised the triggering finding or alternate from the lead) unless the user explicitly asks for a full dual pass. Never reuse an earlier reviewer thread that already holds context.

**Cap: two rounds by default** (Round 1 full dual review plus at most one delta verification round). If Round 2 still finds a confirmed real `blocker` or `major`, stop and ask the user with the round history instead of starting a third round automatically.

## 6. Finish and report

Done when the last snapshot has its required review pass(es) (or a recorded reason a pass is missing), every real in-scope `blocker`, `major` and `minor` finding is resolved, and final verification passes apart from unrelated failures recorded in the baseline.

- **Run heavy verification once before push:** after review fixes settle, run any required integration tests or full debug build (`flutter test integration_test` / `flutter build apk --debug` / `./gradlew assembleDebug`) once.
- Confirm what is delivered matches what was reviewed: the task paths in the working tree must equal the last reviewed `SNAP`, apart from unrelated hunks left out when freezing, formatting, and the lead-verified `minor` and trivial `nit` fixes listed in the report.
- Delete the scratch exports.
- Record deferred in-scope work and findings left for later in `todo/progress.md`; never drop them silently.
- Report to the user: each original finding's outcome; each reviewer finding with its verdict and what happened to it; the reviewers that actually ran, substitutions and missing passes; the rounds run, with snapshot SHAs; the tests written, with their revert-check results; the checks run, with results; and limits (a missing pass, checks not run). Keep the report in the conversation unless the user asks to save it.
