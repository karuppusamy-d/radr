import { DurableObject } from "cloudflare:workers";
import type { RegionClaims } from "./quota.js";
import type { CatalogRegion, Env } from "./types.js";

type Counter = { window: number; used: number };
type CounterKey = "minute" | "month" | "billing" | "rideMinute" | "rideDay";

// Every request counts in one of these, so together they tell when the rider was last here.
const MINUTE_KEYS: CounterKey[] = ["minute", "billing", "rideMinute"];
const IDLE_MS = 365 * 86_400_000;

const MAX_BLOCKS = 200;
const BLOCKED = "blocked:";
const BLOCKED_BY = "blockedBy:";
type Block = { id: string; atMs: number };

// The account hashes this rider has blocked, and those that have blocked this rider.
export interface Apart { blocked: string[]; blockedBy: string[] }

// Each subject has one object. Synchronous storage keeps each check and write in one turn.
export class SubjectQuota extends DurableObject<Env> {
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
    if (MINUTE_KEYS.includes(key)) this.expireAfter(window * 60_000);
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

  // Accounts deleted at Firebase by hand never call erase, so what nobody uses goes by itself.
  override async alarm(): Promise<void> {
    const windows = MINUTE_KEYS.map((key) => this.ctx.storage.kv.get<Counter>(key)?.window ?? 0);
    const idleAt = Math.max(...windows) * 60_000 + IDLE_MS;
    if (idleAt > Date.now()) await this.ctx.storage.setAlarm(idleAt);
    else await this.erase();
  }

  // Riders from before this existed have counters but no alarm, so the counters cannot tell whether one is set.
  private expireAfter(nowMs: number): void {
    const kv = this.ctx.storage.kv;
    if (kv.get<boolean>("expires")) return;
    kv.put("expires", true);
    void this.ctx.storage.setAlarm(nowMs + IDLE_MS);
  }

  async erase(): Promise<void> {
    // First, so that a failure leaves the names needed to try again. Otherwise other accounts would keep this one's hash.
    const own = this.ctx.storage.kv.get<string>("subject");
    if (own) {
      const { blocked, blockedBy } = this.apart();
      await Promise.all([
        ...blocked.map((other) => this.of(other).dropBlockedBy(own)),
        ...blockedBy.map((other) => this.of(other).dropBlocked(own)),
      ]);
    }
    // At this compatibility date deleteAll keeps the alarm. It goes last, so that after a crash in between it still comes.
    await this.ctx.storage.deleteAll();
    await this.ctx.storage.deleteAlarm();
  }

  apart(): Apart {
    return { blocked: [...this.entries(BLOCKED).keys()], blockedBy: [...this.entries(BLOCKED_BY).keys()] };
  }

  blocks(): Block[] {
    return [...this.entries<Block>(BLOCKED).values()].sort((a, b) => b.atMs - a.atMs);
  }

  // Both accounts keep a note, so that a request to join only has to ask the account that sent it. False when the list is full.
  async block(own: string, other: string, id: string, atMs: number): Promise<boolean> {
    const kv = this.ctx.storage.kv;
    const key = BLOCKED + other;
    if (!kv.get(key) && this.entries(BLOCKED).size >= MAX_BLOCKS) return false;
    kv.put("subject", own);
    kv.put(key, { id, atMs } satisfies Block);
    await this.of(other).addBlockedBy(other, own, atMs);
    return true;
  }

  // The other account goes first. If it fails, the block is still in the list and can be taken back again.
  async unblock(id: string): Promise<void> {
    const kv = this.ctx.storage.kv;
    const own = kv.get<string>("subject");
    const other = [...this.entries<Block>(BLOCKED)].find(([, block]) => block.id === id)?.[0];
    if (!own || !other) return;
    await this.of(other).dropBlockedBy(own);
    kv.delete(BLOCKED + other);
  }

  addBlockedBy(own: string, by: string, nowMs: number): void {
    // The account may be deleted already, and nothing else would ever remove this note then.
    this.expireAfter(nowMs);
    this.ctx.storage.kv.put("subject", own);
    this.ctx.storage.kv.put(BLOCKED_BY + by, true);
  }

  dropBlockedBy(by: string): void {
    this.ctx.storage.kv.delete(BLOCKED_BY + by);
  }

  dropBlocked(other: string): void {
    this.ctx.storage.kv.delete(BLOCKED + other);
  }

  private of(subject: string) {
    return this.env.SUBJECT_QUOTA.getByName(subject);
  }

  private entries<T>(prefix: string): Map<string, T> {
    return new Map([...this.ctx.storage.kv.list<T>({ prefix })].map(([key, value]) => [key.slice(prefix.length), value]));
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
