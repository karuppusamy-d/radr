import { describe, expect, it } from "vitest";
import { redactSensitiveText } from "../src/privacy.js";
import { createWorkerHandler } from "../src/worker.js";
import {
  createTestEnv,
  MemoryLogger,
  StubAttestationVerifier,
  StubPlayBillingVerifier,
} from "./helpers.js";

describe("Privacy redaction and zero-PII logging", () => {
  it("redacts raw search queries, coordinates, JWTs, API keys, and presigned signatures", () => {
    const sample =
      "Failed fetching https://api.stadiamaps.com/geocoding/v2/search?text=SecretHomeAddress&focus.point.lat=13.0501&focus.point.lon=80.2824&api_key=stadia_live_12345 with Authorization: Bearer eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1c2VyMSJ9.c2lnbmF0dXJlMTIz and https://acct.r2.cloudflarestorage.com/b/k?X-Amz-Signature=deadbeef1234&X-Amz-Credential=AKIA/20261220/auto/s3/aws4_request near 13.05012, 80.28241 body {\"lat\":13.0501,\"lon\":80.2824}";

    const redacted = redactSensitiveText(sample);
    expect(redacted).not.toContain("SecretHomeAddress");
    expect(redacted).not.toContain("stadia_live_12345");
    expect(redacted).not.toContain("eyJhbGciOiJSUzI1NiJ9");
    expect(redacted).not.toContain("deadbeef1234");
    expect(redacted).not.toContain("AKIA/20261220");
    expect(redacted).not.toContain("13.0501");
    expect(redacted).not.toContain("80.2824");
  });

  it("never logs raw search queries, coordinates, tokens, or API secrets across normal and error requests", async () => {
    const nowMs = Date.UTC(2026, 11, 20, 12, 0, 0);
    const { env } = createTestEnv(() => nowMs);
    const attestation = new StubAttestationVerifier();
    const billing = new StubPlayBillingVerifier();
    const logger = new MemoryLogger();

    const secretAppCheckToken = "appcheck-secret-token-xyz-987654";
    const secretPurchaseToken = "play-purchase-secret-abc-123456";
    attestation.allowToken(secretAppCheckToken, "device-subject-private-id");
    billing.allowReceipt(secretPurchaseToken, {
      valid: true,
      tier: "PRO_SUBSCRIPTION",
      productId: "ridehud_pro_annual",
    });

    const fetcher: typeof fetch = async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.includes("/route/v1")) {
        return Response.json({ trip: { summary: { length: 1.2, time: 120 }, legs: [] } });
      }
      return Response.json({ features: [] });
    };

    const worker = createWorkerHandler({
      attestationVerifier: attestation,
      playBillingVerifier: billing,
      fetcher,
      now: () => nowMs,
      logger,
    });

    const searchQuery = "MyPrivateHomeStreet42";
    const searchRes = await worker.fetch(
      new Request(
        `https://proxy.ridehud.test/v1/search?text=${encodeURIComponent(searchQuery)}&focus.point.lat=13.05123&focus.point.lon=80.28456`,
        {
          method: "GET",
          headers: {
            "X-Firebase-AppCheck": secretAppCheckToken,
            "X-Play-Purchase-Token": secretPurchaseToken,
          },
        }
      ),
      env,
      {} as ExecutionContext
    );
    expect(searchRes.status).toBe(200);

    const routeRes = await worker.fetch(
      new Request("https://proxy.ridehud.test/v1/route", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Firebase-AppCheck": secretAppCheckToken,
        },
        body: JSON.stringify({
          locations: [
            { lat: 13.058123, lon: 80.254987 },
            { lat: 13.060456, lon: 80.258321 },
          ],
          costing: "motorcycle",
        }),
      }),
      env,
      {} as ExecutionContext
    );
    expect(routeRes.status).toBe(200);

    const downloadRes = await worker.fetch(
      new Request("https://proxy.ridehud.test/v1/regions/in-tamil-nadu/download-urls", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Firebase-AppCheck": secretAppCheckToken,
          "X-Play-Purchase-Token": secretPurchaseToken,
        },
        body: JSON.stringify({ artifacts: ["pmtiles"] }),
      }),
      env,
      {} as ExecutionContext
    );
    expect(downloadRes.status).toBe(200);

    const allLogs = logger.serialized();
    expect(logger.events.length).toBe(3);
    expect(allLogs).not.toContain(searchQuery);
    expect(allLogs).not.toContain("13.05123");
    expect(allLogs).not.toContain("80.28456");
    expect(allLogs).not.toContain("13.058123");
    expect(allLogs).not.toContain("80.254987");
    expect(allLogs).not.toContain(secretAppCheckToken);
    expect(allLogs).not.toContain(secretPurchaseToken);
    expect(allLogs).not.toContain("device-subject-private-id");
    expect(allLogs).not.toContain(env.STADIA_MAPS_API_KEY);
    expect(allLogs).not.toContain(env.R2_SECRET_ACCESS_KEY);
  });
});
