import { DurableObject } from "cloudflare:workers";
import type { RegionClaims } from "./quota.js";
import type { CatalogRegion } from "./types.js";

type Counter = { window: number; used: number };
type CounterKey = "minute" | "month" | "billing" | "rideMinute" | "rideDay";

// Each subject has one object. Synchronous storage keeps each check and write in one turn.
export class SubjectQuota extends DurableObject {
  reserveBilling(window: number, limit: number, requestCeiling: number): number | null {
    // No verified outcome can permit this request once both tier limits are exhausted.
    const requests = this.ctx.storage.kv.get<Counter>("minute");
    if (requests && (requests.window > window ||
        (requests.window === window && requests.used >= requestCeiling))) return null;
    return this.reserve("billing", window, limit);
  }

  reserve(key: CounterKey, window: number, limit: number): number | null {
    const kv = this.ctx.storage.kv;
    const counter = kv.get<Counter>(key);
    if (counter && counter.window > window) return null;
    const used = counter?.window === window ? counter.used : 0;
    if (used >= limit) return null;
    kv.put(key, { window, used: used + 1 });
    return used + 1;
  }

  refund(window: number, key: "month" | "rideDay" = "month"): void {
    const kv = this.ctx.storage.kv;
    const counter = kv.get<Counter>(key);
    if (counter?.window === window && counter.used > 0) {
      kv.put(key, { window, used: counter.used - 1 });
    }
  }

  claims(): RegionClaims {
    return this.ctx.storage.kv.get<RegionClaims>("regions") ?? {};
  }

  claim(region: CatalogRegion, limit: number, expectedBuild?: string): RegionClaims | "full" | "changed" {
    const claims = this.claims();
    const previous = claims[region.region_id];
    if (previous?.build_id === region.build_id) return claims;
    if (!previous && Object.keys(claims).length >= limit) return "full";
    // A concurrent grant may have moved the pin while this request was reading R2.
    if (previous?.build_id !== expectedBuild) return "changed";
    claims[region.region_id] = region;
    this.ctx.storage.kv.put("regions", claims);
    return claims;
  }
}
