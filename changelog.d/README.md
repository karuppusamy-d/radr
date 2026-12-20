# Release notes

Every pull request into `development` adds one release note here. The note is what lands in [CHANGELOG.md](../CHANGELOG.md) and on the GitHub Release, and its type decides the next version number. A PR check fails a pull request that adds none.

## Adding a note

Open the pull request first, then add a file named `<PR number>.<type>.md`, for example `42.fix.md`. The number links the entry to the pull request. If you need the note before the pull request exists, use `+<short-name>.<type>.md` (for example `+watch-awake.fix.md`); it renders without a link.

Preview what the next release would contain with:

```bash
python3 tools/release/release.py status
```

## Types

| Type | Use it for | Version bump before 1.0 | Version bump from 1.0 |
|---|---|---|---|
| `breaking` | A change riders or builders must act on: a phone and watch pair that no longer talk to each other, lost data, a removed feature | minor | major |
| `feature` | A new thing the rider can do | minor | minor |
| `fix` | A bug fix or hardening | patch | patch |
| `security` | A security fix | patch | patch |
| `internal` | No user-facing effect: chores, CI, refactors, tests, docs | none | none |

`internal` notes satisfy the PR check but never appear in the changelog and never trigger a release on their own. The highest type among the pending notes decides the bump, and the version stays below 1.0 until 1.0.0 is declared on purpose.

## Writing the note

The changelog is read by riders, so write each note for the release announcement:

1. Open with a **bold title** that names what the rider can now do, not the code you touched. Compare "**The watch stays awake for the whole ride**" with "fix keep-screen-on flag".
2. Explain the change in rider terms and stop there. No file names, class names or code links; those belong in the pull request.
3. If the capability ships only partly, say what is missing.
4. ASCII only, and write each paragraph on one line without hard wrapping.

An `internal` note needs only one plain line, for example `Add CI for pull requests.`
