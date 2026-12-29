import { sha256Hex } from "../crypto.js";
import { HttpError, type AttestationVerifier, type AuthContext, type Env } from "../types.js";
import { parseJsonBodyLimited } from "../validation.js";

const DELETE_ACCOUNT_URL = "https://identitytoolkit.googleapis.com/v1/accounts:delete";
const API_KEY_PATTERN = /^[A-Za-z0-9_-]{20,100}$/;

// No proof of the app is asked: whoever holds the ID token can delete the account at Firebase anyway, and a rider must not be kept from it.
export async function authenticateRider(
  request: Request, env: Env, attestationVerifier: AttestationVerifier, nowMs: number
): Promise<AuthContext> {
  const rider = await attestationVerifier.verify(request, env, nowMs, true);
  if (!rider.valid || !rider.subjectId || !rider.riderVerified) {
    throw new HttpError(401, "RIDER_REQUIRED", rider.reason ?? "Verified rider required");
  }
  return {
    subjectId: rider.subjectId,
    subjectHash: await sha256Hex(rider.subjectId),
    tier: "FREE",
    entitlementCached: false,
  };
}

// Firebase goes first. Erasing the counters of an account that stays would hand out the free quota again.
export async function handleDeleteAccount(
  request: Request, ctx: AuthContext, env: Env, fetcher: typeof fetch
): Promise<Response> {
  const body = await parseJsonBodyLimited(request, 1024) as { apiKey?: unknown } | null;
  // The key is public and part of every app. Firebase refuses it when it belongs to another project than the token.
  const apiKey = body?.apiKey;
  if (typeof apiKey !== "string" || !API_KEY_PATTERN.test(apiKey)) {
    throw new HttpError(400, "INVALID_REQUEST", "apiKey is required");
  }
  const idToken = request.headers.get("Authorization")!.trim().replace(/^Bearer\s+/i, "");

  let status: number;
  let code: string | undefined;
  try {
    const response = await fetcher(DELETE_ACCOUNT_URL, {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Goog-Api-Key": apiKey },
      body: JSON.stringify({ idToken }),
    });
    status = response.status;
    if (!response.ok) {
      const error = await response.json<{ error?: { message?: unknown } }>().catch(() => null);
      code = String(error?.error?.message ?? "").split(":")[0]!.trim();
    }
  } catch {
    throw new HttpError(502, "ACCOUNT_DELETION_FAILED", "Firebase could not be reached");
  }
  if (code === "CREDENTIAL_TOO_OLD_LOGIN_AGAIN" || code === "INVALID_ID_TOKEN" || code === "TOKEN_EXPIRED") {
    throw new HttpError(401, "SIGN_IN_AGAIN", "Sign in again to delete the account");
  }
  // The account can be gone already, when an earlier answer got lost or erasing failed. Then only the rest is left to do.
  if (code !== "USER_NOT_FOUND" && (status < 200 || status > 299)) {
    throw new HttpError(502, "ACCOUNT_DELETION_FAILED", "Firebase did not delete the account");
  }
  await env.SUBJECT_QUOTA.getByName(ctx.subjectHash).erase();
  return new Response(null, { status: 204 });
}
