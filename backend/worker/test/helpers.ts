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
      appId: "com.radr.app",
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

export const SAMPLE_CATALOG: CatalogDocument = {
  schemaVersion: 1,
  generatedAt: "2026-12-01T00:00:00Z",
  regions: [
    {
      id: "in-tn",
      name: "Tamil Nadu",
      countryCode: "IN",
      bbox: [76.2, 8.0, 80.4, 13.6],
      quarterlyRelease: {
        releaseId: "2026-Q4",
        publishedAt: "2026-10-01T00:00:00Z",
        artifacts: {
          pmtiles: {
            objectKey: "regions/in-tn/2026-Q4/map.pmtiles",
            fileName: "in-tn-2026-Q4.pmtiles",
            sha256: "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            sizeBytes: 210_000_000,
          },
          valhalla: {
            objectKey: "regions/in-tn/2026-Q4/valhalla_tiles.tar.zst",
            fileName: "in-tn-2026-Q4-valhalla.tar.zst",
            sha256: "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            sizeBytes: 85_000_000,
          },
          places: {
            objectKey: "regions/in-tn/2026-Q4/places.sqlite.zst",
            fileName: "in-tn-2026-Q4-places.sqlite.zst",
            sha256: "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
            sizeBytes: 18_000_000,
          },
          manifest: {
            objectKey: "regions/in-tn/2026-Q4/manifest.json",
            fileName: "manifest.json",
            sha256: "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
            sizeBytes: 1_200,
          },
        },
      },
      monthlyRelease: {
        releaseId: "2026-12",
        publishedAt: "2026-12-01T00:00:00Z",
        artifacts: {
          pmtiles: {
            objectKey: "regions/in-tn/2026-12/map.pmtiles",
            fileName: "in-tn-2026-12.pmtiles",
            sha256: "1111111111111111111111111111111111111111111111111111111111111111",
            sizeBytes: 215_000_000,
          },
          valhalla: {
            objectKey: "regions/in-tn/2026-12/valhalla_tiles.tar.zst",
            fileName: "in-tn-2026-12-valhalla.tar.zst",
            sha256: "2222222222222222222222222222222222222222222222222222222222222222",
            sizeBytes: 87_000_000,
          },
          places: {
            objectKey: "regions/in-tn/2026-12/places.sqlite.zst",
            fileName: "in-tn-2026-12-places.sqlite.zst",
            sha256: "3333333333333333333333333333333333333333333333333333333333333333",
            sizeBytes: 19_000_000,
          },
          manifest: {
            objectKey: "regions/in-tn/2026-12/manifest.json",
            fileName: "manifest.json",
            sha256: "4444444444444444444444444444444444444444444444444444444444444444",
            sizeBytes: 1_240,
          },
        },
      },
    },
    {
      id: "in-ka",
      name: "Karnataka",
      countryCode: "IN",
      bbox: [74.0, 11.5, 78.6, 18.5],
      quarterlyRelease: {
        releaseId: "2026-Q4",
        publishedAt: "2026-10-01T00:00:00Z",
        artifacts: {
          pmtiles: {
            objectKey: "regions/in-ka/2026-Q4/map.pmtiles",
            fileName: "in-ka-2026-Q4.pmtiles",
            sha256: "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
            sizeBytes: 240_000_000,
          },
        },
      },
      monthlyRelease: {
        releaseId: "2026-12",
        publishedAt: "2026-12-01T00:00:00Z",
        artifacts: {
          pmtiles: {
            objectKey: "regions/in-ka/2026-12/map.pmtiles",
            fileName: "in-ka-2026-12.pmtiles",
            sha256: "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
            sizeBytes: 245_000_000,
          },
        },
      },
    },
    {
      id: "in-kl",
      name: "Kerala",
      countryCode: "IN",
      bbox: [74.8, 8.2, 77.5, 12.8],
      quarterlyRelease: {
        releaseId: "2026-Q4",
        publishedAt: "2026-10-01T00:00:00Z",
        artifacts: {
          pmtiles: {
            objectKey: "regions/in-kl/2026-Q4/map.pmtiles",
            fileName: "in-kl-2026-Q4.pmtiles",
            sha256: "9999999999999999999999999999999999999999999999999999999999999999",
            sizeBytes: 165_000_000,
          },
        },
      },
      monthlyRelease: {
        releaseId: "2026-12",
        publishedAt: "2026-12-01T00:00:00Z",
        artifacts: {
          pmtiles: {
            objectKey: "regions/in-kl/2026-12/map.pmtiles",
            fileName: "in-kl-2026-12.pmtiles",
            sha256: "8888888888888888888888888888888888888888888888888888888888888888",
            sizeBytes: 170_000_000,
          },
        },
      },
    },
  ],
};

export function createTestEnv(
  now: () => number,
  overrides?: Partial<Env>
): {
  env: Env;
  entitlementKv: InMemoryKVNamespace;
  quotaKv: InMemoryKVNamespace;
  bucket: InMemoryR2Bucket;
} {
  const entitlementKv = new InMemoryKVNamespace(now);
  const quotaKv = new InMemoryKVNamespace(now);
  const bucket = new InMemoryR2Bucket();
  bucket.seedJson("catalog.json", SAMPLE_CATALOG);

  const env: Env = {
    REGION_BUCKET: bucket as unknown as R2Bucket,
    ENTITLEMENT_KV: entitlementKv as unknown as KVNamespace,
    QUOTA_KV: quotaKv as unknown as KVNamespace,
    STADIA_MAPS_API_KEY: "test-stadia-secret-key-999",
    STADIA_API_BASE_URL: "https://api.stadiamaps.com",
    ENABLE_STADIA_TRAFFIC: "false",
    R2_ACCOUNT_ID: "acct1234567890",
    R2_ACCESS_KEY_ID: "AKIAEXAMPLEKEYID",
    R2_SECRET_ACCESS_KEY: "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
    R2_BUCKET_NAME: "radr-regions-private",
    R2_CATALOG_KEY: "catalog.json",
    R2_PRESIGN_TTL_SECONDS: "900",
    ENTITLEMENT_CACHE_TTL_SECONDS: "300",
    FREE_REGION_QUOTA: "2",
    FREE_MONTHLY_TRIAL_QUOTA: "15",
    FREE_RATE_LIMIT_PER_MIN: "30",
    PRO_RATE_LIMIT_PER_MIN: "60",
    FIREBASE_PROJECT_NUMBER: "123456789012",
    ANDROID_PACKAGE_NAME: "com.radr.app",
    ...overrides,
  };

  return { env, entitlementKv, quotaKv, bucket };
}
