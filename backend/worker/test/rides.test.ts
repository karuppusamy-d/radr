import { once } from "node:events";
import { readFileSync } from "node:fs";
import { connect } from "node:net";
import { afterAll, afterEach, describe, expect, it, vi } from "vitest";
import { sha256Hex } from "../src/crypto.js";
import { matchRideRoute } from "../src/handlers/rides.js";
import type { Env } from "../src/types.js";
import { createWorkerHandler } from "../src/worker.js";
import staging from "../wrangler.staging.json";
import { createTestEnv, MemoryLogger, StubAttestationVerifier, StubPlayBillingVerifier } from "./helpers.js";
import { DAY, HOUR, MINUTE, position, sealed, Server, startServer, text, type Answer, type Phone, type Ride } from "./ride-harness.js";

const mf = startServer();
const server = new Server(mf);
afterEach(() => server.clock(0));
afterAll(() => mf.dispose());

const NOWHERE = { keys: [], tables: [], alarm: null };
const code = ({ status, body }: Answer) => [status, body.error?.code];
const ok = [204, undefined];
const gone = [404, "RIDE_NOT_FOUND"];
const refusal = ({ status, body: { error } }: Answer) => ({ status, code: error.code, message: error.message, details: error.details });

describe("the switch", () => {
  const paths: Array<[string, string]> = [
    ["POST", "/v1/rides"], ["GET", "/v1/rides/x/preview"], ["POST", "/v1/rides/x/join"], ["POST", "/v1/rides/x/members/1"],
    ["POST", "/v1/rides/x/state"], ["POST", "/v1/rides/x/invite"], ["POST", "/v1/rides/x/me"], ["POST", "/v1/rides/x/leave"],
    ["PUT", "/v1/rides/x/route"], ["GET", "/v1/rides/x/route"], ["PUT", "/v1/rides/x/items/checkin"], ["GET", "/v1/rides/x/live"],
    ["GET", "/v1/blocks"], ["DELETE", "/v1/blocks/x"],
  ];

  it.each([undefined, "", "false", "1", "TRUE", "true "])("answers every ride path like an unknown one when RIDES_ENABLED is %j", async (value) => {
    const { env } = createTestEnv(() => 0, { RIDES_ENABLED: value });
    const attestationVerifier = new StubAttestationVerifier();
    const verify = vi.spyOn(attestationVerifier, "verify");
    const logger = new MemoryLogger();
    const worker = createWorkerHandler({ now: () => 0, attestationVerifier, logger });
    const ask = async (method: string, path: string) => {
      const response = await worker.fetch(new Request(`https://proxy.ridehud.test${path}`, { method }), env);
      const { error } = await response.json() as { error: Record<string, unknown> };
      return { status: response.status, code: error.code, message: error.message };
    };
    const unknown = await ask("GET", "/v1/nothing");
    expect(unknown).toEqual({ status: 404, code: "NOT_FOUND", message: "Endpoint not found" });
    for (const [method, path] of paths) {
      expect(matchRideRoute(path)?.methods).toContain(method);
      expect(await ask(method, path)).toEqual(unknown);
      expect(await ask("DELETE", path)).toEqual(unknown);
    }
    expect(verify).not.toHaveBeenCalled();
    expect(new Set(logger.events.map((e) => e.route))).toEqual(new Set(["/unknown"]));
  });

  it("is off in both checked-in configurations, which bind the room with its own migration", () => {
    expect(staging.vars.RIDES_ENABLED).toBe("false");
    const production = readFileSync("wrangler.toml", "utf8");
    expect(production).toContain('RIDES_ENABLED = "false"\n');
    expect(production).toContain('[[durable_objects.bindings]]\nname = "RIDE_ROOM"\nclass_name = "RideRoom"\n');
    expect(production).toContain('[[migrations]]\ntag = "v2"\nnew_sqlite_classes = ["RideRoom"]\n');
  });
});

describe("creating a ride", () => {
  it("needs sign-in, attestation and the subscription, and Lifetime does not cover it", async () => {
    const ride = await server.ride();
    const anonymous = await mf.dispatchFetch(`https://proxy.ridehud.test${ride.path}/preview`, { headers: ride.invited() });
    expect(anonymous.status).toBe(401);
    for (const receipt of [undefined, "lifetime"]) {
      const answer = await server.phone("guest", receipt).post("/v1/rides", { ...ride.createBody(), id: sealed(16) });
      expect(code(answer)).toEqual([403, "SUBSCRIPTION_REQUIRED"]);
    }
  });

  it("lets a listed tester lead without a receipt", async () => {
    const { env } = createTestEnv(() => 0, {
      RIDES_ENABLED: "true",
      TESTER_SUBJECT_HASHES: await sha256Hex("tester"),
      RIDE_ROOM: { getByName: () => ({ findCreated: () => ({ value: null }), create: async () => ({ value: { created: true, ride: {} } }) }) } as unknown as Env["RIDE_ROOM"],
    });
    const attestationVerifier = { verify: async (request: Request) => ({
      valid: true, riderVerified: true, provider: "firebase_app_check" as const, subjectId: request.headers.get("test-subject")!,
    }) };
    const worker = createWorkerHandler({ now: () => 0, attestationVerifier, logger: new MemoryLogger() });
    for (const [subject, status] of [["tester", 201], ["other", 403]] as const) {
      const response = await worker.fetch(new Request("https://proxy.ridehud.test/v1/rides", {
        method: "POST", headers: { "test-subject": subject },
        body: JSON.stringify({ id: sealed(16), joinTokenHash: sealed(32), preview: sealed() }),
      }), env);
      expect(response.status).toBe(status);
    }
  });

  it("answers a repeat with the same ride and refuses another account", async () => {
    const ride = await server.ride();
    const other = server.phone("other", "subscription");
    const repeat = await ride.leader.post("/v1/rides", { ...ride.createBody(), preview: sealed() });
    expect(repeat.status).toBe(200);
    expect(repeat.body).toMatchObject({ number: 0, ride: { state: "lobby", key: 0, livePositions: false, routeVersion: 0 } });
    expect((await ride.leader.get(`${ride.path}/preview`, ride.invited())).body.preview).toBe(ride.preview);
    expect(code(await other.post("/v1/rides", ride.createBody()))).toEqual([409, "RIDE_EXISTS"]);
  });

  it("answers no repeat for a creator who left or was removed", async () => {
    for (const removed of [false, true]) {
      const ride = await server.ride();
      const rider = await ride.add();
      if (removed) {
        await ride.member(rider.number, { action: "role", role: "leader" });
        expect(code(await ride.member(0, ride.removeBody([rider.number]), rider.phone))).toEqual(ok);
      } else await ride.leave(ride.leader);
      expect(code(await ride.leader.post("/v1/rides", ride.createBody()))).toEqual([409, "RIDE_EXISTS"]);
    }
  });

  it("allows 10 new rides a day and counts neither repeats nor refusals", async () => {
    const leader = server.phone("busy", "subscription");
    const body = (id = sealed(16)) => ({ id, joinTokenHash: sealed(32), preview: sealed() });
    const first = body();
    const pair = await Promise.all([leader.post("/v1/rides", first), leader.post("/v1/rides", first)]);
    expect(pair.map((a) => a.status).sort()).toEqual([200, 201]);
    const taken = (await server.ride()).createBody();
    expect((await leader.post("/v1/rides", taken)).status).toBe(409);
    for (let i = 0; i < 9; i++) expect((await leader.post("/v1/rides", body())).status).toBe(201);
    const refused = await leader.post("/v1/rides", body());
    expect(code(refused)).toEqual([429, "RIDE_QUOTA_EXCEEDED"]);
    expect(Number(refused.headers.get("Retry-After"))).toBeGreaterThan(0);
    expect((await leader.post("/v1/rides", first)).status).toBe(200);
    await server.clock(DAY);
    expect((await leader.post("/v1/rides", body())).status).toBe(201);
  });

  it.each([
    ["another request made the ride in between", async () => ({ value: { created: false, ride: {} } }), 200],
    ["another account made the ride in between", async () => ({ refused: { code: "RIDE_EXISTS" } }), 409],
    ["the room fails", async () => { throw new Error("room failed"); }, 500],
  ])("gives back the daily count when %s", async (_, create, status) => {
    const { env } = createTestEnv(() => 0, {
      RIDES_ENABLED: "true",
      RIDE_ROOM: { getByName: () => ({ findCreated: () => ({ value: null }), create }) } as unknown as Env["RIDE_ROOM"],
    });
    const attestationVerifier = new StubAttestationVerifier();
    attestationVerifier.allowToken("app", "rider");
    const playBillingVerifier = new StubPlayBillingVerifier();
    playBillingVerifier.allowReceipt("receipt", { valid: true, tier: "PRO_SUBSCRIPTION" });
    const worker = createWorkerHandler({ now: () => 0, attestationVerifier, playBillingVerifier, logger: new MemoryLogger() });
    for (let i = 0; i < 11; i++) {
      const response = await worker.fetch(new Request("https://proxy.ridehud.test/v1/rides", {
        method: "POST", headers: { "X-Firebase-AppCheck": "app", "X-Play-Purchase-Token": "receipt" },
        body: JSON.stringify({ id: sealed(16), joinTokenHash: sealed(32), preview: sealed() }),
      }), env);
      expect(response.status).toBe(status);
    }
  });

  it("validates the body", async () => {
    const leader = server.phone("leader", "subscription");
    const body = { id: sealed(16), joinTokenHash: sealed(32), preview: sealed() };
    for (const bad of [
      [], { ...body, id: "short" }, { ...body, id: `${"A".repeat(21)}B` }, { ...body, joinTokenHash: sealed(31) },
      { ...body, preview: "" }, { ...body, preview: "a+b=" }, { ...body, preview: 5 },
    ]) expect(code(await leader.post("/v1/rides", bad))).toEqual([400, "INVALID_REQUEST"]);
    expect(code(await leader.post("/v1/rides", { ...body, preview: sealed(1025) }))).toEqual([413, "PAYLOAD_TOO_LARGE"]);
    expect((await leader.post("/v1/rides", { ...body, preview: sealed(1024) })).status).toBe(201);
  });

  it("keeps its own request counters, so reconnecting costs no route or map requests", async () => {
    const ride = await server.ride();
    const guest = server.phone();
    // All requests have to fall into one minute.
    await server.clock(MINUTE - Date.now() % MINUTE);
    const statuses: number[] = [];
    for (let i = 0; i < 60; i++) statuses.push((await guest.get(`${ride.path}/preview`, ride.invited())).status);
    expect(statuses).toEqual(Array(60).fill(200));
    const refused = await guest.get(`${ride.path}/preview`, ride.invited());
    expect(code(refused)).toEqual([429, "RATE_LIMIT_EXCEEDED"]);
    expect(Number(refused.headers.get("Retry-After"))).toBeGreaterThan(0);
    const others = [];
    for (let i = 0; i < 3; i++) others.push((await guest.get("/v1/regions/catalog")).status);
    expect(others).not.toContain(429);
  });
});

describe("joining", () => {
  it("shows the preview only for the right token and gives every dead end the same answer", async () => {
    const ride = await server.ride();
    const ended = await server.ride();
    await ended.end();
    const guest = server.phone();
    const preview = await guest.get(`${ride.path}/preview`, ride.invited());
    expect(preview).toMatchObject({ status: 200, body: { preview: ride.preview, state: "lobby", livePositions: false, freePlaces: 19 } });

    const answers = [
      await guest.get(`${ride.path}/preview`), await guest.get(`${ride.path}/preview`, ride.invited(sealed(32))),
      await guest.get(`${ride.path}/preview`, ride.invited("%")), await guest.get(`${ended.path}/preview`, ended.invited()),
      await guest.get(`/v1/rides/${sealed(16)}/preview`, ride.invited()), await guest.get("/v1/rides/bad/preview", ride.invited()),
      await ride.join(guest, sealed(), sealed(32)), await ended.join(guest),
      await guest.get(`${ride.path}/route`), await guest.get(`${ride.path}/live`, { Upgrade: "websocket" }),
      await ride.leave(guest), await ended.end(), await ended.leave(ended.leader), await ride.me(guest, "started"),
    ].map(refusal);
    expect(new Set(answers.map((a) => JSON.stringify(a)))).toEqual(
      new Set([JSON.stringify({ status: 404, code: "RIDE_NOT_FOUND", message: "This ride does not exist" })])
    );
  });

  it("tells a waiting guest nothing about the group until the leader accepts", async () => {
    const ride = await server.ride();
    await ride.add();
    const leader = await ride.leader.live(ride);
    await leader.next("hello");
    const guest = await ride.ask();
    expect((await leader.next("member")).member).toMatchObject({ number: 2, state: "pending", request: guest.request, joinedAtMs: null });

    const live = await guest.phone.live(ride);
    expect(await live.next("hello")).toEqual({
      type: "hello", serverTimeMs: expect.any(Number), you: { number: 2, role: "rider", state: "pending" },
    });
    await ride.leader.put(`${ride.path}/items/regroup`, { key: 0, data: sealed() });
    await ride.leader.raw("PUT", `${ride.path}/route`, "route");
    await ride.start();
    expect(await live.drain()).toEqual([]);
    expect(code(await guest.phone.get(`${ride.path}/route`))).toEqual([403, "NOT_ACCEPTED"]);
    expect(code(await guest.phone.put(`${ride.path}/items/checkin`, { key: 0, data: "aa" }))).toEqual([403, "NOT_ACCEPTED"]);

    const body = ride.acceptBody();
    expect(code(await ride.member(2, body))).toEqual(ok);
    const hello = await live.next("hello");
    expect(hello).toMatchObject({ you: { number: 2, state: "joined" }, ride: { state: "riding", routeVersion: 1 }, keys: [{ key: 0, box: body.box }] });
    expect(hello.members.map((m: any) => [m.number, m.role])).toEqual([[0, "leader"], [1, "rider"], [2, "rider"]]);
    expect(hello.items.map((i: any) => i.kind).sort()).toEqual(["regroup", "roster"]);
    expect(await live.drain()).toEqual([]);
  });

  it("shows requests to the leader only", async () => {
    const ride = await server.ride();
    const rider = await ride.add();
    const live = await rider.phone.live(ride);
    await live.next("hello");
    const guest = await ride.ask();
    await ride.leave(guest.phone);
    expect(await live.drain()).toEqual([]);
    await ride.ask();
    expect((await ride.hello(rider.phone)).members).toHaveLength(2);
    expect((await ride.hello(ride.leader)).members.map((m: any) => m.state)).toEqual(["joined", "joined", "pending"]);
  });

  it("answers the same request with the same number and a different one with a conflict", async () => {
    const ride = await server.ride();
    const guest = await ride.ask();
    expect((await ride.join(guest.phone, guest.request)).body).toEqual({ number: 1, state: "pending" });
    expect(refusal(await ride.join(guest.phone))).toMatchObject({ code: "ALREADY_IN_RIDE", details: { number: 1, state: "pending" } });
    expect(code(await ride.join(guest.phone, sealed(), sealed(32)))).toEqual(gone);
    await ride.member(1, ride.acceptBody());
    const oldToken = ride.token;
    await ride.setInvite();
    await ride.leader.post(`${ride.path}/invite`, { joinTokenHash: ride.tokenHash, preview: ride.preview });
    expect((await ride.join(guest.phone, guest.request, oldToken)).body).toEqual({ number: 1, state: "joined" });
    expect(code(await ride.join(ride.leader))).toEqual([409, "ALREADY_IN_RIDE"]);
    expect(code(await ride.leave(guest.phone))).toEqual(ok);
    expect(code(await ride.leave(guest.phone))).toEqual(ok);
    expect((await ride.join(guest.phone)).body).toEqual({ number: 2, state: "pending" });
  });

  it("keeps the box and the roster of the first accept", async () => {
    const ride = await server.ride();
    const guest = await ride.ask();
    const first = ride.acceptBody();
    expect(code(await ride.member(1, first))).toEqual(ok);
    expect(code(await ride.member(1, ride.acceptBody()))).toEqual(ok);
    expect(await ride.hello(guest.phone)).toMatchObject({
      keys: [{ key: 0, box: first.box }], items: [{ kind: "roster", key: 0, data: first.items.roster }],
    });
  });

  it("takes 20 riders and 20 waiting requests", async () => {
    const ride = await server.ride();
    const guests = [];
    for (let i = 0; i < 20; i++) guests.push(await ride.ask());
    expect(code(await ride.join(server.phone()))).toEqual([409, "REQUESTS_FULL"]);
    // Waiting requests take no places.
    expect((await server.phone().get(`${ride.path}/preview`, ride.invited())).body.freePlaces).toBe(19);
    for (const g of guests.slice(0, 19)) expect(code(await ride.member(g.number, ride.acceptBody()))).toEqual(ok);
    expect(code(await ride.member(20, ride.acceptBody()))).toEqual([409, "RIDE_FULL"]);
    expect(code(await ride.join(server.phone()))).toEqual([409, "RIDE_FULL"]);
    await ride.leave(guests[0]!.phone);
    expect(code(await ride.member(20, ride.acceptBody()))).toEqual(ok);
  });

  it("gives the last place and one number per account to parallel requests only once", async () => {
    const ride = await server.ride();
    for (let i = 0; i < 18; i++) await ride.add();
    const guest = server.phone();
    const joins = await Promise.all([1, 2, 3].map(() => ride.join(guest, "same")));
    expect(joins.map((a) => a.body)).toEqual(Array(3).fill({ number: 19, state: "pending" }));
    const other = await ride.ask();
    const accepts = await Promise.all([19, other.number].map((n) => ride.member(n, ride.acceptBody())));
    expect(accepts.map((a) => code(a)[1] ?? "ok").sort()).toEqual(["RIDE_FULL", "ok"]);
  });

  it("stops one account from using up the member numbers", async () => {
    const ride = await server.ride();
    const guest = server.phone();
    for (let i = 1; i <= 10; i++) {
      expect((await ride.join(guest)).body.number).toBe(i);
      await ride.leave(guest);
    }
    expect(code(await ride.join(guest))).toEqual([409, "JOIN_LIMIT"]);
    expect((await ride.join(server.phone())).body.number).toBe(11);
  });

  it("blocks a declined account until there is a new link", async () => {
    const ride = await server.ride();
    const guest = await ride.ask();
    const live = await guest.phone.live(ride);
    expect(code(await ride.member(1, { action: "decline" }))).toEqual(ok);
    expect(code(await ride.member(1, { action: "decline" }))).toEqual(ok);
    expect(await live.closing()).toEqual({ code: 4004, reason: "declined" });
    expect(code(await ride.join(guest.phone))).toEqual([403, "RIDE_DECLINED"]);
    expect(code(await guest.phone.get(`${ride.path}/preview`, ride.invited()))).toEqual([403, "RIDE_DECLINED"]);
    expect(code(await guest.phone.get(`${ride.path}/live`, { Upgrade: "websocket" }))).toEqual([403, "RIDE_DECLINED"]);
    expect(code(await ride.member(1, ride.acceptBody()))).toEqual([409, "WRONG_MEMBER_STATE"]);
    await ride.setInvite();
    await ride.leader.post(`${ride.path}/invite`, { joinTokenHash: ride.tokenHash, preview: ride.preview });
    expect((await ride.join(guest.phone)).body).toEqual({ number: 2, state: "pending" });
  });
});

describe("replacing the invite", () => {
  it("cancels the old link and its requests, keeps the riders, and survives a repeat", async () => {
    const ride = await server.ride();
    const rider = await ride.add();
    const waiting = await ride.ask();
    const live = await waiting.phone.live(ride);
    const oldToken = ride.token;
    await ride.setInvite();
    const body = { joinTokenHash: ride.tokenHash, preview: sealed() };
    expect(code(await ride.leader.post(`${ride.path}/invite`, body))).toEqual(ok);
    expect((await live.closing()).code).toBe(4002);
    expect(code(await waiting.phone.get(`${ride.path}/live`, { Upgrade: "websocket" }))).toEqual(gone);
    expect(code(await ride.join(server.phone(), sealed(), oldToken))).toEqual(gone);
    expect((await server.phone().get(`${ride.path}/preview`, ride.invited())).body.preview).toBe(body.preview);

    const next = await ride.ask();
    const newPreview = { ...body, preview: sealed() };
    expect(code(await ride.leader.post(`${ride.path}/invite`, newPreview))).toEqual(ok);
    expect((await server.phone().get(`${ride.path}/preview`, ride.invited())).body.preview).toBe(newPreview.preview);
    const members = (await ride.hello(ride.leader)).members;
    expect(members.map((m: any) => [m.number, m.state])).toEqual([[0, "joined"], [rider.number, "joined"], [next.number, "pending"]]);
  });
});

describe("roles", () => {
  it("lets only the leader lead", async () => {
    const ride = await server.ride();
    const [a, b, waiting] = [await ride.add(), await ride.add(), await ride.ask()];
    const stranger = server.phone("stranger");
    const requests = (by: Phone): Array<Promise<Answer>> => [
      ride.member(waiting.number, ride.acceptBody(), by), ride.member(waiting.number, { action: "decline" }, by),
      ride.member(b.number, ride.removeBody([0, a.number]), by), ride.member(b.number, { action: "role", role: "sweep" }, by),
      ride.member(b.number, { action: "role", role: "leader" }, by),
      by.post(`${ride.path}/state`, { state: "riding" }), by.post(`${ride.path}/state`, { state: "ended" }),
      by.post(`${ride.path}/invite`, { joinTokenHash: sealed(32), preview: sealed() }),
      by.put(`${ride.path}/items/roster`, { key: 0, data: sealed() }), by.put(`${ride.path}/items/invite`, { key: 0, data: sealed() }),
      by.put(`${ride.path}/items/regroup`, { key: 0, data: sealed() }), by.call("PUT", `${ride.path}/route`, "route"),
    ];
    const before = await ride.hello(ride.leader);
    for (const [by, answer] of [
      [a.phone, [403, "NOT_LEADER"]], [waiting.phone, [403, "NOT_ACCEPTED"]], [stranger, gone],
    ] as const) {
      for (const response of await Promise.all(requests(by))) expect(code(response)).toEqual(answer);
    }
    const after = await ride.hello(ride.leader);
    expect({ ...after, serverTimeMs: 0, ride: 0 }).toEqual({ ...before, serverTimeMs: 0, ride: 0 });
  });

  it("has one sweep, and the leader is not one", async () => {
    const ride = await server.ride();
    await ride.add();
    await ride.add();
    const role = (n: number, value: string) => ride.member(n, { action: "role", role: value });
    const roles = async () => (await ride.hello(ride.leader)).members.map((m: any) => m.role);
    expect(code(await role(1, "sweep"))).toEqual(ok);
    expect(code(await role(1, "sweep"))).toEqual(ok);
    expect(await roles()).toEqual(["leader", "sweep", "rider"]);
    await role(2, "sweep");
    expect(await roles()).toEqual(["leader", "rider", "sweep"]);
    await role(2, "rider");
    expect(await roles()).toEqual(["leader", "rider", "rider"]);
    expect(code(await role(0, "sweep"))).toEqual([409, "HAND_OVER_FIRST"]);
    expect(code(await role(9, "sweep"))).toEqual([409, "WRONG_MEMBER_STATE"]);
    const waiting = await ride.ask();
    expect(refusal(await role(waiting.number, "rider"))).toMatchObject({ code: "WRONG_MEMBER_STATE", details: { state: "pending" } });
    await ride.leave(waiting.phone);
    expect(refusal(await role(waiting.number, "rider"))).toMatchObject({ code: "WRONG_MEMBER_STATE", details: { state: "left" } });
    expect(code(await role(1, "boss"))).toEqual([400, "INVALID_REQUEST"]);
  });

  it("writes a check-in only under the caller's own number", async () => {
    const ride = await server.ride();
    const [a, b] = [await ride.add(), await ride.add()];
    const live = await b.phone.live(ride);
    await live.next("hello");
    const checkin = (phone: Phone, data: string) => phone.put(`${ride.path}/items/checkin`, { key: 0, data, member: b.number });
    expect(code(await checkin(a.phone, "aaaa"))).toEqual(ok);
    expect(await live.next("item")).toEqual({ type: "item", kind: "checkin", member: a.number, key: 0, data: "aaaa" });
    expect(code(await checkin(a.phone, "aaaa"))).toEqual(ok);
    expect(await live.drain()).toEqual([]);
    await checkin(b.phone, "bbbb");
    const items = () => ride.hello(ride.leader).then((h) => h.items.filter((i: any) => i.kind === "checkin").map((i: any) => [i.member, i.data]));
    expect(await items()).toEqual([[1, "aaaa"], [2, "bbbb"]]);
    await ride.leave(a.phone);
    expect(await items()).toEqual([[2, "bbbb"]]);
  });
});

describe("removing a rider", () => {
  it("changes the key for everyone else, closes the socket and blocks the account", async () => {
    const ride = await server.ride();
    const [a, b] = [await ride.add(), await ride.add()];
    await ride.leader.put(`${ride.path}/items/invite`, { key: 0, data: sealed() });
    const [removed, stays] = [await a.phone.live(ride), await b.phone.live(ride)];
    await stays.next("hello");

    expect(refusal(await ride.member(a.number, ride.removeBody([0])))).toMatchObject({
      code: "KEY_CHANGE_INCOMPLETE", details: { members: [b.number], items: ["invite"] },
    });
    expect(refusal(await ride.member(a.number, ride.removeBody([0, b.number])))).toMatchObject({
      code: "KEY_CHANGE_INCOMPLETE", details: { members: [], items: ["invite"] },
    });
    const body = ride.removeBody([0, b.number], { roster: sealed(), invite: sealed() });
    // The leader's own box is needed too, and boxes for anybody else are ignored.
    expect(refusal(await ride.member(a.number, { ...body, boxes: body.boxes.slice(1) }))).toMatchObject({
      code: "KEY_CHANGE_INCOMPLETE", details: { members: [0], items: [] },
    });
    body.boxes.push({ member: a.number, box: sealed() }, { member: 200, box: sealed() });
    expect(refusal(await ride.member(a.number, { ...body, key: 2 }))).toMatchObject({ code: "KEY_MISMATCH", details: { key: 0 } });
    expect(code(await ride.member(a.number, body))).toEqual(ok);
    expect(code(await ride.member(a.number, ride.removeBody([0, b.number])))).toEqual(ok);
    expect(await removed.closing()).toEqual({ code: 4001, reason: "removed" });
    expect(await stays.drain()).toEqual([
      { type: "member", member: expect.objectContaining({ number: a.number, state: "removed" }) },
      { type: "key", key: 1, box: body.boxes[1]!.box },
      { type: "item", kind: "roster", key: 1, data: body.items.roster },
      { type: "item", kind: "invite", key: 1, data: body.items.invite },
    ]);

    for (const answer of [
      await a.phone.get(`${ride.path}/live`, { Upgrade: "websocket" }), await a.phone.get(`${ride.path}/route`),
      await ride.join(a.phone), await a.phone.get(`${ride.path}/preview`, ride.invited()),
    ]) expect(code(answer)).toEqual([403, "RIDE_REMOVED"]);
    expect((await server.inspect(ride)).keys).toEqual(["boxes:0", "boxes:2", "ride"]);
    // A new link does not lift this block.
    await ride.setInvite();
    await ride.leader.post(`${ride.path}/invite`, { joinTokenHash: ride.tokenHash, preview: ride.preview });
    expect(code(await ride.join(a.phone))).toEqual([403, "RIDE_REMOVED"]);
  });

  it("keeps the boxes in order for a phone that was offline and gives a late rider only the newest key", async () => {
    const ride = await server.ride();
    const [a, b, c] = [await ride.add(), await ride.add(), await ride.add()];
    const first = ride.removeBody([0, b.number, c.number]);
    await ride.member(a.number, first);
    ride.key = 1;
    const second = ride.removeBody([0, c.number]);
    await ride.member(b.number, second);
    ride.key = 2;
    expect((await ride.hello(c.phone)).keys).toEqual([
      { key: 0, box: expect.any(String) }, { key: 1, box: first.boxes[2]!.box }, { key: 2, box: second.boxes[1]!.box },
    ]);
    expect(refusal(await ride.member((await ride.ask()).number, { ...ride.acceptBody(), key: 1 }))).toMatchObject({ code: "KEY_MISMATCH", details: { key: 2 } });
    const late = await ride.add(server.phone("late"));
    expect((await ride.hello(late.phone)).keys.map((k: any) => k.key)).toEqual([2]);
    for (const key of [1, 3]) {
      expect(refusal(await c.phone.put(`${ride.path}/items/checkin`, { key, data: "aa" }))).toMatchObject({ code: "KEY_MISMATCH", details: { key: 2 } });
    }
  });

  it("leaves out the check-ins that a late rider has no key for", async () => {
    const ride = await server.ride();
    const [a, b] = [await ride.add(), await ride.add()];
    await a.phone.put(`${ride.path}/items/checkin`, { key: 0, data: "aaaa" });
    await ride.member(b.number, ride.removeBody([0, a.number]));
    ride.key = 1;
    const late = await ride.ask();
    const live = await late.phone.live(ride);
    await ride.member(late.number, ride.acceptBody());
    await live.next("hello");
    const items = async (hello: any) => (await hello).items.map((i: any) => [i.kind, i.key]).sort();
    expect(await items(live.next("hello"))).toEqual([["roster", 1]]);
    for (const phone of [ride.leader, a.phone]) expect(await items(ride.hello(phone))).toEqual([["checkin", 0], ["roster", 1]]);
    await a.phone.put(`${ride.path}/items/checkin`, { key: 1, data: "bbbb" });
    expect(await items(ride.hello(late.phone))).toEqual([["checkin", 1], ["roster", 1]]);
  });

  it("works for all 255 member numbers of a ride, and no more", async () => {
    const ride = await server.ride();
    for (let n = 1; n <= 255; n++) {
      // Each step takes the leader two requests, and 60 a minute are allowed.
      if (n % 25 === 0) await server.clock(n / 25 * MINUTE);
      expect((await ride.add()).number).toBe(n);
      expect(code(await ride.member(n, ride.removeBody([0])))).toEqual(ok);
      ride.key = n;
    }
    expect(code(await ride.join(server.phone()))).toEqual([409, "JOIN_LIMIT"]);
    expect((await ride.hello(ride.leader)).ride.key).toBe(255);
  }, 30_000);

  it("can follow after the rider left, but not under an old number", async () => {
    const ride = await server.ride();
    const cancelled = await ride.ask();
    await ride.leave(cancelled.phone);
    expect(refusal(await ride.member(cancelled.number, ride.removeBody([0])))).toMatchObject({ code: "WRONG_MEMBER_STATE", details: { state: "left" } });
    const [a, b] = [await ride.add(), await ride.add()];
    await ride.leave(a.phone);
    await ride.leave(b.phone);
    // The block holds although the account's last place is a request it cancelled.
    await ride.ask(a.phone);
    await ride.leave(a.phone);
    expect(code(await ride.member(a.number, ride.removeBody([0])))).toEqual(ok);
    expect(code(await ride.join(a.phone))).toEqual([403, "RIDE_REMOVED"]);
    ride.key = 1;
    const again = await ride.ask(b.phone);
    expect(code(await ride.member(b.number, ride.removeBody([0])))).toEqual([409, "WRONG_MEMBER_STATE"]);
    await ride.member(again.number, ride.acceptBody());
    expect(code(await ride.member(b.number, ride.removeBody([0, again.number])))).toEqual([409, "WRONG_MEMBER_STATE"]);
    // Declining the new request frees the old number.
    const c = await ride.add();
    await ride.leave(c.phone);
    const waiting = await ride.ask(c.phone);
    await ride.member(waiting.number, { action: "decline" });
    expect(code(await ride.member(c.number, ride.removeBody([0, again.number])))).toEqual(ok);
    expect(code(await ride.member(0, ride.removeBody([])))).toEqual([409, "HAND_OVER_FIRST"]);
  });
});

describe("blocking a rider", () => {
  const id = () => sealed(16);
  const done = [200, undefined];
  const block = (ride: Ride, number: number, by: Phone, body: object = {}) => ride.member(number, { action: "block", id: id(), ...body }, by);
  const preview = (ride: Ride, phone: Phone) => phone.get(`${ride.path}/preview`, ride.invited());
  const blocks = async (phone: Phone) => (await phone.get("/v1/blocks")).body.blocks;
  const quota = async (phone: Phone, command = "quota") =>
    (await mf.dispatchFetch(`https://proxy.ridehud.test/test/${command}/${await sha256Hex(phone.account)}`)).json() as Promise<any>;
  const notes = async (phone: Phone) => (await quota(phone)).keys.filter((key: string) => key.startsWith("blocked"));

  // Two riders of an ended ride, the first of whom has blocked the second.
  async function apart(blockId = id()) {
    const ride = await server.ride();
    const [blocker, blocked] = [server.phone("blocker", "subscription"), server.phone("blocked", "subscription")];
    await ride.add(blocker);
    const { number } = await ride.add(blocked);
    expect(code(await block(ride, number, blocker, { id: blockId }))).toEqual(done);
    await ride.end();
    return { blocker, blocked };
  }

  it("keeps the two out of each other's rides, and tells only the one who blocked", async () => {
    const { blocker, blocked } = await apart();
    const theirs = await server.ride();
    await theirs.add(blocked);
    expect(code(await preview(theirs, blocker))).toEqual([409, "RIDE_HAS_BLOCKED"]);
    expect(code(await theirs.join(blocker))).toEqual([409, "RIDE_HAS_BLOCKED"]);

    const own = await server.ride();
    await own.add(blocker);
    const nowhere = await blocked.get(`/v1/rides/${sealed(16)}/preview`, own.invited());
    expect(refusal(await preview(own, blocked))).toEqual(refusal(nowhere));
    expect(refusal(await own.join(blocked))).toEqual(refusal(nowhere));
    expect(code(await preview(own, server.phone()))[0]).toBe(200);
  });

  it("counts for a pair that waited together when the leader lets the second one in", async () => {
    for (const swapped of [false, true]) {
      const { blocker, blocked } = await apart();
      const ride = await server.ride();
      const [first, second] = [await ride.ask(swapped ? blocked : blocker), await ride.ask(swapped ? blocker : blocked)];
      expect(code(await ride.member(first.number, ride.acceptBody()))).toEqual(ok);
      expect(code(await ride.member(second.number, ride.acceptBody()))).toEqual([409, "RIDER_BLOCKED"]);
      await ride.leave(first.phone);
      expect(code(await ride.member(second.number, ride.acceptBody()))).toEqual(ok);
    }
  });

  it("changes nothing in the ride they share, until one of them has left it", async () => {
    const ride = await server.ride();
    const [one, two] = [await ride.add(), await ride.add()];
    const live = await two.phone.live(ride);
    await live.next("hello");
    expect(code(await block(ride, two.number, one.phone))).toEqual(done);
    expect(await live.drain()).toEqual([]);
    expect(code(await preview(ride, two.phone))[0]).toBe(200);
    await ride.leave(two.phone);
    expect(code(await ride.join(two.phone))).toEqual(gone);
  });

  it("is for riders of the ride, about somebody the caller has seen there", async () => {
    const ride = await server.ride();
    const [rider, waiting] = [await ride.add(), await ride.ask()];
    const wrong = [409, "WRONG_MEMBER_STATE"];
    expect(code(await block(ride, rider.number, rider.phone))).toEqual(wrong);
    expect(code(await block(ride, 99, rider.phone))).toEqual(wrong);
    expect(code(await block(ride, waiting.number, rider.phone))).toEqual(wrong);
    expect(code(await block(ride, 0, waiting.phone))).toEqual([403, "NOT_ACCEPTED"]);
    expect(code(await block(ride, 0, server.phone()))).toEqual(gone);
    for (const bad of [undefined, 5, "short"]) expect(code(await block(ride, 0, rider.phone, { id: bad }))).toEqual([400, "INVALID_REQUEST"]);
    expect(code(await block(ride, waiting.number, ride.leader))).toEqual(done);
    await ride.leave(rider.phone);
    expect(code(await block(ride, rider.number, ride.leader))).toEqual(done);
    expect(await blocks(ride.leader)).toHaveLength(2);
    expect(await blocks(rider.phone)).toEqual([]);
  });

  // Under the old number the server refuses to remove somebody who is back, so the leader's phone has to know the new one.
  it("says which number the account has now", async () => {
    const ride = await server.ride();
    const [rider, back] = [await ride.add(), await ride.add()];
    const numberAfter = async (by: Phone) => (await block(ride, back.number, by)).body.number;
    expect(await numberAfter(rider.phone)).toBe(back.number);
    await ride.leave(back.phone);
    expect(await numberAfter(ride.leader)).toBeNull();
    for (const { id: own } of await blocks(ride.leader)) await ride.leader.call("DELETE", `/v1/blocks/${own}`);
    for (const { id: own } of await blocks(rider.phone)) await rider.phone.call("DELETE", `/v1/blocks/${own}`);
    const { number } = await ride.ask(back.phone);
    expect(await numberAfter(rider.phone)).toBeNull();
    expect(await numberAfter(ride.leader)).toBe(number);
  });

  it("is listed without the account, once for each person, and can be taken back", async () => {
    const first = id();
    const { blocker, blocked } = await apart(first);
    expect(await blocks(blocker)).toEqual([{ id: first, atMs: expect.any(Number) }]);
    expect(await blocks(blocked)).toEqual([]);

    const ride = await server.ride();
    await ride.add(blocker);
    expect(code(await ride.join(blocked))).toEqual(gone);
    // Nobody else can take it back, also not the blocked one.
    expect(code(await blocked.call("DELETE", `/v1/blocks/${first}`))).toEqual(ok);
    expect(code(await ride.join(blocked))).toEqual(gone);

    expect(code(await blocker.call("DELETE", `/v1/blocks/${first}`))).toEqual(ok);
    expect(code(await blocker.call("DELETE", `/v1/blocks/${first}`))).toEqual(ok);
    expect(code(await blocker.call("DELETE", "/v1/blocks/x"))).toEqual([400, "INVALID_REQUEST"]);
    expect(await blocks(blocker)).toEqual([]);
    const { number } = await ride.add(blocked);

    const [second, third] = [id(), id()];
    for (const again of [second, third]) expect(code(await block(ride, number, blocker, { id: again }))).toEqual(done);
    expect((await blocks(blocker)).map((b: any) => b.id)).toEqual([third]);
  });

  it("stops at 200 people, and one of them can still be blocked again", async () => {
    const ride = await server.ride();
    const { number } = await ride.add();
    const other = await ride.add();
    await quota(ride.leader, "quota-blocks");
    expect(code(await block(ride, number, ride.leader))).toEqual(done);
    expect(code(await block(ride, other.number, ride.leader))).toEqual([409, "BLOCK_LIMIT"]);
    expect(await notes(other.phone)).toEqual([]);
    expect(code(await block(ride, number, ride.leader))).toEqual(done);
  });

  it("leaves no note with the other account when one is deleted", async () => {
    for (const erased of ["blocker", "blocked"] as const) {
      const pair = await apart();
      expect([await notes(pair.blocker), await notes(pair.blocked)].map((n) => n.length)).toEqual([1, 1]);
      await quota(pair[erased], "quota-erase");
      expect([await notes(pair.blocker), await notes(pair.blocked)]).toEqual([[], []]);
    }
  });

  it("expires also with an account that was deleted before it was blocked", async () => {
    const ride = await server.ride();
    const { phone, number } = await ride.add();
    await quota(phone, "quota-erase");
    expect(code(await block(ride, number, ride.leader))).toEqual(done);
    expect((await quota(phone)).alarm).toEqual(expect.any(Number));
    await server.clock(366 * DAY);
    await quota(phone, "quota-alarm");
    expect(await quota(phone)).toEqual({ keys: [], alarm: null });
    expect(await notes(ride.leader)).toEqual([]);
  });
});

describe("a new leader", () => {
  it("takes the role by hand-over, sees the waiting requests, and a repeat changes nothing", async () => {
    const ride = await server.ride();
    const [a, waiting] = [await ride.add(), await ride.ask()];
    const live = await a.phone.live(ride);
    await live.next("hello");
    const hand = { action: "role", role: "leader" };
    expect(code(await ride.member(waiting.number, hand))).toEqual([409, "WRONG_MEMBER_STATE"]);
    expect(code(await ride.member(a.number, hand))).toEqual(ok);
    expect(code(await ride.member(a.number, hand))).toEqual(ok);
    const hello = await live.next("hello");
    expect(hello.you).toEqual({ number: a.number, role: "leader", state: "joined" });
    expect(hello.members.map((m: any) => [m.role, m.state])).toEqual([["rider", "joined"], ["leader", "joined"], ["rider", "pending"]]);
    expect(code(await ride.start())).toEqual([403, "NOT_LEADER"]);
    expect(code(await ride.member(waiting.number, ride.acceptBody(), a.phone))).toEqual(ok);
    // The creator may still repeat the create, whoever leads now.
    expect((await ride.leader.post("/v1/rides", ride.createBody())).status).toBe(200);
  });

  it("is the sweep, or else the rider who has been in longest, when the leader leaves", async () => {
    for (const [sweep, expected] of [[true, 3], [false, 2]] as const) {
      const ride = await server.ride();
      const first = await ride.ask();
      const second = await ride.add();
      await server.clock(1000);
      await ride.member(first.number, ride.acceptBody());
      const third = await ride.add();
      if (sweep) await ride.member(third.number, { action: "role", role: "sweep" });
      const live = await second.phone.live(ride);
      await live.next("hello");
      expect(code(await ride.leave(ride.leader))).toEqual(ok);
      expect(code(await ride.leave(ride.leader))).toEqual(ok);
      const members = (await ride.hello(second.phone)).members;
      expect(members.find((m: any) => m.role === "leader").number).toBe(expected);
      expect(members[0]).toMatchObject({ state: "left", role: "rider" });
      await server.clock(0);
    }
  });

  it("leaves the ride directly when everybody else has arrived", async () => {
    const ride = await server.ride();
    const rider = await ride.add();
    await ride.start();
    await ride.me(rider.phone, "arrived");
    const live = await rider.phone.live(ride);
    await live.next("hello");
    expect(code(await ride.leave(ride.leader))).toEqual(ok);
    expect(await live.closing()).toEqual({ code: 4002, reason: "ended" });
    expect(live.events).toEqual([]);
    expect(await server.inspect(ride)).toEqual({ ...NOWHERE, sockets: 0 });
  });

  it("cannot take over in the lobby, and the time away there does not count after the start", async () => {
    for (const silent of [false, true]) {
      await server.clock(-HOUR);
      const ride = await server.ride();
      const rider = await ride.add();
      const take = () => ride.member(rider.number, { action: "role", role: "leader" }, rider.phone);
      if (silent) await ride.leader.live(ride).then((live) => live.next("hello"));
      await server.clock(0);
      expect(code(await take())).toEqual([409, "RIDE_NOT_STARTED"]);
      await ride.start();
      const { startedAtMs } = (await ride.hello(rider.phone)).ride;
      expect(refusal(await take())).toMatchObject({ code: "LEADER_PRESENT", details: { leaderAwaySinceMs: silent ? null : startedAtMs } });
      await server.clock(14 * MINUTE);
      expect(code(await take())).toEqual([409, "LEADER_PRESENT"]);
      await server.clock(15 * MINUTE + 1000);
      expect((await ride.hello(rider.phone)).ride.leaderAwaySinceMs).toBe(startedAtMs);
      expect(code(await take())).toEqual(ok);
    }
  });

  it("gets 15 minutes of their own after a hand-over", async () => {
    const ride = await server.ride();
    const [next, rider] = [await ride.add(), await ride.add()];
    await ride.start();
    await server.clock(10 * MINUTE);
    await ride.member(next.number, { action: "role", role: "leader" });
    const take = () => ride.member(rider.number, { action: "role", role: "leader" }, rider.phone);
    await server.clock(16 * MINUTE);
    expect(code(await take())).toEqual([409, "LEADER_PRESENT"]);
    await server.clock(25 * MINUTE + 1000);
    expect(code(await take())).toEqual(ok);
  });

  it("may take over after 15 minutes without a connection, the sweep first", async () => {
    const ride = await server.ride();
    const [sweep, rider] = [await ride.add(), await ride.add()];
    await ride.start();
    await ride.member(sweep.number, { action: "role", role: "sweep" });
    const lead = { action: "role", role: "leader" };
    const take = (guest: typeof rider) => ride.member(guest.number, lead, guest.phone);
    const leaderLive = await ride.leader.live(ride);
    const live = await rider.phone.live(ride);
    expect((await live.next("hello")).ride.leaderAwaySinceMs).toBeNull();
    expect(refusal(await take(rider))).toMatchObject({ code: "LEADER_PRESENT", details: { leaderAwaySinceMs: null } });

    leaderLive.ws.close(1000);
    const awaySince = (await live.next("state")).ride.leaderAwaySinceMs;
    expect(awaySince).toEqual(expect.any(Number));
    await server.clock(14 * MINUTE);
    expect(refusal(await take(rider))).toMatchObject({ code: "LEADER_PRESENT", details: { leaderAwaySinceMs: awaySince } });
    await server.clock(15 * MINUTE);
    expect(code(await ride.member(sweep.number, lead, rider.phone))).toEqual([403, "NOT_LEADER"]);
    const sweepLive = await sweep.phone.live(ride);
    await sweepLive.next("hello");
    expect(code(await take(rider))).toEqual([409, "SWEEP_PRESENT"]);
    expect(code(await take(sweep))).toEqual(ok);
    expect(code(await take(sweep))).toEqual(ok);
    // The new leader is connected, so a second takeover at the same moment comes too late.
    expect(code(await take(rider))).toEqual([409, "LEADER_PRESENT"]);
    expect((await ride.hello(ride.leader)).members.map((m: any) => m.role)).toEqual(["rider", "leader", "rider"]);
  });

  it("does not mistake a dead socket for a connected leader, but a ping counts", async () => {
    for (const ping of [false, true]) {
      await server.clock(-20 * MINUTE);
      const ride = await server.ride();
      const [rider, sweep] = [await ride.add(), await ride.add()];
      await ride.member(sweep.number, { action: "role", role: "sweep" });
      await ride.start();
      const leader = await ride.leader.live(ride);
      await leader.next("hello");
      // The sweep's dead socket must not stand in the way either.
      await sweep.phone.live(ride);
      await server.clock(0);
      if (ping) await leader.drain();
      const answer = await ride.member(rider.number, { action: "role", role: "leader" }, rider.phone);
      expect(code(answer)).toEqual(ping ? [409, "LEADER_PRESENT"] : ok);
    }
  });

  it("does not have to wait again when the leader's dead socket finally closes", async () => {
    await server.clock(-20 * MINUTE);
    const ride = await server.ride();
    const rider = await ride.add();
    await ride.start();
    const [live, leader] = [await rider.phone.live(ride), await ride.leader.live(ride)];
    const { serverTimeMs } = await leader.next("hello");
    await live.drain();
    await server.clock(0);
    leader.ws.close(1000);
    const awaySince = (await live.next("state")).ride.leaderAwaySinceMs;
    expect(Math.abs(awaySince - serverTimeMs)).toBeLessThan(1000);
    expect(await live.drain()).toEqual([]);
    expect(code(await ride.member(rider.number, { action: "role", role: "leader" }, rider.phone))).toEqual(ok);
  });

  it("is offered to the connected riders as soon as any request makes the room notice", async () => {
    const requests: Array<(ride: Ride, sweep: Phone) => Promise<unknown>> = [
      (ride, sweep) => ride.hello(sweep), (ride) => ride.leader.post("/v1/rides", ride.createBody()),
      (ride, sweep) => ride.me(sweep, "started"),
    ];
    for (const request of requests) {
      await server.clock(-20 * MINUTE);
      const ride = await server.ride();
      const [rider, other] = [await ride.add(), await ride.add()];
      await ride.start();
      const [live, leader] = [await rider.phone.live(ride), await ride.leader.live(ride)];
      await leader.next("hello");
      await live.drain();
      await server.clock(0);
      await request(ride, other.phone);
      const states = (await live.drain()).filter((e) => e.type === "state");
      expect(states.map((e) => e.ride.leaderAwaySinceMs)).toEqual([expect.any(Number)]);
      // The leader's phone is back.
      await leader.drain();
      await ride.hello(other.phone);
      expect((await live.next("state")).ride.leaderAwaySinceMs).toBeNull();
    }
  });

  it("does not become possible at once when a restart drops the leader's socket", async () => {
    const ride = await server.ride();
    const rider = await ride.add();
    await ride.start();
    await ride.leader.live(ride).then((live) => live.next("hello"));
    await server.evict(ride, "close");
    await server.clock(HOUR);
    const take = () => ride.member(rider.number, { action: "role", role: "leader" }, rider.phone);
    expect(code(await take())).toEqual([409, "LEADER_PRESENT"]);
    await server.clock(HOUR + 15 * MINUTE);
    expect(code(await take())).toEqual(ok);
  });
});

describe("riding", () => {
  it("starts once, and each rider reports only their own state", async () => {
    const ride = await server.ride();
    const rider = await ride.add();
    const live = await ride.leader.live(ride);
    await live.next("hello");
    expect(code(await ride.me(rider.phone, "started"))).toEqual([409, "RIDE_NOT_STARTED"]);
    await ride.start();
    const { startedAtMs, expiresAtMs } = (await live.next("state")).ride;
    expect(expiresAtMs - startedAtMs).toBe(12 * HOUR);
    await server.clock(HOUR);
    expect(code(await ride.start())).toEqual(ok);
    expect((await server.inspect(ride)).alarm).toBe(expiresAtMs);
    expect(code(await ride.me(rider.phone, "started"))).toEqual(ok);
    expect((await live.next("member")).member).toMatchObject({ number: rider.number, state: "started" });
    await ride.me(rider.phone, "arrived");
    expect((await live.next("member")).member.state).toBe("arrived");
    // A repeat that was delayed until after the arrival changes nothing.
    expect(code(await ride.me(rider.phone, "started"))).toEqual(ok);
    expect(await live.drain()).toEqual([]);
    expect(code(await ride.me(rider.phone, "left"))).toEqual([400, "INVALID_REQUEST"]);
    // An arrived leader keeps the role.
    await ride.add();
    await ride.me(ride.leader, "arrived");
    expect((await ride.hello(ride.leader)).you).toMatchObject({ role: "leader", state: "arrived" });
  });

  it("hears a late report or goodbye only for the place it names", async () => {
    const ride = await server.ride();
    const old = await ride.add();
    await ride.start();
    await ride.leave(old.phone);
    const place = async () => (await ride.hello(ride.leader)).members.at(-1);
    // The same account, now from another phone. The old one had no signal and only now sends what it had stored.
    const waiting = await ride.ask(old.phone);
    for (const named of [{ number: old.number }, { request: old.request }]) expect(code(await ride.leave(old.phone, named))).toEqual(ok);
    expect(await place()).toMatchObject({ number: waiting.number, state: "pending" });
    await ride.member(waiting.number, ride.acceptBody());
    for (const named of [{ number: old.number }, { request: old.request }]) expect(code(await ride.leave(old.phone, named))).toEqual(ok);
    for (const state of ["started", "arrived"]) expect(code(await ride.me(old.phone, state, old.number))).toEqual(ok);
    expect(await place()).toMatchObject({ number: waiting.number, state: "joined" });
    // The number of somebody else is no better.
    expect(code(await ride.leave(old.phone, { number: 0 }))).toEqual(ok);
    expect(code(await ride.me(old.phone, "arrived", 0))).toEqual(ok);
    expect((await ride.hello(ride.leader)).members.map((m: any) => m.state)).toEqual(["joined", "left", "joined"]);
    expect(code(await ride.leave(old.phone, { number: waiting.number }))).toEqual(ok);
    expect(await place()).toMatchObject({ number: waiting.number, state: "left" });
  });

  it("lets a phone that never got its number take back its request", async () => {
    const ride = await server.ride();
    for (const isAccepted of [false, true]) {
      const guest = await ride.ask();
      if (isAccepted) await ride.member(guest.number, ride.acceptBody());
      expect(code(await ride.leave(guest.phone, { request: guest.request }))).toEqual(ok);
      expect(code(await guest.phone.get(`${ride.path}/route`))).toEqual([404, "RIDE_NOT_FOUND"]);
    }
  });

  it("refuses a report or a goodbye that names no place", async () => {
    const ride = await server.ride();
    await ride.start();
    for (const place of [{}, { number: "0" }, { number: 256 }, { request: "not base64!" }]) {
      expect(code(await ride.leave(ride.leader, place))).toEqual([400, "INVALID_REQUEST"]);
      expect(code(await ride.leader.post(`${ride.path}/me`, { state: "arrived", ...place }))).toEqual([400, "INVALID_REQUEST"]);
    }
  });

  it("stores the route up to its limit, tells the riders, and locks it at the start", async () => {
    const ride = await server.ride();
    const rider = await ride.add();
    const live = await rider.phone.live(ride);
    await live.next("hello");
    const put = async (bytes: Uint8Array | ReadableStream) => {
      const response = await ride.leader.raw("PUT", `${ride.path}/route`, bytes);
      const text = await response.text();
      return code({ status: response.status, body: text ? JSON.parse(text) : {}, headers: response.headers });
    };
    expect(code(await rider.phone.get(`${ride.path}/route`))).toEqual([409, "ROUTE_MISSING"]);
    const route = new Uint8Array(512 * 1024).fill(7);
    expect(await put(new Uint8Array(512 * 1024 + 1))).toEqual([413, "PAYLOAD_TOO_LARGE"]);
    // A stream declares no length, so the limit has to hold while reading.
    let chunks = 9;
    const undeclared = new ReadableStream({ pull: (c) => (chunks-- ? c.enqueue(new Uint8Array(64 * 1024)) : c.close()) });
    expect(await put(undeclared)).toEqual([413, "PAYLOAD_TOO_LARGE"]);
    expect(await put(new Uint8Array())).toEqual([400, "EMPTY_BODY"]);
    expect(await put(new Uint8Array([1, 2]))).toEqual(ok);
    expect(await put(route)).toEqual(ok);
    expect(await put(route)).toEqual(ok);
    expect(await live.drain()).toEqual([{ type: "route", version: 1 }, { type: "route", version: 2 }]);

    await ride.start();
    expect(await put(route)).toEqual(ok);
    expect(await put(new Uint8Array([1, 2]))).toEqual([409, "ROUTE_LOCKED"]);
    const response = await rider.phone.raw("GET", `${ride.path}/route`);
    expect(response.headers.get("X-Ride-Route-Version")).toBe("2");
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(Buffer.from(await response.arrayBuffer()).equals(route)).toBe(true);
  });

  it("takes a first route after the start", async () => {
    const ride = await server.ride();
    await ride.start();
    expect((await ride.leader.raw("PUT", `${ride.path}/route`, "one")).status).toBe(204);
    expect(await (await ride.leader.raw("GET", `${ride.path}/route`)).text()).toBe("one");
    expect(code(await ride.leader.call("PUT", `${ride.path}/route`, "two"))).toEqual([409, "ROUTE_LOCKED"]);
  });

  it("bounds every sealed field", async () => {
    const ride = await server.ride();
    const tooLarge = [413, "PAYLOAD_TOO_LARGE"];
    expect(code(await ride.join(server.phone(), sealed(513)))).toEqual(tooLarge);
    const guest = await ride.ask();
    expect(code(await ride.member(guest.number, { ...ride.acceptBody(), box: sealed(513) }))).toEqual(tooLarge);
    expect(code(await ride.member(guest.number, { ...ride.acceptBody(), items: { roster: sealed(16 * 1024 + 1) } }))).toEqual(tooLarge);
    expect(code(await ride.member(guest.number, { ...ride.acceptBody(), items: {} }))).toEqual([400, "INVALID_REQUEST"]);
    expect(code(await ride.member(guest.number, { ...ride.acceptBody(), items: { roster: "aa", checkin: "aa" } }))).toEqual([400, "INVALID_REQUEST"]);
    expect(code(await ride.member(guest.number, { ...ride.acceptBody(), items: { roster: sealed(16 * 1024) } }))).toEqual(ok);
    for (const kind of ["invite", "regroup", "checkin"]) {
      expect(code(await ride.leader.put(`${ride.path}/items/${kind}`, { key: 0, data: sealed(1025) }))).toEqual(tooLarge);
      expect(code(await ride.leader.put(`${ride.path}/items/${kind}`, { key: 0, data: sealed(1024) }))).toEqual(ok);
    }
    expect(code(await ride.leader.put(`${ride.path}/items/other`, { key: 0, data: "aa" }))).toEqual([400, "INVALID_REQUEST"]);
    expect(code(await ride.leader.put(`${ride.path}/items/regroup`, { key: 256, data: "aa" }))).toEqual([400, "INVALID_REQUEST"]);
    expect(code(await ride.leader.put(`${ride.path}/items/regroup`, { key: 0, data: sealed(64 * 1024) }))).toEqual(tooLarge);
    const decline = (number: string) => ride.leader.post(`${ride.path}/members/${number}`, { action: "decline" });
    for (const number of ["256", "999", "1000", "01", "00", "-1", "1.0"]) expect(code(await decline(number))).toEqual([400, "INVALID_REQUEST"]);
    for (const number of ["0", "10", "255"]) expect(code(await decline(number))).toEqual([409, "WRONG_MEMBER_STATE"]);
    expect(code(await ride.leader.get(`${ride.path}/state`))).toEqual([405, "METHOD_NOT_ALLOWED"]);
  });

  it("goes on when Play cannot confirm the leader's subscription", async () => {
    const ride = await server.ride();
    const rider = await ride.add(server.phone("rider", "unverifiable"));
    expect(code(await ride.leave(rider.phone))).toEqual(ok);
    const created = await rider.phone.post("/v1/rides", { ...ride.createBody(), id: sealed(16) });
    expect(code(created)).toEqual([503, "BILLING_UNAVAILABLE"]);
  });
});

describe("the live connection", () => {
  it("is one per account, and the older phone is told", async () => {
    const ride = await server.ride();
    const rider = await ride.add();
    const watcher = await rider.phone.live(ride);
    const older = await ride.leader.live(ride);
    const newer = await ride.leader.live(ride);
    await newer.next("hello");
    expect(await older.closing()).toEqual({ code: 4003, reason: "opened on another phone" });
    expect((await server.inspect(ride)).sockets).toBe(2);
    // The late close of the older socket does not count as the leader going away.
    expect((await watcher.drain()).filter((e) => e.type === "state").map((e) => e.ride.leaderAwaySinceMs)).toEqual([null, null]);
    expect(code(await ride.leader.get(`${ride.path}/live`))).toEqual([426, "UPGRADE_REQUIRED"]);
  });

  it.each([["binary", new Uint8Array(79)], ["text", "hello"]])("refuses a %s message", async (_, message) => {
    const ride = await server.ride();
    const rider = await ride.add();
    const [live, leader] = [await rider.phone.live(ride), await ride.leader.live(ride)];
    await leader.next("hello");
    live.ws.send(message);
    expect((await live.closing()).code).toBe(1003);
    expect(await leader.drain()).toEqual([]);
  });

  it("counts as lost when the runtime reports an error", async () => {
    const ride = await server.ride();
    const rider = await ride.add();
    const live = await rider.phone.live(ride);
    const { hostname, port } = await mf.ready;
    const broken = connect(Number(port), hostname);

    broken.write([
      `GET ${ride.path}/live HTTP/1.1`, "Host: proxy.ridehud.test", "Connection: Upgrade", "Upgrade: websocket", "Sec-WebSocket-Version: 13",
      `Sec-WebSocket-Key: ${Buffer.alloc(16).toString("base64")}`, ...Object.entries(ride.leader.headers()).map(([name, value]) => `${name}: ${value}`), "", "",
    ].join("\r\n"));
    await once(broken, "data");
    expect((await live.next("state")).ride.leaderAwaySinceMs).toBeNull();
    // Not a valid frame, which workerd reports as an error and not as a close.
    broken.write(Buffer.alloc(200, 0xff));
    expect((await live.next("state")).ride.leaderAwaySinceMs).toEqual(expect.any(Number));
    broken.destroy();
  });

  it("passes only the account hash on to the room", async () => {
    const ride = await server.ride();
    const answer = await ride.leader.raw("GET", `${ride.path}/live`, undefined, {
      Upgrade: "websocket", "X-Subject-Hash": "somebody", "X-Ride-Join-Token": ride.token,
    });
    expect(answer.status).toBe(101);
    answer.webSocket!.accept();
    const headers = await server.headers(ride);
    expect(headers.map(([name]) => name).sort()).toEqual(["upgrade", "x-subject-hash"]);
    expect(headers.flat()).not.toContain("somebody");
  });

  it("closes when the rider leaves", async () => {
    const ride = await server.ride();
    const rider = await ride.add();
    const [live, leader] = [await rider.phone.live(ride), await ride.leader.live(ride)];
    await ride.leave(rider.phone);
    expect(await live.closing()).toEqual({ code: 1000, reason: "left" });
    expect((await leader.next("member")).member).toMatchObject({ number: rider.number, state: "left" });
    expect(code(await rider.phone.get(`${ride.path}/live`, { Upgrade: "websocket" }))).toEqual(gone);
  });

  it("sets no timer, which would keep the room awake for the whole ride", () => {
    expect(readFileSync("src/ride-room.ts", "utf8")).not.toMatch(/setTimeout|setInterval/);
  });

  it("wakes from hibernation with its sockets, roles and items", async () => {
    const ride = await server.ride();
    const rider = await ride.add();
    const [live, leader] = [await rider.phone.live(ride), await ride.leader.live(ride)];
    const hello = await live.next("hello");
    await leader.next("hello");
    await live.drain();
    await server.evict(ride);
    expect(await live.drain()).toEqual([]);
    await ride.leader.put(`${ride.path}/items/regroup`, { key: 0, data: "abcd" });
    expect(await live.next("item")).toEqual({ type: "item", kind: "regroup", key: 0, data: "abcd" });
    await server.evict(ride);
    leader.ws.close(1000);
    expect((await live.next("state")).ride.leaderAwaySinceMs).toEqual(expect.any(Number));
    await server.evict(ride);
    const again = await ride.hello(rider.phone);
    expect(again.members).toEqual(hello.members);
    expect(again.items).toHaveLength(2);
    expect((await live.closing()).code).toBe(4003);
  });
});

describe("live positions", () => {
  it("are fixed when the ride is created", async () => {
    const ride = await server.ride({ livePositions: true });
    const repeat = await ride.leader.post("/v1/rides", ride.createBody());
    expect(repeat).toMatchObject({ status: 200, body: { ride: { livePositions: true } } });
    const guest = await ride.ask();
    expect((await guest.phone.get(`${ride.path}/preview`, ride.invited())).body.livePositions).toBe(true);
    expect((await ride.hello(ride.leader))).toMatchObject({ ride: { livePositions: true }, positions: [] });
    expect(await (await server.ride()).leader.post("/v1/rides", { ...ride.createBody(), livePositions: "yes" }))
      .toMatchObject({ status: 400, body: { error: { code: "INVALID_REQUEST" } } });
  });

  it("reach everyone in the ride but the sender, byte for byte, and nobody who waits", async () => {
    const { ride, lives: [leader, rider, other] } = await server.convoy(2);
    const waiting = await (await ride.ask()).phone.live(ride);
    await waiting.next("hello");
    await leader!.next("member");
    const record = position(1);
    rider!.ws.send(record);
    expect(await leader!.next("position")).toEqual({ type: "position", record: text(record) });
    expect(await other!.next("position")).toEqual({ type: "position", record: text(record) });
    expect(await rider!.drain()).toEqual([]);
    expect(await waiting.drain()).toEqual([]);
  });

  it("are not accepted in a ride without them", async () => {
    const ride = await server.ride();
    await ride.start();
    await ride.me(ride.leader, "started");
    const live = await ride.leader.live(ride);
    expect(await live.next("hello")).not.toHaveProperty("positions");
    live.ws.send(position(0));
    expect((await live.closing()).code).toBe(1003);
  });

  it.each([
    ["another rider's number", position(2)], ["a wrong length", position(1, { bytes: 80 })],
    ["another version", position(1, { version: 2 })], ["no bytes", Buffer.alloc(0)],
  ])("close the connection with %s", async (_, record) => {
    const { lives: [leader, rider] } = await server.convoy(2);
    rider!.ws.send(record);
    expect((await rider!.closing()).code).toBe(1003);
    expect(await leader!.drain()).toEqual([]);
  });

  it("count only between Start riding and the end of the ride", async () => {
    const ride = await server.ride({ livePositions: true });
    const rider = await ride.add();
    const [leader, live] = [await ride.leader.live(ride), await rider.phone.live(ride)];
    await leader.next("hello");
    const positions = async () => (await leader.drain()).filter((e) => e.type === "position");

    live.ws.send(position(1));
    await live.drain();
    expect(await positions()).toEqual([]);
    await ride.start();
    live.ws.send(position(1, { at: 1000 }));
    await live.drain();
    expect(await positions()).toEqual([]);
    await ride.me(rider.phone, "started");
    live.ws.send(position(1, { at: 2000 }));
    await live.drain();
    expect(await positions()).toHaveLength(1);
    // The last one says that the rider arrived, and may come after the server heard it.
    await ride.me(rider.phone, "arrived");
    live.ws.send(position(1, { at: 3000 }));
    await live.drain();
    expect(await positions()).toHaveLength(1);
  });

  it("must be newer than the last one and not from the future", async () => {
    const { lives: [leader, rider] } = await server.convoy(1);
    const good = [position(1), position(1, { at: 50_000 })];
    for (const record of [good[0]!, position(1), position(1, { at: -5000 }), position(1, { at: 90_000 }), good[1]!]) rider!.ws.send(record);
    await rider!.drain();
    expect((await leader!.drain()).map((e) => e.record)).toEqual(good.map(text));
  });

  it("never go back to an older key, and a phone that is behind on the key still counts", async () => {
    const { ride, lives: [leader, rider] } = await server.convoy(2);
    await ride.member(2, ride.removeBody([0, 1]));
    await rider!.next("item");
    await leader!.drain();
    const [old, current] = [position(1), position(1, { key: 1, at: 4000 })];
    for (const record of [old, position(1, { key: 2, at: 2000 }), current, position(1, { at: 6000 })]) rider!.ws.send(record);
    await rider!.drain();
    expect((await leader!.drain()).map((e) => e.record)).toEqual([old, current].map(text));
  });

  it("all pass after a dead zone, so that the newest one counts, and later ones pass as before", async () => {
    const { ride, phones, lives: [leader, rider] } = await server.convoy(1);
    // The longest a phone writes into a dead connection before it notices: one every 10 seconds for 4 and a half minutes.
    const queued = Array.from({ length: 27 }, (_, i) => position(1, { at: (i - 26) * 10_000 }));
    for (const record of queued) rider!.ws.send(record);
    await rider!.drain();
    expect((await leader!.drain()).map((e) => e.record)).toEqual(queued.map(text));
    expect((await ride.hello(phones[0]!)).positions).toEqual([text(queued.at(-1)!)]);

    const watcher = await phones[0]!.live(ride);
    await watcher.next("hello");
    for (let second = 3; second <= 180; second += 3) {
      await server.clock(second * 1000);
      rider!.ws.send(position(1, { at: second * 1000 }));
      await rider!.drain();
    }
    expect((await watcher.drain()).filter((e) => e.type === "position")).toHaveLength(60);
  });

  it("cut off a phone that floods the ride", async () => {
    const { lives: [leader, rider] } = await server.convoy(1);
    for (let i = 0; i < 45; i++) rider!.ws.send(position(1, { at: (i - 44) * 1000 }));
    expect((await rider!.closing()).code).toBe(1003);
    expect(await leader!.drain()).toHaveLength(40);
  });

  it("are kept for a phone that connects later, also over hibernation, a lost connection and a second phone", async () => {
    const { ride, phones, lives: [leader, rider] } = await server.convoy(2);
    const newest = async () => (await ride.hello(phones[2]!)).positions;
    const [first, second, third] = [position(1), position(1, { at: 1000 }), position(1, { at: 2000 })];
    rider!.ws.send(first);
    await rider!.drain();
    await server.evict(ride);
    expect(await newest()).toEqual([text(first)]);
    expect((await server.inspect(ride)).keys).not.toContain("position:1");

    // Another phone of the same account takes over.
    const again = await phones[1]!.live(ride);
    expect((await again.next("hello")).positions).toEqual([]);
    expect(await newest()).toEqual([text(first)]);
    again.ws.send(first);
    again.ws.send(second);
    await again.drain();
    expect(await newest()).toEqual([text(second)]);
    again.ws.close(1000);
    await again.closing();
    expect(await newest()).toEqual([text(second)]);

    const last = await phones[1]!.live(ride);
    last.ws.send(third);
    await last.drain();
    expect(await newest()).toEqual([text(third)]);
    expect(leader).toBeDefined();
  });

  it("are gone when the rider leaves, is removed or the ride ends", async () => {
    const { ride, phones, lives } = await server.convoy(5);
    const stored = async () => (await server.inspect(ride)).keys.filter((key) => key.startsWith("position:"));
    for (const [number, live] of lives.entries()) {
      live.ws.send(position(number));
      await live.drain();
    }
    for (const live of lives.slice(1, 4)) {
      live.ws.close(1000);
      await live.closing();
    }
    expect(await stored()).toEqual(["position:1", "position:2", "position:3"]);
    await ride.leave(phones[1]!);
    await ride.member(2, ride.removeBody([0, 3, 4, 5]));
    expect(await stored()).toEqual(["position:3"]);
    // The same for riders who are still connected.
    ride.key = 1;
    await ride.leave(phones[4]!);
    await ride.member(5, ride.removeBody([0, 3]));
    for (const live of lives.slice(4)) await live.closing();
    expect(await stored()).toEqual(["position:3"]);
    // Nobody who comes later can open what was sent under the old key.
    ride.key = 2;
    const late = await ride.add();
    expect((await ride.hello(late.phone)).positions).toEqual([]);
    expect((await ride.hello(phones[3]!)).positions).toHaveLength(1);
    await ride.end();
    expect((await lives[0]!.closing()).code).toBe(4002);
    expect(await server.inspect(ride)).toEqual({ ...NOWHERE, sockets: 0 });
  });

  it("show that a leader is there without a ping", async () => {
    const { ride, phones, lives: [leader] } = await server.convoy(1);
    await server.clock(14 * MINUTE);
    leader!.ws.send(position(0, { at: 14 * MINUTE }));
    await leader!.drain();
    await server.clock(16 * MINUTE);
    expect((await ride.hello(phones[1]!)).ride.leaderAwaySinceMs).toBeNull();
  });
});

describe("the end of a ride", () => {
  async function full(): Promise<{ ride: Ride; rider: Phone }> {
    const ride = await server.ride();
    const [rider, removed] = [await ride.add(), await ride.add()];
    await ride.leader.raw("PUT", `${ride.path}/route`, "route");
    await ride.member(removed.number, ride.removeBody([0, rider.number]));
    await rider.phone.put(`${ride.path}/items/checkin`, { key: 1, data: "aa" });
    await ride.ask();
    return { ride, rider: rider.phone };
  }

  it("leaves nothing behind when the leader ends it", async () => {
    const { ride, rider } = await full();
    expect((await server.inspect(ride)).keys).toEqual(["boxes:0", "boxes:1", "ride", "route"]);
    const live = await rider.live(ride);
    expect(code(await ride.end())).toEqual(ok);
    expect(await live.closing()).toEqual({ code: 4002, reason: "ended" });
    expect(code(await ride.end())).toEqual(gone);
    expect(code(await ride.leave(rider))).toEqual(gone);
    expect(await server.inspect(ride)).toEqual({ ...NOWHERE, sockets: 0 });
  });

  it("leaves nothing behind for a ride that never existed", async () => {
    const ride = await server.ride();
    const missing = { id: sealed(16) } as Ride;
    for (const path of ["preview", "route", "live"]) {
      await ride.leader.get(`/v1/rides/${missing.id}/${path}`, { ...ride.invited(), Upgrade: "websocket" });
    }
    expect(await server.inspect(missing)).toEqual({ ...NOWHERE, sockets: 0 });
  });

  it("comes after 7 days in the lobby and 12 hours after the start", async () => {
    for (const [start, limit] of [[false, 7 * DAY], [true, 12 * HOUR]] as const) {
      const { ride, rider } = await full();
      if (start) await ride.start();
      const live = await rider.live(ride);
      await live.next("hello");
      await server.clock(limit - MINUTE);
      await server.alarm(ride);
      const { keys, alarm } = await server.inspect(ride);
      expect(keys).toContain("ride");
      // An alarm that ran early has to come back.
      expect(alarm).toBeGreaterThan(Date.now() + limit - MINUTE);
      await server.clock(limit + 1000);
      // Even before the alarm the ride is over.
      expect(code(await rider.get(`${ride.path}/route`))).toEqual(gone);
      await server.alarm(ride);
      expect((await live.closing()).code).toBe(4002);
      expect(await server.inspect(ride)).toEqual({ ...NOWHERE, sockets: 0 });
      await server.clock(0);
    }
  });

  it("makes room for a new ride with the same ID even before the alarm", async () => {
    for (const same of [true, false]) {
      const { ride, rider } = await full();
      await server.clock(7 * DAY + 1000);
      const creator = same ? ride.leader : server.phone("other", "subscription");
      expect((await creator.post("/v1/rides", ride.createBody())).status).toBe(201);
      expect((await server.inspect(ride)).keys).toEqual(["ride"]);
      expect(code(await ride.leave(rider))).toEqual(gone);
      await server.clock(0);
    }
  });

  it("keeps the alarm until the data is gone, so a crash in between leaves no ride forever", async () => {
    const { ride } = await full();
    await server.crashBetweenDeletions(ride);
    expect((await ride.end()).status).toBe(500);
    const { keys, alarm } = await server.inspect(ride);
    expect(keys).toEqual([]);
    expect(alarm).toEqual(expect.any(Number));
    await server.evict(ride);
    await server.alarm(ride);
    expect(await server.inspect(ride)).toEqual({ ...NOWHERE, sockets: 0 });
  });

  it("is brought by the alarm itself", async () => {
    await server.clock(-7 * DAY + 1000);
    const ride = await server.ride();
    await server.evict(ride);
    await server.clock(0);
    await vi.waitFor(async () => expect(await server.inspect(ride)).toEqual({ ...NOWHERE, sockets: 0 }), { timeout: 4000, interval: 200 });
  });

  it("comes when every member has arrived or left, and not earlier", async () => {
    const ride = await server.ride();
    const [a, b, c] = [await ride.add(), await ride.add(), await ride.add()];
    await ride.start();
    await ride.me(ride.leader, "arrived");
    await ride.me(a.phone, "arrived");
    await ride.leave(b.phone);
    expect((await server.inspect(ride)).keys).toContain("ride");
    expect(code(await ride.member(c.number, ride.removeBody([0, a.number])))).toEqual(ok);
    expect(await server.inspect(ride)).toEqual({ ...NOWHERE, sockets: 0 });
  });

  it("comes when the last member leaves the lobby", async () => {
    const ride = await server.ride();
    const waiting = await ride.ask();
    const live = await waiting.phone.live(ride);
    expect(code(await ride.leave(ride.leader))).toEqual(ok);
    expect((await live.closing()).code).toBe(4002);
    expect(await server.inspect(ride)).toEqual({ ...NOWHERE, sockets: 0 });
  });
});

it("logs no ride ID, token or account", async () => {
  const { length } = await server.logs();
  const ride = await server.ride();
  const rider = await ride.add();
  const live = await rider.phone.live(ride);
  await live.next("hello");
  await ride.leader.put(`${ride.path}/items/regroup`, { key: 0, data: sealed() });
  await ride.leader.raw("PUT", `${ride.path}/route`, "route");
  await rider.phone.raw("GET", `${ride.path}/route`);
  await ride.start();
  await ride.me(rider.phone, "started");
  await ride.member(rider.number, { action: "decline" });
  await rider.phone.get(`${ride.path}/preview`, ride.invited(sealed(32)));
  await rider.phone.get(`${ride.path}/unknown`);
  await rider.phone.get(`${ride.path}x/preview`, ride.invited());
  await rider.phone.call("DELETE", `${ride.path}/live`);
  live.ws.send("something else");
  await live.closing();
  await ride.leave(rider.phone);
  await ride.end();
  await ride.end();

  const lines = (await server.logs()).slice(length);
  const routes = lines.map((line) => JSON.parse(line).route);
  expect(new Set(routes)).toEqual(new Set([
    "/v1/rides", "/unknown", ...["join", "members/:n", "live", "items/:kind", "route", "state", "me", "preview", "leave"].map((r) => `/v1/rides/:id/${r}`),
  ]));
  expect(lines.some((line) => JSON.parse(line).status === 101)).toBe(true);
  const text = lines.join("\n");
  for (const secret of [ride.id, ride.token, ride.tokenHash, ride.preview, rider.request, ride.leader.account, rider.phone.account, "subscription\""]) {
    expect(text).not.toContain(secret);
  }
});
