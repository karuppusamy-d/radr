import { spawnSync } from "node:child_process";
import { chmodSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { afterEach, beforeEach, expect, it } from "vitest";

const script = "tools/region-builder/infra/staging/smoke.sh";
const dist = "gradle-9.9.4-bin";
const cache = "wrapper/dists/" + dist + "/cz5288b31tb0e8cpplasp7z5l";
const executable = cache + "/gradle-9.9.4/bin/gradle";
const marker = dist + ".zip.ok";
let root: string;

function file(path: string, contents = "") {
  const target = join(root, path);
  mkdirSync(dirname(target), { recursive: true });
  writeFileSync(target, contents, { mode: 0o755 });
}

beforeEach(() => {
  root = mkdtempSync(join(tmpdir(), "staging preflight "));
  file(script, readFileSync("../../" + script, "utf8"));
  file("gradle/wrapper/gradle-wrapper.properties",
    "distributionUrl=https\\://services.gradle.org/distributions/" + dist + ".zip\n");
  file(cache + "/" + marker);
  file(executable, "#!/bin/sh\nexit 1\n");
  file("sdk/platforms/placeholder");
  file("backend/worker/node_modules/.bin/wrangler", "#!/bin/sh\nexit 0\n");
  file("bin/npm", "#!/bin/sh\nexit 0\n");
  file("bin/java", "#!/bin/sh\nexit 1\n");
  file("bin/docker", `#!/bin/sh
if [ "$1 $2" = "context inspect" ]; then
  case "$*" in
    *remote*) echo ssh://builder.invalid ;;
    *broken*) echo unix:///stale.sock; exit 1 ;;
    *) echo unix:///local.sock ;;
  esac
else
  echo "daemon access $*"
fi
`);
});

afterEach(() => rmSync(root, { recursive: true, force: true }));

function preflight(context = "", host = "unix:///local.sock") {
  const result = spawnSync("bash", [join(root, script), "--preflight"], {
    encoding: "utf8",
    env: {
      HOME: root, PATH: join(root, "bin") + ":" + process.env.PATH, ANDROID_HOME: join(root, "sdk"),
      GRADLE_USER_HOME: root, DOCKER_CONTEXT: context, DOCKER_HOST: host,
    },
  });
  if (result.error) throw result.error;
  return result;
}

it.each(["remote", "broken"])("rejects a %s Docker context despite a local DOCKER_HOST", (context) => {
  const result = preflight(context);
  expect(result.stdout).not.toContain("daemon access");
  expect(result.status).not.toBe(0);
  expect(result.stderr).toContain("Docker");
});

it("rejects a remote DOCKER_HOST without a context", () => {
  const result = preflight("", "tcp://builder.invalid:2375");
  expect(result.stdout).not.toContain("daemon access");
  expect(result.status).not.toBe(0);
  expect(result.stderr).toContain("Docker");
});

it("rejects a cache marker for a different distribution URL", () => {
  file("gradle/wrapper/gradle-wrapper.properties", "distributionUrl=https://mirror.invalid/" + dist + ".zip\n");
  const result = preflight();
  expect(result.stdout).not.toContain("daemon access");
  expect(result.status).not.toBe(0);
  expect(result.stderr).toContain("Gradle");
});

it("rejects a completed cache without an executable Gradle launcher", () => {
  chmodSync(join(root, executable), 0o644);
  const result = preflight();
  expect(result.stdout).not.toContain("daemon access");
  expect(result.status).not.toBe(0);
  expect(result.stderr).toContain("Gradle");
});

it("accepts a local context and the exact cached distribution", () => {
  const result = preflight("local");
  expect(result.status, result.stderr).toBe(0);
  expect(result.stdout).toContain("daemon access image inspect");
});
