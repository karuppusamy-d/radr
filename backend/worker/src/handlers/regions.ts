import {
  claimRegionSlotIfNeeded,
  getClaimedRegionsState,
  getFreeRegionLimit,
  isR2ProTier,
} from "../quota.js";
import { presignR2GetUrl } from "../s3v4.js";
import {
  HttpError,
  parsePositiveInt,
  type ArtifactKind,
  type AuthContext,
  type CatalogDocument,
  type Env,
  type RegionRelease,
  type UpdateCadence,
} from "../types.js";
import {
  MAX_DOWNLOAD_BODY_BYTES,
  parseJsonBodyLimited,
  validateDownloadUrlsRequest,
  validateRegionId,
} from "../validation.js";

const DEFAULT_CATALOG_KEY = "catalog.json";
const DEFAULT_PRESIGN_TTL_SECONDS = 900;

async function loadCatalog(env: Env): Promise<CatalogDocument> {
  const catalogKey = env.R2_CATALOG_KEY?.trim() || DEFAULT_CATALOG_KEY;
  const object = await env.REGION_BUCKET.get(catalogKey);
  if (!object) {
    throw new HttpError(503, "CATALOG_UNAVAILABLE", "Region catalog is not available");
  }

  let parsed: unknown;
  try {
    parsed = await object.json();
  } catch {
    throw new HttpError(502, "CATALOG_CORRUPT", "Region catalog could not be parsed");
  }

  const doc = parsed as Partial<CatalogDocument>;
  if (!doc || !Array.isArray(doc.regions)) {
    throw new HttpError(502, "CATALOG_CORRUPT", "Region catalog has invalid schema");
  }
  return {
    schemaVersion: typeof doc.schemaVersion === "number" ? doc.schemaVersion : 1,
    generatedAt: typeof doc.generatedAt === "string" ? doc.generatedAt : new Date(0).toISOString(),
    regions: doc.regions,
  };
}

function summarizeRelease(release: RegionRelease) {
  const artifacts: Record<string, { fileName: string; sha256: string; sizeBytes: number }> = {};
  for (const [kind, item] of Object.entries(release.artifacts)) {
    if (!item) continue;
    // Strip internal R2 object keys from catalog responses; clients only receive short-lived presigned URLs.
    artifacts[kind] = {
      fileName: item.fileName,
      sha256: item.sha256,
      sizeBytes: item.sizeBytes,
    };
  }
  return {
    releaseId: release.releaseId,
    publishedAt: release.publishedAt,
    artifacts,
  };
}

export async function handleGetCatalog(
  ctx: AuthContext,
  env: Env
): Promise<Response> {
  const catalog = await loadCatalog(env);
  const pro = isR2ProTier(ctx.tier);
  const cadence: UpdateCadence = pro ? "monthly" : "quarterly";

  let quotaSummary: Record<string, unknown>;
  let claimedIds: string[] = [];
  if (pro) {
    quotaSummary = {
      unlimited: true,
      maxRegions: null,
      updateCadence: cadence,
    };
  } else {
    const limit = getFreeRegionLimit(env);
    const state = await getClaimedRegionsState(ctx, env);
    claimedIds = Object.keys(state.claimedRegions).sort();
    quotaSummary = {
      unlimited: false,
      maxRegions: limit,
      usedRegions: claimedIds.length,
      remainingRegions: Math.max(0, limit - claimedIds.length),
      claimedRegionIds: claimedIds,
      updateCadence: cadence,
    };
  }

  const regions = catalog.regions.map((region) => {
    const activeRelease = pro ? region.monthlyRelease : region.quarterlyRelease;
    return {
      id: region.id,
      name: region.name,
      countryCode: region.countryCode,
      bbox: region.bbox,
      updateCadence: cadence,
      claimed: claimedIds.includes(region.id),
      availableOnTier: Boolean(activeRelease),
      release: activeRelease ? summarizeRelease(activeRelease) : null,
      latestMonthlyReleaseId: region.monthlyRelease.releaseId,
    };
  });

  return Response.json(
    {
      schemaVersion: catalog.schemaVersion,
      generatedAt: catalog.generatedAt,
      tier: ctx.tier,
      quota: quotaSummary,
      regions,
    },
    {
      status: 200,
      headers: {
        "X-Radr-Tier": ctx.tier,
        "X-Radr-Update-Cadence": cadence,
      },
    }
  );
}

export async function handlePostDownloadUrls(
  request: Request,
  rawRegionId: string,
  ctx: AuthContext,
  env: Env,
  nowMs: number
): Promise<Response> {
  const regionId = validateRegionId(rawRegionId);
  const rawBody = await parseJsonBodyLimited(request, MAX_DOWNLOAD_BODY_BYTES, true);
  const payload = validateDownloadUrlsRequest(rawBody);
  const pro = isR2ProTier(ctx.tier);

  if (!pro && payload.channel === "monthly") {
    throw new HttpError(
      403,
      "PRO_REQUIRED_FOR_MONTHLY_UPDATES",
      "Monthly region updates require Radr Pro. Free tier receives quarterly updates.",
      { allowedChannel: "quarterly" }
    );
  }

  const channel: UpdateCadence = pro ? (payload.channel ?? "monthly") : "quarterly";
  const catalog = await loadCatalog(env);
  const region = catalog.regions.find((r) => r.id === regionId);
  if (!region) {
    throw new HttpError(404, "REGION_NOT_FOUND", `Region '${regionId}' was not found`);
  }

  const release = channel === "monthly" ? region.monthlyRelease : region.quarterlyRelease;
  if (!release) {
    throw new HttpError(
      404,
      "QUARTERLY_RELEASE_UNAVAILABLE",
      `Region '${regionId}' does not have a published ${channel} release yet`
    );
  }

  const requestedKinds: ArtifactKind[] =
    payload.artifacts ?? (Object.keys(release.artifacts) as ArtifactKind[]);
  if (requestedKinds.length === 0) {
    throw new HttpError(404, "NO_ARTIFACTS", "No downloadable artifacts exist for this release");
  }

  for (const kind of requestedKinds) {
    if (!release.artifacts[kind]) {
      throw new HttpError(
        404,
        "ARTIFACT_NOT_FOUND",
        `Artifact '${kind}' is not available for region '${regionId}'`
      );
    }
  }

  // Enforce and persist Free 2-region quota before generating any presigned R2 URLs.
  const claimedState = await claimRegionSlotIfNeeded(
    ctx,
    env,
    regionId,
    release.releaseId,
    nowMs
  );

  const ttlSeconds = parsePositiveInt(
    env.R2_PRESIGN_TTL_SECONDS,
    DEFAULT_PRESIGN_TTL_SECONDS,
    60,
    3600
  );
  const bucketName = env.R2_BUCKET_NAME?.trim() || "radr-regions-private";

  const files: Record<
    string,
    { url: string; fileName: string; sha256: string; sizeBytes: number }
  > = {};
  let expiresAt = new Date(nowMs + ttlSeconds * 1000).toISOString();
  let effectiveTtl = ttlSeconds;

  for (const kind of requestedKinds) {
    const artifact = release.artifacts[kind]!;
    const signed = await presignR2GetUrl({
      accountId: env.R2_ACCOUNT_ID,
      bucketName,
      objectKey: artifact.objectKey,
      accessKeyId: env.R2_ACCESS_KEY_ID,
      secretAccessKey: env.R2_SECRET_ACCESS_KEY,
      expiresInSeconds: ttlSeconds,
      nowMs,
    });
    expiresAt = signed.expiresAt;
    effectiveTtl = signed.expiresInSeconds;
    files[kind] = {
      url: signed.url,
      fileName: artifact.fileName,
      sha256: artifact.sha256,
      sizeBytes: artifact.sizeBytes,
    };
  }

  const freeLimit = getFreeRegionLimit(env);
  const claimedIds = Object.keys(claimedState.claimedRegions).sort();

  return Response.json(
    {
      regionId: region.id,
      releaseId: release.releaseId,
      channel,
      tier: ctx.tier,
      expiresInSeconds: effectiveTtl,
      expiresAt,
      quota: pro
        ? { unlimited: true, maxRegions: null }
        : {
            unlimited: false,
            maxRegions: freeLimit,
            usedRegions: claimedIds.length,
            remainingRegions: Math.max(0, freeLimit - claimedIds.length),
            claimedRegionIds: claimedIds,
          },
      files,
    },
    {
      status: 200,
      headers: {
        "X-Radr-Tier": ctx.tier,
        "X-Radr-Update-Cadence": channel,
      },
    }
  );
}
