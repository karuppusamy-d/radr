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

  let upstreamResponse: Response;
  try {
    // Authenticate via Stadia-Auth header so the API key never appears in upstream URLs or logs.
    upstreamResponse = await fetcher(`${getStadiaBaseUrl(env)}/route/v1`, {
      method: "POST",
      headers: {
        Authorization: `Stadia-Auth ${apiKey}`,
        "Content-Type": "application/json",
        Accept: "application/json",
      },
      body: JSON.stringify(payload),
    });
  } catch {
    await refund();
    throw new HttpError(502, "UPSTREAM_ROUTING_ERROR", "Upstream routing service unreachable");
  }

  if (upstreamResponse.status >= 500) {
    await refund();
    throw new HttpError(
      502,
      "UPSTREAM_ROUTING_ERROR",
      `Upstream routing service returned HTTP ${upstreamResponse.status}`
    );
  }

  const bodyText = await upstreamResponse.text();
  return new Response(bodyText, {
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

  let upstreamResponse: Response;
  try {
    upstreamResponse = await fetcher(upstreamUrl.toString(), {
      method: "GET",
      headers: {
        Authorization: `Stadia-Auth ${apiKey}`,
        Accept: "application/json",
      },
    });
  } catch {
    await refund();
    throw new HttpError(502, "UPSTREAM_SEARCH_ERROR", "Upstream search service unreachable");
  }

  if (upstreamResponse.status >= 500) {
    await refund();
    throw new HttpError(
      502,
      "UPSTREAM_SEARCH_ERROR",
      `Upstream search service returned HTTP ${upstreamResponse.status}`
    );
  }

  const bodyText = await upstreamResponse.text();
  return new Response(bodyText, {
    status: upstreamResponse.status,
    headers: {
      "Content-Type": upstreamResponse.headers.get("Content-Type") ?? "application/json; charset=utf-8",
      "X-Radr-Search-Mode": validated.mode,
      ...buildQuotaHeaders(ctx, quotaStatus),
    },
  });
}
