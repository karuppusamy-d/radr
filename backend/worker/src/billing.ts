import { sha256Hex } from "./crypto.js";
import { getGoogleOAuthAccessToken } from "./google-auth.js";
import { enforceBillingLimit } from "./quota.js";
import {
  HttpError,
  parsePositiveInt,
  type AttestationResult,
  type AttestationVerifier,
  type AuthContext,
  type Env,
  type PlayBillingVerifier,
  type PlayPurchaseInput,
  type PurchaseVerificationResult,
  type RideHudTier,
} from "./types.js";

const DEFAULT_ENTITLEMENT_CACHE_TTL = 300;
const MIN_KV_TTL_SECONDS = 60;
// The app asks again after this, so an account taken off the list loses Pro within a day.
const GIVEN_PLAN_SECONDS = 24 * 60 * 60;

interface CachedEntitlement {
  tier: RideHudTier;
  expiresAtEpochSec: number;
}

interface SubscriptionsV2Response {
  subscriptionState?: string;
  externalAccountIdentifiers?: { obfuscatedExternalAccountId?: string };
  acknowledgementState?: string;
  lineItems?: Array<{
    productId?: string;
    expiryTime?: string;
  }>;
}

interface ProductPurchaseResponse {
  purchaseState?: number;
  obfuscatedExternalAccountId?: string;
  productId?: string;
  consumptionState?: number;
  acknowledgementState?: number;
}

function parseIdSet(raw: string | undefined): Set<string> {
  const entries = (raw ?? "")
    .split(",")
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
  return new Set(entries);
}

function configuredProduct(env: Env, id: string, type: string | undefined): boolean {
  const sub = parseIdSet(env.PLAY_PRO_SUBSCRIPTION_IDS).has(id);
  const life = parseIdSet(env.PLAY_PRO_LIFETIME_IDS).has(id);
  return sub !== life && (!type || type === (life ? "inapp" : "subscription"));
}

function billingUnavailable(): HttpError {
  return new HttpError(503, "BILLING_UNAVAILABLE", "Play Billing verification is temporarily unavailable");
}

async function readPurchase<T>(fetcher: typeof fetch, url: string, accessToken: string): Promise<T | null> {
  try {
    const response = await fetcher(url, { headers: { Authorization: `Bearer ${accessToken}` } });
    if ([400, 404, 410].includes(response.status)) return null;
    if (response.ok) return await response.json<T>();
  } catch {
    // A transport or decoding failure cannot establish that a receipt is invalid.
  }
  throw billingUnavailable();
}

async function acknowledge(fetcher: typeof fetch, url: string, token: string) {
  const response = await fetcher(url + ":acknowledge", {
    method: "POST",
    headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" },
    body: "{}",
  }).catch(() => null);
  if (!response?.ok) throw billingUnavailable();
}

// Verifies Google Play subscriptions and lifetime one-time unlocks via the Play Developer API.
export class GooglePlayBillingVerifier implements PlayBillingVerifier {
  private readonly fetcher: typeof fetch;

  constructor(fetcher: typeof fetch = fetch) {
    this.fetcher = fetcher;
  }

  async verifyPurchase(
    input: PlayPurchaseInput,
    env: Env,
    nowMs: number
  ): Promise<PurchaseVerificationResult> {
    const packageName = env.ANDROID_PACKAGE_NAME?.trim() || "net.techbuz.ridehud";
    const subProductIds = parseIdSet(env.PLAY_PRO_SUBSCRIPTION_IDS);
    const lifetimeProductIds = parseIdSet(env.PLAY_PRO_LIFETIME_IDS);
    if (!subProductIds.size && !lifetimeProductIds.size) throw billingUnavailable();
    if (!input.subjectHash || (input.productId && !configuredProduct(env, input.productId, input.purchaseType))) {
      return { valid: false, tier: "FREE" };
    }

    const accessToken = await getGoogleOAuthAccessToken(
      env,
      "https://www.googleapis.com/auth/androidpublisher",
      this.fetcher,
      nowMs
    ).catch(() => null);
    if (!accessToken) throw billingUnavailable();

    const isLifetime =
      input.purchaseType === "inapp" ||
      (input.productId !== undefined && lifetimeProductIds.has(input.productId));

    if (isLifetime) {
      const productId = input.productId?.trim();
      if (!productId || !lifetimeProductIds.has(productId)) {
        return { valid: false, tier: "FREE", reason: "Unknown lifetime product ID" };
      }
      const url = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${encodeURIComponent(
        packageName
      )}/purchases/products/${encodeURIComponent(productId)}/tokens/${encodeURIComponent(
        input.purchaseToken
      )}`;
      const body = await readPurchase<ProductPurchaseResponse>(this.fetcher, url, accessToken);
      if (!body) return { valid: false, tier: "FREE", reason: "Play product receipt check failed" };
      if (body.purchaseState !== 0 || body.consumptionState === 1 ||
          (body.productId !== undefined && body.productId !== productId) ||
          body.obfuscatedExternalAccountId !== input.subjectHash) {
        return { valid: false, tier: "FREE", reason: "Lifetime purchase is not active" };
      }
      if (body.acknowledgementState === 0) await acknowledge(this.fetcher, url, accessToken);
      else if (body.acknowledgementState !== 1) throw billingUnavailable();
      return {
        valid: true,
        tier: "PRO_LIFETIME",
        productId,
      };
    }

    const url = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${encodeURIComponent(
      packageName
    )}/purchases/subscriptionsv2/tokens/${encodeURIComponent(input.purchaseToken)}`;
    const body = await readPurchase<SubscriptionsV2Response>(this.fetcher, url, accessToken);
    if (!body) return { valid: false, tier: "FREE", reason: "Play subscription receipt check failed" };
    const activeState =
      body.subscriptionState === "SUBSCRIPTION_STATE_ACTIVE" ||
      body.subscriptionState === "SUBSCRIPTION_STATE_CANCELED" ||
      body.subscriptionState === "SUBSCRIPTION_STATE_IN_GRACE_PERIOD";
    if (!activeState || body.externalAccountIdentifiers?.obfuscatedExternalAccountId !== input.subjectHash) {
      return { valid: false, tier: "FREE", reason: "Subscription is not active" };
    }

    const activeLineItem = body.lineItems?.find((item) => {
      if (!item.productId || !configuredProduct(env, item.productId, "subscription")) return false;
      if (input.productId && item.productId !== input.productId) return false;
      if (!item.expiryTime) return false;
      const expiryMs = Date.parse(item.expiryTime);
      return Number.isFinite(expiryMs) && expiryMs > nowMs;
    });
    if (!activeLineItem?.expiryTime || !activeLineItem.productId) {
      return { valid: false, tier: "FREE", reason: "No active Pro subscription line item" };
    }

    const expiresAtEpochSec = Math.floor(Date.parse(activeLineItem.expiryTime) / 1000);
    if (body.acknowledgementState === "ACKNOWLEDGEMENT_STATE_PENDING") {
      const ackUrl = url.replace("/subscriptionsv2/", "/subscriptions/" + encodeURIComponent(activeLineItem.productId) + "/");
      await acknowledge(this.fetcher, ackUrl, accessToken);
    } else if (body.acknowledgementState !== "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED") {
      throw billingUnavailable();
    }

    return {
      valid: true,
      tier: "PRO_SUBSCRIPTION",
      productId: activeLineItem.productId,
      expiresAtEpochSec,
    };
  }
}

// Staging testers and the account for Google's reviewers. A receipt goes first, so testers can still test buying.
function hasProWithoutPurchase(subjectHash: string, attestation: AttestationResult, env: Env): boolean {
  return attestation.riderVerified === true && (env.TESTER_SUBJECT_HASHES ?? "").split(",").includes(subjectHash);
}

export async function authenticateAndResolveEntitlement(
  request: Request,
  env: Env,
  attestationVerifier: AttestationVerifier,
  playBillingVerifier: PlayBillingVerifier,
  nowMs: number,
  refresh = false
): Promise<AuthContext> {
  const attestation = await attestationVerifier.verify(request, env, nowMs);
  if (!attestation.valid || !attestation.subjectId || !attestation.provider) {
    throw new HttpError(
      401,
      "ATTESTATION_FAILED",
      attestation.reason ?? "Client attestation failed"
    );
  }

  const subjectHash = await sha256Hex(attestation.subjectId);
  const purchaseToken = request.headers.get("X-Play-Purchase-Token")?.trim();
  const productId = request.headers.get("X-Play-Product-Id")?.trim() || undefined;
  const rawType = request.headers.get("X-Play-Purchase-Type")?.trim().toLowerCase();
  const purchaseType =
    rawType === "inapp" || rawType === "subscription" ? rawType : undefined;

  // Legacy app IDs and caller-chosen Integrity nonces cannot establish ownership.
  if ((refresh || purchaseToken) && attestation.riderVerified !== true) {
    throw new HttpError(401, "RIDER_REQUIRED", "Verified rider required");
  }
  if (rawType && !purchaseType) throw new HttpError(400, "INVALID_TYPE", "Invalid purchase type");
  // With no product either, the app only asks which plan the rider has.
  const isCheckout = refresh && !purchaseToken && (productId !== undefined || rawType !== undefined);
  if (isCheckout && (!productId || !purchaseType ||
      !configuredProduct(env, productId, purchaseType) ||
      !env.GOOGLE_SERVICE_ACCOUNT_EMAIL?.trim() || !env.GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY?.trim())) {
    throw billingUnavailable();
  }

  // Avoid extra Play Billing calls when no receipt token is attached.
  if (!purchaseToken) {
    const isGiven = hasProWithoutPurchase(subjectHash, attestation, env);
    return {
      subjectId: attestation.subjectId,
      subjectHash,
      tier: isGiven ? "PRO_SUBSCRIPTION" : "FREE",
      expiresAtEpochSec: isGiven ? Math.floor(nowMs / 1000) + GIVEN_PLAN_SECONDS : undefined,
      attestationProvider: attestation.provider,
      entitlementCached: false,
    };
  }

  const receiptDigest = await sha256Hex(
    JSON.stringify([purchaseToken, productId, purchaseType, env.PLAY_PRO_SUBSCRIPTION_IDS, env.PLAY_PRO_LIFETIME_IDS])
  );
  const cacheKey = `ent:v2:${subjectHash}:${receiptDigest}`;
  const nowSec = Math.floor(nowMs / 1000);

  const cached = refresh ? null : await env.ENTITLEMENT_KV.get<CachedEntitlement>(cacheKey, "json");
  if (cached && cached.expiresAtEpochSec > nowSec) {
    return {
      subjectId: attestation.subjectId,
      subjectHash,
      tier: cached.tier,
      attestationProvider: attestation.provider,
      entitlementCached: true,
    };
  }

  await enforceBillingLimit(subjectHash, env, nowMs);
  const result = await playBillingVerifier.verifyPurchase(
    { purchaseToken, productId, purchaseType, subjectHash },
    env,
    nowMs
  );
  const tier: RideHudTier = result.valid ? result.tier : "FREE";

  const configuredTtl = parsePositiveInt(
    env.ENTITLEMENT_CACHE_TTL_SECONDS,
    DEFAULT_ENTITLEMENT_CACHE_TTL,
    MIN_KV_TTL_SECONDS,
    3600
  );
  // KV must retain entries for at least 60 seconds. Authorization ends at the actual paid expiry.
  const effectiveTtl = result.valid
    ? Math.min(configuredTtl, (result.expiresAtEpochSec ?? nowSec + configuredTtl) - nowSec)
    : MIN_KV_TTL_SECONDS;
  await env.ENTITLEMENT_KV.put(
    cacheKey,
    JSON.stringify({
      tier,
      expiresAtEpochSec: nowSec + effectiveTtl,
    } satisfies CachedEntitlement),
    { expirationTtl: Math.max(MIN_KV_TTL_SECONDS, effectiveTtl) }
  );

  return {
    subjectId: attestation.subjectId,
    subjectHash,
    tier,
    expiresAtEpochSec: result.valid ? result.expiresAtEpochSec : undefined,
    attestationProvider: attestation.provider,
    entitlementCached: false,
  };
}
