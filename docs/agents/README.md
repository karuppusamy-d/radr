# Coding agent setup

The repository supports several coding agents from one set of files. Rules, skills and the prose hook live once under [`.agents/`](../../.agents/); each agent reaches them through a path it already reads, so nothing is copied and there is no setup script to run after cloning.

## Layout

| Path | What it holds |
| --- | --- |
| [AGENTS.md](../../AGENTS.md) | Shared project context: formatting rules, skills, how to check prose, repository orientation. Every agent except Claude Code reads it natively. |
| [CLAUDE.md](../../CLAUDE.md) | Two imports: `AGENTS.md` and the rules. Claude Code does not read `AGENTS.md` on its own, so keep it. |
| [.agents/rules/agent-instructions.md](../../.agents/rules/agent-instructions.md) | The always-on operating rules (Rules 1 to 13). Its `trigger: always_on` frontmatter is what Antigravity needs to load it. |
| [.agents/skills/](../../.agents/skills/) | One folder per skill, each with a `SKILL.md`. The repository ships the workflow skills (`commit-message-generator`, `split-commits`, `council`, `independent-fix-review`); third-party skills are installed locally and git-ignored (see [Third-party skills](#third-party-skills)). |
| [.agents/hooks/check-prose.mjs](../../.agents/hooks/check-prose.mjs) | The Rule 10 (comments of one or two lines), Rule 11 (no hard-wrapped prose or comments) and ASCII check across Markdown, Dart, Kotlin, and JS/TS files. |
| [.claude/skills](../../.claude/skills) | Committed relative symlink to `../.agents/skills`. |
| [.claude/settings.json](../../.claude/settings.json) | Claude Code hooks (runs the prose check after every edit). |
| [.githooks/commit-msg](../../.githooks/commit-msg) | Rejects AI attribution in commit messages (Rule 13). Enable once per clone with `git config core.hooksPath .githooks`. |
| [opencode.json](../../opencode.json) | OpenCode: loads the rules file through `instructions`. |
| [.gemini/settings.json](../../.gemini/settings.json) | Gemini CLI: reads `AGENTS.md` as its context file instead of `GEMINI.md`. |

## What each agent loads

| | Claude Code | Codex | Antigravity (`agy`) | OpenCode | Others (Cursor, Copilot, Gemini CLI, ...) |
| --- | --- | --- | --- | --- | --- |
| Project context | `CLAUDE.md`, which imports `AGENTS.md` | `AGENTS.md` | `AGENTS.md` | `AGENTS.md` (it ignores `CLAUDE.md` when both exist) | `AGENTS.md` |
| Always-on rules | imported by `CLAUDE.md` | `AGENTS.md` tells it to read the file | `.agents/rules/` | `instructions` in `opencode.json` | `AGENTS.md` tells the agent to read the file |
| Skills | `.claude/skills` symlink | `.agents/skills` | `.agents/skills` | `.agents/skills` | varies; most read `.agents/skills` or `.claude/skills` |
| Invoking a skill | `/<name>` or automatic | `$<name>` or automatic | `/<name>` or automatic | `@<name>` or automatic | varies |
| Prose check | automatic, after every edit | run it by hand | run it by hand | run it by hand | run it by hand |

OpenCode finds every skill twice, through `.claude/skills` and `.agents/skills`. Both paths lead to the same folder, and OpenCode keeps one copy, so nothing needs changing.

## Adding or updating skills

1. Create `.agents/skills/<name>/SKILL.md`. The folder name is the skill id: lowercase words joined by hyphens.
2. Start it with frontmatter holding `name` (the same as the folder) and a `description` that says when to use it. Without a description, OpenCode does not list the skill and Antigravity skips it.
3. Put scripts and reference files beside `SKILL.md` and link them relatively. Antigravity scans one level deep, so do not nest a skill inside another folder.
4. If the skill needs a tool only one agent has, add a `compatibility` line to the frontmatter naming that agent.
5. Keep `SKILL.md` under 24 KB, the most Antigravity reads.

### Third-party skills

Third-party skills are not committed: they would need their upstream license files, and their text is not ours to edit. Each one is git-ignored in [.gitignore](../../.gitignore), so install the ones you want locally:

| Skill | Source | Install |
| --- | --- | --- |
| `adaptive`, `edge-to-edge`, `jetpack-compose-performance`, `wear-compose-m3` | [android/skills](https://github.com/android/skills) (Apache 2.0) | `npx skills add android/skills --project --agent universal --yes --skill <skill-name>` |
| `mobile-android-design` | [wshobson/agents](https://github.com/wshobson/agents) | `npx skills add wshobson/agents --project --agent universal --yes --skill mobile-android-design` |
| `impeccable` | [pbakaus/impeccable](https://github.com/pbakaus/impeccable) (Apache 2.0, 4.11.1) | Copy its skill folder to `.agents/skills/impeccable/`. Its `scripts/impeccable` launcher downloads the platform engine on first use and checks it against `scripts/engine-checksums.txt`. |

The local, git-ignored `skills-lock.json` tracks installs made with `npx skills`. Run `npx skills update` to refresh them. Add each new third-party skill folder to `.gitignore`. List manually copied skills in `COPIED_SKILLS` in [check-prose.mjs](../../.agents/hooks/check-prose.mjs) so the prose check skips upstream text.

There is no separate commands or workflows folder. Antigravity has deprecated `.agent/workflows` in favour of `.agents/skills`, Codex and OpenCode never read workflows, and Claude Code lists every skill as a slash command.

## MCP servers

The repository configures no MCP servers. Add any you want in your own agent config.

## Git hooks

Enable the repository commit-msg hook once per clone so Rule 13 (no AI attribution in commit messages) is enforced locally:

```bash
git config core.hooksPath .githooks
```

## The prose check outside Claude Code

Only Claude Code runs [check-prose.mjs](../../.agents/hooks/check-prose.mjs) automatically. In any other agent, run it from the repository root before finishing; it checks lines that differ from `HEAD` in files changed in the last 24 hours (the `duration_ms` window; widen it for a longer session) and prints nothing when they are clean:

```bash
echo '{"tool_name":"Bash","duration_ms":86400000}' | node .agents/hooks/check-prose.mjs
```

It compares a file with its copy in `HEAD`, so a file that was moved and not yet committed reports every line as new. Ignore the lines your change did not write. Existing text that breaks the rules is reported only when an edit touches those lines. Third-party skills (those in `skills-lock.json`, plus `impeccable`) are never checked.

## Symlinks on Windows

`.claude/skills` is stored in git as a symlink. macOS and Linux check it out as one with no extra steps. On Windows, git writes a symlink only when Developer Mode is on (Settings, System, For developers) and `core.symlinks` is true; otherwise it writes a small text file holding the target path, and Claude Code finds no skills.

To enable it for new clones:

```powershell
git config --global core.symlinks true
```

To fix an existing clone, run `git config core.symlinks true` from the repository root, delete `.claude\skills` with `cmd /c del .claude\skills` (or `cmd /c rmdir .claude\skills` if it is a junction; never use PowerShell `Remove-Item` on a junction), then run `git checkout -- .claude/skills`. Codex, OpenCode and Antigravity read `.agents/skills` directly, so they work on Windows either way.
