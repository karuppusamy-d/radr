import {
  isStadiaProTier,
  reserveStadiaTrialQuota,
  type TrialQuotaStatus,
} from "../quota.js";
import {
  HttpError,
  parseBoolFlag,
  type AuthContext,
  type Env,
} from "../types.js";
import {
  MAX_ROUTE_BODY_BYTES,
  parseJsonBodyLimited,
  validateSearchParams,
  validateValhallaRouteRequest,
} from "../validation.js";

const DEFAULT_STADIA_BASE_URL = "https://api.stadiamaps.com";

function requireStadiaKey(env: Env): string {
  const key = env.STADIA_MAPS_API_KEY?.trim();
  if (!key) {
    throw new HttpError(
      503,
      "STADIA_PROXY_NOT_CONFIGURED",
      "Stadia Maps proxy credentials are not configured"
    );
  }
  return key;
}

function getStadiaBaseUrl(env: Env): string {
  return (env.STADIA_API_BASE_URL?.trim() || DEFAULT_STADIA_BASE_URL).replace(/\/+$/, "");
}

function buildQuotaHeaders(
  ctx: AuthContext,
  quota: TrialQuotaStatus
): Record<string, string> {
  const headers: Record<string, string> = {
    "X-Radr-Tier": ctx.tier,
    "X-Radr-Quota-Reset": quota.resetAt,
  };
  if (quota.unlimited) {
    headers["X-Radr-Quota-Limit"] = "unlimited";
    headers["X-Radr-Quota-Remaining"] = "unlimited";
  } else {
    headers["X-Radr-Quota-Limit"] = String(quota.limit ?? 0);
    headers["X-Radr-Quota-Remaining"] = String(quota.remaining ?? 0);
  }
  return headers;
}

async function fetchStadia(
  fetcher: typeof fetch,
  url: string,
  init: RequestInit,
  refund: () => Promise<void>,
  errorCode: string
) {
  try {
    const response = await fetcher(url, init);
    if (response.status < 500 && ![401, 403, 429].includes(response.status)) {
      // A disconnect can happen after the headers arrive.
      return { response, body: await response.text() };
    }
  } catch {
    // Network and body failures use the same refund path as service outages.
  }
  await refund();
  throw new HttpError(502, errorCode, "Upstream Stadia service unavailable");
}

export async function handlePostRoute(
  request: Request,
  ctx: AuthContext,
  env: Env,
  fetcher: typeof fetch,
  nowMs: number
): Promise<Response> {
  const contentType = request.headers.get("Content-Type")?.toLowerCase() ?? "";
  if (!contentType.includes("application/json")) {
    throw new HttpError(
      415,
      "UNSUPPORTED_MEDIA_TYPE",
      "Content-Type must be application/json"
    );
  }

  const rawBody = await parseJsonBodyLimited(request, MAX_ROUTE_BODY_BYTES, false);
  const enableTraffic = parseBoolFlag(env.ENABLE_STADIA_TRAFFIC, false);
  const isProSub = isStadiaProTier(ctx.tier);
  const { payload, trafficApplied } = validateValhallaRouteRequest(rawBody, {
    enableTraffic,
    isProSubscription: isProSub,
  });

  const apiKey = requireStadiaKey(env);
  const { status: quotaStatus, refund } = await reserveStadiaTrialQuota(ctx, env, nowMs);

  const { response: upstreamResponse, body } = await fetchStadia(fetcher, `${getStadiaBaseUrl(env)}/route/v1`, {
    method: "POST",
    headers: {
      Authorization: `Stadia-Auth ${apiKey}`,
      "Content-Type": "application/json",
      Accept: "application/json",
    },
    body: JSON.stringify(payload),
  }, refund, "UPSTREAM_ROUTING_ERROR");

  return new Response(body, {
    status: upstreamResponse.status,
    headers: {
      "Content-Type": upstreamResponse.headers.get("Content-Type") ?? "application/json; charset=utf-8",
      "X-Radr-Traffic-Enabled": trafficApplied ? "true" : "false",
      ...buildQuotaHeaders(ctx, quotaStatus),
    },
  });
}

export async function handleGetSearch(
  request: Request,
  ctx: AuthContext,
  env: Env,
  fetcher: typeof fetch,
  nowMs: number
): Promise<Response> {
  const url = new URL(request.url);
  const validated = validateSearchParams(url);
  const apiKey = requireStadiaKey(env);
  const { status: quotaStatus, refund } = await reserveStadiaTrialQuota(ctx, env, nowMs);

  const upstreamPath =
    validated.mode === "autocomplete"
      ? "/geocoding/v2/autocomplete"
      : "/geocoding/v2/search";
  const upstreamUrl = new URL(`${getStadiaBaseUrl(env)}${upstreamPath}`);
  upstreamUrl.searchParams.set("text", validated.text);
  upstreamUrl.searchParams.set("size", String(validated.size));
  if (validated.focusLat !== undefined && validated.focusLon !== undefined) {
    upstreamUrl.searchParams.set("focus.point.lat", String(validated.focusLat));
    upstreamUrl.searchParams.set("focus.point.lon", String(validated.focusLon));
  }
  if (validated.layers) {
    upstreamUrl.searchParams.set("layers", validated.layers);
  }
  if (validated.boundaryCountry) {
    upstreamUrl.searchParams.set("boundary.country", validated.boundaryCountry);
  }

  const { response: upstreamResponse, body } = await fetchStadia(fetcher, upstreamUrl.toString(), {
    method: "GET",
    headers: {
      Authorization: `Stadia-Auth ${apiKey}`,
      Accept: "application/json",
    },
  }, refund, "UPSTREAM_SEARCH_ERROR");

  return new Response(body, {
    status: upstreamResponse.status,
    headers: {
      "Content-Type": upstreamResponse.headers.get("Content-Type") ?? "application/json; charset=utf-8",
      "X-Radr-Search-Mode": validated.mode,
      ...buildQuotaHeaders(ctx, quotaStatus),
    },
  });
}
