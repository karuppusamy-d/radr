import {
  HttpError,
  parsePositiveInt,
  type AuthContext,
  type Env,
  type RadrTier,
} from "./types.js";

const DEFAULT_FREE_RATE_LIMIT_PER_MIN = 12;
const DEFAULT_PRO_RATE_LIMIT_PER_MIN = 60;
const DEFAULT_FREE_MONTHLY_TRIAL_QUOTA = 15;
const DEFAULT_FREE_REGION_QUOTA = 2;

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

export interface ClaimedRegionRecord {
  firstClaimedAt: string;
  lastReleaseId: string;
  lastUpdatedAt: string;
}

export interface ClaimedRegionsState {
  claimedRegions: Record<string, ClaimedRegionRecord>;
}

export function isR2ProTier(tier: RadrTier): boolean {
  return tier === "PRO_SUBSCRIPTION" || tier === "PRO_LIFETIME";
}

// Lifetime covers offline/R2 features, not ongoing hosted Stadia Maps API calls.
export function isStadiaProTier(tier: RadrTier): boolean {
  return tier === "PRO_SUBSCRIPTION";
}

export async function enforceRateLimit(
  ctx: AuthContext,
  env: Env,
  nowMs: number
): Promise<RateLimitDecision> {
  const limit = isR2ProTier(ctx.tier)
    ? parsePositiveInt(env.PRO_RATE_LIMIT_PER_MIN, DEFAULT_PRO_RATE_LIMIT_PER_MIN, 1, 600)
    : parsePositiveInt(env.FREE_RATE_LIMIT_PER_MIN, DEFAULT_FREE_RATE_LIMIT_PER_MIN, 1, 120);

  const windowMinute = Math.floor(nowMs / 60_000);
  const secondsIntoWindow = Math.floor((nowMs % 60_000) / 1000);
  const retryAfterSeconds = Math.max(1, 60 - secondsIntoWindow);
  const key = `rl:${windowMinute}:${ctx.subjectHash}`;

  const currentRaw = await env.QUOTA_KV.get(key);
  const current = currentRaw ? Number.parseInt(currentRaw, 10) || 0 : 0;
  if (current >= limit) {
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

  const next = current + 1;
  await env.QUOTA_KV.put(key, String(next), { expirationTtl: 120 });

  return {
    allowed: true,
    limit,
    remaining: Math.max(0, limit - next),
    retryAfterSeconds,
  };
}

function currentMonthWindow(nowMs: number): {
  monthKey: string;
  resetAt: string;
  ttlSeconds: number;
} {
  const now = new Date(nowMs);
  const year = now.getUTCFullYear();
  const month = now.getUTCMonth();
  const monthKey = `${year}-${String(month + 1).padStart(2, "0")}`;
  const nextMonthMs = Date.UTC(year, month + 1, 1, 0, 0, 0);
  const resetAt = new Date(nextMonthMs).toISOString();
  const ttlSeconds = Math.max(3600, Math.ceil((nextMonthMs - nowMs) / 1000) + 86400);
  return { monthKey, resetAt, ttlSeconds };
}

export async function reserveStadiaTrialQuota(
  ctx: AuthContext,
  env: Env,
  nowMs: number
): Promise<{ status: TrialQuotaStatus; refund: () => Promise<void> }> {
  const { monthKey, resetAt, ttlSeconds } = currentMonthWindow(nowMs);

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
  const key = `trial:${monthKey}:${ctx.subjectHash}`;
  const currentRaw = await env.QUOTA_KV.get(key);
  const current = currentRaw ? Number.parseInt(currentRaw, 10) || 0 : 0;

  if (current >= limit) {
    throw new HttpError(
      429,
      "TRIAL_QUOTA_EXCEEDED",
      "Monthly free online trial quota reached. Use downloaded offline regions or upgrade to Radr Pro.",
      { limit, used: current, remaining: 0, resetAt },
      {
        "X-Radr-Quota-Limit": String(limit),
        "X-Radr-Quota-Remaining": "0",
        "X-Radr-Quota-Reset": resetAt,
      }
    );
  }

  const next = current + 1;
  await env.QUOTA_KV.put(key, String(next), { expirationTtl: ttlSeconds });

  const refund = async () => {
    const latestRaw = await env.QUOTA_KV.get(key);
    const latest = latestRaw ? Number.parseInt(latestRaw, 10) || 0 : 0;
    if (latest > 0) {
      await env.QUOTA_KV.put(key, String(latest - 1), { expirationTtl: ttlSeconds });
    }
  };

  return {
    status: {
      unlimited: false,
      limit,
      used: next,
      remaining: Math.max(0, limit - next),
      resetAt,
    },
    refund,
  };
}

export async function getClaimedRegionsState(
  ctx: AuthContext,
  env: Env
): Promise<ClaimedRegionsState> {
  const key = `r2-regions:${ctx.subjectHash}`;
  const stored = await env.QUOTA_KV.get<ClaimedRegionsState>(key, "json");
  return stored && stored.claimedRegions ? stored : { claimedRegions: {} };
}

export function getFreeRegionLimit(env: Env): number {
  return parsePositiveInt(env.FREE_REGION_QUOTA, DEFAULT_FREE_REGION_QUOTA, 1, 20);
}

export async function claimRegionSlotIfNeeded(
  ctx: AuthContext,
  env: Env,
  regionId: string,
  releaseId: string,
  nowMs: number
): Promise<ClaimedRegionsState> {
  if (isR2ProTier(ctx.tier)) {
    return { claimedRegions: {} };
  }

  const limit = getFreeRegionLimit(env);
  const state = await getClaimedRegionsState(ctx, env);
  const existing = state.claimedRegions[regionId];
  const claimedIds = Object.keys(state.claimedRegions);

  if (!existing && claimedIds.length >= limit) {
    throw new HttpError(
      403,
      "REGION_QUOTA_EXCEEDED",
      `Free tier is limited to ${limit} regional packs. Upgrade to Radr Pro for unlimited global downloads.`,
      {
        limit,
        used: claimedIds.length,
        claimedRegions: claimedIds,
      }
    );
  }

  const nowIso = new Date(nowMs).toISOString();
  state.claimedRegions[regionId] = {
    firstClaimedAt: existing?.firstClaimedAt ?? nowIso,
    lastReleaseId: releaseId,
    lastUpdatedAt: nowIso,
  };

  const key = `r2-regions:${ctx.subjectHash}`;
  await env.QUOTA_KV.put(key, JSON.stringify(state));
  return state;
}
