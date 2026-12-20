import { DurableObject } from "cloudflare:workers";
import type { RegionClaims } from "./quota.js";
import type { CatalogRegion } from "./types.js";

type Counter = { window: number; used: number };

// Each subject has one object. Synchronous storage keeps each check and write in one turn.
export class SubjectQuota extends DurableObject {
  reserve(key: "minute" | "month", window: number, limit: number): number | null {
    const kv = this.ctx.storage.kv;
    const counter = kv.get<Counter>(key);
    if (counter && counter.window > window) return null;
    const used = counter?.window === window ? counter.used : 0;
    if (used >= limit) return null;
    kv.put(key, { window, used: used + 1 });
    return used + 1;
  }

  refund(month: number): void {
    const kv = this.ctx.storage.kv;
    const counter = kv.get<Counter>("month");
    if (counter?.window === month && counter.used > 0) {
      kv.put("month", { window: month, used: counter.used - 1 });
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
