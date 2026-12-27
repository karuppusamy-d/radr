import { describe, expect, it } from "vitest";
import { claimRegion } from "../src/quota.js";
import { sha256Hex } from "../src/crypto.js";
import type { Env, RideHudTier } from "../src/types.js";
import { createWorkerHandler } from "../src/worker.js";
import {
  BUILD_DATE, createTestEnv, LATEST, MemoryLogger, publish, QUARTERLY,
  StubAttestationVerifier, StubPlayBillingVerifier,
} from "./helpers.js";

const tn = "in-tamil-nadu";
const build = "20261201T000000Z";
const directory = `packs/${tn}/${build}/`;
const next = "2027-02-01T00:00:00Z";

function setup(tier: RideHudTier = "FREE", overrides?: Partial<Env>) {
  let time = Date.parse(BUILD_DATE) + 10 * 86_400_000;
  const now = () => time;
  const { env, bucket } = createTestEnv(now, overrides);
  const attestationVerifier = new StubAttestationVerifier();
  const playBillingVerifier = new StubPlayBillingVerifier();
  attestationVerifier.allowToken("token", "rider");
  const headers = new Headers({ "X-Firebase-AppCheck": "token", "Content-Type": "application/json" });
  if (tier !== "FREE") {
    playBillingVerifier.allowReceipt("receipt", { valid: true, tier });
    headers.set("X-Play-Purchase-Token", "receipt");
  }
  const worker = createWorkerHandler({ now, attestationVerifier, playBillingVerifier, logger: new MemoryLogger() });
  const request = (path: string, method = "GET", body?: unknown) => worker.fetch(
    new Request(`https://proxy.ridehud.test/v1/regions/${path}`, { method, headers, body: JSON.stringify(body) }), env
  );
  return {
    bucket, request,
    setTime: (ms: number) => { time = ms; },
    catalog: () => request("catalog"),
    manifest: (id = tn) => request(`${id}/manifest`),
    grant: (body?: unknown, id = tn) => request(`${id}/download-urls`, "POST", body),
  };
}

describe("M2 packs and M4 download contract", () => {
  it("returns public snake_case metadata and verbatim manifests without claiming a slot", async () => {
    const { bucket, catalog, manifest } = setup();
    const response = await manifest();
    expect(response.status).toBe(200);
    expect(response.headers.get("X-RideHud-Tier")).toBe("FREE");
    expect(response.headers.get("X-RideHud-Update-Cadence")).toBe("quarterly");
    const raw = await response.text();
    expect(raw).toBe(await (await bucket.get(directory + "manifest.json"))!.text());
    const index = await catalog();
    expect(index.headers.get("X-RideHud-Tier")).toBe("FREE");
    expect(index.headers.get("X-RideHud-Update-Cadence")).toBe("quarterly");
    const body = await index.text();
    expect(body + raw).not.toMatch(/manifest_key|objectKey|packs\/|ridehud-packs/);
    const published = publish(bucket);
    expect(JSON.parse(body)).toEqual({
      schema_version: 1, generated_at: BUILD_DATE, tier: "FREE", update_cadence: "quarterly",
      quota: {
        unlimited: false, max_regions: 2, used_regions: 0, remaining_regions: 2,
        claimed_region_ids: [], update_cadence: "quarterly",
      },
      regions: published.regions.map(({ manifest_key, ...region }) =>
        ({ ...region, claimed: false, available_on_tier: true })),
    });
  });

  it("blocks monthly requests and a third distinct Free region but allows repeats", async () => {
    const { grant, catalog } = setup();
    const denied = await grant({ channel: "monthly" });
    expect(denied.status).toBe(403);
    expect(await denied.json()).toMatchObject({ error: { code: "PRO_REQUIRED_FOR_MONTHLY_UPDATES" } });
    const first = await grant();
    expect(first.status).toBe(200);
    expect(await first.json()).toMatchObject({
      region_id: tn, build_id: build, build_date: BUILD_DATE, tier: "FREE", channel: "quarterly",
      expires_in_seconds: 900, expires_at: "2026-12-11T00:15:00.000Z",
      quota: { used_regions: 1, remaining_regions: 1, claimed_region_ids: [tn] },
      files: [
        { filename: "map.pmtiles", role: "map", compression: "none" },
        { filename: "valhalla_tiles.tar.zst", role: "routing", uncompressed_sha256: "c".repeat(64) },
        { filename: "places.sqlite.zst", role: "search", compression: "zstd" },
      ],
    });
    expect((await grant({}, "in-karnataka")).status).toBe(200);
    expect((await grant({ channel: "quarterly" })).status).toBe(200);
    const third = await grant({}, "in-kerala");
    expect(third.status).toBe(403);
    expect(await third.json()).toMatchObject({ error: { code: "REGION_QUOTA_EXCEEDED" } });
    expect(await (await catalog()).json()).toMatchObject({
      quota: { used_regions: 2, remaining_regions: 0, claimed_region_ids: ["in-karnataka", tn] },
      regions: [{ claimed: true }, { claimed: false, available_on_tier: false }, { claimed: true }],
    });
  });

  it("reserves the last slot atomically when claims arrive together", async () => {
    const { env, bucket } = createTestEnv(Date.now);
    const ctx = {
      tier: "FREE", subjectHash: "hashed", subjectId: "rider",
      attestationProvider: "firebase_app_check", entitlementCached: false,
    } as const;
    const { regions } = publish(bucket);
    await claimRegion(ctx, env, regions[0]!);
    const results = await Promise.allSettled(regions.slice(1).map((region) => claimRegion(ctx, env, region)));
    expect(results.filter((result) => result.status === "fulfilled")).toHaveLength(1);
  });

  it("limits simultaneous grants to two distinct regions", async () => {
    const { grant, catalog } = setup();
    const responses = await Promise.all([tn, "in-kerala", "in-karnataka"].map((id) => grant({}, id)));
    expect(responses.map((response) => response.status).sort()).toEqual([200, 200, 403]);
    expect(await (await catalog()).json()).toMatchObject({ quota: { used_regions: 2 } });
  });

  it("pins all three endpoints until exactly 90 days after build time, then pins the next grant", async () => {
    const { bucket, grant, manifest, catalog, setTime } = setup();
    expect((await grant()).status).toBe(200);
    publish(bucket, next);
    const boundary = Date.parse(BUILD_DATE) + 90 * 86_400_000;
    setTime(boundary - 1);
    expect(await (await catalog()).json()).toMatchObject({ regions: [{}, {}, { build_id: build, osm_timestamp: BUILD_DATE }] });
    expect(await (await manifest()).json()).toMatchObject({ build_id: build });
    expect(await (await grant({ files: ["map.pmtiles"] })).json()).toMatchObject({
      build_id: build, files: [{ url: expect.stringContaining(directory + "map.pmtiles?") }],
    });
    setTime(boundary);
    expect(await (await manifest()).json()).toMatchObject({ build_date: next });
    expect(await (await grant()).json()).toMatchObject({ build_date: next, quota: { used_regions: 1 } });
    publish(bucket, "2027-03-01T00:00:00Z");
    expect(await (await grant()).json()).toMatchObject({ build_date: next });
  });

  it("uses a published quarterly catalog and signs only selected filenames under the publisher prefix", async () => {
    const { bucket, grant, manifest, catalog } = setup("FREE", { R2_PREFIX: "/preview/in/" });
    publish(bucket, BUILD_DATE, LATEST, "preview/in/");
    const older = "2026-10-01T00:00:00Z";
    publish(bucket, older, QUARTERLY, "preview/in/");
    expect(await (await catalog()).json()).toMatchObject({ generated_at: older });
    expect(await (await manifest()).json()).toMatchObject({ build_date: older });
    const response = await grant({ files: ["places.sqlite.zst", "map.pmtiles"] });
    const data = await response.json<{ files: { filename: string; url: string }[] }>();
    expect(data.files.map((f) => f.filename)).toEqual(["places.sqlite.zst", "map.pmtiles"]);
    for (const file of data.files) {
      const url = new URL(file.url);
      expect(url.pathname).toBe(`/ridehud-packs/preview/in/packs/${tn}/20261001T000000Z/${file.filename}`);
      expect(url.searchParams.get("X-Amz-Signature")).toMatch(/^[0-9a-f]{64}$/);
      expect(Object.keys(file)).not.toContain("content");
      expect(Object.keys(file)).not.toContain("manifest_key");
    }
  });

  it("resolves role aliases and hashes the exact manifest bytes", async () => {
    const { grant, manifest } = setup();
    const raw = await (await manifest()).text();
    const response = await grant({ artifacts: ["valhalla", "places", "pmtiles", "manifest"] });
    expect(await response.json()).toMatchObject({ files: [
      { filename: "valhalla_tiles.tar.zst", role: "routing" },
      { filename: "places.sqlite.zst", role: "search" },
      { filename: "map.pmtiles", role: "map", sha256: "a".repeat(64), compressed_bytes: 210_000_000 },
      { filename: "manifest.json", role: "manifest", sha256: await sha256Hex(raw), compressed_bytes: raw.length },
    ] });
  });

  it.each(["PRO_LIFETIME", "PRO_SUBSCRIPTION"] as const)("always serves latest monthly packs for %s", async (tier) => {
    const { bucket, grant, manifest, catalog } = setup(tier);
    publish(bucket, "2026-10-01T00:00:00Z", QUARTERLY);
    expect(await (await catalog()).json()).toMatchObject({ tier, update_cadence: "monthly", generated_at: BUILD_DATE });
    expect(await (await manifest()).json()).toMatchObject({ build_id: build });
    for (const id of [tn, "in-karnataka", "in-kerala"]) {
      const response = await grant({ channel: "quarterly" }, id);
      expect(response.headers.get("X-RideHud-Update-Cadence")).toBe("monthly");
      expect(await response.json()).toMatchObject({
        region_id: id, tier, channel: "monthly", build_id: build, quota: { unlimited: true, max_regions: null },
      });
    }
  });

  it("rejects malformed paths and selectors without burning quota", async () => {
    const { grant, request, manifest, catalog } = setup();
    for (const id of ["in_ka", "in--tn", "%", "in-tn%2Fignored"]) {
      expect((await manifest(id)).status).toBe(400);
    }
    expect((await request(`${tn}/manifest`, "POST")).status).toBe(405);
    expect((await manifest("in-unknown")).status).toBe(404);
    for (const payload of [
      { files: ["map.pmtiles"], artifacts: ["pmtiles"] }, { files: [] }, { files: ["../secrets"] },
      { files: ["other.pmtiles"] }, { artifacts: ["other"] }, { build_id: "other" }, { channel: "weekly" },
    ]) expect((await grant(payload)).status).toBe(400);
    expect(await (await catalog()).json()).toMatchObject({ quota: { used_regions: 0 } });
  });

  it("fails closed on bad quarterly data, mismatched keys, pro-only regions and malformed manifests", async () => {
    const { bucket, catalog, manifest, grant } = setup();
    bucket.seedJson(QUARTERLY, { schema_version: 2 });
    expect((await catalog()).status).toBe(502);
    const index = publish(bucket, BUILD_DATE, QUARTERLY);
    index.regions[2]!.manifest_key = index.regions[1]!.manifest_key;
    bucket.seedJson(QUARTERLY, index);
    expect((await grant()).status).toBe(502);
    index.regions[2]!.manifest_key = directory + "manifest.json";
    index.regions[2]!.tier = "pro";
    bucket.seedJson(QUARTERLY, index);
    expect((await grant()).status).toBe(403);
    expect((await manifest()).status).toBe(403);
    publish(bucket, BUILD_DATE, QUARTERLY);
    const key = directory + "manifest.json";
    const original = JSON.parse(await (await bucket.get(key))!.text());
    for (const invalid of [
      { ...original, region_id: "in-kerala" }, { ...original, builder: { objectKey: "hidden" } },
      { ...original, files: original.files.slice(1) },
      { ...original, files: original.files.map((file: object) => ({ ...file, uncompressed_sha256: undefined })) },
    ]) {
      bucket.seedJson(key, invalid);
      expect((await grant()).status).toBe(502);
      expect((await manifest()).status).toBe(502);
    }
  });
});
