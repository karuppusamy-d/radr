import assetLinks from "../../../web/invite/.well-known/assetlinks.template.json";
import deleteAccountPage from "../../../web/delete-account/index.html";
import invitePage from "../../../web/invite/index.html";
import privacyPage from "../../../web/privacy/index.html";
import termsPage from "../../../web/terms/index.html";

// A Worker of its own: it has no access to riders, rides or secrets. See docs/group-rides-invite-page.md.
interface InviteEnv {
  // SHA-256 fingerprints of the certificates that sign the app, separated by commas.
  APP_CERT_SHA256?: string;
}

const COMMON_HEADERS = {
  "X-Content-Type-Options": "nosniff",
  "Strict-Transport-Security": "max-age=31536000",
  "Referrer-Policy": "no-referrer",
};

function html(page: string): Response {
  const policy = /http-equiv="Content-Security-Policy" content="([^"]+)"/.exec(page)![1]!;
  return new Response(page, {
    headers: {
      ...COMMON_HEADERS,
      "Content-Type": "text/html; charset=utf-8",
      "Content-Security-Policy": `${policy}; frame-ancestors 'none'`,
      // no-transform keeps Cloudflare from adding scripts such as its analytics.
      "Cache-Control": "public, max-age=3600, no-transform",
    },
  });
}

function respond(pathname: string, env: InviteEnv): Response {
  if (pathname.startsWith("/j/")) return html(invitePage);
  // Google Play links to the first two from the store page, and the app to the last two.
  if (pathname === "/delete-account") return html(deleteAccountPage);
  if (pathname === "/privacy") return html(privacyPage);
  if (pathname === "/terms") return html(termsPage);
  if (pathname === "/.well-known/assetlinks.json" && env.APP_CERT_SHA256) {
    const links = assetLinks.map((link) => ({
      ...link,
      target: { ...link.target, sha256_cert_fingerprints: env.APP_CERT_SHA256!.split(",") },
    }));
    return Response.json(links, { headers: { ...COMMON_HEADERS, "Cache-Control": "public, max-age=3600" } });
  }
  return new Response("Not found\n", { status: 404, headers: { ...COMMON_HEADERS, "Cache-Control": "no-store" } });
}

export default {
  fetch(request: Request, env: InviteEnv): Response {
    if (request.method !== "GET" && request.method !== "HEAD") {
      return new Response("Method not allowed\n", { status: 405, headers: { ...COMMON_HEADERS, Allow: "GET, HEAD" } });
    }
    const response = respond(new URL(request.url).pathname, env);
    return request.method === "HEAD" ? new Response(null, response) : response;
  },
};
