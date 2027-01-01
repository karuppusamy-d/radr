import { base64UrlDecodeToString, verifyJwtRs256 } from "./crypto.js";
import { getGoogleOAuthAccessToken } from "./google-auth.js";
import type { AttestationResult, AttestationVerifier, Env } from "./types.js";

const DEFAULT_APP_CHECK_JWKS_URL = "https://firebaseappcheck.googleapis.com/v1/jwks";
const AUTH_JWKS_URL = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const JWKS_CACHE_TTL_SECONDS = 3600;
const JWKS_REFRESH_INTERVAL_MS = 60_000;
const CLOCK_SKEW_SECONDS = 60;
const PLAY_INTEGRITY_MAX_AGE_MS = 5 * 60 * 1000;

interface JwkKey extends JsonWebKey {
  kid?: string;
}

interface JwksPayload {
  keys: JwkKey[];
  fetchedAtMs: number;
  expiresAtMs: number;
}

interface KeyCache {
  url: string;
  current?: JwksPayload;
  loading?: symbol;
  nextRefreshMs: number;
}

interface JwtHeader {
  alg?: string;
  typ?: string;
  kid?: string;
}

interface JwtPayload {
  iss?: string;
  sub?: string;
  aud?: string | string[];
  exp?: number;
  iat?: number;
  auth_time?: number;
  email_verified?: boolean;
  firebase?: { tenant?: unknown; sign_in_provider?: string };
}

interface PlayIntegrityDecodeResponse {
  tokenPayloadExternal?: {
    requestDetails?: {
      requestPackageName?: string;
      timestampMillis?: string;
    };
    appIntegrity?: {
      appRecognitionVerdict?: string;
      packageName?: string;
    };
    deviceIntegrity?: {
      deviceRecognitionVerdict?: string[];
    };
    accountDetails?: {
      appLicensingVerdict?: string;
    };
  };
}

function extractBearerToken(request: Request): string | null {
  const authHeader = request.headers.get("Authorization")?.trim();
  if (!authHeader) return null;
  const match = /^Bearer\s+(\S+)$/i.exec(authHeader);
  return match?.[1] ?? null;
}

function parseJsonSafe<T>(raw: string): T | null {
  try {
    return JSON.parse(raw) as T;
  } catch {
    return null;
  }
}

function isTimestamp(value: unknown): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value > 0;
}

export class ProductionAttestationVerifier implements AttestationVerifier {
  private readonly fetcher: typeof fetch;
  private readonly keyCaches: Partial<Record<"auth" | "app", KeyCache>> = {};

  constructor(fetcher: typeof fetch = fetch) {
    this.fetcher = fetcher;
  }

  async verify(
    request: Request,
    env: Env,
    nowMs: number,
    riderOnly = false
  ): Promise<AttestationResult> {
    const bearer = extractBearerToken(request);
    if (riderOnly) {
      if (!bearer) return { valid: false, reason: "Supply a Firebase ID token" };
      const result = await this.verifyFirebaseJwt(bearer, "auth", env, nowMs);
      return result.valid ? { ...result, riderVerified: true } : result;
    }
    const appCheck = request.headers.get("X-Firebase-AppCheck")?.trim();
    const integrity = request.headers.get("X-Play-Integrity-Token")?.trim();
    if (!bearer || (!appCheck && !integrity) || (appCheck && integrity)) {
      return { valid: false, reason: "Supply a Firebase ID token and one attestation token" };
    }

    const rider = await this.verifyFirebaseJwt(bearer, "auth", env, nowMs);
    if (!rider.valid) return rider;
    const app = appCheck
      ? await this.verifyFirebaseJwt(appCheck, "app", env, nowMs)
      : await this.verifyPlayIntegrityToken(integrity!, env, nowMs);
    if (!app.valid) return app;
    return {
      ...app,
      subjectId: rider.subjectId,
      riderVerified: true,
      expiresAtEpochSec: Math.min(rider.expiresAtEpochSec!, app.expiresAtEpochSec!),
    };
  }

  private async verifyFirebaseJwt(
    token: string,
    kind: "auth" | "app",
    env: Env,
    nowMs: number
  ): Promise<AttestationResult> {
    const parts = token.split(".");
    if (parts.length !== 3 || parts.some((part) => !/^[A-Za-z0-9_-]+$/.test(part) || part.length % 4 === 1)) {
      return { valid: false, reason: "Malformed Firebase JWT" };
    }

    const header = parseJsonSafe<JwtHeader>(base64UrlDecodeToString(parts[0]!));
    const payload = parseJsonSafe<JwtPayload>(base64UrlDecodeToString(parts[1]!));
    if (!header || !payload) {
      return { valid: false, reason: "Unreadable Firebase JWT" };
    }
    if (header.typ !== "JWT" || header.alg !== "RS256" || typeof header.kid !== "string" || !header.kid) {
      return { valid: false, reason: "Invalid Firebase JWT header" };
    }
    const nowSec = Math.floor(nowMs / 1000);
    if (!isTimestamp(payload.exp) || payload.exp <= nowSec) {
      return { valid: false, reason: "Firebase token expired" };
    }
    if (!isTimestamp(payload.iat) || payload.iat > nowSec + CLOCK_SKEW_SECONDS ||
        payload.iat >= payload.exp || typeof payload.sub !== "string" || !payload.sub.trim()) {
      return { valid: false, reason: "Invalid Firebase token claims" };
    }

    const projectId = env.FIREBASE_PROJECT_ID?.trim();
    if (kind === "auth") {
      // The quota namespace is single-tenant and only supports the app's verified sign-in methods.
      const provider = payload.firebase?.sign_in_provider;
      if (!projectId || payload.iss !== `https://securetoken.google.com/${projectId}` ||
          payload.aud !== projectId || payload.sub.length > 128 || payload.email_verified !== true ||
          payload.firebase?.tenant !== undefined || (provider !== "password" && provider !== "google.com") ||
          !isTimestamp(payload.auth_time) || payload.auth_time > payload.iat) {
        return { valid: false, reason: "Invalid Firebase rider identity" };
      }
    } else {
      const projectNumber = env.FIREBASE_PROJECT_NUMBER?.trim();
      const audiences = Array.isArray(payload.aud) ? payload.aud : [payload.aud];
      if (!projectNumber || payload.iss !== `https://firebaseappcheck.googleapis.com/${projectNumber}` ||
          !audiences.includes(`projects/${projectNumber}`) || payload.sub !== env.FIREBASE_APP_ID?.trim()) {
        return { valid: false, reason: "Invalid Firebase App Check identity" };
      }
    }

    const jwk = await this.lookupJwk(header.kid, kind, env, nowMs);
    if (!jwk || !(await verifyJwtRs256(token, jwk))) {
      return { valid: false, reason: "Firebase token verification failed" };
    }
    return kind === "auth"
      ? { valid: true, subjectId: `firebase:${projectId}:${payload.sub}`, expiresAtEpochSec: payload.exp }
      : { valid: true, appId: payload.sub, provider: "firebase_app_check", expiresAtEpochSec: payload.exp };
  }

  private async lookupJwk(kid: string, kind: "auth" | "app", env: Env, nowMs: number): Promise<JwkKey | null> {
    const url = kind === "auth" ? AUTH_JWKS_URL : env.FIREBASE_APP_CHECK_JWKS_URL?.trim() || DEFAULT_APP_CHECK_JWKS_URL;
    let cache = this.keyCaches[kind];
    if (!cache || cache.url !== url) {
      cache = { url, nextRefreshMs: 0 };
      this.keyCaches[kind] = cache;
    }

    // Share only plain key data. Each Worker request waits on its own timers, never another request's I/O.
    for (let delay = 4; ; delay *= 2) {
      const current = cache.current && cache.current.expiresAtMs > nowMs ? cache.current : undefined;
      const hit = current?.keys.find(key => key.kid === kid);
      if (hit) return hit;
      if (!cache.loading || delay > 1024) {
        if (current && nowMs < cache.nextRefreshMs) return null;
        break;
      }
      await new Promise(resolve => setTimeout(resolve, delay));
    }

    // A cancelled request can leave its marker behind. Bound the wait and ignore a superseded fetch.
    const marker = Symbol();
    cache.loading = marker;
    try {
      const cacheKey = kind === "auth" ? "firebase-auth:jwks" : "firebase-app-check:jwks";
      const cached = await env.ENTITLEMENT_KV.get<JwksPayload>(cacheKey, "json");
      if (cached && cached.expiresAtMs > nowMs && (!cache.current || cached.fetchedAtMs > cache.current.fetchedAtMs)) {
        if (cache.loading === marker) {
          cache.current = cached;
          cache.nextRefreshMs = cached.fetchedAtMs + JWKS_REFRESH_INTERVAL_MS;
        }
        const hit = cached.keys.find(key => key.kid === kid);
        if (hit) return hit;
        if (nowMs < cached.fetchedAtMs + JWKS_REFRESH_INTERVAL_MS) return null;
      }

      if (cache.loading === marker) cache.nextRefreshMs = nowMs + JWKS_REFRESH_INTERVAL_MS;
      const response = await this.fetcher(url, { method: "GET" });
      if (!response.ok) return null;
      const { keys } = await response.json<{ keys: JwkKey[] }>();
      if (!Array.isArray(keys)) return null;

      const maxAge = response.headers.get("Cache-Control")?.match(/\bmax-age=(\d+)/i)?.[1];
      const ttl = Math.min(Number(maxAge ?? JWKS_CACHE_TTL_SECONDS), JWKS_CACHE_TTL_SECONDS);
      const value = { keys, fetchedAtMs: nowMs, expiresAtMs: nowMs + ttl * 1000 };
      if (cache.loading === marker) {
        cache.current = value;
        // KV has a minimum TTL of 60s and rate-limits competing writes across isolates.
        if (ttl >= 60) {
          try {
            await env.ENTITLEMENT_KV.put(cacheKey, JSON.stringify(value), { expirationTtl: ttl });
          } catch {
            // Verification still uses the keys just fetched from the configured issuer.
          }
        }
      }
      return keys.find(key => key.kid === kid) ?? null;
    } finally {
      if (cache.loading === marker) cache.loading = undefined;
    }
  }

  private async verifyPlayIntegrityToken(
    integrityToken: string,
    env: Env,
    nowMs: number
  ): Promise<AttestationResult> {
    const packageName = env.ANDROID_PACKAGE_NAME?.trim() || "net.techbuz.ridehud";
    const accessToken = await getGoogleOAuthAccessToken(
      env,
      "https://www.googleapis.com/auth/playintegrity",
      this.fetcher,
      nowMs
    );
    if (!accessToken) {
      return { valid: false, reason: "Play Integrity credentials are not configured" };
    }

    const response = await this.fetcher(
      `https://playintegrity.googleapis.com/v1/${encodeURIComponent(packageName)}:decodeIntegrityToken`,
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${accessToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ integrity_token: integrityToken }),
      }
    );
    if (!response.ok) {
      return { valid: false, reason: "Play Integrity verification call failed" };
    }

    const decoded = (await response.json()) as PlayIntegrityDecodeResponse;
    const verdict = decoded.tokenPayloadExternal;
    const appVerdict = verdict?.appIntegrity?.appRecognitionVerdict;
    const deviceVerdicts = verdict?.deviceIntegrity?.deviceRecognitionVerdict ?? [];
    const reqPackage = verdict?.requestDetails?.requestPackageName;
    const timestampMs = Number(verdict?.requestDetails?.timestampMillis ?? "0");

    if (reqPackage !== packageName || verdict?.appIntegrity?.packageName !== packageName) {
      return { valid: false, reason: "Play Integrity package mismatch" };
    }
    if (appVerdict !== "PLAY_RECOGNIZED") {
      return { valid: false, reason: "Play Integrity app not recognized" };
    }
    const meetsDevice =
      deviceVerdicts.includes("MEETS_DEVICE_INTEGRITY") ||
      deviceVerdicts.includes("MEETS_STRONG_INTEGRITY");
    if (!meetsDevice) {
      return { valid: false, reason: "Play Integrity device verdict rejected" };
    }
    if (
      !Number.isFinite(timestampMs) ||
      Math.abs(nowMs - timestampMs) > PLAY_INTEGRITY_MAX_AGE_MS
    ) {
      return { valid: false, reason: "Play Integrity token timestamp expired" };
    }

    return {
      valid: true,
      appId: packageName,
      provider: "play_integrity",
      expiresAtEpochSec: Math.floor((timestampMs + PLAY_INTEGRITY_MAX_AGE_MS) / 1000),
    };
  }
}
