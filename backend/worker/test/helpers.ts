import { vi } from "vitest";
import { SubjectQuota } from "../src/subject-quota.js";

vi.mock("cloudflare:workers", () => ({
  DurableObject: class {
    constructor(protected ctx: DurableObjectState) {}
  },
}));

import type {
  AttestationResult,
  AttestationVerifier,
  CatalogDocument,
  Env,
  PlayBillingVerifier,
  PlayPurchaseInput,
  PrivacySafeLogEvent,
  PrivacySafeLogger,
  PurchaseVerificationResult,
} from "../src/types.js";

interface StoredKvItem {
  value: string;
  expiresAtMs?: number;
}

export class InMemoryKVNamespace {
  private readonly store = new Map<string, StoredKvItem>();
  private readonly now: () => number;

  constructor(now: () => number = () => Date.now()) {
    this.now = now;
  }

  async get(key: string, type?: "text" | "json"): Promise<unknown> {
    const entry = this.store.get(key);
    if (!entry) return null;
    if (entry.expiresAtMs !== undefined && this.now() >= entry.expiresAtMs) {
      this.store.delete(key);
      return null;
    }
    if (type === "json") {
      return JSON.parse(entry.value);
    }
    return entry.value;
  }

  async put(
    key: string,
    value: string,
    options?: { expirationTtl?: number }
  ): Promise<void> {
    const expiresAtMs =
      options?.expirationTtl !== undefined
        ? this.now() + options.expirationTtl * 1000
        : undefined;
    this.store.set(key, { value, expiresAtMs });
  }

  async delete(key: string): Promise<void> {
    this.store.delete(key);
  }

  keys(): string[] {
    return Array.from(this.store.keys());
  }
}

export class InMemoryR2Bucket {
  private readonly objects = new Map<string, string>();

  seedJson(key: string, value: unknown): void {
    this.objects.set(key, JSON.stringify(value));
  }

  async get(key: string): Promise<{ json: () => Promise<unknown>; text: () => Promise<string> } | null> {
    const raw = this.objects.get(key);
    if (raw === undefined) return null;
    return {
      json: async () => JSON.parse(raw),
      text: async () => raw,
    };
  }
}

export class StubAttestationVerifier implements AttestationVerifier {
  private readonly tokens = new Map<string, AttestationResult>();

  allowToken(token: string, subjectId: string, provider: "firebase_app_check" | "play_integrity" = "firebase_app_check"): void {
    this.tokens.set(token, {
      valid: true,
      subjectId,
      riderVerified: true,
      appId: "net.techbuz.ridehud",
      provider,
      expiresAtEpochSec: Math.floor(Date.now() / 1000) + 3600,
    });
  }

  async verify(request: Request): Promise<AttestationResult> {
    const token =
      request.headers.get("X-Firebase-AppCheck")?.trim() ||
      request.headers.get("Authorization")?.replace(/^Bearer\s+/i, "").trim() ||
      request.headers.get("X-Play-Integrity-Token")?.trim();
    if (!token) {
      return { valid: false, reason: "Missing attestation token" };
    }
    return (
      this.tokens.get(token) ?? {
        valid: false,
        reason: "Invalid stub attestation token",
      }
    );
  }
}

export class StubPlayBillingVerifier implements PlayBillingVerifier {
  readonly calls: PlayPurchaseInput[] = [];
  private readonly receipts = new Map<string, PurchaseVerificationResult>();

  allowReceipt(purchaseToken: string, result: PurchaseVerificationResult): void {
    this.receipts.set(purchaseToken, result);
  }

  async verifyPurchase(input: PlayPurchaseInput): Promise<PurchaseVerificationResult> {
    this.calls.push(input);
    return (
      this.receipts.get(input.purchaseToken) ?? {
        valid: false,
        tier: "FREE",
        reason: "Unknown purchase token",
      }
    );
  }
}

export class MemoryLogger implements PrivacySafeLogger {
  readonly events: PrivacySafeLogEvent[] = [];

  log(event: PrivacySafeLogEvent): void {
    this.events.push(event);
  }

  serialized(): string {
    return JSON.stringify(this.events);
  }
}

export const BUILD_DATE = "2026-12-01T00:00:00Z";
export const LATEST = "catalog/v1/catalog.json";
export const QUARTERLY = "catalog/v1/quarterly.json";

const launchRegions = [
  ["in-karnataka", "Karnataka", "IN-KA", [74.0, 11.5, 78.6, 18.5]],
  ["in-kerala", "Kerala", "IN-KL", [74.8, 8.2, 77.5, 12.8]],
  ["in-tamil-nadu", "Tamil Nadu", "IN-TN", [76.2, 8.0, 80.4, 13.6]],
] as const;

export function publish(
  bucket: InMemoryR2Bucket,
  buildDate = BUILD_DATE,
  catalogKey = LATEST,
  prefix = ""
) {
  const buildId = buildDate.replace(/[-:]/g, "");
  const catalog: CatalogDocument = {
    schema_version: 1,
    generated_at: buildDate,
    regions: launchRegions.map(([region_id, display_name, code, bbox]) => ({
      region_id, display_name, country_code: "IN", subdivision_codes: [code], bbox: [...bbox],
      build_id: buildId, build_date: buildDate, osm_timestamp: buildDate,
      manifest_key: `packs/${region_id}/${buildId}/manifest.json`,
      download_bytes: 313_000_000, install_bytes: 450_000_000, tier: "free",
    })),
  };
  bucket.seedJson(prefix + catalogKey, catalog);
  for (const { manifest_key, download_bytes, install_bytes, tier, ...metadata } of catalog.regions) {
    bucket.seedJson(prefix + manifest_key, {
      schema_version: 1,
      ...metadata,
      attribution: "OpenStreetMap contributors",
      builder: { pipeline_version: "1" },
      files: [
        {
          filename: "map.pmtiles", role: "map", sha256: "a".repeat(64), compression: "none",
          compressed_bytes: 210_000_000, uncompressed_bytes: 210_000_000, content: { maxzoom: 14 },
        },
        {
          filename: "valhalla_tiles.tar.zst", role: "routing", sha256: "b".repeat(64), compression: "zstd",
          compressed_bytes: 85_000_000, uncompressed_bytes: 190_000_000, uncompressed_sha256: "c".repeat(64),
        },
        {
          filename: "places.sqlite.zst", role: "search", sha256: "d".repeat(64), compression: "zstd",
          compressed_bytes: 18_000_000, uncompressed_bytes: 50_000_000, uncompressed_sha256: "e".repeat(64),
        },
      ],
    });
  }
  return catalog;
}

export function createTestEnv(
  now: () => number,
  overrides?: Partial<Env>
): {
  env: Env;
  entitlementKv: InMemoryKVNamespace;
  bucket: InMemoryR2Bucket;
} {
  const entitlementKv = new InMemoryKVNamespace(now);
  const subjects = new Map<string, SubjectQuota>();
  const quotas = {
    getByName(id: string) {
      if (!subjects.has(id)) {
        const data = new Map<string, unknown>();
        const kv = {
          get: (key: string) => structuredClone(data.get(key)),
          put: (key: string, value: unknown) => data.set(key, structuredClone(value)),
          delete: (key: string) => data.delete(key),
          list: ({ prefix }: { prefix: string }) => [...data].filter(([key]) => key.startsWith(prefix)),
        };
        const storage = {
          kv,
          setAlarm: async () => {},
          deleteAlarm: async () => {},
          deleteAll: async () => data.clear(),
        };
        subjects.set(id, new SubjectQuota({ storage } as unknown as DurableObjectState, { SUBJECT_QUOTA: quotas } as unknown as Env));
      }
      return subjects.get(id)!;
    },
  };
  const bucket = new InMemoryR2Bucket();
  publish(bucket);

  const env: Env = {
    REGION_BUCKET: bucket as unknown as R2Bucket,
    ENTITLEMENT_KV: entitlementKv as unknown as KVNamespace,
    SUBJECT_QUOTA: quotas as unknown as Env["SUBJECT_QUOTA"],
    // Rides are tested in Miniflare. Any use of the binding here is a mistake and throws.
    RIDE_ROOM: undefined as unknown as Env["RIDE_ROOM"],
    STADIA_MAPS_API_KEY: "test-stadia-secret-key-999",
    STADIA_API_BASE_URL: "https://api.stadiamaps.com",
    ENABLE_STADIA_TRAFFIC: "false",
    R2_ACCOUNT_ID: "acct1234567890",
    R2_ACCESS_KEY_ID: "AKIAEXAMPLEKEYID",
    R2_SECRET_ACCESS_KEY: "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
    R2_PRESIGN_TTL_SECONDS: "900",
    ENTITLEMENT_CACHE_TTL_SECONDS: "300",
    FREE_REGION_QUOTA: "2",
    FREE_MONTHLY_TRIAL_QUOTA: "15",
    FREE_RATE_LIMIT_PER_MIN: "30",
    PRO_RATE_LIMIT_PER_MIN: "60",
    FIREBASE_PROJECT_NUMBER: "123456789012",
    PLAY_PRO_SUBSCRIPTION_IDS: "ridehud_pro_annual",
    PLAY_PRO_LIFETIME_IDS: "ridehud_pro_lifetime",
    ANDROID_PACKAGE_NAME: "net.techbuz.ridehud",
    ...overrides,
  };

  return { env, entitlementKv, bucket };
}
