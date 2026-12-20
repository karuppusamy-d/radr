import { sha256Hex, signJwtRs256 } from "./crypto.js";
import type { Env } from "./types.js";

interface CachedOAuthToken {
  accessToken: string;
  expiresAtEpochSec: number;
}

// Exchanges a Google service account private key for a short-lived OAuth2 access token cached in KV.
export async function getGoogleOAuthAccessToken(
  env: Env,
  scope: string,
  fetcher: typeof fetch,
  nowMs: number
): Promise<string | null> {
  const email = env.GOOGLE_SERVICE_ACCOUNT_EMAIL?.trim();
  const privateKey = env.GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY?.trim();
  if (!email || !privateKey) return null;

  const nowSec = Math.floor(nowMs / 1000);
  const scopeHash = (await sha256Hex(`${email}:${scope}`)).slice(0, 16);
  const cacheKey = `google-oauth:${scopeHash}`;

  const cached = await env.ENTITLEMENT_KV.get<CachedOAuthToken>(cacheKey, "json");
  if (cached && cached.expiresAtEpochSec - 60 > nowSec) {
    return cached.accessToken;
  }

  const assertion = await signJwtRs256(
    { alg: "RS256", typ: "JWT" },
    {
      iss: email,
      scope,
      aud: "https://oauth2.googleapis.com/token",
      iat: nowSec,
      exp: nowSec + 3600,
    },
    privateKey
  );

  const response = await fetcher("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    }),
  });
  if (!response.ok) return null;

  const payload = (await response.json()) as {
    access_token?: string;
    expires_in?: number;
  };
  if (!payload.access_token) return null;

  const ttl = Math.max(60, Math.min((payload.expires_in ?? 3600) - 60, 3540));
  const record: CachedOAuthToken = {
    accessToken: payload.access_token,
    expiresAtEpochSec: nowSec + ttl,
  };
  await env.ENTITLEMENT_KV.put(cacheKey, JSON.stringify(record), {
    expirationTtl: ttl,
  });
  return payload.access_token;
}
