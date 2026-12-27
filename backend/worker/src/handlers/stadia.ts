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
  validatePlaceParams,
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
    "X-RideHud-Tier": ctx.tier,
    "X-RideHud-Quota-Reset": quota.resetAt,
  };
  if (quota.unlimited) {
    headers["X-RideHud-Quota-Limit"] = "unlimited";
    headers["X-RideHud-Quota-Remaining"] = "unlimited";
  } else {
    headers["X-RideHud-Quota-Limit"] = String(quota.limit ?? 0);
    headers["X-RideHud-Quota-Remaining"] = String(quota.remaining ?? 0);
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
      "X-RideHud-Traffic-Enabled": trafficApplied ? "true" : "false",
      ...buildQuotaHeaders(ctx, quotaStatus),
    },
  });
}

function stadiaGet(
  env: Env,
  fetcher: typeof fetch,
  path: string,
  params: Record<string, string | undefined>,
  refund: () => Promise<void>
) {
  const upstreamUrl = new URL(`${getStadiaBaseUrl(env)}${path}`);
  for (const [name, value] of Object.entries(params)) {
    if (value !== undefined) upstreamUrl.searchParams.set(name, value);
  }
  return fetchStadia(fetcher, upstreamUrl.toString(), {
    method: "GET",
    headers: {
      Authorization: `Stadia-Auth ${requireStadiaKey(env)}`,
      Accept: "application/json",
    },
  }, refund, "UPSTREAM_SEARCH_ERROR");
}

function hasNoFeatures(body: string): boolean {
  try {
    const { features } = JSON.parse(body) as { features?: unknown };
    return Array.isArray(features) && features.length === 0;
  } catch {
    return false;
  }
}

export async function handleGetSearch(
  request: Request,
  ctx: AuthContext,
  env: Env,
  fetcher: typeof fetch,
  nowMs: number
): Promise<Response> {
  const validated = validateSearchParams(new URL(request.url));
  requireStadiaKey(env);
  const { status: quotaStatus, refund } = await reserveStadiaTrialQuota(ctx, env, nowMs);

  const params = {
    text: validated.text,
    size: String(validated.size),
    "focus.point.lat": validated.focusLat?.toString(),
    "focus.point.lon": validated.focusLon?.toString(),
    layers: validated.layers,
    "boundary.country": validated.boundaryCountry,
    lang: validated.lang,
  };
  let mode = validated.mode;
  let upstream = await stadiaGet(env, fetcher, `/geocoding/v2/${mode}`, params, refund);
  // Autocomplete finds shops and landmarks that full search misses, but only full search knows house numbers.
  if (mode === "autocomplete" && upstream.response.ok && hasNoFeatures(upstream.body)) {
    mode = "search";
    upstream = await stadiaGet(env, fetcher, `/geocoding/v2/${mode}`, params, refund);
  }

  return new Response(upstream.body, {
    status: upstream.response.status,
    headers: {
      "Content-Type": upstream.response.headers.get("Content-Type") ?? "application/json; charset=utf-8",
      "X-RideHud-Search-Mode": mode,
      ...buildQuotaHeaders(ctx, quotaStatus),
    },
  });
}

// Autocomplete results carry no coordinates, so the app looks up the one the rider picks.
export async function handleGetPlace(
  request: Request,
  ctx: AuthContext,
  env: Env,
  fetcher: typeof fetch,
  nowMs: number
): Promise<Response> {
  const { id, lang } = validatePlaceParams(new URL(request.url));
  requireStadiaKey(env);
  const { status: quotaStatus, refund } = await reserveStadiaTrialQuota(ctx, env, nowMs);
  const { response, body } = await stadiaGet(env, fetcher, "/geocoding/v2/place_details", { ids: id, lang }, refund);

  return new Response(body, {
    status: response.status,
    headers: {
      "Content-Type": response.headers.get("Content-Type") ?? "application/json; charset=utf-8",
      ...buildQuotaHeaders(ctx, quotaStatus),
    },
  });
}
