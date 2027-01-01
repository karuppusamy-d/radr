import { execFile } from "node:child_process";
import { once } from "node:events";
import { readFileSync } from "node:fs";
import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import { basename, join } from "node:path";
import { promisify } from "node:util";
import { convertV4MiniflareOptions, Miniflare } from "miniflare";
import { expect, it, vi } from "vitest";
import { createWorkerHandler } from "../src/worker.js";
import config from "../wrangler.staging.json";
import { createTestEnv, MemoryLogger, StubAttestationVerifier, StubPlayBillingVerifier } from "./helpers.js";
import { nodeReferenceS3v4Signature } from "./reference.js";

const { R2_BUCKET_NAME: bucketName, R2_PREFIX: prefix } = config.vars;

function failRequest(res: ServerResponse) {
  if (res.headersSent) res.destroy();
  else res.writeHead(500).end();
}

function failGradle(error: unknown): never {
  if (error instanceof Error && "stdout" in error && typeof error.stdout === "string") {
    console.error(error.stdout.slice(-2000));
  }
  throw error;
}

it("preserves a Gradle spawn failure without stdout", () => {
  const cause = new Error("spawn failed");
  expect(() => failGradle(cause)).toThrow(cause);
});

it("closes a partial response without writing a second status", () => {
  const response = { headersSent: true, destroy: vi.fn(), writeHead: vi.fn().mockReturnThis(), end: vi.fn() };
  failRequest(response as unknown as ServerResponse);
  expect(response.writeHead).not.toHaveBeenCalled();
  expect(response.destroy).toHaveBeenCalledOnce();
});

it("keeps the staging signer and binding on the same isolated bucket", () => {
  expect(config.name).toBe("staging");
  expect(config.workers_dev).toBe(false);
  expect(config.preview_urls).toBe(false);
  expect(config).not.toHaveProperty("routes");
  expect(config).not.toHaveProperty("route");
  expect(bucketName).toBe("ridehud-packs-staging");
  expect(prefix).toBe("staging");
  expect(config.r2_buckets).toEqual([{ binding: "REGION_BUCKET", bucket_name: bucketName }]);
  expect(config.kv_namespaces).toEqual([{ binding: "ENTITLEMENT_KV", id: "REPLACE_WITH_STAGING_KV_ID" }]);
  expect(config.durable_objects.bindings).toEqual([
    { name: "SUBJECT_QUOTA", class_name: "SubjectQuota" },
    { name: "RIDE_ROOM", class_name: "RideRoom" },
  ]);
  expect(config.migrations).toEqual([
    { tag: "v1", new_sqlite_classes: ["SubjectQuota"] },
    { tag: "v2", new_sqlite_classes: ["RideRoom"] },
  ]);
  expect(config.vars.RIDES_ENABLED).toBe("false");
  expect(config.vars.ENABLE_STADIA_TRAFFIC).toBe("false");
  expect(config.vars.R2_CATALOG_KEY).toBe("catalog/v1/catalog.json");
  expect(config.vars.R2_QUARTERLY_CATALOG_KEY).toBe("catalog/v1/quarterly.json");
  expect(config.vars.R2_PRESIGN_TTL_SECONDS).toBe("900");
});

const dir = process.env.RIDEHUD_STAGING_DIR;
it.skipIf(!dir)("installs two builder snapshots via signed local R2 downloads", async () => {
  // The wrapper can attempt a download even when the requested task runs offline.
  const gradle = process.env.RIDEHUD_STAGING_GRADLE;
  if (!gradle) throw new Error("Run the staging smoke script to select cached Gradle");
  const mf = new Miniflare(convertV4MiniflareOptions({
    script: "addEventListener('fetch', e => e.respondWith(new Response(null, {status:403})))",
    r2Buckets: ["REGION_BUCKET"],
  }));
  const server = createServer();
  try {
    const bucket = await mf.getR2Bucket("REGION_BUCKET");
    const publish = async (index: number) => {
      const root = join(dir!, String(index));
      const keys: string[] = JSON.parse(readFileSync(join(root, "keys.json"), "utf8"));
      for (const key of keys) {
        const file = basename(key);
        const path = file === "catalog.json" ? file : "pack/" + (file === "latest.json" ? "manifest.json" : file);
        await bucket.put(key, readFileSync(join(root, path)));
      }
    };
    await publish(0);
    let time = Date.parse("2026-12-10T00:00:00Z");
    const now = () => time;
    const { env } = createTestEnv(now, { ...config.vars, REGION_BUCKET: bucket as unknown as R2Bucket });
    const attestationVerifier = new StubAttestationVerifier();
    attestationVerifier.allowToken("fixture", "local-rider");
    const worker = createWorkerHandler({
      now, attestationVerifier, playBillingVerifier: new StubPlayBillingVerifier(),
      logger: new MemoryLogger(), fetcher: async () => { throw new Error("No upstream allowed"); },
    });
    const origin = "https://proxy.invalid";
    const catalog = "/v1/regions/catalog";
    expect((await worker.fetch(new Request(origin + catalog), env)).status).toBe(401);
    const requests: string[] = [];
    let expired = 0;
    let corruptNextSearch = true;
    const storage = async (req: IncomingMessage, res: ServerResponse) => {
      const host = env.R2_ACCOUNT_ID + ".r2.cloudflarestorage.com";
      const url = new URL("https://" + host + req.url);
      const date = url.searchParams.get("X-Amz-Date") ?? "";
      const ttl = Number(config.vars.R2_PRESIGN_TTL_SECONDS);
      const sig = nodeReferenceS3v4Signature({
        host, canonicalUri: url.pathname, accessKeyId: env.R2_ACCESS_KEY_ID,
        secretAccessKey: env.R2_SECRET_ACCESS_KEY, region: "auto",
        amzDate: date, dateStamp: date.slice(0, 8), expiresInSeconds: ttl,
      });
      const issued = Date.parse(date.replace(/^(....)(..)(..)T(..)(..)(..)Z$/, "$1-$2-$3T$4:$5:$6Z"));
      const query = url.searchParams;
      const scope = env.R2_ACCESS_KEY_ID + "/" + date.slice(0, 8) + "/auto/s3/aws4_request";
      if (time >= issued + ttl * 1000) expired++;
      if (req.method !== "GET" || !url.pathname.startsWith("/" + bucketName + "/" + prefix + "/packs/") ||
          !Number.isFinite(issued) || time < issued || time >= issued + ttl * 1000 ||
          query.size !== 6 || query.get("X-Amz-Signature") !== sig || query.get("X-Amz-SignedHeaders") !== "host" ||
          query.get("X-Amz-Algorithm") !== "AWS4-HMAC-SHA256" || query.get("X-Amz-Expires") !== String(ttl) ||
          query.get("X-Amz-Credential") !== scope) {
        res.writeHead(403).end();
        return;
      }
      const key = url.pathname.slice(bucketName.length + 2);
      const offset = Number(req.headers.range?.match(/^bytes=(\d+)-$/)?.[1] ?? 0);
      const object = await bucket.get(key, { range: { offset } });
      if (!object) throw new Error("Missing fixture artifact");
      requests.push(basename(key) + ":" + offset);
      if (offset) res.setHeader("Content-Range", "bytes " + offset + "-" + (object.size - 1) + "/" + object.size);
      // A slow resumed map outlives the other URLs in the same grant.
      if (offset && key.endsWith("/map.pmtiles")) time += ttl * 1000;
      const bytes = Buffer.from(await object.arrayBuffer());
      if (corruptNextSearch && key.endsWith("/20270201T000000Z/places.sqlite.zst")) {
        bytes[0] = bytes[0]! ^ 1;
        corruptNextSearch = false;
      }
      res.writeHead(offset ? 206 : 200).end(bytes);
    };

    const serve = async (req: IncomingMessage, res: ServerResponse) => {
      if (!req.url?.startsWith("/v1/regions/")) return storage(req, res);
      if (req.headers["x-fixture"] === "publish") await publish(1);
      if (req.headers["x-fixture"] === "eligible") time = Date.parse("2027-03-01T00:00:00Z");
      const chunks = [];
      for await (const chunk of req) chunks.push(chunk);
      const headers = new Headers({ "Content-Type": "application/json" });
      if (req.headers["x-firebase-appcheck"] === "fixture") headers.set("X-Firebase-AppCheck", "fixture");
      const response = await worker.fetch(new Request(origin + req.url, {
        method: req.method, headers, body: chunks.length ? Buffer.concat(chunks).toString() : undefined,
      }), env);
      const body = await response.text();
      if (req.url === catalog && body.includes("manifest_key")) throw new Error("Private catalog path");
      res.writeHead(response.status).end(body);
    };
    server.on("request", (req, res) => {
      void serve(req, res).catch((error: unknown) => {
        console.error(error);
        failRequest(res);
      });
    });
    server.listen(0, "127.0.0.1");
    await once(server, "listening");
    const address = server.address();
    if (!address || typeof address === "string") throw new Error("No loopback port");
    const port = String(address.port);
    const unsigned = "http://127.0.0.1:" + port + "/" + bucketName + "/" + prefix + "/packs/in-fixture/latest.json";
    expect((await fetch(unsigned)).status).toBe(403);
    const args = ["--offline", "--max-workers=2", ":app:testFossDebugUnitTest", "--rerun",
      "--tests", "*RegionStagingSmokeTest"];
    try {
      await promisify(execFile)(gradle, args, {
        cwd: "../..", env: { ...process.env, RIDEHUD_STAGING_PORT: port }, timeout: 240_000,
      });
    } catch (error) {
      failGradle(error);
    }
    expect(expired).toBe(1);
    expect(requests).toEqual([
      "map.pmtiles:0", "map.pmtiles:128", "valhalla_tiles.tar.zst:0", "places.sqlite.zst:0",
      "map.pmtiles:0", "valhalla_tiles.tar.zst:128", "places.sqlite.zst:0", "places.sqlite.zst:0",
    ]);
  } finally {
    server.close();
    server.closeAllConnections();
    await mf.dispose();
  }
}, 260_000);
