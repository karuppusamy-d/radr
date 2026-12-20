import { base64UrlDecodeToString, verifyJwtRs256 } from "./crypto.js";
import { getGoogleOAuthAccessToken } from "./google-auth.js";
import type { AttestationResult, AttestationVerifier, Env } from "./types.js";

const DEFAULT_APP_CHECK_JWKS_URL = "https://firebaseappcheck.googleapis.com/v1/jwks";
const JWKS_CACHE_KEY = "firebase-app-check:jwks";
const JWKS_CACHE_TTL_SECONDS = 3600;
const JWKS_REFRESH_INTERVAL_MS = 60_000;
const CLOCK_SKEW_SECONDS = 60;
const PLAY_INTEGRITY_MAX_AGE_MS = 5 * 60 * 1000;

interface JwkKey extends JsonWebKey {
  kid?: string;
}

interface JwksPayload {
  keys: JwkKey[];
  fetchedAtMs?: number;
}

interface AppCheckJwtHeader {
  alg?: string;
  typ?: string;
  kid?: string;
}

interface AppCheckJwtPayload {
  iss?: string;
  sub?: string;
  aud?: string | string[];
  exp?: number;
  iat?: number;
}

interface PlayIntegrityDecodeResponse {
  tokenPayloadExternal?: {
    requestDetails?: {
      requestPackageName?: string;
      timestampMillis?: string;
      nonce?: string;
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

// Production verifier supporting Firebase App Check RS256 JWTs and Google Play Integrity tokens.
export class ProductionAttestationVerifier implements AttestationVerifier {
  private readonly fetcher: typeof fetch;
  private nextRefreshMs = 0;

  constructor(fetcher: typeof fetch = fetch) {
    this.fetcher = fetcher;
  }

  async verify(
    request: Request,
    env: Env,
    nowMs: number
  ): Promise<AttestationResult> {
    const appCheckToken =
      request.headers.get("X-Firebase-AppCheck")?.trim() ||
      extractBearerToken(request);
    if (appCheckToken) {
      return this.verifyAppCheckJwt(appCheckToken, env, nowMs);
    }

    const playIntegrityToken = request.headers
      .get("X-Play-Integrity-Token")
      ?.trim();
    if (playIntegrityToken) {
      return this.verifyPlayIntegrityToken(playIntegrityToken, env, nowMs);
    }

    return { valid: false, reason: "Missing attestation token" };
  }

  private async verifyAppCheckJwt(
    token: string,
    env: Env,
    nowMs: number
  ): Promise<AttestationResult> {
    const projectNumber = env.FIREBASE_PROJECT_NUMBER?.trim();
    if (!projectNumber) {
      return { valid: false, reason: "Firebase App Check project number is not configured" };
    }

    const parts = token.split(".");
    if (parts.length !== 3 || parts.some((part) => !/^[A-Za-z0-9_-]+$/.test(part) || part.length % 4 === 1)) {
      return { valid: false, reason: "Malformed App Check JWT" };
    }

    const header = parseJsonSafe<AppCheckJwtHeader>(base64UrlDecodeToString(parts[0]!));
    const payload = parseJsonSafe<AppCheckJwtPayload>(base64UrlDecodeToString(parts[1]!));
    if (!header || !payload) {
      return { valid: false, reason: "Unreadable App Check JWT" };
    }
    if (header.typ !== "JWT") return { valid: false, reason: "Invalid App Check token type" };
    if (header.alg !== "RS256" || !header.kid) {
      return { valid: false, reason: "Unsupported App Check JWT algorithm or missing kid" };
    }

    const nowSec = Math.floor(nowMs / 1000);
    const expectedIssuer = `https://firebaseappcheck.googleapis.com/${projectNumber}`;
    const expectedAudience = `projects/${projectNumber}`;
    const audiences = Array.isArray(payload.aud)
      ? payload.aud
      : payload.aud
        ? [payload.aud]
        : [];

    if (payload.iss !== expectedIssuer) {
      return { valid: false, reason: "App Check issuer mismatch" };
    }
    if (!audiences.includes(expectedAudience)) {
      return { valid: false, reason: "App Check audience mismatch" };
    }
    if (typeof payload.exp !== "number" || payload.exp <= nowSec) {
      return { valid: false, reason: "App Check token expired" };
    }
    if (typeof payload.iat !== "number" || payload.iat > nowSec + CLOCK_SKEW_SECONDS) {
      return { valid: false, reason: "App Check token issued in the future" };
    }
    if (!payload.sub || typeof payload.sub !== "string") {
      return { valid: false, reason: "App Check token missing subject" };
    }

    const jwk = await this.lookupJwk(header.kid, env, nowMs);
    if (!jwk) {
      return { valid: false, reason: "App Check signing key not found" };
    }

    const signatureValid = await verifyJwtRs256(token, jwk);
    if (!signatureValid) {
      return { valid: false, reason: "App Check JWT signature verification failed" };
    }

    return {
      valid: true,
      subjectId: payload.sub,
      appId: payload.sub,
      provider: "firebase_app_check",
      expiresAtEpochSec: payload.exp,
    };
  }

  private async lookupJwk(kid: string, env: Env, nowMs: number): Promise<JwkKey | null> {
    const cached = await env.ENTITLEMENT_KV.get<JwksPayload>(JWKS_CACHE_KEY, "json");
    const hit = cached?.keys?.find((k) => k.kid === kid);
    if (hit) return hit;
    if (cached) {
      // Limit retries per isolate even if the refresh fails, without extending the cached keys' lifetime.
      const refreshAfter = (cached.fetchedAtMs ?? 0) + JWKS_REFRESH_INTERVAL_MS;
      if (nowMs < Math.max(refreshAfter, this.nextRefreshMs)) return null;
      this.nextRefreshMs = nowMs + JWKS_REFRESH_INTERVAL_MS;
    }

    const jwksUrl = env.FIREBASE_APP_CHECK_JWKS_URL?.trim() || DEFAULT_APP_CHECK_JWKS_URL;
    const response = await this.fetcher(jwksUrl, { method: "GET" });
    if (!response.ok) return null;

    const payload = (await response.json()) as JwksPayload;
    if (!Array.isArray(payload.keys)) return null;

    await env.ENTITLEMENT_KV.put(JWKS_CACHE_KEY, JSON.stringify({ keys: payload.keys, fetchedAtMs: nowMs }), {
      expirationTtl: JWKS_CACHE_TTL_SECONDS,
    });
    return payload.keys.find((k) => k.kid === kid) ?? null;
  }

  private async verifyPlayIntegrityToken(
    integrityToken: string,
    env: Env,
    nowMs: number
  ): Promise<AttestationResult> {
    const packageName = env.ANDROID_PACKAGE_NAME?.trim() || "com.radr.app";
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

    const subjectId =
      verdict?.requestDetails?.nonce?.trim() ||
      `play-integrity:${packageName}`;
    return {
      valid: true,
      subjectId,
      appId: packageName,
      provider: "play_integrity",
      expiresAtEpochSec: Math.floor((timestampMs + PLAY_INTEGRITY_MAX_AGE_MS) / 1000),
    };
  }
}
