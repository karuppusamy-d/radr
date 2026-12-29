import { afterAll, describe, expect, it } from "vitest";
import { sha256Hex } from "../src/crypto.js";
import type { AttestationVerifier } from "../src/types.js";
import { createWorkerHandler } from "../src/worker.js";
import { createTestEnv, MemoryLogger, StubPlayBillingVerifier } from "./helpers.js";
import { DAY, Server, startServer } from "./ride-harness.js";

const KEY = "test-web-api-key_0123456789";

function setup(firebase: () => Response | Promise<Response>) {
  const now = Date.UTC(2026, 11, 30, 9);
  const { env } = createTestEnv(() => now);
  const calls: Request[] = [];
  const scopes: (boolean | undefined)[] = [];
  const attestationVerifier: AttestationVerifier = {
    async verify(request, _env, _now, riderOnly) {
      scopes.push(riderOnly);
      const id = /^Bearer (\w+)$/.exec(request.headers.get("Authorization") ?? "")?.[1];
      return id ? { valid: true, riderVerified: true, subjectId: id, provider: "firebase_app_check" } : { valid: false };
    },
  };
  const logger = new MemoryLogger();
  const worker = createWorkerHandler({
    now: () => now, attestationVerifier, playBillingVerifier: new StubPlayBillingVerifier(), logger,
    fetcher: async (input, init) => {
      calls.push(new Request(input as string, init as RequestInit));
      return firebase();
    },
  });
  const remove = (body: unknown = { apiKey: KEY }, rider: string | null = "rider", method = "POST") => worker.fetch(
    new Request("https://proxy.ridehud.test/v1/account/delete", {
      method, headers: rider ? { Authorization: `Bearer ${rider}` } : {},
      body: method === "GET" ? undefined : JSON.stringify(body),
    }), env);
  const quota = async (rider: string) => env.SUBJECT_QUOTA.getByName(await sha256Hex(rider));
  const claim = async (rider: string) =>
    (await quota(rider)).claim({ region_id: "in-goa", build_id: "1" } as never, 2);
  const claimed = async (rider: string) => Object.keys(await (await quota(rider)).claims());
  return { remove, claim, claimed, calls, scopes, logger };
}

const refused = (message: string, status = 400) => () => Response.json({ error: { message } }, { status });
const code = async (response: Response) => ((await response.json()) as { error: { code: string } }).error.code;

describe("deleting an account", () => {
  it("deletes it at Firebase with the rider's own token and erases only that rider's data", async () => {
    const { remove, claim, claimed, calls, scopes, logger } = setup(() => Response.json({}));
    await claim("rider");
    await claim("other");
    const response = await remove();
    expect([response.status, await response.text()]).toEqual([204, ""]);
    expect(calls).toHaveLength(1);
    expect(calls[0]!.url).toBe("https://identitytoolkit.googleapis.com/v1/accounts:delete");
    expect(calls[0]!.headers.get("X-Goog-Api-Key")).toBe(KEY);
    expect(await calls[0]!.json()).toEqual({ idToken: "rider" });
    expect(await claimed("rider")).toEqual([]);
    expect(await claimed("other")).toEqual(["in-goa"]);
    // No App Check: a phone that fails it must still be able to delete its account.
    expect(scopes).toEqual([true]);
    expect(logger.serialized()).not.toContain(KEY);
  });

  it("keeps the data while the account still exists, or the free quota would start again", async () => {
    for (const [firebase, status, expected] of [
      [refused("CREDENTIAL_TOO_OLD_LOGIN_AGAIN"), 401, "SIGN_IN_AGAIN"],
      [refused("INVALID_ID_TOKEN"), 401, "SIGN_IN_AGAIN"],
      [refused("TOO_MANY_ATTEMPTS_TRY_LATER : wait"), 502, "ACCOUNT_DELETION_FAILED"],
      [() => new Response("busy", { status: 503 }), 502, "ACCOUNT_DELETION_FAILED"],
      [() => { throw new Error("offline"); }, 502, "ACCOUNT_DELETION_FAILED"],
    ] as const) {
      const { remove, claim, claimed } = setup(firebase);
      await claim("rider");
      const response = await remove();
      expect([response.status, await code(response)]).toEqual([status, expected]);
      expect(await claimed("rider")).toEqual(["in-goa"]);
    }
  });

  it("finishes a deletion whose answer was lost", async () => {
    const { remove, claim, claimed } = setup(refused("USER_NOT_FOUND"));
    await claim("rider");
    expect((await remove()).status).toBe(204);
    expect(await claimed("rider")).toEqual([]);
  });

  it("asks Firebase nothing without a rider, a usable key or the right method", async () => {
    const { remove, calls } = setup(() => Response.json({}));
    expect((await remove(undefined, null)).status).toBe(401);
    for (const body of [{}, null, { apiKey: 5 }, { apiKey: "short" }, { apiKey: `${KEY}&x=1` }]) {
      expect((await remove(body)).status).toBe(400);
    }
    expect((await remove(undefined, "rider", "GET")).status).toBe(405);
    expect(calls).toHaveLength(0);
  });
});

describe("what the server keeps for a rider", () => {
  const mf = startServer();
  const server = new Server(mf);
  afterAll(() => mf.dispose());
  const control = async (path: string) => (await mf.dispatchFetch(`https://proxy.ridehud.test/test/${path}`)).json() as Promise<any>;

  it("goes at once when it is erased, and by itself a year after the last request", async () => {
    const phone = server.phone();
    const subject = await sha256Hex(phone.account);
    const request = () => mf.dispatchFetch("https://proxy.ridehud.test/v1/entitlement", { method: "POST", headers: phone.headers({ "X-Play-Purchase-Token": "lifetime" }) });
    expect((await request()).status).toBe(200);
    const first = await control(`quota/${subject}`);
    expect(first.keys).toContain("minute");
    expect(Math.abs(first.alarm - Date.now() - 365 * DAY)).toBeLessThan(120_000);

    // Still in use half a year later, so the alarm moves instead of erasing.
    await server.clock(183 * DAY);
    expect((await request()).status).toBe(200);
    await server.clock(366 * DAY);
    await control(`quota-alarm/${subject}`);
    const used = await control(`quota/${subject}`);
    expect(used.keys).toContain("minute");
    expect(used.alarm).toBeGreaterThan(first.alarm + 180 * DAY);

    await server.clock(549 * DAY);
    await control(`quota-alarm/${subject}`);
    expect(await control(`quota/${subject}`)).toEqual({ keys: [], alarm: null });

    await request();
    expect((await control(`quota/${subject}`)).alarm).toEqual(expect.any(Number));
    await control(`quota-erase/${subject}`);
    expect(await control(`quota/${subject}`)).toEqual({ keys: [], alarm: null });
  });

  it("also goes by itself when the rider was here before data could expire", async () => {
    await server.clock(0);
    const phone = server.phone();
    const subject = await sha256Hex(phone.account);
    await control(`quota-old/${subject}`);
    expect((await control(`quota/${subject}`)).alarm).toBeNull();

    const response = await mf.dispatchFetch("https://proxy.ridehud.test/v1/entitlement", { method: "POST", headers: phone.headers({ "X-Play-Purchase-Token": "lifetime" }) });
    expect(response.status).toBe(200);
    expect(Math.abs((await control(`quota/${subject}`)).alarm - Date.now() - 365 * DAY)).toBeLessThan(120_000);
  });
});
