import { createHmac, createHash } from "node:crypto";

export function nodeReferenceS3v4Signature(opts: {
  host: string;
  canonicalUri: string;
  accessKeyId: string;
  secretAccessKey: string;
  region: string;
  amzDate: string;
  dateStamp: string;
  expiresInSeconds: number;
}): string {
  const scope = `${opts.dateStamp}/${opts.region}/s3/aws4_request`;
  const canonicalQuery = [
    `X-Amz-Algorithm=AWS4-HMAC-SHA256`,
    `X-Amz-Credential=${encodeURIComponent(`${opts.accessKeyId}/${scope}`)}`,
    `X-Amz-Date=${opts.amzDate}`,
    `X-Amz-Expires=${opts.expiresInSeconds}`,
    `X-Amz-SignedHeaders=host`,
  ].join("&");

  const canonicalRequest = [
    "GET",
    opts.canonicalUri,
    canonicalQuery,
    `host:${opts.host}\n`,
    "host",
    "UNSIGNED-PAYLOAD",
  ].join("\n");

  const reqHash = createHash("sha256").update(canonicalRequest).digest("hex");
  const stringToSign = [
    "AWS4-HMAC-SHA256",
    opts.amzDate,
    scope,
    reqHash,
  ].join("\n");

  const kDate = createHmac("sha256", `AWS4${opts.secretAccessKey}`)
    .update(opts.dateStamp)
    .digest();
  const kRegion = createHmac("sha256", kDate).update(opts.region).digest();
  const kService = createHmac("sha256", kRegion).update("s3").digest();
  const kSigning = createHmac("sha256", kService).update("aws4_request").digest();
  return createHmac("sha256", kSigning).update(stringToSign).digest("hex");
}
