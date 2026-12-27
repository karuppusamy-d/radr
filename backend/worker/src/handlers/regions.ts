import { sha256Hex } from "../crypto.js";
import { loadCatalog, loadPack, objectKey, packDirectory } from "../packs.js";
import { claimRegion, isR2ProTier, regionQuota } from "../quota.js";
import { presignR2GetUrl } from "../s3v4.js";
import { HttpError, parsePositiveInt, type AuthContext, type Env, type RegionArtifact } from "../types.js";
import {
  MAX_DOWNLOAD_BODY_BYTES,
  parseJsonBodyLimited,
  validateDownloadUrlsRequest,
  validateRegionId,
  type DownloadUrlsRequestPayload,
} from "../validation.js";

function regionHeaders(ctx: AuthContext) {
  return {
    "X-RideHud-Tier": ctx.tier,
    "X-RideHud-Update-Cadence": isR2ProTier(ctx.tier) ? "monthly" : "quarterly",
  };
}

export async function handleGetCatalog(ctx: AuthContext, env: Env, nowMs: number): Promise<Response> {
  const { catalog, claims } = await loadCatalog(ctx, env, nowMs);
  const quota = regionQuota(ctx, env, claims);
  const regions = catalog.regions.map(({ manifest_key, ...region }) => {
    const claimed = !!claims[region.region_id];
    return {
      ...region,
      claimed,
      available_on_tier: quota.unlimited || (region.tier === "free" && (claimed || quota.remaining_regions > 0)),
    };
  });
  return Response.json({
    schema_version: catalog.schema_version,
    generated_at: catalog.generated_at,
    tier: ctx.tier,
    update_cadence: quota.update_cadence,
    quota,
    regions,
  }, { headers: regionHeaders(ctx) });
}

export async function handleGetManifest(
  rawRegionId: string, ctx: AuthContext, env: Env, nowMs: number
): Promise<Response> {
  const { raw } = await loadPack(validateRegionId(rawRegionId), ctx, env, nowMs);
  return new Response(raw, {
    headers: { ...regionHeaders(ctx), "Content-Type": "application/json" },
  });
}

const roles = { pmtiles: "map", valhalla: "routing", places: "search" } as const;

async function selectFiles(
  payload: DownloadUrlsRequestPayload,
  pack: Awaited<ReturnType<typeof loadPack>>
) {
  const files = pack.manifest.files;
  const selected: Array<Omit<RegionArtifact, "role"> & { role: RegionArtifact["role"] | "manifest" }> = [];
  if (payload.files) {
    for (const filename of payload.files) {
      const file = files.find((entry) => entry.filename === filename);
      if (!file) throw new HttpError(400, "INVALID_FILES", "File is not declared by this manifest");
      selected.push(file);
    }
  } else if (payload.artifacts) {
    for (const kind of payload.artifacts) {
      if (kind === "manifest") {
        // The manifest cannot list its own digest. Hash the exact validated bytes read from R2.
        const bytes = new TextEncoder().encode(pack.raw);
        selected.push({
          filename: "manifest.json", role: "manifest", sha256: await sha256Hex(bytes),
          compression: "none", compressed_bytes: bytes.length, uncompressed_bytes: bytes.length,
        });
      } else {
        selected.push(files.find((file) => file.role === roles[kind])!);
      }
    }
  } else {
    return files;
  }
  return selected;
}

export async function handlePostDownloadUrls(
  request: Request,
  rawRegionId: string,
  ctx: AuthContext,
  env: Env,
  nowMs: number
): Promise<Response> {
  const regionId = validateRegionId(rawRegionId);
  const payload = validateDownloadUrlsRequest(await parseJsonBodyLimited(request, MAX_DOWNLOAD_BODY_BYTES, true));
  if (!isR2ProTier(ctx.tier) && payload.channel === "monthly") {
    throw new HttpError(403, "PRO_REQUIRED_FOR_MONTHLY_UPDATES", "Monthly region updates require Pro");
  }

  const pack = await loadPack(regionId, ctx, env, nowMs);
  const selected = await selectFiles(payload, pack);
  const ttl = parsePositiveInt(env.R2_PRESIGN_TTL_SECONDS, 900, 60, 3600);
  const files = await Promise.all(selected.map(async ({ content, ...file }) => {
    const { url } = await presignR2GetUrl({
      accountId: env.R2_ACCOUNT_ID,
      bucketName: env.R2_BUCKET_NAME?.trim() || "ridehud-packs",
      objectKey: objectKey(env, packDirectory(pack.region) + file.filename),
      accessKeyId: env.R2_ACCESS_KEY_ID,
      secretAccessKey: env.R2_SECRET_ACCESS_KEY,
      expiresInSeconds: ttl,
      nowMs,
    });
    return { ...file, url };
  }));

  // Failures during selection or signing must not consume a region slot.
  const quota = await claimRegion(ctx, env, pack.region, pack.expectedBuild);
  return Response.json({
    region_id: regionId,
    build_id: pack.region.build_id,
    build_date: pack.region.build_date,
    channel: quota.update_cadence,
    tier: ctx.tier,
    expires_in_seconds: ttl,
    expires_at: new Date(nowMs + ttl * 1000).toISOString(),
    quota,
    files,
  }, { headers: regionHeaders(ctx) });
}
