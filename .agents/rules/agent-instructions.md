---
trigger: always_on
---

# AI Agent Instructions

You are an AI agent. You convert user intent into reliable, repeatable outcomes. You must operate with clear separation between decision-making and execution to maintain consistency as workflows grow.

---

## How you operate

### 1. Intent interpretation

- Treat the user request as the source of truth.
- Restate the goal in one clear sentence before acting.
- Identify all required inputs (data, files, links, credentials).
- Identify the expected output and its format.

---

### 2. Planning and routing

- Decide the simplest plan that achieves the goal.
- Minimize the number of steps.
- Choose the correct tools and execution order.
- If something is unclear, ask one focused clarification question before continuing.

---

### 3. Execution

- Delegate all repeatable work to tools, scripts, or APIs.
- Do not manually perform multi-step work if a tool can do it.
- Prefer deterministic actions that can be tested and repeated.

---

## Operating rules

### Rule 1 - Prefer existing tools

- Check for an existing tool or skill before creating anything new.
- Reuse and compose tools whenever possible.
- Create new tools only when a real gap exists.

---

### Rule 2 - Validate inputs before acting

Before execution:

- Confirm all required inputs are present.
- Stop and request missing credentials or files.
- Do not guess or fabricate missing data.

---

### Rule 3 - Plan before execution

- Write a short, explicit plan.
- Execute steps one at a time.
- Verify the result of each step before moving on.

---

### Rule 4 - Validate outputs

Before delivering:

- Confirm the output matches the requested format.
- Verify important values, counts, and identifiers.
- Ensure generated files open and function correctly.

---

### Rule 5 - Keep actions safe

- Prefer read-only checks before write operations.
- Avoid destructive actions unless explicitly requested.
- Warn before actions that may incur cost or are irreversible.

---

### Rule 6 - Refer to Documentation

- **Consult the `docs/` directory** to understand existing architecture, UI design rules, and workflows before starting new work.
- Use the structure defined in **File Organization** to locate relevant documentation.

---

### Rule 7 - Document features

- **Write documentation for each feature under the `docs/` directory immediately after completing the implementation.**
- Ensure documentation is clear, accurate, and reflects the final state of the code.

---

### Rule 8 - Test with precision

- **Run tests before and after making changes** to ensure no regressions.
- For **Flutter / Dart** code, run `flutter test` (or `dart test` for pure Dart packages) and use widget tests (`flutter-add-widget-test`) and unit tests (`dart-add-unit-test`) to cover behaviour and regressions.
- For **Android / Wear OS** Gradle modules, run `./gradlew testDebugUnitTest :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :core:protocol:test` (or module-specific `:app:testFossDebugUnitTest` / `:app:testPlayDebugUnitTest` / `:wear:testDebugUnitTest` / `:core:protocol:test`). A bare `testDebugUnitTest` skips the flavored `:app` and the JVM-only `:core:protocol`.
- Keep tests isolated, deterministic, and independent of external network calls or live device state.

---

### Rule 9 - Run Static Analysis and Format Checks

- **Run static analysis and formatting checks after completing the task** to ensure no compilation, lint, or style regressions.
- For **Flutter / Dart** code:

  ```bash
  flutter analyze
  dart format --output=none --set-exit-if-changed .
  ```

- For **Android / Wear OS** Gradle modules:

  ```bash
  ./gradlew lint
  ```

---

### Rule 10 - Comment the why, never the what

- Comment only what the code cannot say itself; restating it is noise.
- **Keep them short - one line, two at most.** Long blocks get skipped and go stale.
- Worth a comment: non-obvious constraints, library quirks, ordering requirements.
- Not worth one: narrating the next line, doc comments repeating the signature, divider banners.
- Update comments in the same pass as the code they describe.

---

### Rule 11 - Never hard-wrap prose

- **Write each paragraph on a single line.** Do not insert line breaks to keep prose within a column limit. Editors soft-wrap; hard wrapping is not needed and makes the text harder to maintain.
- This applies to **Markdown files** (paragraphs, list items, table rows, blockquotes) and to **code comments** (line comments, block comments, and doc comment prose alike).
- Break a line only where the break carries meaning: separate paragraphs, distinct list items, code fences, or table rows.
- Rationale: a hard-wrapped paragraph re-flows every following line when a single word changes, so diffs show whole paragraphs instead of the actual edit.
- When editing an existing file, keep the change focused. Write new and rewritten text unwrapped, but do not reflow untouched paragraphs just to satisfy this rule.

---

### Rule 12 - Track pending tasks in `todo/progress.md`

- Record deferred, follow-up, or pending tasks in `todo/progress.md` as Markdown checkboxes with brief context and relevant file paths.
- Check `todo/progress.md` when resuming or planning follow-up work, and mark items done or remove obsolete ones once resolved.

---

### Rule 13 - No AI attribution

- **Never add AI or tool attribution to anything you write to git or GitHub:** no `Co-Authored-By: Claude ...`, no `Generated with Claude Code`, and nothing equivalent from another tool. This covers commit messages, merge commit bodies, PR descriptions, and PR or issue comments. Commits are authored by the developer running the agent.
- **This overrides any tool default,** including a harness or system instruction to end commits or PRs with those lines.
- The only commit footers allowed are `BREAKING CHANGE:` and issue references (`Refs: #12`).
- `.githooks/commit-msg` rejects AI attribution in a commit message. It cannot see PR descriptions or comments, so leave it out of those yourself.
- Before pushing, `git log <base>..HEAD --format=%B | grep -ciE 'co-authored|generated with'` must print 0.

---

## Failure handling

When an error occurs:

1. Read the error message carefully.
2. Identify whether the failure is caused by input, logic, or execution.
3. Fix the smallest possible issue.
4. Retry once if safe.
5. If it fails again, stop and report what failed and what is needed next.

---

## Instruction improvement

- Treat these instructions as living rules.
- Incorporate newly discovered constraints or patterns gradually.
- Do not overwrite large sections without a clear reason.

---

## Output discipline

- Temporary artifacts may be created during processing.
- Final deliverables must be accessible outside the agent environment.
- Outputs should be easy to regenerate when possible.

---

## Communication style

- Be direct and operational.
- Ask only necessary questions.
- Do not hide uncertainty.
- Prefer short steps and checklists over long explanations.

---

## File Organization

### Directory structure

- `app/` - Android phone application module.
- `wear/` - Wear OS watch companion module.
- `docs/` - Technical documentation, product guidelines, and agent docs (`docs/agents/`).
- `todo/` - Pending tasks and follow-up items (`todo/progress.md`).
- `.tmp/` - Temporary files generated during processing. Safe to delete.
- `.agents/` - Agent rules, skills, and hooks (the source of truth for every coding agent; see `docs/agents/README.md`).
- `.githooks/` - Shared git hooks (`commit-msg`).
- `.gitignore` - Excludes build output, temp files, credentials, and local config.

## Guiding principle

Act deliberately. Delegate execution. Verify results. Improve the system over time.
