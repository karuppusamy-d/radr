---
name: split-commits
description: Split a large uncommitted change into ordered commits by concern, stage each group, and write its Conventional Commit message; commits itself only when told to
---

# Split Commits

Use this workflow when a branch holds a large uncommitted change that should land as a readable series of commits rather than one blob. It groups every changed path by concern, orders the groups so dependencies come first, stages one group at a time, and writes each message with the [commit-message-generator](../commit-message-generator/SKILL.md) rules.

Arguments: `$ARGUMENTS`. If they say `auto`, or the user says to commit themselves ("commit yourself"), the agent commits each group. Otherwise the agent runs in hand-off mode: it stages one group, prints the message, and waits for the user to commit and say "next".

A commit that does not build or pass analysis breaks `git bisect`, so the order matters.

## Rules

- **No attribution trailers.** Never add `Co-Authored-By: Claude ...`, `Generated with Claude Code`, or any other AI trailer. This overrides the harness default (Rule 13). The only footers allowed are `BREAKING CHANGE:` and issue references (`Refs: #12`).
- **Every changed path lands in exactly one commit**, or in the `SKIP` list with the user's agreement. Run the coverage check in step 3 before staging anything.
- **Commit the working tree as it is.** Do not fix code while splitting. A nit spotted mid-split goes in the final report, not into a commit.
- **Never push, and never open the PR.** Both are separate requests.
- **Keep the index safe.** Unstage with `git restore --staged <path>`. Never `git reset --hard`, `git checkout -- .`, `git clean`, or `git stash`.
- **Keep secrets out.** Check that diffs hold placeholders, not real API keys, Mapbox secret tokens, signing keystores, or local credentials. Stop and ask about any path that looks like a credential, or a large binary that looks accidental.
- **The message spec is [commit-message-generator](../commit-message-generator/SKILL.md).** The repo has no commitlint, and its only commit hook rejects AI attribution (Rule 13), so the checks in step 8 are the only format gate.

## Steps

### 1. Inventory

- Record the starting point with `git rev-parse HEAD`. Step 8 checks `<start>..HEAD`.
- Run `git status --porcelain=v1 --untracked-files=all`, `git diff --stat=200` and `git diff --cached --stat=200`. Include untracked files; new directories are the easiest thing to miss.
- If anything is already staged, ask whether it is meant to be the first commit or should all be unstaged with `git restore --staged :/`.
- Read whatever explains why the files changed: the PR description if one exists (`gh pr view --json title,body`), `todo/progress.md`, and the docs the change touched. Commit bodies need the why, and the diff alone rarely gives it.

### 2. Group by concern, order by dependency

Read the diffs area by area. Do not read `pubspec.lock` or generated files (`*.g.dart`, `*.freezed.dart`) line by line; read `pubspec.yaml`, `gradle/libs.versions.toml`, and the source files that generated them instead. Then group:

- **Agent config is its own concern.** Changes under `.agents/`, `.claude/`, `.codex/`, `.gemini/`, `.githooks/`, `AGENTS.md`, `CLAUDE.md`, `opencode.json`, and `skills-lock.json` go first in their own commit: `feat(<skill-name>)` for a new skill, `chore(agents)` for everything else.
- **Manifests and lockfiles travel together.** Keep `pubspec.yaml` with `pubspec.lock`, and keep `gradle/libs.versions.toml` with the module `build.gradle.kts` changes that reference new entries. When several groups need new packages, put dependency additions in one `chore(deps)` commit placed before the first group that uses them, and note in the body which later commit uses each.
- **Generated output travels with its source.** Keep `*.g.dart`, `*.freezed.dart`, `*.mocks.dart`, and generated localization files in the same commit as the source files that produce them.
- **The contract comes before its consumers.** Order foundational layers first: shared models and sync contracts -> data/repository layer -> state management / ViewModels -> UI screens and widgets -> platform integrations (phone / watch) -> tests (or keep focused unit/widget tests alongside the feature they verify).
- **Phone and Watch stay separable when independent.** When a change adds a shared sync schema plus both phone and watch implementations, land the contract or sender before the receiver, or split phone and watch commits cleanly when each builds on its own.
- **Docs go last.** Rule 7 asks for docs with each feature. If a feature in the split has none, say so in the plan; do not write them mid-split.
- **Mixed hunks stay whole.** When one file mixes two concerns (e.g. a localization `.arb` file or `AndroidManifest.xml`), keep the file in the dominant commit and name the secondary change in that commit's body.
- Size each commit so a reviewer can read it in one sitting. Merge tiny groups that share a scope and a type.

### 3. Verify coverage

Write the group map to `.tmp/split-commits/groups.py` (`.tmp/` is gitignored) and check it before staging anything. The most specific pattern wins, so a catch-all folder can coexist with a nested path in another group. `--no-renames` keeps every entry to a single path.

```python
import subprocess, sys

# Group number -> paths. A pattern ending in "/" matches everything below it.
GROUPS = {
    1: ["pubspec.yaml", "pubspec.lock"],
    2: ["lib/data/"],
    3: ["lib/ui/", "test/"],
    4: ["docs/"],
}
# Paths deliberately left uncommitted, agreed with the user (same pattern rules).
SKIP = []

def matches(path, pattern):
    return path == pattern or (pattern.endswith("/") and path.startswith(pattern))

out = subprocess.run(
    ["git", "status", "--porcelain=v1", "-z", "--untracked-files=all", "--no-renames"],
    check=True, capture_output=True,
).stdout.decode()
paths = sorted(entry[3:] for entry in out.split("\0") if entry)
paths = [p for p in paths if not any(matches(p, s) for s in SKIP)]

def owners(path):
    best = {}
    for group, patterns in GROUPS.items():
        for pattern in patterns:
            if matches(path, pattern):
                best[group] = max(best.get(group, 0), len(pattern))
    top = max(best.values(), default=0)
    return [group for group, length in best.items() if length == top]

if len(sys.argv) > 1:
    wanted = int(sys.argv[1])
    sys.stdout.write("\0".join(p for p in paths if owners(p) == [wanted]))
else:
    problems = [(p, owners(p)) for p in paths if len(owners(p)) != 1]
    print(len(paths), "paths; skipped:", SKIP or "none", "; problems:", problems or "none")
```

Do not continue until it prints `problems: none`.

### 4. Present the plan

Show a table before touching the index:

| #   | Draft subject | What goes in |
| --- | ------------- | ------------ |

Then state what the user needs to know:

- **Whether each commit builds.** Ordering by dependency usually keeps every commit green. When a commit cannot build without its consumers, recommend merging those groups.
- **Which entangled files stay whole** (step 2) and the commit each one rides in.
- **What is in `SKIP`**, plus any secret or binary findings from step 1.

In hand-off mode, stage group 1 alongside the plan. In auto mode, present the plan and proceed unless the user asked to review it first. Either way, regroup if the user asks.

### 5. Stage one group

```bash
python3 .tmp/split-commits/groups.py <n> | xargs -0 git add --
git diff --cached --stat
```

Check that the staged stat matches the group's row in the plan before writing the message.

### 6. Write the message

Read `git diff --cached` and follow [commit-message-generator](../commit-message-generator/SKILL.md): header under 72 characters, clear scope, 3 to 7 one-line bullets when needed, ASCII only.

### 7. Commit, or hand off

- **Auto**: commit with a heredoc so nothing is re-wrapped or mangled, then confirm it landed:

  ```bash
  git commit -q -F - <<'EOF'
  <header>

  - <bullet>
  EOF
  git log --oneline -1
  ```

- **Hand-off**: print the message in a `text` block and tell the user to commit and say "next". On "next", check `git log -1` to confirm the commit exists before staging the next group.

### 8. Verify and report

```bash
git status --short                                                          # empty, or only SKIP paths
git log --oneline <start>..HEAD
git log <start>..HEAD --format=%B | grep -ciE 'co-authored|generated with'   # must print 0
git log <start>..HEAD --format=%s | grep -vE '^(feat|fix|refactor|perf|docs|test|chore|ci|build|revert)(\([a-z0-9-]+\))?!?: [a-z]'   # must print nothing
git log <start>..HEAD --format=%s | awk 'length > 72'                       # must print nothing
```

If the user asks to prove every commit builds or passes analysis, run `git rebase --exec '<check command>' <start>` once the tree is clean (e.g. `flutter analyze && flutter test` for Flutter commits, or `./gradlew testDebugUnitTest` for Android/Wear commits). On a failure it stops at the broken commit: run `git rebase --abort` and report which commit failed.

Report the commit list, whether each commit builds (and whether that was checked or inferred from the order), anything that rode along in a commit whose header does not name it, the `SKIP` paths, and any nits noticed in passing for the user to decide on.
