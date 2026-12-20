import { encodeRfc3986, hmacSha256, hmacSha256Hex } from "./crypto.js";
import { HttpError } from "./types.js";

export interface PresignR2Params {
  accountId: string;
  bucketName: string;
  objectKey: string;
  accessKeyId: string;
  secretAccessKey: string;
  expiresInSeconds?: number;
  nowMs?: number;
  region?: string;
  endpointHost?: string;
  pathStyle?: boolean;
}

export interface PresignedUrlResult {
  url: string;
  expiresInSeconds: number;
  expiresAt: string;
}

const MIN_EXPIRES_SECONDS = 60;
const MAX_EXPIRES_SECONDS = 3600;
const DEFAULT_EXPIRES_SECONDS = 900;

function formatAmzDate(date: Date): { amzDate: string; dateStamp: string } {
  const year = date.getUTCFullYear().toString().padStart(4, "0");
  const month = (date.getUTCMonth() + 1).toString().padStart(2, "0");
  const day = date.getUTCDate().toString().padStart(2, "0");
  const hours = date.getUTCHours().toString().padStart(2, "0");
  const minutes = date.getUTCMinutes().toString().padStart(2, "0");
  const seconds = date.getUTCSeconds().toString().padStart(2, "0");
  const dateStamp = `${year}${month}${day}`;
  return { amzDate: `${dateStamp}T${hours}${minutes}${seconds}Z`, dateStamp };
}

export function validateObjectKey(objectKey: string): string {
  const trimmed = objectKey.trim();
  if (
    !trimmed ||
    trimmed.startsWith("/") ||
    trimmed.includes("\\") ||
    /[\x00-\x1f\x7f]/.test(trimmed)
  ) {
    throw new HttpError(400, "INVALID_OBJECT_KEY", "Invalid R2 object key");
  }
  const segments = trimmed.split("/");
  if (segments.some((seg) => seg === "" || seg === "." || seg === "..")) {
    throw new HttpError(400, "INVALID_OBJECT_KEY", "Path traversal is not permitted in R2 object keys");
  }
  return trimmed;
}

async function deriveSigningKey(
  secretAccessKey: string,
  dateStamp: string,
  region: string,
  service: string
): Promise<Uint8Array> {
  const kDate = await hmacSha256(`AWS4${secretAccessKey}`, dateStamp);
  const kRegion = await hmacSha256(kDate, region);
  const kService = await hmacSha256(kRegion, service);
  return hmacSha256(kService, "aws4_request");
}

// Signs an S3v4 presigned GET URL using Web Crypto so private Cloudflare R2 objects stay unauthenticated-proof.
export async function presignR2GetUrl(
  params: PresignR2Params
): Promise<PresignedUrlResult> {
  const safeKey = validateObjectKey(params.objectKey);
  if (!params.accessKeyId || !params.secretAccessKey || !params.bucketName) {
    throw new HttpError(500, "R2_SIGNING_NOT_CONFIGURED", "R2 presigning credentials are not configured");
  }
  const region = params.region ?? "auto";
  const pathStyle = params.pathStyle ?? true;
  const host =
    params.endpointHost ??
    `${params.accountId}.r2.cloudflarestorage.com`;
  if (!host || host.startsWith(".")) {
    throw new HttpError(500, "R2_SIGNING_NOT_CONFIGURED", "R2 account endpoint is not configured");
  }

  const rawExpires = params.expiresInSeconds ?? DEFAULT_EXPIRES_SECONDS;
  const expiresInSeconds = Math.min(
    Math.max(Math.floor(rawExpires), MIN_EXPIRES_SECONDS),
    MAX_EXPIRES_SECONDS
  );
  const nowMs = params.nowMs ?? Date.now();
  const nowDate = new Date(nowMs);
  const { amzDate, dateStamp } = formatAmzDate(nowDate);
  const credentialScope = `${dateStamp}/${region}/s3/aws4_request`;

  const encodedKeyPath = safeKey
    .split("/")
    .map((segment) => encodeRfc3986(segment))
    .join("/");
  const canonicalUri = pathStyle
    ? `/${encodeRfc3986(params.bucketName)}/${encodedKeyPath}`
    : `/${encodedKeyPath}`;

  const queryParams: Array<[string, string]> = [
    ["X-Amz-Algorithm", "AWS4-HMAC-SHA256"],
    ["X-Amz-Credential", `${params.accessKeyId}/${credentialScope}`],
    ["X-Amz-Date", amzDate],
    ["X-Amz-Expires", String(expiresInSeconds)],
    ["X-Amz-SignedHeaders", "host"],
  ];
  queryParams.sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0));

  const canonicalQueryString = queryParams
    .map(([k, v]) => `${encodeRfc3986(k)}=${encodeRfc3986(v)}`)
    .join("&");

  const canonicalHeaders = `host:${host}\n`;
  const signedHeaders = "host";
  const canonicalRequest = [
    "GET",
    canonicalUri,
    canonicalQueryString,
    canonicalHeaders,
    signedHeaders,
    "UNSIGNED-PAYLOAD",
  ].join("\n");

  const canonicalRequestHash = await sha256HexString(canonicalRequest);
  const stringToSign = [
    "AWS4-HMAC-SHA256",
    amzDate,
    credentialScope,
    canonicalRequestHash,
  ].join("\n");

  const signingKey = await deriveSigningKey(
    params.secretAccessKey,
    dateStamp,
    region,
    "s3"
  );
  const signature = await hmacSha256Hex(signingKey, stringToSign);

  const url = `https://${host}${canonicalUri}?${canonicalQueryString}&X-Amz-Signature=${signature}`;
  const expiresAt = new Date(nowMs + expiresInSeconds * 1000).toISOString();

  return { url, expiresInSeconds, expiresAt };
}

async function sha256HexString(input: string): Promise<string> {
  const bytes = new TextEncoder().encode(input);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  const arr = new Uint8Array(digest);
  let hex = "";
  for (let i = 0; i < arr.length; i++) {
    hex += arr[i]!.toString(16).padStart(2, "0");
  }
  return hex;
}
