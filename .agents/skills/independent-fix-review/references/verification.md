# Checks, revert check and snapshot

Run every block from the repository root: `git archive` and a `.` pathspec cover only the current directory. Agent shells do not keep variables between calls. Each block sets its own placeholders: fill them in, quote every path, run the block in one invocation, and record the SHAs and paths it prints. The blocks that take task paths set `GIT_LITERAL_PATHSPECS=1` inside a subshell so bracket characters in paths are never expanded as wildcards; exported into a shell that keeps state, it would turn the blind diff's `:(top)` magic into a literal path and empty the diff. The blocks chain with `&&` instead of relying on `set -e`, which shells ignore inside `&&` or `||` lists.

## Project checks

Run only the checks that match the touched stack:

```bash
# Fast checks for Flutter / Dart (run on initial patch and every delta round)
flutter analyze
dart format --output=none --set-exit-if-changed .
flutter test

# Fast checks for Android / Wear OS (when Gradle modules change); bare testDebugUnitTest skips flavored :app and JVM-only :core:protocol
./gradlew testDebugUnitTest :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :core:protocol:test

# Heavy pre-push gate (run ONCE after review fixes settle)
flutter test integration_test
./gradlew assembleDebug
```

Report missing local SDKs or targets alongside the checks actually run.

## Revert check

Run it in the working tree. `fix_base` is `HEAD` for the original fixes (or the fix's parent commit when it is already committed) and the last reviewed `SNAP` for any fix made after a review, so earlier fixes stay in place. First confirm the fixed files differ from `fix_base` only by this fix; otherwise build `fix.patch` from the fix's hunks alone.

Untracked files: a file the fixes added stays untracked, because the skill never commits, and `git diff <commit>` shows an untracked file that the commit holds as deleted. Before any diff of the working tree against `HEAD` or a snapshot (here, and in the leave-out and delivery checks), run `git add -N` on every untracked task file, from this round or an earlier one, and `git rm -q --cached` them afterwards, which returns each to untracked without touching other staged work. Drop those lines when there are none.

```bash
(
  scratch='<scratch dir>'; fix_base='<HEAD or SNAP>'
  export GIT_LITERAL_PATHSPECS=1
  git add -N -- '<untracked task file>' &&
    git diff --no-ext-diff --no-textconv "$fix_base" -- '<fixed source file>' > "$scratch/fix.patch" &&
    test -s "$scratch/fix.patch" &&                # an empty patch reverts nothing
    git apply -R "$scratch/fix.patch" && echo "fix reversed: run the test now, it must fail for the expected reason"
)
```

Run the regression test, then restore the fix and run it again; it must pass:

```bash
(
  export GIT_LITERAL_PATHSPECS=1
  git apply '<scratch dir>/fix.patch' &&
    git rm -q --cached -- '<untracked task file>'
)
```

Diffing from a commit (`HEAD` or `SNAP`) rather than plain `git diff` keeps a fix that is already staged in the patch. When the fixes are already in place before the skill starts, take the step 1 baseline in the reversed state too, leaving the fixes' own regression tests out of it.

## Snapshot

`review_parent` is `BASE` for the first round and the previous `SNAP` after that. `review_paths` lists the exact task paths and must not be empty: `git add -A --` with no paths stages the whole tree.

```bash
(
  review_parent='<commit SHA>'
  review_paths=('<task path>' '<task path>')
  [ "${#review_paths[@]}" -gt 0 ] || exit 1
  index_dir=$(mktemp -d) || exit 1
  export GIT_LITERAL_PATHSPECS=1
  export GIT_INDEX_FILE="$index_dir/snapshot.index"
  git read-tree "$review_parent" &&
    git add -A -- "${review_paths[@]}" &&
    git commit-tree "$(git write-tree)" -p "$review_parent" -m "Independent review snapshot"
  rc=$?
  rm -f "$GIT_INDEX_FILE" && rmdir "$index_dir"
  exit $rc
)
```

The printed SHA is `SNAP`; no SHA means a step failed. It is on no branch, so `git gc` could prune it after about two weeks, far longer than a review. For task paths that also hold unrelated edits, replace `git add -A` with `git apply --cached` of the task-only patch, built against `review_parent`.

Before using it, check what the snapshot leaves out, with untracked task files added as intent-to-add: `git diff --stat "$SNAP"` lists every working-tree change it does not hold (a merge in progress, other uncommitted edits, unrelated hunks left out of task files), and `git status --short` shows other untracked files. All of those ran in the checks but are not in `SNAP`.

To confirm delivery matches the review, again with untracked task files added as intent-to-add: `GIT_LITERAL_PATHSPECS=1 git diff --no-ext-diff --no-textconv "$SNAP" -- '<task path>'`.

## Diffs and exports

Each round gets its own directory and each reviewer its own export.

```bash
unset GIT_LITERAL_PATHSPECS                        # the blind diff needs pathspec magic
scratch='<scratch dir>'; round='<n>'; review_parent='<commit SHA>'; SNAP='<snapshot SHA>'
out="$scratch/review-$round"
mkdir -p "$out" && mkdir "$out/briefed" "$out/blind" &&    # fails on a rerun rather than mixing in stale files
  git diff --no-ext-diff --no-textconv "$review_parent" "$SNAP" > "$out/full.diff" &&
  git diff --no-ext-diff --no-textconv "$review_parent" "$SNAP" -- ':(top)' ':(top,exclude,literal)<findings file>' > "$out/blind.diff" &&
  test -s "$out/blind.diff" &&
  (set -o pipefail; git archive "$SNAP" | tar -x -C "$out/briefed") &&
  (set -o pipefail; git archive "$SNAP" | tar -x -C "$out/blind") &&
  rm -f -- "$out/blind/<findings file>"
```

`$scratch` is the session scratchpad, or a `mktemp -d` directory under `$TMPDIR` when there is none. Never put an export inside the repository (`.tmp/` included), where Flutter or Gradle tools could pick up a second copy of the code. From the blind export, delete every file that records the findings, including unchanged tracked ones such as a review report or `todo/progress.md` entries about them. Delete `$scratch/review-*` when the review is done.
