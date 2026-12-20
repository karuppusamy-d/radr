import { describe, expect, it } from "vitest";
import { ProductionAttestationVerifier } from "../src/attestation.js";
import { GooglePlayBillingVerifier } from "../src/billing.js";
import { base64UrlEncodeBytes, base64UrlEncodeJson } from "../src/crypto.js";
import { createWorkerHandler } from "../src/worker.js";
import {
  createTestEnv,
  MemoryLogger,
  StubAttestationVerifier,
  StubPlayBillingVerifier,
} from "./helpers.js";

const VALID_ROUTE_BODY = {
  locations: [
    { lat: 13.058, lon: 80.254, heading: 90 },
    { lat: 13.0604, lon: 80.258 },
  ],
  costing: "motorcycle",
  directions_options: { units: "kilometers" },
};

describe("Radr backend proxy Worker integration", () => {
  it("rejects unauthenticated requests with 401 and allows /health liveness checks", async () => {
    const nowMs = Date.UTC(2026, 11, 20, 8, 0, 0);
    const { env } = createTestEnv(() => nowMs);
    const worker = createWorkerHandler({
      attestationVerifier: new StubAttestationVerifier(),
      playBillingVerifier: new StubPlayBillingVerifier(),
      now: () => nowMs,
      logger: new MemoryLogger(),
    });

    const health = await worker.fetch(
      new Request("https://proxy.radr.test/health"),
      env,
      {} as ExecutionContext
    );
    expect(health.status).toBe(200);
    expect(health.headers.get("Cache-Control")).toBe("no-store");

    const blocked = await worker.fetch(
      new Request("https://proxy.radr.test/v1/regions/catalog"),
      env,
      {} as ExecutionContext
    );
    expect(blocked.status).toBe(401);
    const body = (await blocked.json()) as { error: { code: string } };
    expect(body.error.code).toBe("ATTESTATION_FAILED");
  });

  it("verifies real RS256 Firebase App Check JWTs against JWKS", async () => {
    const nowMs = Date.UTC(2026, 11, 20, 9, 0, 0);
    const nowSec = Math.floor(nowMs / 1000);
    const { env } = createTestEnv(() => nowMs);

    const keyPair = (await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"]
    )) as CryptoKeyPair;
    const publicJwk = (await crypto.subtle.exportKey("jwk", keyPair.publicKey)) as JsonWebKey & {
      kid?: string;
    };
    publicJwk.kid = "test-kid-1";

    const header = { alg: "RS256", typ: "JWT", kid: "test-kid-1" };
    const payload = {
      iss: "https://firebaseappcheck.googleapis.com/123456789012",
      aud: ["projects/123456789012", "projects/radr-prod"],
      sub: "1:123456789012:android:abcdef123456",
      iat: nowSec - 10,
      exp: nowSec + 600,
    };
    const signingInput = `${base64UrlEncodeJson(header)}.${base64UrlEncodeJson(payload)}`;
    const sigBuffer = await crypto.subtle.sign(
      { name: "RSASSA-PKCS1-v1_5" },
      keyPair.privateKey,
      new TextEncoder().encode(signingInput)
    );
    const jwt = `${signingInput}.${base64UrlEncodeBytes(new Uint8Array(sigBuffer))}`;

    let jwksFetches = 0;
    const verifier = new ProductionAttestationVerifier(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.includes("/jwks")) {
        jwksFetches++;
        return Response.json({ keys: [publicJwk] });
      }
      return new Response("Not found", { status: 404 });
    });

    const req = new Request("https://proxy.radr.test/v1/regions/catalog", {
      headers: { "X-Firebase-AppCheck": jwt },
    });
    const first = await verifier.verify(req, env, nowMs);
    expect(first.valid).toBe(true);
    expect(first.subjectId).toBe("1:123456789012:android:abcdef123456");
    expect(first.provider).toBe("firebase_app_check");
    expect(jwksFetches).toBe(1);

    // Second verification reuses JWKS from ENTITLEMENT_KV without refetching.
    const second = await verifier.verify(req, env, nowMs + 10_000);
    expect(second.valid).toBe(true);
    expect(jwksFetches).toBe(1);

    // Expired token is rejected.
    const expired = await verifier.verify(req, env, nowMs + 700_000);
    expect(expired.valid).toBe(false);
    expect(expired.reason).toContain("expired");
  });

  it("caches verified Play Billing tier in KV with short TTL", async () => {
    let currentNowMs = Date.UTC(2026, 11, 20, 9, 0, 0);
    const { env } = createTestEnv(() => currentNowMs, {
      ENTITLEMENT_CACHE_TTL_SECONDS: "120",
    });
    const attestation = new StubAttestationVerifier();
    const billing = new StubPlayBillingVerifier();
    attestation.allowToken("tok-pro", "user-pro-1");
    billing.allowReceipt("receipt-sub-1", {
      valid: true,
      tier: "PRO_SUBSCRIPTION",
      productId: "radr_pro_annual",
      expiresAtEpochSec: Math.floor(currentNowMs / 1000) + 86400,
    });

    const worker = createWorkerHandler({
      attestationVerifier: attestation,
      playBillingVerifier: billing,
      now: () => currentNowMs,
      logger: new MemoryLogger(),
    });

    const makeReq = () =>
      new Request("https://proxy.radr.test/v1/regions/catalog", {
        headers: {
          "X-Firebase-AppCheck": "tok-pro",
          "X-Play-Purchase-Token": "receipt-sub-1",
          "X-Play-Product-Id": "radr_pro_annual",
        },
      });

    const r1 = await worker.fetch(makeReq(), env, {} as ExecutionContext);
    expect(r1.status).toBe(200);
    expect(r1.headers.get("X-Radr-Tier")).toBe("PRO_SUBSCRIPTION");
    expect(billing.calls.length).toBe(1);

    // Within 120s TTL: served from ENTITLEMENT_KV cache.
    currentNowMs += 60_000;
    const r2 = await worker.fetch(makeReq(), env, {} as ExecutionContext);
    expect(r2.status).toBe(200);
    expect(r2.headers.get("X-Radr-Tier")).toBe("PRO_SUBSCRIPTION");
    expect(billing.calls.length).toBe(1);

    // After TTL expires: verifier is consulted again.
    currentNowMs += 130_000;
    const r3 = await worker.fetch(makeReq(), env, {} as ExecutionContext);
    expect(r3.status).toBe(200);
    expect(billing.calls.length).toBe(2);
  });

  it("enforces Free 2-region quota and quarterly cadence vs Pro unlimited monthly R2 downloads", async () => {
    const nowMs = Date.UTC(2026, 11, 20, 10, 0, 0);
    const { env } = createTestEnv(() => nowMs);
    const attestation = new StubAttestationVerifier();
    const billing = new StubPlayBillingVerifier();

    attestation.allowToken("tok-free", "free-rider-1");
    attestation.allowToken("tok-lifetime", "lifetime-rider-1");
    billing.allowReceipt("receipt-life", {
      valid: true,
      tier: "PRO_LIFETIME",
      productId: "radr_pro_lifetime",
    });

    const worker = createWorkerHandler({
      attestationVerifier: attestation,
      playBillingVerifier: billing,
      now: () => nowMs,
      logger: new MemoryLogger(),
    });

    // Free catalog returns quarterly cadence and strips raw R2 object keys.
    const freeCatalogRes = await worker.fetch(
      new Request("https://proxy.radr.test/v1/regions/catalog", {
        headers: { "X-Firebase-AppCheck": "tok-free" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(freeCatalogRes.status).toBe(200);
    const freeCatalog = (await freeCatalogRes.json()) as {
      tier: string;
      quota: { maxRegions: number; remainingRegions: number; updateCadence: string };
      regions: Array<{ id: string; release: { releaseId: string; artifacts: Record<string, Record<string, unknown>> } }>;
    };
    expect(freeCatalog.tier).toBe("FREE");
    expect(freeCatalog.quota.maxRegions).toBe(2);
    expect(freeCatalog.quota.remainingRegions).toBe(2);
    expect(freeCatalog.quota.updateCadence).toBe("quarterly");
    expect(freeCatalog.regions[0]!.release.releaseId).toBe("2026-Q4");
    expect(freeCatalog.regions[0]!.release.artifacts.pmtiles!.objectKey).toBeUndefined();

    // Free user explicitly requesting monthly channel is blocked.
    const monthlyDenied = await worker.fetch(
      new Request("https://proxy.radr.test/v1/regions/in-tn/download-urls", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Firebase-AppCheck": "tok-free",
        },
        body: JSON.stringify({ channel: "monthly" }),
      }),
      env,
      {} as ExecutionContext
    );
    expect(monthlyDenied.status).toBe(403);
    expect(((await monthlyDenied.json()) as { error: { code: string } }).error.code).toBe(
      "PRO_REQUIRED_FOR_MONTHLY_UPDATES"
    );

    // Free user claims region 1 (in-tn) and region 2 (in-ka) on quarterly channel.
    const dl1 = await worker.fetch(
      new Request("https://proxy.radr.test/v1/regions/in-tn/download-urls", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Firebase-AppCheck": "tok-free",
        },
        body: JSON.stringify({ artifacts: ["pmtiles", "valhalla"] }),
      }),
      env,
      {} as ExecutionContext
    );
    expect(dl1.status).toBe(200);
    const dl1Json = (await dl1.json()) as {
      releaseId: string;
      channel: string;
      expiresInSeconds: number;
      files: Record<string, { url: string }>;
      quota: { usedRegions: number; remainingRegions: number };
    };
    expect(dl1Json.releaseId).toBe("2026-Q4");
    expect(dl1Json.channel).toBe("quarterly");
    expect(dl1Json.expiresInSeconds).toBe(900);
    expect(dl1Json.quota.usedRegions).toBe(1);
    expect(dl1Json.files.pmtiles!.url).toContain("X-Amz-Signature=");
    expect(dl1Json.files.pmtiles!.url).toContain("2026-Q4/map.pmtiles");

    const dl2 = await worker.fetch(
      new Request("https://proxy.radr.test/v1/regions/in-ka/download-urls", {
        method: "POST",
        headers: { "X-Firebase-AppCheck": "tok-free" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(dl2.status).toBe(200);

    // Re-downloading already-claimed in-tn still succeeds for Free.
    const dl1Again = await worker.fetch(
      new Request("https://proxy.radr.test/v1/regions/in-tn/download-urls", {
        method: "POST",
        headers: { "X-Firebase-AppCheck": "tok-free" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(dl1Again.status).toBe(200);

    // 3rd distinct region (in-kl) is blocked with 403 REGION_QUOTA_EXCEEDED.
    const dl3Blocked = await worker.fetch(
      new Request("https://proxy.radr.test/v1/regions/in-kl/download-urls", {
        method: "POST",
        headers: { "X-Firebase-AppCheck": "tok-free" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(dl3Blocked.status).toBe(403);
    expect(((await dl3Blocked.json()) as { error: { code: string } }).error.code).toBe(
      "REGION_QUOTA_EXCEEDED"
    );

    // PRO_LIFETIME gets unlimited regions and monthly releases across all 3 regions.
    for (const regionId of ["in-tn", "in-ka", "in-kl"]) {
      const proDl = await worker.fetch(
        new Request(`https://proxy.radr.test/v1/regions/${regionId}/download-urls`, {
          method: "POST",
          headers: {
            "X-Firebase-AppCheck": "tok-lifetime",
            "X-Play-Purchase-Token": "receipt-life",
            "X-Play-Product-Id": "radr_pro_lifetime",
            "X-Play-Purchase-Type": "inapp",
          },
        }),
        env,
        {} as ExecutionContext
      );
      expect(proDl.status).toBe(200);
      const body = (await proDl.json()) as { releaseId: string; channel: string; files: Record<string, { url: string }> };
      expect(body.releaseId).toBe("2026-12");
      expect(body.channel).toBe("monthly");
      expect(body.files.pmtiles!.url).toContain("2026-12/map.pmtiles");
    }
  });

  it("enforces Free 15/mo Stadia trial quota across /v1/route and /v1/search and refunds upstream 5xx", async () => {
    let nowMs = Date.UTC(2026, 11, 20, 11, 0, 0);
    const { env } = createTestEnv(() => nowMs, {
      FREE_RATE_LIMIT_PER_MIN: "50",
    });
    const attestation = new StubAttestationVerifier();
    const billing = new StubPlayBillingVerifier();
    attestation.allowToken("tok-free-trial", "free-trial-device");

    let failUpstreamNext = false;
    const upstreamRequests: Array<{ url: string; authHeader: string | null; body?: string }> = [];
    const fetcher: typeof fetch = async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      const headers = new Headers(init?.headers);
      upstreamRequests.push({
        url,
        authHeader: headers.get("Authorization"),
        body: typeof init?.body === "string" ? init.body : undefined,
      });
      if (failUpstreamNext) {
        failUpstreamNext = false;
        return new Response("upstream down", { status: 503 });
      }
      if (url.includes("/route/v1")) {
        return Response.json({ trip: { summary: { length: 1, time: 60 }, legs: [] } });
      }
      return Response.json({ features: [{ properties: { name: "Marina Beach" } }] });
    };

    const worker = createWorkerHandler({
      attestationVerifier: attestation,
      playBillingVerifier: billing,
      fetcher,
      now: () => nowMs,
      logger: new MemoryLogger(),
    });

    // Send 10 route requests and 5 search requests (total 15).
    for (let i = 0; i < 10; i++) {
      const res = await worker.fetch(
        new Request("https://proxy.radr.test/v1/route", {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            "X-Firebase-AppCheck": "tok-free-trial",
          },
          body: JSON.stringify(VALID_ROUTE_BODY),
        }),
        env,
        {} as ExecutionContext
      );
      expect(res.status).toBe(200);
      expect(res.headers.get("X-Radr-Quota-Remaining")).toBe(String(15 - (i + 1)));
    }

    // Trigger an upstream 503; it must NOT consume one of the remaining 5 slots.
    failUpstreamNext = true;
    const upstreamFail = await worker.fetch(
      new Request("https://proxy.radr.test/v1/search?text=Marina&mode=autocomplete&api_key=client_spoof", {
        headers: { "X-Firebase-AppCheck": "tok-free-trial" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(upstreamFail.status).toBe(502);

    // Remaining 5 search requests succeed.
    for (let i = 0; i < 5; i++) {
      const mode = i % 2 === 0 ? "autocomplete" : "search";
      const res = await worker.fetch(
        new Request(
          `https://proxy.radr.test/v1/search?text=Marina&mode=${mode}&focus.point.lat=13.05&focus.point.lon=80.28&api_key=spoof`,
          { headers: { "X-Firebase-AppCheck": "tok-free-trial" } }
        ),
        env,
        {} as ExecutionContext
      );
      expect(res.status).toBe(200);
      expect(res.headers.get("X-Radr-Quota-Remaining")).toBe(String(5 - (i + 1)));
    }

    // 16th request is rejected with 429 TRIAL_QUOTA_EXCEEDED.
    const sixteenth = await worker.fetch(
      new Request("https://proxy.radr.test/v1/search?text=Anna+Salai", {
        headers: { "X-Firebase-AppCheck": "tok-free-trial" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(sixteenth.status).toBe(429);
    expect(((await sixteenth.json()) as { error: { code: string } }).error.code).toBe(
      "TRIAL_QUOTA_EXCEEDED"
    );

    // Verify server-side Stadia-Auth header is sent and spoofed api_key query param was stripped.
    expect(upstreamRequests.every((r) => r.authHeader === `Stadia-Auth ${env.STADIA_MAPS_API_KEY}`)).toBe(true);
    expect(upstreamRequests.every((r) => !r.url.includes("api_key"))).toBe(true);
    expect(upstreamRequests.some((r) => r.url.includes("/geocoding/v2/autocomplete"))).toBe(true);
    expect(upstreamRequests.some((r) => r.url.includes("/geocoding/v2/search"))).toBe(true);

    // Advance clock to next UTC month (Jan 1, 2027) -> quota resets cleanly.
    nowMs = Date.UTC(2027, 0, 1, 0, 5, 0);
    const nextMonth = await worker.fetch(
      new Request("https://proxy.radr.test/v1/search?text=Anna+Salai", {
        headers: { "X-Firebase-AppCheck": "tok-free-trial" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(nextMonth.status).toBe(200);
    expect(nextMonth.headers.get("X-Radr-Quota-Remaining")).toBe("14");
  });

  it("grants unlimited Stadia access to PRO_SUBSCRIPTION and gates ENABLE_STADIA_TRAFFIC", async () => {
    const nowMs = Date.UTC(2026, 11, 20, 12, 0, 0);
    const { env: envTrafficOff } = createTestEnv(() => nowMs, {
      ENABLE_STADIA_TRAFFIC: "false",
      PRO_RATE_LIMIT_PER_MIN: "100",
    });
    const { env: envTrafficOn } = createTestEnv(() => nowMs, {
      ENABLE_STADIA_TRAFFIC: "true",
      PRO_RATE_LIMIT_PER_MIN: "100",
    });

    const attestation = new StubAttestationVerifier();
    const billing = new StubPlayBillingVerifier();
    attestation.allowToken("tok-sub", "sub-rider");
    attestation.allowToken("tok-free", "free-rider");
    billing.allowReceipt("receipt-sub", {
      valid: true,
      tier: "PRO_SUBSCRIPTION",
      productId: "radr_pro_annual",
    });

    const forwardedBodies: Array<Record<string, unknown>> = [];
    const fetcher: typeof fetch = async (_input, init) => {
      if (typeof init?.body === "string") {
        forwardedBodies.push(JSON.parse(init.body) as Record<string, unknown>);
      }
      return Response.json({ trip: { summary: { length: 1, time: 60 }, legs: [] } });
    };

    const worker = createWorkerHandler({
      attestationVerifier: attestation,
      playBillingVerifier: billing,
      fetcher,
      now: () => nowMs,
      logger: new MemoryLogger(),
    });

    // Pro Subscription can exceed 15 requests/month without hitting trial cap.
    for (let i = 0; i < 18; i++) {
      const res = await worker.fetch(
        new Request("https://proxy.radr.test/v1/route", {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            "X-Firebase-AppCheck": "tok-sub",
            "X-Play-Purchase-Token": "receipt-sub",
          },
          body: JSON.stringify({
            ...VALID_ROUTE_BODY,
            date_time: { type: 0 },
            speed_types: ["current"],
          }),
        }),
        envTrafficOff,
        {} as ExecutionContext
      );
      expect(res.status).toBe(200);
      expect(res.headers.get("X-Radr-Quota-Remaining")).toBe("unlimited");
      expect(res.headers.get("X-Radr-Traffic-Enabled")).toBe("false");
    }

    // With ENABLE_STADIA_TRAFFIC=false, client-supplied date_time and speed_types were stripped.
    expect(forwardedBodies[0]!.date_time).toBeUndefined();
    expect(forwardedBodies[0]!.speed_types).toBeUndefined();

    // With ENABLE_STADIA_TRAFFIC=true, PRO_SUBSCRIPTION gets live traffic enabled.
    const proTrafficRes = await worker.fetch(
      new Request("https://proxy.radr.test/v1/route", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Firebase-AppCheck": "tok-sub",
          "X-Play-Purchase-Token": "receipt-sub",
        },
        body: JSON.stringify(VALID_ROUTE_BODY),
      }),
      envTrafficOn,
      {} as ExecutionContext
    );
    expect(proTrafficRes.status).toBe(200);
    expect(proTrafficRes.headers.get("X-Radr-Traffic-Enabled")).toBe("true");
    const lastProBody = forwardedBodies[forwardedBodies.length - 1]!;
    expect(lastProBody.date_time).toEqual({ type: 0 });
    expect(lastProBody.speed_types).toEqual([
      "current",
      "predicted",
      "constrained",
      "freeflow",
    ]);

    // Even when ENABLE_STADIA_TRAFFIC=true, FREE tier never gets paid live traffic.
    const freeTrafficRes = await worker.fetch(
      new Request("https://proxy.radr.test/v1/route", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Firebase-AppCheck": "tok-free",
        },
        body: JSON.stringify(VALID_ROUTE_BODY),
      }),
      envTrafficOn,
      {} as ExecutionContext
    );
    expect(freeTrafficRes.status).toBe(200);
    expect(freeTrafficRes.headers.get("X-Radr-Traffic-Enabled")).toBe("false");
    const lastFreeBody = forwardedBodies[forwardedBodies.length - 1]!;
    expect(lastFreeBody.date_time).toBeUndefined();
    expect(lastFreeBody.speed_types).toBeUndefined();
  });

  it("enforces rate limiting and strict input validation", async () => {
    const nowMs = Date.UTC(2026, 11, 20, 14, 0, 0);
    const { env } = createTestEnv(() => nowMs, { FREE_RATE_LIMIT_PER_MIN: "3" });
    const attestation = new StubAttestationVerifier();
    attestation.allowToken("tok-rl", "rl-device");

    const worker = createWorkerHandler({
      attestationVerifier: attestation,
      playBillingVerifier: new StubPlayBillingVerifier(),
      fetcher: async () => Response.json({ features: [] }),
      now: () => nowMs,
      logger: new MemoryLogger(),
    });

    // Invalid coordinates return 400.
    const badCoords = await worker.fetch(
      new Request("https://proxy.radr.test/v1/route", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Firebase-AppCheck": "tok-rl",
        },
        body: JSON.stringify({
          locations: [
            { lat: 999, lon: 80.2 },
            { lat: 13.0, lon: 80.3 },
          ],
          costing: "motorcycle",
        }),
      }),
      env,
      {} as ExecutionContext
    );
    expect(badCoords.status).toBe(400);

    // Invalid search query (too short) returns 400.
    const shortQuery = await worker.fetch(
      new Request("https://proxy.radr.test/v1/search?text=a", {
        headers: { "X-Firebase-AppCheck": "tok-rl" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(shortQuery.status).toBe(400);

    // 3rd valid request hits limit, 4th is rate limited with 429 + Retry-After.
    const third = await worker.fetch(
      new Request("https://proxy.radr.test/v1/search?text=Chennai", {
        headers: { "X-Firebase-AppCheck": "tok-rl" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(third.status).toBe(200);

    const fourth = await worker.fetch(
      new Request("https://proxy.radr.test/v1/search?text=Chennai", {
        headers: { "X-Firebase-AppCheck": "tok-rl" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(fourth.status).toBe(429);
    expect(fourth.headers.get("Retry-After")).toBeTruthy();
    expect(((await fourth.json()) as { error: { code: string } }).error.code).toBe(
      "RATE_LIMIT_EXCEEDED"
    );
  });

  it("caps PRO_LIFETIME to the 15/mo Stadia trial quota and verifies Play Developer API receipts", async () => {
    const nowMs = Date.UTC(2026, 11, 20, 15, 0, 0);
    const { env } = createTestEnv(() => nowMs, {
      PRO_RATE_LIMIT_PER_MIN: "100",
    });

    // Generate an ephemeral RSA key pair to exercise GooglePlayBillingVerifier's RS256 OAuth2 assertion path.
    const keyPair = (await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"]
    )) as CryptoKeyPair;
    const pkcs8 = new Uint8Array(
      (await crypto.subtle.exportKey("pkcs8", keyPair.privateKey)) as ArrayBuffer
    );
    let binary = "";
    for (let i = 0; i < pkcs8.length; i++) binary += String.fromCharCode(pkcs8[i]!);
    const pem = `-----BEGIN PRIVATE KEY-----\n${btoa(binary)}\n-----END PRIVATE KEY-----`;
    env.GOOGLE_SERVICE_ACCOUNT_EMAIL = "billing@radr.iam.gserviceaccount.com";
    env.GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY = pem;

    const billingVerifier = new GooglePlayBillingVerifier(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.includes("oauth2.googleapis.com/token")) {
        return Response.json({ access_token: "google-oauth-access-token", expires_in: 3600 });
      }
      if (url.includes("/purchases/subscriptionsv2/tokens/active-sub")) {
        return Response.json({
          subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
          lineItems: [
            {
              productId: "radr_pro_annual",
              expiryTime: "2027-12-20T15:00:00Z",
            },
          ],
        });
      }
      if (url.includes("/purchases/products/radr_pro_lifetime/tokens/active-life")) {
        return Response.json({ purchaseState: 0, acknowledgementState: 1 });
      }
      return new Response("Not found", { status: 404 });
    });

    const subResult = await billingVerifier.verifyPurchase(
      { purchaseToken: "active-sub", productId: "radr_pro_annual" },
      env,
      nowMs
    );
    expect(subResult.valid).toBe(true);
    expect(subResult.tier).toBe("PRO_SUBSCRIPTION");

    const lifeResult = await billingVerifier.verifyPurchase(
      { purchaseToken: "active-life", productId: "radr_pro_lifetime", purchaseType: "inapp" },
      env,
      nowMs
    );
    expect(lifeResult.valid).toBe(true);
    expect(lifeResult.tier).toBe("PRO_LIFETIME");

    // Verify PRO_LIFETIME still shares the 15/mo Stadia trial cap on /v1/search.
    const attestation = new StubAttestationVerifier();
    attestation.allowToken("tok-life", "lifetime-device");
    const worker = createWorkerHandler({
      attestationVerifier: attestation,
      playBillingVerifier: billingVerifier,
      fetcher: async () => Response.json({ features: [] }),
      now: () => nowMs,
      logger: new MemoryLogger(),
    });

    for (let i = 0; i < 15; i++) {
      const res = await worker.fetch(
        new Request("https://proxy.radr.test/v1/search?text=Marina", {
          headers: {
            "X-Firebase-AppCheck": "tok-life",
            "X-Play-Purchase-Token": "active-life",
            "X-Play-Product-Id": "radr_pro_lifetime",
            "X-Play-Purchase-Type": "inapp",
          },
        }),
        env
      );
      expect(res.status).toBe(200);
      expect(res.headers.get("X-Radr-Tier")).toBe("PRO_LIFETIME");
    }

    const blocked = await worker.fetch(
      new Request("https://proxy.radr.test/v1/search?text=Marina", {
        headers: {
          "X-Firebase-AppCheck": "tok-life",
          "X-Play-Purchase-Token": "active-life",
          "X-Play-Product-Id": "radr_pro_lifetime",
          "X-Play-Purchase-Type": "inapp",
        },
      }),
      env
    );
    expect(blocked.status).toBe(429);
    expect(((await blocked.json()) as { error: { code: string } }).error.code).toBe(
      "TRIAL_QUOTA_EXCEEDED"
    );
  });
});
