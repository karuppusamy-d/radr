import { describe, expect, it, vi } from "vitest";
import { ProductionAttestationVerifier } from "../src/attestation.js";
import { GooglePlayBillingVerifier } from "../src/billing.js";
import { base64UrlEncodeBytes, base64UrlEncodeJson, sha256Hex } from "../src/crypto.js";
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

describe("RideHud backend proxy Worker integration", () => {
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
      new Request("https://proxy.ridehud.test/health"),
      env,
      {} as ExecutionContext
    );
    expect(health.status).toBe(200);
    expect(health.headers.get("Cache-Control")).toBe("no-store");

    const blocked = await worker.fetch(
      new Request("https://proxy.ridehud.test/v1/regions/catalog"),
      env,
      {} as ExecutionContext
    );
    expect(blocked.status).toBe(401);
    const body = (await blocked.json()) as { error: { code: string } };
    expect(body.error.code).toBe("ATTESTATION_FAILED");
  });

  it("returns 401 for malformed App Check encoding", async () => {
    const { env } = createTestEnv(() => 0);
    const worker = createWorkerHandler({ logger: new MemoryLogger() });
    const result = await worker.fetch(new Request("https://proxy.ridehud.test/v1/regions/catalog", {
      headers: { "X-Firebase-AppCheck": "bad!.payload.signature" },
    }), env);
    expect(result.status).toBe(401);
  });

  async function credentials(maxAge = 3600) {
    const nowMs = Date.UTC(2026, 11, 20, 9, 0, 0);
    const nowSec = Math.floor(nowMs / 1000);
    const { env, entitlementKv } = createTestEnv(() => nowMs);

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
      aud: ["projects/123456789012", "projects/ridehud-prod"],
      sub: "1:123456789012:android:abcdef123456",
      iat: nowSec - 10,
      exp: nowSec + 600,
    };
    env.FIREBASE_PROJECT_ID = "ridehud-prod";
    env.FIREBASE_APP_ID = payload.sub;
    const riderKey = await crypto.subtle.generateKey({
      name: "RSASSA-PKCS1-v1_5", modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256",
    }, true, ["sign", "verify"]) as CryptoKeyPair;
    const riderJwk = await crypto.subtle.exportKey("jwk", riderKey.publicKey);
    async function signToken(typ: string, claims: object = payload, signingKey = keyPair.privateKey) {
      const signingInput = `${base64UrlEncodeJson({ ...header, typ })}.${base64UrlEncodeJson(claims)}`;
      const sigBuffer = await crypto.subtle.sign(
        { name: "RSASSA-PKCS1-v1_5" },
        signingKey,
        new TextEncoder().encode(signingInput)
      );
      return `${signingInput}.${base64UrlEncodeBytes(new Uint8Array(sigBuffer))}`;
    }
    const jwt = await signToken("JWT");

    const rider = {
      iss: "https://securetoken.google.com/ridehud-prod", aud: "ridehud-prod", sub: "rider-A",
      email_verified: true, firebase: { sign_in_provider: "password" },
      iat: nowSec - 5, exp: nowSec + 300, auth_time: nowSec - 20,
    };
    const idToken = await signToken("JWT", rider, riderKey.privateKey);
    const Authorization = `Bearer ${idToken}`;
    let authFetches = 0;
    let jwksFetches = 0;
    const verifier = new ProductionAttestationVerifier(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.endsWith("/jwk/securetoken@system.gserviceaccount.com")) {
        authFetches++;
        return Response.json({ keys: [{ ...riderJwk, kid: header.kid }] }, {
          headers: { "Cache-Control": `public, max-age=${maxAge}` },
        });
      }
      if (url.includes(":decodeIntegrityToken")) {
        return Response.json({ tokenPayloadExternal: {
          requestDetails: { requestPackageName: "net.techbuz.ridehud", timestampMillis: String(nowMs), nonce: "changing" },
          appIntegrity: { appRecognitionVerdict: "PLAY_RECOGNIZED", packageName: "net.techbuz.ridehud" },
          deviceIntegrity: { deviceRecognitionVerdict: ["MEETS_DEVICE_INTEGRITY"] },
        } });
      }
      if (url.includes("/jwks")) {
        jwksFetches++;
        if (jwksFetches === 2) return new Response(null, { status: 503 });
        return Response.json({ keys: [publicJwk] });
      }
      return new Response("Not found", { status: 404 });
    });

    const req = new Request("https://proxy.ridehud.test/v1/regions/catalog", {
      headers: { Authorization, "X-Firebase-AppCheck": jwt },
    });
    const verify = (headers: Record<string, string>) => verifier.verify(new Request(req.url, { headers }), env, nowMs);
    const withRider = async (changes: object) => verify({
      Authorization: `Bearer ${await signToken("JWT", { ...rider, ...changes }, riderKey.privateKey)}`,
      "X-Firebase-AppCheck": jwt,
    });
    return {
      nowMs, nowSec, env, entitlementKv, verifier, req, verify, withRider, signToken, jwt, Authorization, header,
      payload, rider, riderKey, authFetches: () => authFetches, jwksFetches: () => jwksFetches,
    };
  }

  it("accepts the rider alone only when asked to, with the same checks", async () => {
    const { verifier, env, req, nowMs, Authorization, signToken, rider, riderKey } = await credentials();
    const verify = (authorization: string, riderOnly?: boolean) =>
      verifier.verify(new Request(req.url, { headers: { Authorization: authorization } }), env, nowMs, riderOnly);
    expect(await verify(Authorization, true)).toMatchObject({ valid: true, riderVerified: true, subjectId: "firebase:ridehud-prod:rider-A" });
    expect((await verify(Authorization)).valid).toBe(false);
    const unverified = await signToken("JWT", { ...rider, email_verified: false }, riderKey.privateKey);
    expect((await verify(`Bearer ${unverified}`, true)).valid).toBe(false);
    expect((await verify("", true)).valid).toBe(false);
  });

  it("coalesces cold JWKS bursts despite delayed KV visibility", async () => {
    const { verifier, env, entitlementKv, req, nowMs, authFetches, jwksFetches } = await credentials();
    vi.spyOn(entitlementKv, "get").mockResolvedValue(null);
    const put = vi.spyOn(entitlementKv, "put");
    const results = await Promise.all(Array.from({ length: 8 }, () => verifier.verify(req.clone(), env, nowMs)));
    expect(authFetches()).toBe(1);
    expect(jwksFetches()).toBe(1);
    expect(put).toHaveBeenCalledTimes(2);
    expect(results.every(result => result.riderVerified)).toBe(true);
  });

  it("verifies signatures despite KV write failures and expires local keys on time", async () => {
    const { verifier, env, entitlementKv, req, nowMs, authFetches, jwksFetches, Authorization, signToken, payload, riderKey } =
      await credentials(60);
    vi.spyOn(entitlementKv, "put").mockRejectedValue(new Error("KV rate limit"));
    expect((await verifier.verify(req, env, nowMs)).riderVerified).toBe(true);
    const invalid = new Request(req.url, {
      headers: { Authorization, "X-Firebase-AppCheck": await signToken("JWT", payload, riderKey.privateKey) },
    });
    expect((await verifier.verify(invalid, env, nowMs + 59_999)).valid).toBe(false);
    expect(authFetches()).toBe(1);
    expect((await verifier.verify(req, env, nowMs + 60_000)).riderVerified).toBe(true);
    expect(authFetches()).toBe(2);
    expect(jwksFetches()).toBe(1);
  });

  it("serves cached keys without waiting for a load abandoned by a cancelled request", async () => {
    const { verifier, env, entitlementKv, req, nowMs, authFetches } = await credentials();
    const save = entitlementKv.put.bind(entitlementKv);
    const put = vi.spyOn(entitlementKv, "put").mockImplementation((key, ...rest) =>
      key === "firebase-auth:jwks" ? new Promise<void>(() => {}) : save(key, ...rest));
    void verifier.verify(req.clone(), env, nowMs);
    await vi.waitFor(() => expect(put).toHaveBeenCalledTimes(1));
    const timer = vi.spyOn(globalThis, "setTimeout");
    try {
      expect((await verifier.verify(req, env, nowMs)).riderVerified).toBe(true);
      expect(timer).not.toHaveBeenCalled();
    } finally {
      timer.mockRestore();
    }
    expect(authFetches()).toBe(1);
  });

  it("honors a JWKS lifetime shorter than the minimum KV TTL", async () => {
    const { verifier, env, entitlementKv, req, nowMs, authFetches } = await credentials(2);
    expect((await verifier.verify(req, env, nowMs)).valid).toBe(true);
    expect(entitlementKv.keys()).not.toContain("firebase-auth:jwks");
    expect((await verifier.verify(req, env, nowMs + 1_999)).valid).toBe(true);
    expect(authFetches()).toBe(1);
    expect((await verifier.verify(req, env, nowMs + 2_000)).valid).toBe(true);
    expect(authFetches()).toBe(2);
  });

  it("uses one quota per verified rider across ID token refreshes on the same app", async () => {
    const {
      nowMs, nowSec, env, verifier, req, withRider, signToken, jwt, payload, rider, riderKey, authFetches, jwksFetches,
    } = await credentials();
    const first = await verifier.verify(req, env, nowMs);
    expect(first.valid).toBe(true);
    expect(first.subjectId).toBe("firebase:ridehud-prod:rider-A");
    expect(first.riderVerified).toBe(true);
    expect(first.appId).toBe(payload.sub);
    expect(first.expiresAtEpochSec).toBe(rider.exp);
    expect(first.provider).toBe("firebase_app_check");
    expect(jwksFetches()).toBe(1);

    // Second verification reuses JWKS from ENTITLEMENT_KV without refetching.
    const second = await verifier.verify(req, env, nowMs + 10_000);
    expect(second.valid).toBe(true);
    expect(jwksFetches()).toBe(1);

    expect((await withRider({ iat: nowSec })).subjectId).toBe(first.subjectId);
    expect((await withRider({ sub: "rider-B", firebase: { sign_in_provider: "google.com" } })).subjectId)
      .toBe("firebase:ridehud-prod:rider-B");
    expect(authFetches()).toBe(1);

    env.FREE_RATE_LIMIT_PER_MIN = "1";
    const worker = createWorkerHandler({
      attestationVerifier: verifier, now: () => nowMs, logger: new MemoryLogger(),
    });
    const catalog = async (sub: string) => {
      const renewed = await signToken("JWT", { ...rider, sub, iat: nowSec }, riderKey.privateKey);
      return worker.fetch(new Request(req.url, {
        headers: { Authorization: `Bearer ${renewed}`, "X-Firebase-AppCheck": jwt, "X-Rider-Id": "ignored" },
      }), env);
    };
    expect((await worker.fetch(req, env)).status).toBe(200);
    expect((await catalog("rider-A")).status).toBe(429);
    expect((await catalog("rider-B")).status).toBe(200);
  });

  it("rejects missing credentials, invalid claims and signatures from the wrong key set", async () => {
    const { nowSec, verify, withRider, jwt, Authorization, signToken, riderKey, rider, payload } = await credentials();
    for (const claims of [
      { sub: "" }, { exp: nowSec }, { iat: nowSec + 90 }, { auth_time: nowSec + 10 },
      { aud: "another" }, { iss: "another" }, { email_verified: false },
      { firebase: { sign_in_provider: "anonymous" } }, { firebase: { sign_in_provider: "password", tenant: "other" } },
    ]) {
      const invalid = await withRider(claims);
      expect(invalid.valid).toBe(false);
      expect(invalid.riderVerified).toBeUndefined();
    }
    const invalidHeaders: Record<string, string>[] = [
      { Authorization }, { Authorization: `Bearer ${jwt}` }, { "X-Firebase-AppCheck": jwt },
      { "X-Play-Integrity-Token": "nonce-only" }, { Authorization, "X-Firebase-AppCheck": "bad!.payload.signature" },
      { Authorization, "X-Firebase-AppCheck": await signToken("JWT", { ...payload, sub: "other-app" }) },
      { Authorization, "X-Firebase-AppCheck": await signToken("JWT", payload, riderKey.privateKey) },
      { Authorization: `Bearer ${await signToken("JWT", rider)}`, "X-Firebase-AppCheck": jwt },
    ];
    for (const headers of invalidHeaders) {
      const invalid = await verify(headers);
      expect(invalid.valid).toBe(false);
      expect(invalid.riderVerified).toBeUndefined();
      expect(invalid.subjectId).toBeUndefined();
    }
  });

  it("keeps the same rider across app attestation methods and ignores the Integrity nonce", async () => {
    const { nowSec, env, verify, Authorization, jwt } = await credentials();
    const first = await verify({ Authorization, "X-Firebase-AppCheck": jwt });
    env.GOOGLE_SERVICE_ACCOUNT_EMAIL = "test@example.invalid";
    env.GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY = "unused";
    const scope = await sha256Hex("test@example.invalid:https://www.googleapis.com/auth/playintegrity");
    await env.ENTITLEMENT_KV.put(`google-oauth:${scope.slice(0, 16)}`, JSON.stringify({
      accessToken: "test", expiresAtEpochSec: nowSec + 3600,
    }));
    const integrity = await verify({ Authorization, "X-Play-Integrity-Token": "test" });
    expect(integrity.subjectId).toBe(first.subjectId);
    expect(integrity.riderVerified).toBe(true);
  });

  it("limits App Check key rotation retries independently of the Auth key set", async () => {
    const { nowMs, nowSec, verifier, env, req, jwt, Authorization, header, signToken, payload, jwksFetches } = await credentials();
    expect((await verifier.verify(req, env, nowMs)).valid).toBe(true);
    const unknownKey = new Request(req.url, {
      headers: { Authorization, "X-Firebase-AppCheck": [base64UrlEncodeJson({ ...header, kid: "unknown" }), ...jwt.split(".").slice(1)].join(".") },
    });
    expect((await verifier.verify(unknownKey, env, nowMs + 10_000)).valid).toBe(false);
    expect(jwksFetches()).toBe(1);
    expect((await verifier.verify(unknownKey, env, nowMs + 61_000)).valid).toBe(false);
    expect(jwksFetches()).toBe(2);
    expect((await verifier.verify(unknownKey, env, nowMs + 62_000)).valid).toBe(false);
    expect((await verifier.verify(req, env, nowMs + 62_000)).valid).toBe(true);
    expect.soft(jwksFetches()).toBe(2);
    expect((await verifier.verify(unknownKey, env, nowMs + 121_000)).valid).toBe(false);
    expect(jwksFetches()).toBe(3);

    const wrongType = new Request(req.url, { headers: { Authorization, "X-Firebase-AppCheck": await signToken("other") } });
    expect((await verifier.verify(wrongType, env, nowMs)).valid).toBe(false);

    const expiredApp = new Request(req.url, {
      headers: { Authorization, "X-Firebase-AppCheck": await signToken("JWT", { ...payload, exp: nowSec }) },
    });
    expect((await verifier.verify(expiredApp, env, nowMs)).valid).toBe(false);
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
      productId: "ridehud_pro_annual",
      expiresAtEpochSec: Math.floor(currentNowMs / 1000) + 86400,
    });

    const worker = createWorkerHandler({
      attestationVerifier: attestation,
      playBillingVerifier: billing,
      now: () => currentNowMs,
      logger: new MemoryLogger(),
    });

    const makeReq = () =>
      new Request("https://proxy.ridehud.test/v1/regions/catalog", {
        headers: {
          "X-Firebase-AppCheck": "tok-pro",
          "X-Play-Purchase-Token": "receipt-sub-1",
          "X-Play-Product-Id": "ridehud_pro_annual",
        },
      });

    const r1 = await worker.fetch(makeReq(), env, {} as ExecutionContext);
    expect(r1.status).toBe(200);
    expect(r1.headers.get("X-RideHud-Tier")).toBe("PRO_SUBSCRIPTION");
    expect(billing.calls.length).toBe(1);

    // Within 120s TTL: served from ENTITLEMENT_KV cache.
    currentNowMs += 60_000;
    const r2 = await worker.fetch(makeReq(), env, {} as ExecutionContext);
    expect(r2.status).toBe(200);
    expect(r2.headers.get("X-RideHud-Tier")).toBe("PRO_SUBSCRIPTION");
    expect(billing.calls.length).toBe(1);

    // After TTL expires: verifier is consulted again.
    currentNowMs += 130_000;
    const r3 = await worker.fetch(makeReq(), env, {} as ExecutionContext);
    expect(r3.status).toBe(200);
    expect(billing.calls.length).toBe(2);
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
        new Request("https://proxy.ridehud.test/v1/route", {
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
      expect(res.headers.get("X-RideHud-Quota-Remaining")).toBe(String(15 - (i + 1)));
    }

    // Trigger an upstream 503; it must NOT consume one of the remaining 5 slots.
    failUpstreamNext = true;
    const upstreamFail = await worker.fetch(
      new Request("https://proxy.ridehud.test/v1/search?text=Marina&mode=autocomplete&api_key=client_spoof", {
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
          `https://proxy.ridehud.test/v1/search?text=Marina&mode=${mode}&focus.point.lat=13.05&focus.point.lon=80.28&api_key=spoof`,
          { headers: { "X-Firebase-AppCheck": "tok-free-trial" } }
        ),
        env,
        {} as ExecutionContext
      );
      expect(res.status).toBe(200);
      expect(res.headers.get("X-RideHud-Quota-Remaining")).toBe(String(5 - (i + 1)));
    }

    // 16th request is rejected with 429 TRIAL_QUOTA_EXCEEDED.
    const sixteenth = await worker.fetch(
      new Request("https://proxy.ridehud.test/v1/search?text=Anna+Salai", {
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
      new Request("https://proxy.ridehud.test/v1/search?text=Anna+Salai", {
        headers: { "X-Firebase-AppCheck": "tok-free-trial" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(nextMonth.status).toBe(200);
    expect(nextMonth.headers.get("X-RideHud-Quota-Remaining")).toBe("14");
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
      productId: "ridehud_pro_annual",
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
        new Request("https://proxy.ridehud.test/v1/route", {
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
      expect(res.headers.get("X-RideHud-Quota-Remaining")).toBe("unlimited");
      expect(res.headers.get("X-RideHud-Traffic-Enabled")).toBe("false");
    }

    // With ENABLE_STADIA_TRAFFIC=false, client-supplied date_time and speed_types were stripped.
    expect(forwardedBodies[0]!.date_time).toBeUndefined();
    expect(forwardedBodies[0]!.speed_types).toBeUndefined();

    // With ENABLE_STADIA_TRAFFIC=true, PRO_SUBSCRIPTION gets live traffic enabled.
    const proTrafficRes = await worker.fetch(
      new Request("https://proxy.ridehud.test/v1/route", {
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
    expect(proTrafficRes.headers.get("X-RideHud-Traffic-Enabled")).toBe("true");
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
      new Request("https://proxy.ridehud.test/v1/route", {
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
    expect(freeTrafficRes.headers.get("X-RideHud-Traffic-Enabled")).toBe("false");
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
      new Request("https://proxy.ridehud.test/v1/route", {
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
      new Request("https://proxy.ridehud.test/v1/search?text=a", {
        headers: { "X-Firebase-AppCheck": "tok-rl" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(shortQuery.status).toBe(400);

    // 3rd valid request hits limit, 4th is rate limited with 429 + Retry-After.
    const third = await worker.fetch(
      new Request("https://proxy.ridehud.test/v1/search?text=Chennai", {
        headers: { "X-Firebase-AppCheck": "tok-rl" },
      }),
      env,
      {} as ExecutionContext
    );
    expect(third.status).toBe(200);

    const fourth = await worker.fetch(
      new Request("https://proxy.ridehud.test/v1/search?text=Chennai", {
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
    env.GOOGLE_SERVICE_ACCOUNT_EMAIL = "billing@ridehud.iam.gserviceaccount.com";
    env.GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY = pem;

    const subjectHash = await sha256Hex("lifetime-device");
    const billingVerifier = new GooglePlayBillingVerifier(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.includes("oauth2.googleapis.com/token")) {
        return Response.json({ access_token: "google-oauth-access-token", expires_in: 3600 });
      }
      if (url.includes("/purchases/subscriptionsv2/tokens/active-sub")) {
        return Response.json({
          subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
          acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
          externalAccountIdentifiers: { obfuscatedExternalAccountId: subjectHash },
          lineItems: [
            {
              productId: "ridehud_pro_annual",
              expiryTime: "2027-12-20T15:00:00Z",
            },
          ],
        });
      }
      if (url.includes("/purchases/products/ridehud_pro_lifetime/tokens/active-life")) {
        return Response.json({ purchaseState: 0, acknowledgementState: 1, obfuscatedExternalAccountId: subjectHash });
      }
      return new Response("Not found", { status: 404 });
    });

    const subResult = await billingVerifier.verifyPurchase(
      { subjectHash, purchaseToken: "active-sub", productId: "ridehud_pro_annual" },
      env,
      nowMs
    );
    expect(subResult.valid).toBe(true);
    expect(subResult.tier).toBe("PRO_SUBSCRIPTION");

    const lifeResult = await billingVerifier.verifyPurchase(
      { subjectHash, purchaseToken: "active-life", productId: "ridehud_pro_lifetime", purchaseType: "inapp" },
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
        new Request("https://proxy.ridehud.test/v1/search?text=Marina", {
          headers: {
            "X-Firebase-AppCheck": "tok-life",
            "X-Play-Purchase-Token": "active-life",
            "X-Play-Product-Id": "ridehud_pro_lifetime",
            "X-Play-Purchase-Type": "inapp",
          },
        }),
        env
      );
      expect(res.status).toBe(200);
      expect(res.headers.get("X-RideHud-Tier")).toBe("PRO_LIFETIME");
    }

    const blocked = await worker.fetch(
      new Request("https://proxy.ridehud.test/v1/search?text=Marina", {
        headers: {
          "X-Firebase-AppCheck": "tok-life",
          "X-Play-Purchase-Token": "active-life",
          "X-Play-Product-Id": "ridehud_pro_lifetime",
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
