import { nodeReferenceS3v4Signature } from "./reference.js";
import { describe, expect, it } from "vitest";
import { presignR2GetUrl } from "../src/s3v4.js";

describe("S3v4 R2 presigned URL signing", () => {
  it("produces an exact S3v4 HMAC-SHA256 signature for Cloudflare R2 path-style URLs", async () => {
    const nowMs = Date.UTC(2026, 11, 20, 10, 15, 30);
    const result = await presignR2GetUrl({
      accountId: "acct1234567890",
      bucketName: "ridehud-packs",
      objectKey: "packs/in-tamil-nadu/20261201T000000Z/map.pmtiles",
      accessKeyId: "AKIAIOSFODNN7EXAMPLE",
      secretAccessKey: "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
      expiresInSeconds: 900,
      nowMs,
    });

    const expectedSig = nodeReferenceS3v4Signature({
      host: "acct1234567890.r2.cloudflarestorage.com",
      canonicalUri: "/ridehud-packs/packs/in-tamil-nadu/20261201T000000Z/map.pmtiles",
      accessKeyId: "AKIAIOSFODNN7EXAMPLE",
      secretAccessKey: "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
      region: "auto",
      amzDate: "20261220T101530Z",
      dateStamp: "20261220",
      expiresInSeconds: 900,
    });

    const parsed = new URL(result.url);
    expect(parsed.origin).toBe("https://acct1234567890.r2.cloudflarestorage.com");
    expect(parsed.pathname).toBe("/ridehud-packs/packs/in-tamil-nadu/20261201T000000Z/map.pmtiles");
    expect(parsed.searchParams.get("X-Amz-Algorithm")).toBe("AWS4-HMAC-SHA256");
    expect(parsed.searchParams.get("X-Amz-Credential")).toBe(
      "AKIAIOSFODNN7EXAMPLE/20261220/auto/s3/aws4_request"
    );
    expect(parsed.searchParams.get("X-Amz-Date")).toBe("20261220T101530Z");
    expect(parsed.searchParams.get("X-Amz-Expires")).toBe("900");
    expect(parsed.searchParams.get("X-Amz-SignedHeaders")).toBe("host");
    expect(parsed.searchParams.get("X-Amz-Signature")).toBe(expectedSig);
    expect(result.expiresInSeconds).toBe(900);
    expect(result.expiresAt).toBe("2026-12-20T10:30:30.000Z");
  });

  it("clamps presigned URL TTL to the [60, 3600] short-lived window", async () => {
    const nowMs = Date.UTC(2026, 11, 20, 10, 0, 0);
    const tooLong = await presignR2GetUrl({
      accountId: "acct1",
      bucketName: "ridehud-packs",
      objectKey: "packs/in-tamil-nadu/20261201T000000Z/map.pmtiles",
      accessKeyId: "AKIA1",
      secretAccessKey: "secret1",
      expiresInSeconds: 999_999,
      nowMs,
    });
    expect(tooLong.expiresInSeconds).toBe(3600);
    expect(new URL(tooLong.url).searchParams.get("X-Amz-Expires")).toBe("3600");

    const tooShort = await presignR2GetUrl({
      accountId: "acct1",
      bucketName: "ridehud-packs",
      objectKey: "packs/in-tamil-nadu/20261201T000000Z/map.pmtiles",
      accessKeyId: "AKIA1",
      secretAccessKey: "secret1",
      expiresInSeconds: 5,
      nowMs,
    });
    expect(tooShort.expiresInSeconds).toBe(60);
    expect(new URL(tooShort.url).searchParams.get("X-Amz-Expires")).toBe("60");
  });

  it("rejects path traversal and malformed R2 object keys", async () => {
    await expect(
      presignR2GetUrl({
        accountId: "acct1",
        bucketName: "ridehud-packs",
        objectKey: "regions/../secrets.json",
        accessKeyId: "AKIA1",
        secretAccessKey: "secret1",
      })
    ).rejects.toThrow(/Path traversal/i);

    await expect(
      presignR2GetUrl({
        accountId: "acct1",
        bucketName: "ridehud-packs",
        objectKey: "/leading-slash.pmtiles",
        accessKeyId: "AKIA1",
        secretAccessKey: "secret1",
      })
    ).rejects.toThrow(/Invalid R2 object key/i);
  });
});
