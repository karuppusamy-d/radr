import {
  HttpError,
  type ArtifactKind,
  type UpdateCadence,
} from "./types.js";

const REGION_ID_PATTERN = /^[a-z]{2}-[a-z0-9]+(-[a-z0-9]+)*$/;
const ALLOWED_ARTIFACTS = new Set<ArtifactKind>([
  "pmtiles",
  "valhalla",
  "places",
  "manifest",
]);
const ALLOWED_COSTINGS = new Set([
  "motorcycle",
  "bicycle",
  "motor_scooter",
  "auto",
  "pedestrian",
]);
const ALLOWED_LOCATION_TYPES = new Set([
  "break",
  "through",
  "via",
  "break_through",
]);
const ALLOWED_PELIAS_LAYERS = new Set([
  "venue",
  "address",
  "street",
  "neighbourhood",
  "borough",
  "localadmin",
  "locality",
  "county",
  "macrocounty",
  "region",
  "macroregion",
  "country",
  "coarse",
]);
const COUNTRY_CODE_PATTERN = /^[A-Za-z]{2,3}(,[A-Za-z]{2,3}){0,4}$/;
const LANGUAGE_PATTERN = /^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,2}$/;
const DATE_TIME_VALUE_PATTERN = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/;
const CONTROL_CHAR_PATTERN = /[\x00-\x1f\x7f]/;
// No commas: Stadia bills each ID in a comma-separated list, but one request reserves one trial slot.
const PLACE_ID_PATTERN = /^[a-z0-9_]+:[^\s,\x00-\x1f\x7f]{1,200}$/i;
const FORBIDDEN_COSTING_OPTION_KEYS = new Set([
  "__proto__",
  "constructor",
  "prototype",
  "use_live_traffic",
  "speed_types",
]);

export const MAX_ROUTE_BODY_BYTES = 16 * 1024;
export const MAX_DOWNLOAD_BODY_BYTES = 4 * 1024;

export interface DownloadUrlsRequestPayload {
  files?: string[];
  artifacts?: ArtifactKind[];
  channel?: UpdateCadence;
}

export interface ValidatedSearchParams {
  mode: "search" | "autocomplete";
  text: string;
  size: number;
  focusLat?: number;
  focusLon?: number;
  layers?: string;
  boundaryCountry?: string;
  lang: string;
}

export interface SanitizedValhallaRequest {
  locations: Array<{
    lat: number;
    lon: number;
    heading?: number;
    type?: string;
  }>;
  costing: string;
  directions_options: {
    units: "kilometers" | "miles";
    language?: string;
  };
  costing_options?: Record<string, Record<string, number | boolean>>;
  date_time?: { type: number; value?: string };
  speed_types?: string[];
}

export function validateRegionId(raw: string): string {
  if (!REGION_ID_PATTERN.test(raw)) {
    throw new HttpError(400, "INVALID_REGION_ID", "Region ID must be a valid lowercase slug");
  }
  return raw;
}

// Stops reading at the limit, because a chunked body does not declare its length.
export async function readBodyLimited(request: Request, maxBytes: number): Promise<Uint8Array> {
  const tooLarge = () => new HttpError(413, "PAYLOAD_TOO_LARGE", "Request body exceeds maximum size");
  if (Number(request.headers.get("Content-Length")) > maxBytes) throw tooLarge();
  const chunks: Uint8Array[] = [];
  let size = 0;
  const reader = request.body?.getReader();
  while (reader) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.byteLength;
    if (size > maxBytes) {
      await reader.cancel();
      throw tooLarge();
    }
    chunks.push(value);
  }
  const body = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) {
    body.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return body;
}

export async function parseJsonBodyLimited(
  request: Request,
  maxBytes: number,
  allowEmpty = false
): Promise<unknown> {
  const rawText = new TextDecoder().decode(await readBodyLimited(request, maxBytes));
  if (!rawText.trim()) {
    if (allowEmpty) return {};
    throw new HttpError(400, "EMPTY_BODY", "Request body must not be empty");
  }

  try {
    return JSON.parse(rawText);
  } catch {
    throw new HttpError(400, "INVALID_JSON", "Request body must be valid JSON");
  }
}

export function isPackFilename(value: unknown): value is string {
  return typeof value === "string" && value !== "" && value === value.trim() &&
    ![".", "..", "manifest.json"].includes(value) &&
    !value.includes("/") && !value.includes("\\") && !CONTROL_CHAR_PATTERN.test(value);
}

export function validateDownloadUrlsRequest(
  body: unknown
): DownloadUrlsRequestPayload {
  if (body === null || typeof body !== "object" || Array.isArray(body)) {
    throw new HttpError(400, "INVALID_REQUEST", "Request body must be a JSON object");
  }
  const obj = body as Record<string, unknown>;
  const result: DownloadUrlsRequestPayload = {};

  if (Object.keys(obj).some((key) => !["channel", "files", "artifacts"].includes(key)) ||
      (obj.files !== undefined && obj.artifacts !== undefined)) {
    throw new HttpError(400, "INVALID_REQUEST", "Use either files or artifacts and an optional channel");
  }
  if (obj.files !== undefined) {
    if (!Array.isArray(obj.files) || obj.files.length < 1 || obj.files.length > 3 ||
        !obj.files.every(isPackFilename)) {
      throw new HttpError(400, "INVALID_FILES", "Expected one to three pack filenames");
    }
    result.files = [...new Set(obj.files)];
  }

  if (obj.artifacts !== undefined) {
    if (!Array.isArray(obj.artifacts) || obj.artifacts.length === 0 || obj.artifacts.length > 4) {
      throw new HttpError(400, "INVALID_ARTIFACTS", "artifacts must be a non-empty array of valid artifact kinds");
    }
    const deduped: ArtifactKind[] = [];
    for (const entry of obj.artifacts) {
      if (typeof entry !== "string" || !ALLOWED_ARTIFACTS.has(entry as ArtifactKind)) {
        throw new HttpError(400, "INVALID_ARTIFACTS", "Unsupported artifact kind requested");
      }
      if (!deduped.includes(entry as ArtifactKind)) {
        deduped.push(entry as ArtifactKind);
      }
    }
    result.artifacts = deduped;
  }

  if (obj.channel !== undefined) {
    if (obj.channel !== "quarterly" && obj.channel !== "monthly") {
      throw new HttpError(400, "INVALID_CHANNEL", "channel must be 'quarterly' or 'monthly'");
    }
    result.channel = obj.channel;
  }

  return result;
}

function isFiniteInRange(value: unknown, min: number, max: number): value is number {
  return typeof value === "number" && Number.isFinite(value) && value >= min && value <= max;
}

export function validateValhallaRouteRequest(
  body: unknown,
  opts: { enableTraffic: boolean; isProSubscription: boolean }
): { payload: SanitizedValhallaRequest; trafficApplied: boolean } {
  if (body === null || typeof body !== "object" || Array.isArray(body)) {
    throw new HttpError(400, "INVALID_ROUTE_REQUEST", "Route request must be a JSON object");
  }
  const obj = body as Record<string, unknown>;

  const maxLocations = opts.isProSubscription ? 20 : 4;
  if (
    !Array.isArray(obj.locations) ||
    obj.locations.length < 2 ||
    obj.locations.length > maxLocations
  ) {
    throw new HttpError(
      400,
      "INVALID_LOCATIONS",
      `locations must contain between 2 and ${maxLocations} waypoints`
    );
  }

  const locations: SanitizedValhallaRequest["locations"] = [];
  for (const rawLoc of obj.locations) {
    if (rawLoc === null || typeof rawLoc !== "object" || Array.isArray(rawLoc)) {
      throw new HttpError(400, "INVALID_LOCATIONS", "Each location must be an object");
    }
    const loc = rawLoc as Record<string, unknown>;
    if (!isFiniteInRange(loc.lat, -90, 90) || !isFiniteInRange(loc.lon, -180, 180)) {
      throw new HttpError(400, "INVALID_COORDINATES", "Location lat/lon values are out of range");
    }
    const cleanLoc: SanitizedValhallaRequest["locations"][number] = {
      lat: loc.lat,
      lon: loc.lon,
    };
    if (loc.heading !== undefined) {
      if (!isFiniteInRange(loc.heading, 0, 360)) {
        throw new HttpError(400, "INVALID_HEADING", "Location heading must be between 0 and 360");
      }
      cleanLoc.heading = Math.round(loc.heading) % 360;
    }
    if (loc.type !== undefined) {
      if (typeof loc.type !== "string" || !ALLOWED_LOCATION_TYPES.has(loc.type)) {
        throw new HttpError(400, "INVALID_LOCATION_TYPE", "Unsupported location waypoint type");
      }
      cleanLoc.type = loc.type;
    }
    locations.push(cleanLoc);
  }

  if (typeof obj.costing !== "string" || !ALLOWED_COSTINGS.has(obj.costing)) {
    throw new HttpError(400, "INVALID_COSTING", "Unsupported Valhalla costing profile");
  }

  const directionsOptions: SanitizedValhallaRequest["directions_options"] = {
    units: "kilometers",
  };
  if (obj.directions_options !== undefined) {
    if (
      obj.directions_options === null ||
      typeof obj.directions_options !== "object" ||
      Array.isArray(obj.directions_options)
    ) {
      throw new HttpError(400, "INVALID_DIRECTIONS_OPTIONS", "directions_options must be an object");
    }
    const dir = obj.directions_options as Record<string, unknown>;
    if (dir.units !== undefined) {
      if (dir.units !== "kilometers" && dir.units !== "miles") {
        throw new HttpError(400, "INVALID_UNITS", "directions_options.units must be kilometers or miles");
      }
      directionsOptions.units = dir.units;
    }
    if (dir.language !== undefined) {
      if (typeof dir.language !== "string" || !LANGUAGE_PATTERN.test(dir.language)) {
        throw new HttpError(400, "INVALID_LANGUAGE", "directions_options.language must be a valid BCP-47 tag");
      }
      directionsOptions.language = dir.language;
    }
  }

  const sanitized: SanitizedValhallaRequest = {
    locations,
    costing: obj.costing,
    directions_options: directionsOptions,
  };

  if (obj.costing_options !== undefined) {
    if (
      obj.costing_options === null ||
      typeof obj.costing_options !== "object" ||
      Array.isArray(obj.costing_options)
    ) {
      throw new HttpError(400, "INVALID_COSTING_OPTIONS", "costing_options must be an object");
    }
    const rawPerCosting = (obj.costing_options as Record<string, unknown>)[obj.costing];
    if (rawPerCosting !== undefined) {
      if (
        rawPerCosting === null ||
        typeof rawPerCosting !== "object" ||
        Array.isArray(rawPerCosting)
      ) {
        throw new HttpError(400, "INVALID_COSTING_OPTIONS", "costing_options profile must be an object");
      }
      const cleanProfileOpts: Record<string, number | boolean> = {};
      for (const [k, v] of Object.entries(rawPerCosting as Record<string, unknown>)) {
        if (FORBIDDEN_COSTING_OPTION_KEYS.has(k) || !/^[a-z_]{1,40}$/.test(k)) {
          continue;
        }
        if (typeof v === "boolean" || (typeof v === "number" && Number.isFinite(v))) {
          cleanProfileOpts[k] = v;
        }
      }
      if (Object.keys(cleanProfileOpts).length > 0) {
        sanitized.costing_options = { [obj.costing]: cleanProfileOpts };
      }
    }
  }

  // Adaptive live traffic is gated behind the opt-in server flag and Pro Subscription to prevent surprise Stadia Standard billing.
  let trafficApplied = false;
  if (opts.enableTraffic && opts.isProSubscription) {
    trafficApplied = true;
    let dateTime: { type: number; value?: string } = { type: 0 };
    if (obj.date_time && typeof obj.date_time === "object" && !Array.isArray(obj.date_time)) {
      const dt = obj.date_time as Record<string, unknown>;
      if (dt.type === 0) {
        dateTime = { type: 0 };
      } else if (
        (dt.type === 1 || dt.type === 2) &&
        typeof dt.value === "string" &&
        DATE_TIME_VALUE_PATTERN.test(dt.value)
      ) {
        dateTime = { type: dt.type, value: dt.value };
      }
    }
    sanitized.date_time = dateTime;
    sanitized.speed_types = ["current", "predicted", "constrained", "freeflow"];
  }

  return { payload: sanitized, trafficApplied };
}

// Geocoding v2 has no default language and mixes local scripts into place names without one.
function validateLang(url: URL): string {
  const lang = url.searchParams.get("lang")?.trim() || "en";
  if (!LANGUAGE_PATTERN.test(lang)) {
    throw new HttpError(400, "INVALID_LANGUAGE", "Query parameter 'lang' must be a valid BCP-47 tag");
  }
  return lang;
}

export function validatePlaceParams(url: URL): { id: string; lang: string } {
  const id = url.searchParams.get("id")?.trim() ?? "";
  if (!PLACE_ID_PATTERN.test(id)) {
    throw new HttpError(400, "INVALID_PLACE_ID", "Query parameter 'id' must be one place ID from /v1/search");
  }
  return { id, lang: validateLang(url) };
}

export function validateSearchParams(url: URL): ValidatedSearchParams {
  const rawText = url.searchParams.get("text") ?? "";
  const text = rawText.trim();
  if (text.length < 2 || text.length > 120 || CONTROL_CHAR_PATTERN.test(text)) {
    throw new HttpError(
      400,
      "INVALID_QUERY",
      "Query parameter 'text' must be 2 to 120 printable characters"
    );
  }

  const rawMode = (url.searchParams.get("mode") ?? "search").trim().toLowerCase();
  if (rawMode !== "search" && rawMode !== "autocomplete") {
    throw new HttpError(400, "INVALID_MODE", "Query parameter 'mode' must be 'search' or 'autocomplete'");
  }

  const rawSize = url.searchParams.get("size");
  let size = 6;
  if (rawSize !== null && rawSize.trim() !== "") {
    const parsedSize = Number.parseInt(rawSize.trim(), 10);
    if (!Number.isFinite(parsedSize) || parsedSize < 1 || parsedSize > 10) {
      throw new HttpError(400, "INVALID_SIZE", "Query parameter 'size' must be between 1 and 10");
    }
    size = parsedSize;
  }

  const rawLat = url.searchParams.get("focus.point.lat");
  const rawLon = url.searchParams.get("focus.point.lon");
  let focusLat: number | undefined;
  let focusLon: number | undefined;
  if (rawLat !== null || rawLon !== null) {
    if (rawLat === null || rawLon === null) {
      throw new HttpError(
        400,
        "INVALID_FOCUS_POINT",
        "Both focus.point.lat and focus.point.lon must be provided together"
      );
    }
    const lat = Number(rawLat);
    const lon = Number(rawLon);
    if (!isFiniteInRange(lat, -90, 90) || !isFiniteInRange(lon, -180, 180)) {
      throw new HttpError(400, "INVALID_FOCUS_POINT", "Focus point coordinates are out of range");
    }
    focusLat = lat;
    focusLon = lon;
  }

  let layers: string | undefined;
  const rawLayers = url.searchParams.get("layers")?.trim();
  if (rawLayers) {
    const parts = rawLayers
      .split(",")
      .map((s) => s.trim().toLowerCase())
      .filter(Boolean);
    if (parts.length === 0 || parts.some((p) => !ALLOWED_PELIAS_LAYERS.has(p))) {
      throw new HttpError(400, "INVALID_LAYERS", "Unsupported Pelias layer filter");
    }
    layers = parts.join(",");
  }

  let boundaryCountry: string | undefined;
  const rawCountry = url.searchParams.get("boundary.country")?.trim();
  if (rawCountry) {
    if (!COUNTRY_CODE_PATTERN.test(rawCountry)) {
      throw new HttpError(400, "INVALID_COUNTRY", "boundary.country must be ISO-3166 country codes");
    }
    boundaryCountry = rawCountry.toUpperCase();
  }

  return {
    mode: rawMode,
    text,
    size,
    lang: validateLang(url),
    ...(focusLat !== undefined ? { focusLat, focusLon } : {}),
    ...(layers ? { layers } : {}),
    ...(boundaryCountry ? { boundaryCountry } : {}),
  };
}
