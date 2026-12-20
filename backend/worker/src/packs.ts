import { Validator, type Schema } from "@cfworker/json-schema";
import catalogSchema from "../../../tools/region-builder/schemas/catalog.schema.json";
import manifestSchema from "../../../tools/region-builder/schemas/manifest.schema.json";
import { entitledBuild, getClaims, isR2ProTier } from "./quota.js";
import { validateObjectKey } from "./s3v4.js";
import {
  HttpError, type AuthContext, type CatalogDocument, type CatalogRegion,
  type Env, type PackManifest,
} from "./types.js";
import { isPackFilename } from "./validation.js";

const catalogValidator = new Validator(catalogSchema as Schema, "2020-12");
const manifestValidator = new Validator(manifestSchema as Schema, "2020-12");

export function objectKey(env: Env, key: string): string {
  const prefix = env.R2_PREFIX?.replace(/^\/+|\/+$/g, "");
  return validateObjectKey(prefix ? `${prefix}/${key}` : key);
}

export function packDirectory(region: CatalogRegion): string {
  return `packs/${region.region_id}/${region.build_id}/`;
}

function parseDocument(raw: string, validator: Validator, error: HttpError): unknown {
  let doc: unknown;
  try {
    doc = JSON.parse(raw);
  } catch {
    throw error;
  }
  if (!validator.validate(doc).valid) throw error;
  return doc;
}

export async function loadCatalog(ctx: AuthContext, env: Env, nowMs: number) {
  const pro = isR2ProTier(ctx.tier);
  const quarterly = pro ? null : await env.REGION_BUCKET.get(
    objectKey(env, env.R2_QUARTERLY_CATALOG_KEY?.trim() || "catalog/v1/quarterly.json")
  );
  const object = quarterly ?? await env.REGION_BUCKET.get(
    objectKey(env, env.R2_CATALOG_KEY?.trim() || "catalog/v1/catalog.json")
  );
  if (!object) throw new HttpError(503, "CATALOG_UNAVAILABLE", "Region catalog is unavailable");

  const error = new HttpError(502, "CATALOG_CORRUPT", "Invalid region catalog");
  const catalog = parseDocument(await object.text(), catalogValidator, error) as CatalogDocument;
  const ids = new Set<string>();
  for (const region of catalog.regions) {
    if (ids.has(region.region_id) || !Number.isFinite(Date.parse(region.build_date)) ||
        region.manifest_key !== packDirectory(region) + "manifest.json") throw error;
    ids.add(region.region_id);
  }

  const claims = await getClaims(ctx, env);
  if (!pro && !quarterly) {
    catalog.regions = catalog.regions.map((region) => region.tier === "free"
      ? entitledBuild(region, claims[region.region_id], nowMs)
      : region);
  }
  return { catalog, claims };
}

// M2 permits arbitrary metadata under source, builder and content. Reject internal paths even there.
function containsPrivateKey(value: unknown): boolean {
  if (typeof value === "string") return /(?:^|\/)(?:packs|catalog\/v1)\//.test(value);
  return !!value && typeof value === "object" && Object.entries(value).some(([key, item]) =>
    /^(?:manifest|object|r2)_?key$/i.test(key) || containsPrivateKey(item)
  );
}

export async function loadPack(regionId: string, ctx: AuthContext, env: Env, nowMs: number) {
  const { catalog, claims } = await loadCatalog(ctx, env, nowMs);
  const region = catalog.regions.find((entry) => entry.region_id === regionId);
  if (!region) throw new HttpError(404, "REGION_NOT_FOUND", "Unknown region");
  if (region.tier === "pro" && !isR2ProTier(ctx.tier)) {
    throw new HttpError(403, "PRO_REQUIRED_FOR_REGION", "This region requires Pro");
  }

  const error = new HttpError(502, "MANIFEST_CORRUPT", "Invalid region manifest");
  if (region.manifest_key !== packDirectory(region) + "manifest.json") throw error;
  const object = await env.REGION_BUCKET.get(objectKey(env, region.manifest_key));
  if (!object) throw new HttpError(503, "MANIFEST_UNAVAILABLE", "Region manifest is unavailable");
  const raw = await object.text();
  const manifest = parseDocument(raw, manifestValidator, error) as PackManifest;
  const files = manifest.files;
  if (manifest.region_id !== regionId || manifest.build_id !== region.build_id ||
      manifest.build_date !== region.build_date || containsPrivateKey(manifest) ||
      files.some((file) => !isPackFilename(file.filename)) ||
      new Set(files.map((file) => file.role)).size !== files.length ||
      new Set(files.map((file) => file.filename)).size !== files.length) throw error;
  return { region, manifest, raw, expectedBuild: claims[regionId]?.build_id };
}
