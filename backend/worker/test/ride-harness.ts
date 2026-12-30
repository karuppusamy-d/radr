import { randomBytes } from "node:crypto";
import { build } from "esbuild";
import { convertV4MiniflareOptions, Miniflare } from "miniflare";
import { sha256Bytes } from "../src/crypto.js";

const ORIGIN = "https://proxy.ridehud.test";
const script = await build({
  entryPoints: ["test/ride-worker.ts"], bundle: true, write: false, format: "esm", target: "es2022",
  external: ["cloudflare:workers"],
});

export const HOUR = 3_600_000;
export const MINUTE = 60_000;
export const DAY = 24 * HOUR;

export type Json = Record<string, any>;
export interface Answer { status: number; body: Json; headers: { get(name: string): string | null } }

// A record as a phone sends it. The time is that of the server, which tests can move.
export function position(member: number, { key = 0, at = 0, bytes = 79, version = 1 } = {}) {
  const record = randomBytes(bytes);
  record.set([version, key, member]);
  record.writeUInt32BE(Math.floor((Date.now() + at) / 1000), 3);
  return record;
}

export const text = (record: Buffer) => record.toString("base64url");

export const sealed = (bytes = 40) => randomBytes(bytes).toString("base64url");

export function startServer() {
  return new Miniflare(convertV4MiniflareOptions({
    modules: true, script: script.outputFiles[0]!.text, compatibilityDate: "2026-01-01",
    bindings: { RIDES_ENABLED: "true", FREE_RATE_LIMIT_PER_MIN: "3" },
    kvNamespaces: ["ENTITLEMENT_KV"], r2Buckets: ["REGION_BUCKET"],
    durableObjects: {
      SUBJECT_QUOTA: { className: "SubjectQuota", useSQLite: true },
      RIDE_ROOM: { className: "RideRoom", useSQLite: true },
    },
  }));
}

export class Live {
  readonly events: Json[] = [];
  readonly texts: string[] = [];
  closed: { code: number; reason: string } | null = null;
  private wake: () => void = () => {};

  constructor(readonly ws: any, private readonly evict: () => Promise<void>) {
    ws.addEventListener("message", ({ data }: { data: string | ArrayBuffer }) => {
      if (data === "pong") this.texts.push(data);
      else if (typeof data !== "string") this.events.push({ type: "position", record: Buffer.from(data).toString("base64url") });
      else this.events.push(JSON.parse(data));
      this.wake();
    });
    ws.addEventListener("close", ({ code, reason }: { code: number; reason: string }) => {
      this.closed = { code, reason };
      this.wake();
    });
    ws.accept();
  }

  private async until<T>(read: () => T | null | undefined, what: string): Promise<T> {
    const deadline = performance.now() + 5000;
    for (;;) {
      const value = read();
      if (value) return value;
      const left = deadline - performance.now();
      if (left <= 0) throw new Error(`No ${what}. Got ${JSON.stringify(this.events)} ${JSON.stringify(this.closed)}`);
      await new Promise<void>((resolve) => {
        const timer = setTimeout(resolve, left);
        this.wake = () => { clearTimeout(timer); resolve(); };
      });
    }
  }

  // Takes the oldest event of the type and drops the ones before it.
  async next(type: string): Promise<Json> {
    return this.until(() => {
      const index = this.events.findIndex((e) => e.type === type);
      return index < 0 ? null : this.events.splice(0, index + 1).at(-1);
    }, type);
  }

  // workerd sends the close frame at once but keeps the TCP connection until the object goes idle, and the client here waits for that.
  async closing() {
    // It rejects when the object is idle already.
    await this.evict().catch(() => {});
    return this.until(() => this.closed, "close");
  }

  // Everything sent before the pong has arrived when this returns.
  async drain(): Promise<Json[]> {
    this.ws.send("ping");
    await this.until(() => this.texts.shift(), "pong");
    return this.events.splice(0);
  }
}

const evict = (mf: Miniflare, ride: Ride, webSockets: "hibernate" | "close") =>
  mf.unsafeEvictDurableObject("", "RideRoom", { name: ride.id, webSockets });

let accounts = 0;

export class Server {
  constructor(readonly mf: Miniflare) {}

  private async control(path: string) {
    return (await this.mf.dispatchFetch(`${ORIGIN}/test/${path}`)).json() as Promise<any>;
  }

  clock = (offsetMs: number) => this.control(`clock/${offsetMs}`);
  logs = (): Promise<string[]> => this.control("logs");
  inspect = (ride: Ride): Promise<{ keys: string[]; tables: string[]; alarm: number | null; sockets: number }> =>
    this.control(`inspect/${ride.id}`);
  alarm = (ride: Ride) => this.control(`alarm/${ride.id}`);
  headers = (ride: Ride): Promise<string[][]> => this.control(`headers/${ride.id}`);
  crashBetweenDeletions = (ride: Ride) => this.control(`crash/${ride.id}`);
  evict = (ride: Ride, webSockets: "hibernate" | "close" = "hibernate") =>
    evict(this.mf, ride, webSockets);

  // A running ride with live positions. Everybody has tapped Start riding and is connected, the leader first.
  async convoy(riders: number) {
    const ride = await this.ride({ livePositions: true });
    const phones = [ride.leader];
    for (let i = 0; i < riders; i++) phones.push((await ride.add()).phone);
    await ride.start();
    for (const phone of phones) await ride.me(phone, "started");
    const lives: Live[] = [];
    for (const phone of phones) lives.push(await phone.live(ride));
    for (const live of lives) await live.next("hello");
    for (const live of lives) await live.drain();
    return { ride, phones, lives };
  }

  phone(name = "rider", receipt?: string): Phone {
    return new Phone(this.mf, `${name}-${++accounts}`, receipt);
  }

  async ride(extra: Json = {}): Promise<Ride> {
    const ride = new Ride(this, this.phone("leader", "subscription"));
    await ride.setInvite();
    const created = await ride.leader.post("/v1/rides", { ...ride.createBody(), ...extra });
    if (created.status !== 201) throw new Error(JSON.stringify(created));
    return ride;
  }
}

export class Phone {
  constructor(private readonly mf: Miniflare, readonly account: string, readonly receipt?: string) {}

  headers(extra: Record<string, string> = {}): Record<string, string> {
    return {
      Authorization: `Bearer ${this.account}`, "X-Firebase-AppCheck": "app",
      ...(this.receipt ? { "X-Play-Purchase-Token": this.receipt } : {}), ...extra,
    };
  }

  raw(method: string, path: string, body?: any, headers?: Record<string, string>) {
    return this.mf.dispatchFetch(ORIGIN + path, {
      method, body, headers: this.headers(headers), ...(body instanceof ReadableStream ? { duplex: "half" } : {}),
    } as any);
  }

  async call(method: string, path: string, body?: unknown, headers?: Record<string, string>): Promise<Answer> {
    const response = await this.raw(method, path, body === undefined ? undefined : JSON.stringify(body), headers);
    const text = await response.text();
    return { status: response.status, body: text ? JSON.parse(text) : {}, headers: response.headers };
  }

  get = (path: string, headers?: Record<string, string>) => this.call("GET", path, undefined, headers);
  post = (path: string, body: unknown = {}, headers?: Record<string, string>) => this.call("POST", path, body, headers);
  put = (path: string, body: unknown) => this.call("PUT", path, body);

  async live(ride: Ride): Promise<Live> {
    const response = await this.raw("GET", `${ride.path}/live`, undefined, { Upgrade: "websocket" });
    if (response.status !== 101) throw new Error(await response.text());
    return new Live(response.webSocket, () => evict(this.mf, ride, "hibernate"));
  }
}

export interface Guest { phone: Phone; number: number; request: string }

export class Ride {
  readonly id = sealed(16);
  readonly path = `/v1/rides/${this.id}`;
  readonly preview = sealed(100);
  token = sealed(32);
  tokenHash = "";
  key = 0;
  // The newest number of each account, as its phone knows it.
  private readonly numbers = new Map<string, number>();

  constructor(private readonly server: Server, public leader: Phone) {}

  private numberOf = (phone: Phone) => this.numbers.get(phone.account) ?? 0;

  async setInvite() {
    this.token = sealed(32);
    this.tokenHash = Buffer.from(await sha256Bytes(Buffer.from(this.token, "base64url"))).toString("base64url");
  }

  createBody = () => ({ id: this.id, joinTokenHash: this.tokenHash, preview: this.preview });
  invited = (token = this.token) => ({ "X-Ride-Join-Token": token });
  member = (number: number, body: Json, by = this.leader) => by.post(`${this.path}/members/${number}`, body);
  acceptBody = () => ({ action: "accept", key: this.key, box: sealed(), items: { roster: sealed() } });

  async join(phone: Phone, request = sealed(), token = this.token): Promise<Answer> {
    const answer = await phone.post(`${this.path}/join`, { request }, this.invited(token));
    if (answer.status === 200) this.numbers.set(phone.account, answer.body.number);
    return answer;
  }

  async ask(phone = this.server.phone()): Promise<Guest> {
    const request = sealed();
    const { status, body } = await this.join(phone, request);
    if (status !== 200) throw new Error(JSON.stringify(body));
    return { phone, number: body.number, request };
  }

  async add(phone?: Phone): Promise<Guest> {
    const guest = await this.ask(phone);
    const { status, body } = await this.member(guest.number, this.acceptBody());
    if (status !== 204) throw new Error(JSON.stringify(body));
    return guest;
  }

  removeBody(remaining: number[], items: Json = { roster: sealed() }) {
    return { action: "remove", key: this.key + 1, boxes: remaining.map((member) => ({ member, box: sealed() })), items };
  }

  start = () => this.leader.post(`${this.path}/state`, { state: "riding" });
  end = () => this.leader.post(`${this.path}/state`, { state: "ended" });
  me = (phone: Phone, state: string, number = this.numberOf(phone)) => phone.post(`${this.path}/me`, { state, number });
  leave = (phone: Phone, place: Json = { number: this.numberOf(phone) }) => phone.post(`${this.path}/leave`, place);

  // What the member would see after opening the app.
  async hello(phone: Phone): Promise<Json> {
    const live = await phone.live(this);
    const hello = await live.next("hello");
    live.ws.close(1000);
    await live.closing();
    return hello;
  }
}
