import { readFileSync } from "node:fs";
import { build } from "esbuild";
import { convertV4MiniflareOptions, Miniflare } from "miniflare";
import { afterAll, describe, expect, it } from "vitest";
import config from "../wrangler.invite.json";

const read = (path: string) => readFileSync(`../../${path}`, "utf8");
const page = read("web/invite/index.html");
const CERTS = ["AB:".repeat(31) + "01", "CD:".repeat(31) + "02"];

const script = await build({ entryPoints: ["src/invite-page.ts"], bundle: true, write: false, format: "esm", target: "es2022", loader: { ".html": "text" } });
const start = (bindings: Record<string, string>) => new Miniflare(convertV4MiniflareOptions({
  modules: true, script: script.outputFiles[0]!.text, compatibilityDate: config.compatibility_date, bindings,
}));
const mf = start({ APP_CERT_SHA256: CERTS.join(",") });
const unsigned = start({});
afterAll(() => Promise.all([mf.dispose(), unsigned.dispose()]));

const get = (path: string, init?: { method: string }) => mf.dispatchFetch(`https://ridehud.techbuz.net${path}`, { redirect: "manual", ...init });

describe("the invite page", () => {
  it("answers every invite path with the unchanged page and all its headers", async () => {
    for (const path of ["/j/1AAAAAAAAAAAAAAAAAAAAAA", "/j/9anything", "/j/", "/j/1AAAA?utm=x"]) {
      const response = await get(path);
      expect(response.status).toBe(200);
      expect(await response.text()).toBe(page);
      const policy = /Content-Security-Policy" content="([^"]+)"/.exec(page)![1];
      expect(Object.fromEntries(response.headers)).toMatchObject({
        "content-type": "text/html; charset=utf-8",
        "content-security-policy": `${policy}; frame-ancestors 'none'`,
        "referrer-policy": "no-referrer",
        "x-content-type-options": "nosniff",
        "strict-transport-security": "max-age=31536000",
        "cache-control": "public, max-age=3600, no-transform",
      });
      expect(response.headers.has("set-cookie")).toBe(false);
    }
  });

  it.each(["delete-account", "privacy", "terms"])("serves the page %s the same way", async (name) => {
    const response = await get(`/${name}`);
    expect([response.status, await response.text()]).toEqual([200, read(`web/${name}/index.html`)]);
    expect(response.headers.get("content-security-policy")).toMatch(/^default-src 'none'; style-src 'sha256-[^']+'.*; frame-ancestors 'none'$/);
    expect(response.headers.get("content-type")).toBe("text/html; charset=utf-8");
  });

  it("names the app and its certificates, so that Android opens the links", async () => {
    const response = await get("/.well-known/assetlinks.json");
    expect(response.status).toBe(200);
    expect(response.headers.get("content-type")).toBe("application/json");
    expect(await response.json()).toEqual([{
      relation: ["delegate_permission/common.handle_all_urls"],
      target: { namespace: "android_app", package_name: "net.techbuz.ridehud", sha256_cert_fingerprints: CERTS },
    }]);
  });

  it("never publishes the placeholder of the template", async () => {
    const response = await unsigned.dispatchFetch("https://ridehud.techbuz.net/.well-known/assetlinks.json");
    expect(response.status).toBe(404);
    expect(await response.text()).not.toContain("REPLACE_WITH");
    expect((await unsigned.dispatchFetch("https://ridehud.techbuz.net/j/1A")).status).toBe(200);
  });

  it("has nothing else and only answers reads", async () => {
    for (const path of ["/", "/j", "/index.html", "/.well-known/assetlinks.template.json", "/v1/rides", "/delete-account/", "/privacy/", "/terms/"]) expect((await get(path)).status).toBe(404);
    const head = await get("/j/1A", { method: "HEAD" });
    expect([head.status, await head.text(), head.headers.get("content-type")]).toEqual([200, "", "text/html; charset=utf-8"]);
    const post = await get("/j/1A", { method: "POST" });
    expect([post.status, post.headers.get("allow")]).toEqual([405, "GET, HEAD"]);
  });

  it("is served at the address the app puts into its links, without logs or access to anything", () => {
    const host = /const val HOST = "([^"]+)"/.exec(read("app/src/main/java/net/techbuz/ridehud/data/group/RideInvite.kt"))![1];
    expect(config.routes).toEqual([{ pattern: host, custom_domain: true }]);
    expect(config.observability.enabled).toBe(false);
    expect([config.workers_dev, config.preview_urls]).toEqual([false, false]);
    expect(Object.keys(config).sort()).toEqual(["compatibility_date", "main", "name", "observability", "preview_urls", "routes", "workers_dev"]);
  });
});
