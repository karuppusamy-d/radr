#!/usr/bin/env node
// PostToolUse hook for Write, Edit and Bash. Reports comment runs past two lines, hard-wrapped prose and comments, and non-ASCII prose in text just written: the mechanical backstop for Rules 10 and 11 of .agents/rules/agent-instructions.md and the ASCII rule in AGENTS.md.
// Only fresh lines are reported (an Edit's new_string; otherwise lines absent from HEAD), because Rule 11 forbids reflowing paragraphs the edit did not touch.
import { spawnSync } from "node:child_process";
import { readFileSync, statSync } from "node:fs";
import {
  basename,
  dirname,
  extname,
  isAbsolute,
  relative,
  resolve,
} from "node:path";

const MARKDOWN = new Set([".md", ".mdx"]);
const CODE = new Set([
  ".dart",
  ".kt",
  ".kts",
  ".java",
  ".swift",
  ".ts",
  ".tsx",
  ".js",
  ".jsx",
  ".mjs",
  ".cjs",
  ".mts",
  ".cts",
  ".css",
  ".scss",
]);
// Generated output and scratch space are nobody's prose.
const SKIP_PATH =
  /(^|[\\/])(node_modules|build|dist|\.dart_tool|\.gradle|\.symlinks|Pods|coverage|tmp|\.tmp|generated)([\\/]|$)|\.(g|freezed|mocks|generated)\.dart$|\.generated\.|CHANGELOG\.md$|pubspec\.lock$|pnpm-lock/;
// Tool directives read like comments but are not prose.
const DIRECTIVE =
  /^\/\/\s*(\/|ignore:|ignore_for_file:|noinspection|@ts-|eslint|prettier|biome|istanbul|c8\b|v8\b|#|region\b|endregion\b|sourceMappingURL)/i;
// A run that ends in code punctuation or opens with a keyword is commented-out code, not a paragraph.
const CODE_LIKE =
  /[;{}]$|^\s*(import|export|part|package|const|final|late|var|let|val|fun|void|return|if|for|while|function|class|enum|mixin|sealed|extension|typedef|override|await)\b|=>|^\s*[?:]\s|^\s*[\w$.]+\(|^\s*[\w$"']+:\s.*[,([{]$/;
const MAX_SHOWN = 20;
const MAX_ASCII = 5;
const MAX_BASH_FILES = 20;
// Slack added to a Bash command's run window so a write that landed just before the clock started still counts.
const BASH_WINDOW_SLACK_MS = 3000;

const key = (line) => line.replace(/\s+$/, "");

function main() {
  let input;
  try {
    input = JSON.parse(readFileSync(0, "utf8"));
  } catch {
    return;
  }
  const root = resolve(
    process.env.CLAUDE_PROJECT_DIR || input.cwd || process.cwd()
  );
  const reports =
    input.tool_name === "Bash"
      ? checkBashChanges(input, root)
      : checkOneFile(input, root);
  if (reports.length === 0) return;

  const sections = reports.map(({ file, findings }) => {
    const rel = relative(root, file) || file;
    const shown = findings.slice(0, MAX_SHOWN);
    const body = shown
      .map(
        (f) =>
          `  L${f.line}: ${f.msg} (${f.rule === "fmt" ? "AGENTS.md formatting rule" : `Rule ${f.rule}`})`
      )
      .join("\n");
    const more =
      findings.length > shown.length
        ? `\n  ...and ${findings.length - shown.length} more`
        : "";
    return `${rel}:\n${body}${more}`;
  });
  const total = reports.reduce((n, r) => n + r.findings.length, 0);
  const files = reports.map((r) => relative(root, r.file) || r.file).join(", ");
  const reason = `check-prose: text you just wrote breaks project rules.\n${sections.join("\n")}\nFix these in the same file now. Only fresh lines are reported; leave paragraphs you did not touch exactly as they are (Rule 11).`;
  process.stdout.write(
    JSON.stringify({
      decision: "block",
      reason,
      systemMessage: `check-prose: ${total} finding(s) in ${files}`,
    })
  );
}

function kindOf(filePath) {
  const ext = extname(filePath).toLowerCase();
  return MARKDOWN.has(ext) ? "markdown" : CODE.has(ext) ? "code" : null;
}

// Third-party skills copied in by hand rather than through the skills CLI, so absent from skills-lock.json.
const COPIED_SKILLS = ["impeccable"];

let thirdPartySkills;
function isThirdPartySkill(filePath, root) {
  const m = /^\.agents[\\/]skills[\\/]([^\\/]+)[\\/]/.exec(
    relative(root, filePath)
  );
  if (!m) return false;
  if (!thirdPartySkills) {
    thirdPartySkills = new Set(COPIED_SKILLS);
    try {
      const lock = JSON.parse(
        readFileSync(resolve(root, "skills-lock.json"), "utf8")
      );
      for (const name of Object.keys(lock.skills ?? {}))
        thirdPartySkills.add(name);
    } catch {
      // No lock file: only the copied skills are skipped.
    }
  }
  return thirdPartySkills.has(m[1]);
}

// Upstream text in third-party skills is not ours to reflow; edits there are lost on the next update anyway.
function eligible(filePath, root) {
  return (
    typeof filePath === "string" &&
    isAbsolute(filePath) &&
    filePath.startsWith(root) &&
    !SKIP_PATH.test(filePath) &&
    !isThirdPartySkill(filePath, root) &&
    kindOf(filePath) !== null
  );
}

function checkOneFile(input, root) {
  const toolInput = input.tool_input ?? {};
  const filePath = toolInput.file_path;
  if (!eligible(filePath, root)) return [];
  let text;
  try {
    text = readFileSync(filePath, "utf8");
  } catch {
    return [];
  }
  const lines = text.split(/\r?\n/);
  const fresh = new Set();
  const add = (s) => {
    for (const l of String(s).split(/\r?\n/)) fresh.add(key(l));
  };
  if (toolInput.new_string !== undefined) add(toolInput.new_string);
  if (Array.isArray(toolInput.edits))
    for (const e of toolInput.edits)
      if (e && e.new_string !== undefined) add(e.new_string);
  if (
    toolInput.content !== undefined ||
    (fresh.size === 0 && input.tool_name === "Write")
  )
    for (const l of freshVersusHead(filePath, lines)) fresh.add(l);
  fresh.delete("");
  const findings = analyze(filePath, lines, fresh);
  return findings.length ? [{ file: filePath, findings }] : [];
}

// A Bash payload names no files, so the ones it changed are taken to be those git sees as modified or untracked with an mtime inside the command's run window.
function checkBashChanges(input, root) {
  const since =
    Date.now() - (Number(input.duration_ms) || 0) - BASH_WINDOW_SLACK_MS;
  const r = spawnSync(
    "git",
    ["status", "--porcelain", "--untracked-files=all", "--no-renames"],
    { cwd: root, encoding: "utf8" }
  );
  if (r.status !== 0) return [];
  const reports = [];
  for (const row of r.stdout.split("\n")) {
    if (row.length < 4 || row[0] === "D" || row[1] === "D") continue;
    let rel = row.slice(3);
    if (rel.startsWith('"')) {
      try {
        rel = JSON.parse(rel);
      } catch {
        continue;
      }
    }
    const filePath = resolve(root, rel);
    if (!eligible(filePath, root)) continue;
    let text;
    try {
      if (statSync(filePath).mtimeMs < since) continue;
      text = readFileSync(filePath, "utf8");
    } catch {
      continue;
    }
    const lines = text.split(/\r?\n/);
    const findings = analyze(filePath, lines, freshVersusHead(filePath, lines));
    if (findings.length) reports.push({ file: filePath, findings });
    if (reports.length >= MAX_BASH_FILES) break;
  }
  return reports;
}

function freshVersusHead(filePath, lines) {
  const r = spawnSync("git", ["show", `HEAD:./${basename(filePath)}`], {
    cwd: dirname(filePath),
    encoding: "utf8",
  });
  const head =
    r.status === 0 ? new Set(r.stdout.split(/\r?\n/).map(key)) : null;
  const fresh = new Set();
  for (const l of lines) {
    const k = key(l);
    if (k && (!head || !head.has(k))) fresh.add(k);
  }
  return fresh;
}

function analyze(filePath, lines, fresh) {
  if (fresh.size === 0) return [];
  const all =
    kindOf(filePath) === "markdown" ? checkMarkdown(lines) : checkCode(lines);
  return all
    .filter((f) =>
      (f.lines ?? [f.line]).some((n) => fresh.has(key(lines[n - 1] ?? "")))
    )
    .sort((a, b) => a.line - b.line);
}

function checkAscii(out, n, text) {
  const m = /[\u0080-\u{10FFFF}]/u.exec(text);
  if (!m) return;
  const cp = m[0].codePointAt(0).toString(16).toUpperCase().padStart(4, "0");
  out.push({
    line: n,
    rule: "fmt",
    msg: `non-ASCII character "${m[0]}" (U+${cp}); write plain ASCII`,
  });
}

function classifyMd(line, prev) {
  if (line === "") return "break";
  if (/^\s{0,3}#{1,6}(\s|$)/.test(line)) return "break";
  if (
    /^\s{0,3}(=+|-{3,}|\*{3,}|_{3,})\s*$/.test(line) ||
    /^\s*([-*_]\s*){3,}$/.test(line)
  )
    return "break";
  if (/^\s*(\||<|\[[^\]]+\]:\s)/.test(line)) return "break";
  if (/^\s*>/.test(line)) return /^\s*>\s*$/.test(line) ? "break" : "quote";
  if (/^\s*([-*+]|\d+[.)])(\s+|$)/.test(line)) return "item";
  if (/^( {4,}|\t)/.test(line) && prev === "break") return "break";
  return "prose";
}

function checkMarkdown(lines) {
  const out = [];
  let fence = null;
  let front = false;
  let prev = "break";
  let flagged = false;
  let ascii = 0;
  lines.forEach((raw, i) => {
    const n = i + 1;
    const line = key(raw);
    if (i === 0 && line === "---") {
      front = true;
      return;
    }
    if (front) {
      if (line === "---") front = false;
      return;
    }
    const fenceM = /^\s{0,3}(`{3,}|~{3,})/.exec(line);
    if (fenceM) {
      if (!fence) fence = fenceM[1][0];
      else if (fenceM[1][0] === fence) fence = null;
      prev = "break";
      flagged = false;
      return;
    }
    if (fence) return;
    const kind = classifyMd(line, prev);
    if (kind !== "break" && ascii < MAX_ASCII) {
      const before = out.length;
      checkAscii(out, n, line);
      if (out.length > before) ascii++;
    }
    // A deliberate hard break (two trailing spaces or a backslash) on the line before is a line break the author asked for.
    const continues = i === 0 || !/( {2,}|\\)$/.test(lines[i - 1]);
    const wrapped =
      (kind === "prose" &&
        (prev === "prose" || prev === "item") &&
        continues) ||
      (kind === "quote" && prev === "quote" && continues);
    if (wrapped) {
      if (!flagged)
        out.push({
          line: n,
          rule: 11,
          msg: "hard-wrapped paragraph; write it on one line",
        });
      flagged = true;
    } else {
      flagged = false;
    }
    prev = kind;
  });
  return out;
}

function checkCode(lines) {
  const out = [];
  let i = 0;
  while (i < lines.length) {
    const t = lines[i].trim();
    if (/^\{?\/\*/.test(t)) i = checkBlock(lines, i, out);
    else if (/^\/\//.test(t) && !/^\/\/\//.test(t))
      i = checkLineRun(lines, i, out);
    else i++;
  }
  return out;
}

function checkLineRun(lines, start, out) {
  const indent = /^\s*/.exec(lines[start])[0];
  const run = [];
  let j = start;
  while (j < lines.length) {
    const t = lines[j].trim();
    if (
      !/^\/\//.test(t) ||
      /^\/\/\//.test(t) ||
      /^\s*/.exec(lines[j])[0] !== indent
    )
      break;
    if (DIRECTIVE.test(t)) {
      if (run.length > 0) break;
      j++;
      continue;
    }
    run.push({ n: j + 1, text: t.replace(/^\/\/\s?/, "") });
    j++;
  }
  if (run.length === 0) return Math.max(j, start + 1);
  if (run.some((r) => CODE_LIKE.test(r.text))) return j;
  for (const r of run) checkAscii(out, r.n, r.text);
  if (run.length >= 3)
    out.push({
      line: run[0].n,
      lines: run.map((r) => r.n),
      rule: 10,
      msg: `comment runs ${run.length} lines; one line, two at most, and say why rather than what`,
    });
  // A line that does not end a sentence and is followed by another comment line is a hard wrap.
  const k = run.findIndex(
    (r, idx) => idx < run.length - 1 && !/[.!?:]["')\]]*$/.test(r.text)
  );
  if (k !== -1)
    out.push({
      line: run[k + 1].n,
      lines: [run[k].n, run[k + 1].n],
      rule: 11,
      msg: "sentence wrapped across comment lines; write it on one line",
    });
  return j;
}

function checkBlock(lines, start, out) {
  let end = start;
  while (end < lines.length && !lines[end].includes("*/")) end++;
  if (end >= lines.length) return start + 1;
  let prev = "break";
  let flagged = false;
  let inExample = false;
  let fence = false;
  for (let i = start; i <= end; i++) {
    const n = i + 1;
    let b = lines[i].trim();
    if (i === start) b = b.replace(/^\{?\/\*\*?\s?/, "");
    if (i === end) b = b.replace(/\s*\*\/\}?\s*$/, "");
    if (i !== start) b = b.replace(/^\*\s?/, "");
    b = key(b);
    if (/^```/.test(b)) {
      fence = !fence;
      prev = "break";
      flagged = false;
      continue;
    }
    if (fence) continue;
    let kind;
    if (b === "") kind = "break";
    else if (/^@\w+/.test(b)) {
      kind = "tag";
      inExample = /^@example\b/.test(b);
    } else if (inExample) continue;
    else if (/^([-*+]|\d+[.)])(\s+|$)/.test(b)) kind = "item";
    else if (/^(\||#{1,6}\s)/.test(b)) kind = "break";
    else kind = "prose";
    if (kind !== "break") checkAscii(out, n, b);
    if (
      kind === "prose" &&
      (prev === "prose" || prev === "tag" || prev === "item")
    ) {
      if (!flagged)
        out.push({
          line: n,
          rule: 11,
          msg: "hard-wrapped comment paragraph; write it on one line",
        });
      flagged = true;
    } else if (kind !== "prose") {
      flagged = false;
    }
    prev = kind;
  }
  return end + 1;
}

try {
  main();
} catch {
  // A broken checker must never break the edit it follows.
}
