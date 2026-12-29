import { ProductionAttestationVerifier } from "./attestation.js";
import {
  authenticateAndResolveEntitlement,
  GooglePlayBillingVerifier,
} from "./billing.js";
import { authenticateRider, handleDeleteAccount } from "./handlers/account.js";
import { handleGetCatalog, handleGetManifest, handlePostDownloadUrls } from "./handlers/regions.js";
import { handleRide, matchRideRoute } from "./handlers/rides.js";
import { handleGetPlace, handleGetSearch, handlePostRoute } from "./handlers/stadia.js";
import { createConsoleLogger } from "./privacy.js";
import { enforceRateLimit, enforceRideRateLimit } from "./quota.js";
import {
  HttpError,
  type AuthContext,
  type Env,
  type WorkerDependencies,
} from "./types.js";

const MANIFEST_ROUTE = /^\/v1\/regions\/([^/]+)\/manifest$/;
const DOWNLOAD_URLS_ROUTE = /^\/v1\/regions\/([^/]+)\/download-urls$/;

function resolveDependencies(
  overrides?: Partial<WorkerDependencies>
): WorkerDependencies {
  const fetcher = overrides?.fetcher ?? ((input, init) => fetch(input, init));
  return {
    fetcher,
    attestationVerifier:
      overrides?.attestationVerifier ?? new ProductionAttestationVerifier(fetcher),
    playBillingVerifier:
      overrides?.playBillingVerifier ?? new GooglePlayBillingVerifier(fetcher),
    now: overrides?.now ?? (() => Date.now()),
    logger: overrides?.logger ?? createConsoleLogger(),
  };
}

function classifyRoutePattern(pathname: string): string {
  if (pathname === "/health") return "/health";
  if (pathname === "/v1/entitlement") return "/v1/entitlement";
  if (pathname === "/v1/account/delete") return "/v1/account/delete";
  if (pathname === "/v1/regions/catalog") return "/v1/regions/catalog";
  if (MANIFEST_ROUTE.test(pathname)) return "/v1/regions/:regionId/manifest";
  if (DOWNLOAD_URLS_ROUTE.test(pathname)) return "/v1/regions/:regionId/download-urls";
  if (pathname === "/v1/route") return "/v1/route";
  if (pathname === "/v1/search") return "/v1/search";
  if (pathname === "/v1/place") return "/v1/place";
  return "/unknown";
}

// Only creating a ride needs the subscription. Without the receipt, a Play outage cannot stop a ride that is under way.
function withoutReceipt(request: Request): Request {
  const headers = new Headers(request.headers);
  for (const name of ["X-Play-Purchase-Token", "X-Play-Product-Id", "X-Play-Purchase-Type"]) headers.delete(name);
  return new Request(request.url, { headers });
}

function withSecurityHeaders(
  response: Response,
  requestId: string,
  extraHeaders?: Record<string, string>
): Response {
  // A copy of an upgrade response would lose its WebSocket.
  if (response.status === 101) return response;
  const headers = new Headers(response.headers);
  headers.set("Cache-Control", "no-store");
  headers.set("X-Content-Type-Options", "nosniff");
  headers.set("X-Request-Id", requestId);
  if (extraHeaders) {
    for (const [k, v] of Object.entries(extraHeaders)) {
      headers.set(k, v);
    }
  }
  return new Response(response.body, {
    status: response.status,
    statusText: response.statusText,
    headers,
  });
}

export interface RideHudWorkerHandler {
  fetch(request: Request, env: Env, ctx?: ExecutionContext): Promise<Response>;
}

export function createWorkerHandler(
  dependencyOverrides?: Partial<WorkerDependencies>
): RideHudWorkerHandler {
  const deps = resolveDependencies(dependencyOverrides);

  return {
    async fetch(request: Request, env: Env): Promise<Response> {
      const startMs = deps.now();
      const requestId = crypto.randomUUID();
      const url = new URL(request.url);
      const pathname = url.pathname;
      const ride = env.RIDES_ENABLED === "true" ? matchRideRoute(pathname) : null;
      const routePattern = ride?.pattern ?? classifyRoutePattern(pathname);
      let authCtx: AuthContext | undefined;

      try {
        if (pathname === "/health") {
          if (request.method !== "GET") {
            throw new HttpError(405, "METHOD_NOT_ALLOWED", "Use GET for /health");
          }
          const ok = withSecurityHeaders(
            Response.json({ status: "ok", service: "ridehud-backend-proxy" }),
            requestId
          );
          deps.logger.log({
            level: "info",
            requestId,
            method: request.method,
            route: routePattern,
            status: 200,
            durationMs: deps.now() - startMs,
          });
          return ok;
        }

        if (routePattern === "/unknown") {
          throw new HttpError(404, "NOT_FOUND", "Endpoint not found");
        }

        // Validate HTTP method before running attestation or billing lookups.
        if (
          (routePattern === "/v1/regions/catalog" || routePattern === "/v1/search" ||
            routePattern === "/v1/place" || routePattern === "/v1/regions/:regionId/manifest") &&
          request.method !== "GET"
        ) {
          throw new HttpError(405, "METHOD_NOT_ALLOWED", `Method ${request.method} not allowed`);
        }
        if (
          (routePattern === "/v1/route" || routePattern === "/v1/entitlement" || routePattern === "/v1/account/delete" ||
            routePattern === "/v1/regions/:regionId/download-urls") &&
          request.method !== "POST"
        ) {
          throw new HttpError(405, "METHOD_NOT_ALLOWED", `Method ${request.method} not allowed`);
        }

        if (ride && !ride.methods.includes(request.method)) {
          throw new HttpError(405, "METHOD_NOT_ALLOWED", `Method ${request.method} not allowed`);
        }

        authCtx = routePattern === "/v1/account/delete"
          ? await authenticateRider(request, env, deps.attestationVerifier, startMs)
          : await authenticateAndResolveEntitlement(
          ride && routePattern !== "/v1/rides" ? withoutReceipt(request) : request,
          env,
          deps.attestationVerifier,
          deps.playBillingVerifier,
          startMs,
          routePattern === "/v1/entitlement"
        );

        const rateLimit = ride
          ? await enforceRideRateLimit(authCtx, env, startMs)
          : await enforceRateLimit(authCtx, env, startMs);

        let response: Response;
        if (ride) {
          response = await handleRide(request, ride, authCtx, env, startMs);
        } else if (routePattern === "/v1/account/delete") {
          response = await handleDeleteAccount(request, authCtx, env, deps.fetcher);
        } else if (routePattern === "/v1/entitlement") {
          response = Response.json({
            subjectHash: authCtx.subjectHash,
            tier: authCtx.tier,
            expiresAtEpochSec: authCtx.expiresAtEpochSec,
          });
        } else if (routePattern === "/v1/regions/catalog") {
          response = await handleGetCatalog(authCtx, env, startMs);
        } else if (routePattern === "/v1/regions/:regionId/manifest") {
          response = await handleGetManifest(MANIFEST_ROUTE.exec(pathname)![1]!, authCtx, env, startMs);
        } else if (routePattern === "/v1/regions/:regionId/download-urls") {
          const match = DOWNLOAD_URLS_ROUTE.exec(pathname);
          const rawRegionId = match![1]!;
          response = await handlePostDownloadUrls(
            request,
            rawRegionId,
            authCtx,
            env,
            startMs
          );
        } else if (routePattern === "/v1/route") {
          response = await handlePostRoute(
            request,
            authCtx,
            env,
            deps.fetcher,
            startMs
          );
        } else if (routePattern === "/v1/place") {
          response = await handleGetPlace(request, authCtx, env, deps.fetcher, startMs);
        } else {
          response = await handleGetSearch(
            request,
            authCtx,
            env,
            deps.fetcher,
            startMs
          );
        }

        const finalResponse = withSecurityHeaders(response, requestId, {
          "X-RateLimit-Limit": String(rateLimit.limit),
          "X-RateLimit-Remaining": String(rateLimit.remaining),
        });

        deps.logger.log({
          level: "info",
          requestId,
          method: request.method,
          route: routePattern,
          status: finalResponse.status,
          durationMs: deps.now() - startMs,
          tier: authCtx.tier,
          subjectHashPrefix: authCtx.subjectHash.slice(0, 8),
          cached: authCtx.entitlementCached,
        });
        return finalResponse;
      } catch (err) {
        if (err instanceof HttpError) {
          const errorResponse = withSecurityHeaders(
            Response.json(
              {
                error: {
                  code: err.code,
                  message: err.message,
                  requestId,
                  ...(err.details ? { details: err.details } : {}),
                },
              },
              { status: err.status }
            ),
            requestId,
            err.headers
          );
          deps.logger.log({
            level: err.status >= 500 ? "error" : "warn",
            requestId,
            method: request.method,
            route: routePattern,
            status: err.status,
            durationMs: deps.now() - startMs,
            tier: authCtx?.tier,
            subjectHashPrefix: authCtx?.subjectHash.slice(0, 8),
            errorCode: err.code,
          });
          return errorResponse;
        }

        deps.logger.log({
          level: "error",
          requestId,
          method: request.method,
          route: routePattern,
          status: 500,
          durationMs: deps.now() - startMs,
          tier: authCtx?.tier,
          subjectHashPrefix: authCtx?.subjectHash.slice(0, 8),
          errorCode: "INTERNAL_ERROR",
        });

        return withSecurityHeaders(
          Response.json(
            {
              error: {
                code: "INTERNAL_ERROR",
                message: "Internal server error",
                requestId,
              },
            },
            { status: 500 }
          ),
          requestId
        );
      }
    },
  };
}
