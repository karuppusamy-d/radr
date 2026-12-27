import { describe, expect, it, vi } from "vitest";
import { sha256Hex } from "../src/crypto.js";
import { createWorkerHandler } from "../src/worker.js";
import { createTestEnv, MemoryLogger, StubAttestationVerifier } from "./helpers.js";

const start = Date.UTC(2026, 11, 20);
const origin = "https://proxy.ridehud.test/v1/";
const headers = { "X-Firebase-AppCheck": "test", "Content-Type": "application/json" };

function setup(fetcher: typeof fetch) {
  let time = start;
  const now = () => time;
  const { env, entitlementKv } = createTestEnv(now, { FREE_MONTHLY_TRIAL_QUOTA: "1" });
  const attestationVerifier = new StubAttestationVerifier();
  attestationVerifier.allowToken("test", "rider");
  const worker = createWorkerHandler({ now, fetcher, attestationVerifier, logger: new MemoryLogger() });
  const route = () => worker.fetch(new Request(origin + "route", {
    method: "POST", headers,
    body: JSON.stringify({ costing: "auto", locations: [{ lat: 10, lon: 20 }, { lat: 11, lon: 21 }] }),
  }), env);
  const search = () => worker.fetch(new Request(origin + "search?text=Marina", { headers }), env);
  const catalog = () => worker.fetch(new Request(origin + "regions/catalog", {
    headers: { ...headers, "X-Play-Purchase-Token": "receipt" },
  }), env);
  return { env, entitlementKv, route, search, catalog, advance: (ms: number) => { time += ms; } };
}

describe("Stadia trial reservations", () => {
  it.each(["route", "search"] as const)("refunds %s when a successful response breaks mid-body", async (path) => {
    const fetcher = vi.fn<typeof fetch>().mockResolvedValueOnce(new Response(new ReadableStream({
      start(controller) { controller.error(new Error("disconnected")); },
    }))).mockResolvedValueOnce(Response.json({}));
    const api = setup(fetcher);
    expect((await api[path]()).status).toBe(502);
    expect((await api.search()).status).toBe(200);
  });

  for (const path of ["route", "search"] as const) {
    it.each([401, 403, 429])(`refunds ${path} and maps upstream %i to 502`, async (status) => {
      const api = setup(vi.fn<typeof fetch>()
        .mockResolvedValueOnce(new Response(null, { status }))
        .mockResolvedValueOnce(Response.json({})));
      const result = await api[path]();
      expect(result.status).toBe(502);
      expect(await result.json()).toMatchObject({
        error: { code: path === "route" ? "UPSTREAM_ROUTING_ERROR" : "UPSTREAM_SEARCH_ERROR" },
      });
      expect((await api.search()).status).toBe(200);
    });

    it.each([400, 422])(`charges ${path} and preserves upstream %i`, async (status) => {
      const api = setup(async () => new Response("invalid request", { status }));
      const result = await api[path]();
      expect(result.status).toBe(status);
      expect(await result.text()).toBe("invalid request");
      expect((await api.search()).status).toBe(429);
    });
  }

  it("allows just one simultaneous route or search to use the final trial slot", async () => {
    const fetcher = vi.fn<typeof fetch>(async () => Response.json({}));
    const api = setup(fetcher);
    const results = await Promise.all([api.route(), api.search()]);
    expect(results.map((r) => r.status).sort()).toEqual([200, 429]);
    expect(fetcher).toHaveBeenCalledTimes(1);
  });
});

describe("Play subscription lifecycle", async () => {
  async function billing(fetcher: typeof fetch) {
    const api = setup(fetcher);
    const email = "billing@example.invalid";
    api.env.GOOGLE_SERVICE_ACCOUNT_EMAIL = email;
    api.env.GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY = "unused";
    const scopeHash = await sha256Hex(email + ":https://www.googleapis.com/auth/androidpublisher");
    await api.entitlementKv.put("google-oauth:" + scopeHash.slice(0, 16), JSON.stringify({
      accessToken: "cached", expiresAtEpochSec: start / 1000 + 3600,
    }));
    return api;
  }

  const owner = await sha256Hex("rider");
  function purchase(state: string) {
    return Response.json({
      externalAccountIdentifiers: { obfuscatedExternalAccountId: owner },
      acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
      subscriptionState: "SUBSCRIPTION_STATE_" + state,
      lineItems: [{ productId: "ridehud_pro_annual", expiryTime: new Date(start + 10000).toISOString() }],
    });
  }

  it.each(["ACTIVE", "CANCELED"])("honors %s only until paid expiry, even within KV minimum TTL", async (state) => {
    const api = await billing(async () => purchase(state));
    expect((await api.catalog()).headers.get("X-RideHud-Tier")).toBe("PRO_SUBSCRIPTION");
    api.advance(10000);
    expect((await api.catalog()).headers.get("X-RideHud-Tier")).toBe("FREE");
  });

  it("rejects an active subscription without a verified expiry", async () => {
    const api = await billing(async () => Response.json({
      externalAccountIdentifiers: { obfuscatedExternalAccountId: owner },
      acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
      subscriptionState: "SUBSCRIPTION_STATE_ACTIVE", lineItems: [{ productId: "ridehud_pro_annual" }],
    }));
    expect((await api.catalog()).headers.get("X-RideHud-Tier")).toBe("FREE");
  });

  it("does not cache a Play outage as an invalid receipt", async () => {
    const api = await billing(vi.fn<typeof fetch>()
      .mockResolvedValueOnce(new Response(null, { status: 503 }))
      .mockResolvedValueOnce(purchase("ACTIVE")));
    expect((await api.catalog()).status).toBe(503);
    expect((await api.catalog()).headers.get("X-RideHud-Tier")).toBe("PRO_SUBSCRIPTION");
  });
});
