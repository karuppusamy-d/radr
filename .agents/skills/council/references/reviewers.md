# Reviewer runtime

| Reviewer | Orca / CLI runtime | T3 Code (`delegate_task`) target | Model | Default effort |
| --- | --- | --- | --- | --- |
| Sol | Codex collaboration / `codex exec` | `providerInstanceId: "codex"` | `gpt-6.2-sol` | `low` |
| Neon | Antigravity CLI (`agy`) | `providerInstanceId: "antigravity"` | `gemini-4-neon-low` (CLI) / `gemini-4-neon` (T3) | `low` |
| Opus, on explicit request | Antigravity CLI (`agy`) | matching Opus provider from `orchestrator_capabilities` | `claude-opus-5-5-low` | `low` |

- **Match effort and packet discipline across T3 Code and Orca.** Always set reasoning effort explicitly to `low` for read-only reviews unless the user asks for higher effort. Never leave `target.options` unset in T3 Code: omitting it inherits `high` effort and multiplies review token usage 10x-20x compared to Orca.
- **T3 Code (`delegate_task`):** call `orchestrator_capabilities` once per thread before the first review delegate, then pin **distinct** provider instances and models for Sol (`codex` / `gpt-6.2-sol`) and Neon (`antigravity` / `gemini-4-neon`), passing the low-effort option advertised by `orchestrator_capabilities` in `target.options`. Never spawn two Sol delegates when a Sol + Neon pair is requested. Inline the scoped diff (or point to the single pre-generated patch file) and list the exact changed files and immediate caller paths so delegated reviewers inspect only the relevant slice instead of running 40-60 exploratory tool calls across a full worktree; state a target read budget of ~5-15 files.
- **Orca / Codex lead:** spawn Sol with the collaboration tool using `model: "gpt-6.2-sol"`, `fork_turns: "none"`, and `low` reasoning effort by default. Give the fresh reviewer a self-contained prompt with the scoped diff packet. When it may read source, point it to its source export (an unpacked snapshot) and ask it to read only the changed files and direct callers there. Specify that repository edits, dependency installation, local services, and test runs are the lead's responsibility.
- **Non-Codex CLI lead (Orca Antigravity / Claude Code):** start Sol with `codex exec -m gpt-6.2-sol -c model_reasoning_effort=low -s read-only --ephemeral --skip-git-repo-check -C "$review_dir" -o "$output_path" "$(cat "$packet_path")"`, reading the packet from a file so the shell never expands `$` or backticks inside a diff. If `agy models` lists no Opus model, a Claude Code lead runs Opus as a fresh `Agent` (never a fork) with `model: "opus"`.
- **Antigravity CLI (`agy`) for Neon:** use a new `agy` invocation per review without resuming a conversation. Run it from an empty scratch directory, or from the reviewer's source export when the review needs to read files (as in independent-fix-review). Headless `agy` reads files in its working directory and auto-denies writes; add `--sandbox` and never `--dangerously-skip-permissions`. Put the complete, scoped diff packet in the argument. The headless CLI reads the `-p` argument, so supply text directly. From an empty directory, ask for read-only analysis of the supplied packet without tools; from an export, ask it to read only files in that directory within a ~5-15 file budget.
- **Independence and scoping:** start work independently. Read responses only after all first passes have started. Use low effort and one concise pass by default. Honor an explicit effort or model-version request for the named family when the runtime supports it. Discover Antigravity IDs with `agy models` if needed.
- **Sanitized packets:** use only relevant, authorized material. Omit credentials, raw environment files, unrelated working-tree edits, and confidential data beyond the review scope. Include a short deployment-context header when applicable (for example fresh DB reset vs. legacy data, internal admin vs. public surface). For a blind pass, use a separate packet and keep the issue brief and peer responses out of it. If a diff is too large for one useful prompt, split it along coherent behavior boundaries or state which subset was reviewed.
- **Failures and disclosure:** check the exit status and report for an actual analysis. If a requested model or tool is unavailable, report the missing pass and proceed with available evidence. Keep reviewers' model identities accurate and disclose any substitution, whether user-approved or a skill's stated fallback.

Example for Neon. Set `review_dir` to an empty scratch directory (or the reviewer's export) and `packet_path` to the absolute path of the sanitized packet. For Opus, use the Opus ID above only when the user has asked for that reviewer. Raise `--print-timeout` (for example to 600s) when the reviewer reads an export or runs at higher effort.

```bash
(
  cd "$review_dir" &&
  agy --model gemini-4-neon-low --sandbox --disable-slash-commands --print-timeout 90s \
    -p "$(cat "$packet_path")"
)
```
