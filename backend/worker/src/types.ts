import type { RideRoom } from "./ride-room.js";
import type { SubjectQuota } from "./subject-quota.js";

// Member and key numbers of a ride are one byte in the position record.
export const MAX_RIDE_NUMBER = 255;

export type RideHudTier = "FREE" | "PRO_SUBSCRIPTION" | "PRO_LIFETIME";
export type UpdateCadence = "quarterly" | "monthly";
export type ArtifactKind = "pmtiles" | "valhalla" | "places" | "manifest";

export interface Env {
  REGION_BUCKET: R2Bucket;
  ENTITLEMENT_KV: KVNamespace;
  SUBJECT_QUOTA: DurableObjectNamespace<SubjectQuota>;
  RIDE_ROOM: DurableObjectNamespace<RideRoom>;
  RIDES_ENABLED?: string;

  STADIA_MAPS_API_KEY: string;
  STADIA_API_BASE_URL?: string;
  ENABLE_STADIA_TRAFFIC?: string;

  R2_ACCOUNT_ID: string;
  R2_ACCESS_KEY_ID: string;
  R2_SECRET_ACCESS_KEY: string;
  R2_BUCKET_NAME?: string;
  R2_CATALOG_KEY?: string;
  R2_QUARTERLY_CATALOG_KEY?: string;
  R2_PREFIX?: string;
  R2_PRESIGN_TTL_SECONDS?: string;

  FIREBASE_PROJECT_ID?: string;
  FIREBASE_APP_ID?: string;
  FIREBASE_PROJECT_NUMBER?: string;
  FIREBASE_APP_CHECK_JWKS_URL?: string;
  ANDROID_PACKAGE_NAME?: string;
  GOOGLE_SERVICE_ACCOUNT_EMAIL?: string;
  GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY?: string;
  PLAY_PRO_SUBSCRIPTION_IDS?: string;
  PLAY_PRO_LIFETIME_IDS?: string;

  ENTITLEMENT_CACHE_TTL_SECONDS?: string;
  FREE_REGION_QUOTA?: string;
  FREE_MONTHLY_TRIAL_QUOTA?: string;
  FREE_RATE_LIMIT_PER_MIN?: string;
  PRO_RATE_LIMIT_PER_MIN?: string;
  TESTER_SUBJECT_HASHES?: string;
}

export interface AttestationResult {
  valid: boolean;
  subjectId?: string;
  riderVerified?: boolean;
  appId?: string;
  provider?: "firebase_app_check" | "play_integrity";
  expiresAtEpochSec?: number;
  reason?: string;
}

export interface AttestationVerifier {
  // With riderOnly the ID token is enough, without a proof of the app.
  verify(request: Request, env: Env, nowMs: number, riderOnly?: boolean): Promise<AttestationResult>;
}

export interface PlayPurchaseInput {
  subjectHash: string;
  purchaseToken: string;
  productId?: string;
  purchaseType?: "subscription" | "inapp";
}

export interface PurchaseVerificationResult {
  valid: boolean;
  tier: RideHudTier;
  productId?: string;
  expiresAtEpochSec?: number;
  reason?: string;
}

export interface PlayBillingVerifier {
  verifyPurchase(
    input: PlayPurchaseInput,
    env: Env,
    nowMs: number
  ): Promise<PurchaseVerificationResult>;
}

export interface AuthContext {
  subjectId: string;
  subjectHash: string;
  tier: RideHudTier;
  // Missing where only the rider was checked, not the app.
  attestationProvider?: "firebase_app_check" | "play_integrity";
  entitlementCached: boolean;
  expiresAtEpochSec?: number;
}

export interface RegionArtifact {
  filename: string;
  role: "map" | "routing" | "search";
  sha256: string;
  uncompressed_sha256?: string;
  compressed_bytes: number;
  uncompressed_bytes: number;
  compression: "none" | "zstd";
  content?: Record<string, unknown>;
}

interface PackMetadata {
  region_id: string;
  display_name: string;
  country_code: string;
  subdivision_codes?: string[];
  bbox: number[];
  build_id: string;
  build_date: string;
  osm_timestamp: string;
}

export interface PackManifest extends PackMetadata {
  schema_version: 1;
  files: RegionArtifact[];
}

export interface CatalogRegion extends PackMetadata {
  manifest_key: string;
  download_bytes: number;
  install_bytes: number;
  tier: "free" | "pro";
}

export interface CatalogDocument {
  schema_version: 1;
  generated_at: string;
  regions: CatalogRegion[];
}

export interface PrivacySafeLogEvent {
  level: "info" | "warn" | "error";
  requestId: string;
  method: string;
  route: string;
  status: number;
  durationMs: number;
  tier?: RideHudTier;
  subjectHashPrefix?: string;
  errorCode?: string;
  cached?: boolean;
  note?: string;
}

export interface PrivacySafeLogger {
  log(event: PrivacySafeLogEvent): void;
}

export interface WorkerDependencies {
  attestationVerifier: AttestationVerifier;
  playBillingVerifier: PlayBillingVerifier;
  fetcher: typeof fetch;
  now: () => number;
  logger: PrivacySafeLogger;
}

export class HttpError extends Error {
  readonly status: number;
  readonly code: string;
  readonly details?: Record<string, unknown>;
  readonly headers?: Record<string, string>;

  constructor(
    status: number,
    code: string,
    message: string,
    details?: Record<string, unknown>,
    headers?: Record<string, string>
  ) {
    super(message);
    this.status = status;
    this.code = code;
    this.details = details;
    this.headers = headers;
  }
}

export function parsePositiveInt(
  raw: string | undefined,
  fallback: number,
  min = 1,
  max = Number.MAX_SAFE_INTEGER
): number {
  if (!raw) return fallback;
  const parsed = Number.parseInt(raw.trim(), 10);
  if (!Number.isFinite(parsed) || parsed < min) return fallback;
  return Math.min(parsed, max);
}

export function parseBoolFlag(raw: string | undefined, fallback = false): boolean {
  if (!raw) return fallback;
  const normalized = raw.trim().toLowerCase();
  if (normalized === "true" || normalized === "1") return true;
  if (normalized === "false" || normalized === "0") return false;
  return fallback;
}
