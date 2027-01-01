import { describe, expect, it } from "vitest";
import { createWorkerHandler } from "../src/worker.js";
import { createTestEnv, MemoryLogger, StubAttestationVerifier } from "./helpers.js";

const now = () => Date.UTC(2026, 11, 20);
const PALACE = { properties: { gid: "openstreetmap:poi:way/656323590", name: "Mysore Palace" } };
const ADDRESS = { geometry: { coordinates: [80.27, 13.07] }, properties: { name: "12 Anna Salai" } };

function setup(reply: (url: URL) => Response) {
  const { env } = createTestEnv(now);
  const attestationVerifier = new StubAttestationVerifier();
  attestationVerifier.allowToken("test", "rider");
  const upstream: URL[] = [];
  const fetcher: typeof fetch = async (input) => {
    const url = new URL(String(input));
    upstream.push(url);
    return reply(url);
  };
  const worker = createWorkerHandler({ now, fetcher, attestationVerifier, logger: new MemoryLogger() });
  const get = (path: string, method = "GET") =>
    worker.fetch(new Request("https://proxy.ridehud.test/v1/" + path, { method, headers: { "X-Firebase-AppCheck": "test" } }), env);
  return { get, upstream };
}

const features = (...items: unknown[]) => Response.json({ features: items });

describe("GET /v1/search", () => {
  it("returns autocomplete matches without a second request", async () => {
    const { get, upstream } = setup(() => features(PALACE));
    const res = await get("search?text=Mysore+Palace&mode=autocomplete&focus.point.lat=13.05&focus.point.lon=80.28");
    expect(await res.json()).toEqual({ features: [PALACE] });
    expect(res.headers.get("X-RideHud-Search-Mode")).toBe("autocomplete");
    expect(upstream.map((u) => u.pathname)).toEqual(["/geocoding/v2/autocomplete"]);
    expect(Object.fromEntries(upstream[0]!.searchParams)).toEqual({
      text: "Mysore Palace", size: "6", "focus.point.lat": "13.05", "focus.point.lon": "80.28", lang: "en",
    });
  });

  it("repeats an empty autocomplete as a full search for one trial request", async () => {
    const { get, upstream } = setup((url) => (url.pathname.endsWith("/autocomplete") ? features() : features(ADDRESS)));
    const res = await get("search?text=12+Anna+Salai&mode=autocomplete");
    expect(await res.json()).toEqual({ features: [ADDRESS] });
    expect(res.headers.get("X-RideHud-Search-Mode")).toBe("search");
    expect(res.headers.get("X-RideHud-Quota-Remaining")).toBe("14");
    expect(upstream.map((u) => u.pathname)).toEqual(["/geocoding/v2/autocomplete", "/geocoding/v2/search"]);
  });

  it("refunds the trial request once when the repeated search fails", async () => {
    let down = true;
    const { get } = setup((url) => {
      if (url.pathname.endsWith("/autocomplete")) return features();
      return down ? new Response(null, { status: 503 }) : features(ADDRESS);
    });
    expect((await get("search?text=12+Anna+Salai&mode=autocomplete")).status).toBe(502);
    down = false;
    const res = await get("search?text=12+Anna+Salai&mode=autocomplete");
    expect(res.headers.get("X-RideHud-Quota-Remaining")).toBe("14");
  });

  it("forwards a valid language and rejects others", async () => {
    const { get, upstream } = setup(() => features(PALACE));
    expect((await get("search?text=Mysore&lang=kn-IN")).status).toBe(200);
    expect(upstream[0]!.searchParams.get("lang")).toBe("kn-IN");
    expect((await get("search?text=Mysore&lang=x%26y")).status).toBe(400);
    expect(upstream).toHaveLength(1);
  });
});

describe("GET /v1/place", () => {
  it("looks up one place and uses one trial request", async () => {
    const located = { ...PALACE, geometry: { coordinates: [76.6554, 12.3052] } };
    const { get, upstream } = setup(() => features(located));
    const res = await get("place?id=" + encodeURIComponent(PALACE.properties.gid));
    expect(await res.json()).toEqual({ features: [located] });
    expect(res.headers.get("X-RideHud-Quota-Remaining")).toBe("14");
    expect(upstream[0]!.pathname).toBe("/geocoding/v2/place_details");
    expect(Object.fromEntries(upstream[0]!.searchParams)).toEqual({ ids: PALACE.properties.gid, lang: "en" });
  });

  it.each(["", "a:poi:1,a:poi:2", "no-separator", "a:poi:1 2", "a:" + "x".repeat(201)])(
    "rejects %j without calling Stadia", async (id) => {
      const { get, upstream } = setup(() => features());
      const res = await get("place?id=" + encodeURIComponent(id));
      expect(res.status).toBe(400);
      expect(await res.json()).toMatchObject({ error: { code: "INVALID_PLACE_ID" } });
      expect(upstream).toHaveLength(0);
    });

  it("allows only GET", async () => {
    const { get } = setup(() => features());
    expect((await get("place?id=a:poi:1", "POST")).status).toBe(405);
  });
});
