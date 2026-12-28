import {
  HttpError,
  parsePositiveInt,
  type AuthContext,
  type Env,
  type CatalogRegion,
  type RideHudTier,
} from "./types.js";

const DEFAULT_FREE_RATE_LIMIT_PER_MIN = 12;
const DEFAULT_PRO_RATE_LIMIT_PER_MIN = 60;
const DEFAULT_FREE_MONTHLY_TRIAL_QUOTA = 15;
const DEFAULT_FREE_REGION_QUOTA = 2;
const RIDE_RATE_LIMIT_PER_MIN = 60;
const NEW_RIDES_PER_DAY = 10;
const DAY_MS = 86_400_000;

export interface RateLimitDecision {
  allowed: boolean;
  limit: number;
  remaining: number;
  retryAfterSeconds: number;
}

export interface TrialQuotaStatus {
  unlimited: boolean;
  limit: number | null;
  used: number;
  remaining: number | null;
  resetAt: string;
}

export type RegionClaims = Record<string, CatalogRegion>;

export function isR2ProTier(tier: RideHudTier): boolean {
  return tier === "PRO_SUBSCRIPTION" || tier === "PRO_LIFETIME";
}

// Lifetime covers offline/R2 features, not ongoing hosted Stadia Maps API calls.
export function isStadiaProTier(tier: RideHudTier): boolean {
  return tier === "PRO_SUBSCRIPTION";
}

function minuteLimits(env: Env) {
  return {
    free: parsePositiveInt(env.FREE_RATE_LIMIT_PER_MIN, DEFAULT_FREE_RATE_LIMIT_PER_MIN, 1, 120),
    pro: parsePositiveInt(env.PRO_RATE_LIMIT_PER_MIN, DEFAULT_PRO_RATE_LIMIT_PER_MIN, 1, 600),
  };
}

// The tier is unknown before Publisher responds. Count attempts independently, including failures.
export async function enforceBillingLimit(subjectHash: string, env: Env, nowMs: number): Promise<void> {
  const { free, pro } = minuteLimits(env);
  const limit = Math.min(free, pro);
  const subject = env.SUBJECT_QUOTA.getByName(subjectHash);
  const next = await subject.reserveBilling(Math.floor(nowMs / 60_000), limit, Math.max(free, pro));
  rateDecision(next, limit, nowMs);
}

export async function enforceRateLimit(
  ctx: AuthContext,
  env: Env,
  nowMs: number
): Promise<RateLimitDecision> {
  const { free, pro } = minuteLimits(env);
  const limit = isR2ProTier(ctx.tier) ? pro : free;
  const subject = env.SUBJECT_QUOTA.getByName(ctx.subjectHash);
  const next = await subject.reserve("minute", Math.floor(nowMs / 60_000), limit);
  return rateDecision(next, limit, nowMs);
}

// Reconnecting in weak signal must not use up the requests a rider needs for routes and maps.
export async function enforceRideRateLimit(ctx: AuthContext, env: Env, nowMs: number): Promise<RateLimitDecision> {
  const subject = env.SUBJECT_QUOTA.getByName(ctx.subjectHash);
  const next = await subject.reserve("rideMinute", Math.floor(nowMs / 60_000), RIDE_RATE_LIMIT_PER_MIN);
  return rateDecision(next, RIDE_RATE_LIMIT_PER_MIN, nowMs);
}

export async function reserveNewRide(ctx: AuthContext, env: Env, nowMs: number): Promise<{ refund: () => Promise<void> }> {
  const day = Math.floor(nowMs / DAY_MS);
  const subject = env.SUBJECT_QUOTA.getByName(ctx.subjectHash);
  if (await subject.reserve("rideDay", day, NEW_RIDES_PER_DAY) === null) {
    const retryAfterSeconds = Math.ceil(((day + 1) * DAY_MS - nowMs) / 1000);
    throw new HttpError(
      429, "RIDE_QUOTA_EXCEEDED", "Too many new rides today",
      { limit: NEW_RIDES_PER_DAY, retryAfterSeconds }, { "Retry-After": String(retryAfterSeconds) }
    );
  }
  return { refund: () => subject.refund(day, "rideDay") };
}

function rateDecision(next: number | null, limit: number, nowMs: number): RateLimitDecision {
  const secondsIntoWindow = Math.floor((nowMs % 60_000) / 1000);
  const retryAfterSeconds = Math.max(1, 60 - secondsIntoWindow);
  if (next === null) {
    throw new HttpError(
      429,
      "RATE_LIMIT_EXCEEDED",
      "Too many requests. Please wait before retrying.",
      { limit, retryAfterSeconds },
      {
        "Retry-After": String(retryAfterSeconds),
        "X-RateLimit-Limit": String(limit),
        "X-RateLimit-Remaining": "0",
      }
    );
  }

  return {
    allowed: true,
    limit,
    remaining: Math.max(0, limit - next),
    retryAfterSeconds,
  };
}

export async function reserveStadiaTrialQuota(
  ctx: AuthContext,
  env: Env,
  nowMs: number
): Promise<{ status: TrialQuotaStatus; refund: () => Promise<void> }> {
  const now = new Date(nowMs);
  const nextMonth = Date.UTC(now.getUTCFullYear(), now.getUTCMonth() + 1, 1);
  const resetAt = new Date(nextMonth).toISOString();

  if (isStadiaProTier(ctx.tier)) {
    return {
      status: {
        unlimited: true,
        limit: null,
        used: 0,
        remaining: null,
        resetAt,
      },
      refund: async () => {},
    };
  }

  const limit = parsePositiveInt(
    env.FREE_MONTHLY_TRIAL_QUOTA,
    DEFAULT_FREE_MONTHLY_TRIAL_QUOTA,
    1,
    100
  );
  const subject = env.SUBJECT_QUOTA.getByName(ctx.subjectHash);
  const next = await subject.reserve("month", nextMonth, limit);
  if (next === null) {
    throw new HttpError(
      429,
      "TRIAL_QUOTA_EXCEEDED",
      "Monthly free online trial quota reached. Use downloaded offline regions or upgrade to RideHud Pro.",
      { limit, used: limit, remaining: 0, resetAt },
      {
        "X-RideHud-Quota-Limit": String(limit),
        "X-RideHud-Quota-Remaining": "0",
        "X-RideHud-Quota-Reset": resetAt,
      }
    );
  }

  return {
    status: {
      unlimited: false,
      limit,
      used: next,
      remaining: Math.max(0, limit - next),
      resetAt,
    },
    refund: () => subject.refund(nextMonth),
  };
}

export function getFreeRegionLimit(env: Env): number {
  return parsePositiveInt(env.FREE_REGION_QUOTA, DEFAULT_FREE_REGION_QUOTA, 1, 2);
}

export async function getClaims(ctx: AuthContext, env: Env): Promise<RegionClaims> {
  if (isR2ProTier(ctx.tier)) return {};
  return env.SUBJECT_QUOTA.getByName(ctx.subjectHash).claims();
}

export function entitledBuild(
  latest: CatalogRegion,
  claimed: CatalogRegion | undefined,
  nowMs: number
): CatalogRegion {
  if (!claimed) return latest;
  // Pin the whole catalog entry so a newer build cannot change the displayed sizes or OSM date.
  const eligibleAt = Date.parse(claimed.build_date) + 90 * 86_400_000;
  if (nowMs < eligibleAt || latest.build_id <= claimed.build_id) return claimed;
  return latest;
}

export function regionQuota(ctx: AuthContext, env: Env, claims: RegionClaims) {
  if (isR2ProTier(ctx.tier)) {
    return { unlimited: true, max_regions: null, update_cadence: "monthly" } as const;
  }
  const limit = getFreeRegionLimit(env);
  const ids = Object.keys(claims).sort();
  return {
    unlimited: false,
    max_regions: limit,
    used_regions: ids.length,
    remaining_regions: Math.max(0, limit - ids.length),
    claimed_region_ids: ids,
    update_cadence: "quarterly",
  } as const;
}

export async function claimRegion(
  ctx: AuthContext,
  env: Env,
  region: CatalogRegion,
  expectedBuild?: string
) {
  if (isR2ProTier(ctx.tier)) return regionQuota(ctx, env, {});
  const claims = await env.SUBJECT_QUOTA.getByName(ctx.subjectHash)
    .claim(region, getFreeRegionLimit(env), expectedBuild);
  if (claims === "full") {
    throw new HttpError(403, "REGION_QUOTA_EXCEEDED", "Free region limit reached");
  }
  if (claims === "changed") {
    throw new HttpError(409, "REGION_BUILD_CHANGED", "Refresh the region manifest and retry");
  }
  return regionQuota(ctx, env, claims);
}
