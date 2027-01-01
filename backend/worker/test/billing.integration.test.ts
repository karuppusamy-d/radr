import { describe, expect, it, vi } from "vitest";
import { sha256Hex } from "../src/crypto.js";
import { createWorkerHandler } from "../src/worker.js";
import { createTestEnv, MemoryLogger } from "./helpers.js";

const now = Date.UTC(2026, 11, 20);
const rider = "firebase:project:RiderA";
const owner = "b692542bba8480e0114ab80f837c408b0d6b3e3e6a386c757245a895e290591a";
const expiry = now + 86400000;

const lifetime = {
  obfuscatedExternalAccountId: owner,
  purchaseState: 0,
  acknowledgementState: 0,
};
const subscription = {
  externalAccountIdentifiers: { obfuscatedExternalAccountId: owner },
  subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
  acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
  lineItems: [{ productId: "annual", expiryTime: new Date(expiry).toISOString() }],
};

async function setup(type: "subscription" | "inapp", initial: object) {
  const email = "billing@example.invalid";
  const { env, entitlementKv } = createTestEnv(() => now, {
    GOOGLE_SERVICE_ACCOUNT_EMAIL: email, GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY: "unused",
    PLAY_PRO_SUBSCRIPTION_IDS: "annual,monthly", PLAY_PRO_LIFETIME_IDS: "offline",
  });
  const hash = await sha256Hex(email + ":https://www.googleapis.com/auth/androidpublisher");
  await entitlementKv.put("google-oauth:" + hash.slice(0, 16), JSON.stringify({
    accessToken: "cached", expiresAtEpochSec: now / 1000 + 3600,
  }));
  const state = { purchase: initial, ackStatus: 204, riderVerified: true as boolean | undefined };
  const fetcher = vi.fn<typeof fetch>(async (_url, init) =>
    init?.method === "POST" ? new Response(null, { status: state.ackStatus }) : Response.json(state.purchase)
  );
  const logger = new MemoryLogger();
  const api = createWorkerHandler({
    now: () => now, fetcher, logger,
    attestationVerifier: {
      verify: async (request) => ({
        valid: true, subjectId: request.headers.get("test-subject")!, provider: "play_integrity",
        riderVerified: state.riderVerified,
      }),
    },
  });
  const call = (subject = rider, path = "entitlement", token = "test-receipt") =>
    api.fetch(new Request("https://proxy.ridehud.test/v1/" + path, {
      method: path === "entitlement" ? "POST" : "GET",
      headers: {
        "test-subject": subject, "X-Play-Purchase-Token": token, "X-Play-Purchase-Type": type,
        "X-Play-Product-Id": type === "subscription" ? "annual" : "offline",
      },
    }), env);
  return { state, fetcher, logger, api, call, env };
}

describe("verified rider billing", () => {
  it("bounds failed Publisher work across refresh and uncached routes per rider", async () => {
    const { env, state, call, fetcher } = await setup("inapp", lifetime);
    env.FREE_RATE_LIMIT_PER_MIN = "1";
    state.ackStatus = 503;
    expect((await call()).status).toBe(503);
    expect(fetcher).toHaveBeenCalledTimes(2);
    const blocked = await call(rider, "regions/catalog", "different");
    expect(blocked.status).toBe(429);
    expect(blocked.headers.get("Retry-After")).toBe("60");
    expect((await call()).status).toBe(429);
    expect(fetcher).toHaveBeenCalledTimes(2);
    expect((await call("another-rider")).status).toBe(200);
    expect(fetcher).toHaveBeenCalledTimes(3);
  });

  it("reserves concurrent receipt checks once and leaves cached Pro traffic its tier quota", async () => {
    const { env, call, fetcher } = await setup("inapp", lifetime);
    env.FREE_RATE_LIMIT_PER_MIN = "1";
    env.PRO_RATE_LIMIT_PER_MIN = "2";
    const results = await Promise.all([call(), call()]);
    expect(results.map(r => r.status).sort()).toEqual([200, 429]);
    expect(fetcher).toHaveBeenCalledTimes(2);
    const cached = await call(rider, "regions/catalog");
    expect(cached.status).toBe(200);
    expect(cached.headers.get("X-RateLimit-Remaining")).toBe("0");
    expect((await call(rider, "regions/catalog")).status).toBe(429);
    expect(fetcher).toHaveBeenCalledTimes(2);
  });

  it("does not call Publisher when ordinary requests exhausted both tier limits", async () => {
    const { env, call, fetcher } = await setup("inapp", lifetime);
    env.FREE_RATE_LIMIT_PER_MIN = env.PRO_RATE_LIMIT_PER_MIN = "1";
    expect((await call(rider, "regions/catalog", "")).status).toBe(200);
    expect((await call()).status).toBe(429);
    expect(fetcher).not.toHaveBeenCalled();
  });

  it.each([undefined, false])("rejects legacy nonce matching the rider with flag %s even on cache hit", async (flag) => {
    const { state, call, fetcher } = await setup("inapp", lifetime);
    expect((await call()).status).toBe(200);
    state.riderVerified = flag;
    expect((await call(rider, "regions/catalog")).status).toBe(401);
    expect((await call()).status).toBe(401);
    expect(fetcher).toHaveBeenCalledTimes(2);
  });

  it("confirms identity and configuration before checkout without a Play call", async () => {
    const { env, call, fetcher } = await setup("inapp", lifetime);
    expect(await (await call(rider, "entitlement", "")).json()).toEqual({ subjectHash: owner, tier: "FREE" });
    delete env.PLAY_PRO_LIFETIME_IDS;
    expect((await call(rider, "entitlement", "")).status).toBe(503);
    expect(fetcher).not.toHaveBeenCalled();
  });

  it("gives only the listed testers the subscription, and a receipt still decides", async () => {
    const { env, state, call, fetcher } = await setup("inapp", { ...lifetime, purchaseState: 1 });
    const tier = async (subject: string, token = "") =>
      (await call(subject, "regions/catalog", token)).headers.get("X-RideHud-Tier");
    expect(await tier(rider)).toBe("FREE");
    env.TESTER_SUBJECT_HASHES = `${"0".repeat(64)},${owner}`;
    expect(await tier(rider)).toBe("PRO_SUBSCRIPTION");
    expect(await tier("firebase:project:RiderB")).toBe("FREE");
    expect(fetcher).not.toHaveBeenCalled();
    expect(await tier(rider, "refunded")).toBe("FREE");
    // Without a verified sign-in the ID can be chosen by the caller.
    state.riderVerified = undefined;
    expect(await tier(rider)).toBe("FREE");
  });

  it("tells a rider the plan they have without a purchase, for a day and without any product", async () => {
    const { env, state, api, fetcher } = await setup("inapp", lifetime);
    delete env.PLAY_PRO_LIFETIME_IDS;
    const plan = (subject = rider) => api.fetch(new Request("https://proxy.ridehud.test/v1/entitlement", {
      method: "POST", headers: { "test-subject": subject },
    }), env);
    expect(await (await plan()).json()).toEqual({ subjectHash: owner, tier: "FREE" });
    env.TESTER_SUBJECT_HASHES = owner;
    expect(await (await plan()).json()).toEqual({
      subjectHash: owner, tier: "PRO_SUBSCRIPTION", expiresAtEpochSec: now / 1000 + 86_400,
    });
    expect(await (await plan("firebase:project:RiderB")).json()).toMatchObject({ tier: "FREE" });
    state.riderVerified = undefined;
    expect((await plan()).status).toBe(401);
    expect(fetcher).not.toHaveBeenCalled();
  });

  for (const type of ["subscription", "inapp"] as const) {
    it(type + " binds before acknowledgement and rejects replay on both sides of a cache fill", async () => {
      const { call, fetcher, logger } = await setup(type, type === "subscription" ? subscription : lifetime);
      const other = rider.toLowerCase();
      expect(await (await call(other)).json()).toMatchObject({ tier: "FREE" });
      expect(fetcher).toHaveBeenCalledTimes(1);
      const response = await call();
      expect(response.headers.get("cache-control")).toBe("no-store");
      const expected = type === "subscription"
        ? { tier: "PRO_SUBSCRIPTION", expiresAtEpochSec: expiry / 1000 }
        : { tier: "PRO_LIFETIME" };
      expect(await response.json()).toEqual({ subjectHash: owner, ...expected });
      const path = type === "subscription" ? "subscriptions/annual" : "products/offline";
      expect(fetcher).toHaveBeenNthCalledWith(3,
        expect.stringContaining("/purchases/" + path + "/tokens/test-receipt:acknowledge"),
        expect.objectContaining({ method: "POST" })
      );
      expect((await call(other, "regions/catalog")).headers.get("X-RideHud-Tier")).toBe("FREE");
      expect((await call(rider, "regions/catalog")).headers.get("X-RideHud-Tier")).toBe(expected.tier);
      expect(fetcher).toHaveBeenCalledTimes(3);
      expect(logger.serialized()).not.toContain("test-receipt");
      expect(logger.serialized()).not.toContain(rider);
    });
  }

  it("retries failed acknowledgement and bypasses cached Pro on refund", async () => {
    const { state, call, fetcher } = await setup("inapp", lifetime);
    state.ackStatus = 503;
    expect((await call()).status).toBe(503);
    state.ackStatus = 204;
    expect(await (await call()).json()).toMatchObject({ tier: "PRO_LIFETIME" });
    state.purchase = { ...lifetime, acknowledgementState: 1, purchaseState: 1 };
    expect(await (await call()).json()).toMatchObject({ tier: "FREE" });
    expect((await call(rider, "regions/catalog")).headers.get("X-RideHud-Tier")).toBe("FREE");
    expect(fetcher).toHaveBeenCalledTimes(5);
  });

  it.each([
    { ...lifetime, purchaseState: 2 },
    { ...lifetime, obfuscatedExternalAccountId: undefined },
    { ...lifetime, consumptionState: 1 },
    { ...lifetime, productId: "other" },
  ])("rejects invalid lifetime receipts before acknowledgement", async (purchase) => {
    const { call, fetcher } = await setup("inapp", purchase);
    expect(await (await call()).json()).toMatchObject({ tier: "FREE" });
    expect(fetcher).toHaveBeenCalledTimes(1);
  });

  it.each([
    { ...subscription, subscriptionState: "SUBSCRIPTION_STATE_PENDING" },
    { ...subscription, subscriptionState: "SUBSCRIPTION_STATE_ON_HOLD" },
    { ...subscription, externalAccountIdentifiers: undefined },
    { ...subscription, lineItems: [{ productId: "annual", expiryTime: new Date(now).toISOString() }] },
    { ...subscription, lineItems: [{ productId: "monthly", expiryTime: new Date(expiry).toISOString() }] },
  ])("rejects invalid subscriptions before acknowledgement", async (purchase) => {
    const { call, fetcher } = await setup("subscription", purchase);
    expect(await (await call()).json()).toMatchObject({ tier: "FREE" });
    expect(fetcher).toHaveBeenCalledTimes(1);
  });
});
