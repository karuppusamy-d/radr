// Runs inside workerd: the real handler and room, with stub sign-in, a clock that tests can move, and captured logs.
import { RideRoom as ProductionRideRoom } from "../src/ride-room.js";
import { SubjectQuota as ProductionSubjectQuota } from "../src/subject-quota.js";
import { HttpError, type Env } from "../src/types.js";
import { createWorkerHandler } from "../src/worker.js";


let offsetMs = 0;
const realNow = Date.now.bind(Date);
Date.now = () => realNow() + offsetMs;

const logs: string[] = [];
for (const level of ["log", "info", "warn", "error", "debug"] as const) {
  console[level] = (...args: unknown[]) => void logs.push(args.map(String).join(" "));
}

export class SubjectQuota extends ProductionSubjectQuota {
  async inspect() {
    return { keys: [...this.ctx.storage.kv.list()].map(([key]) => key), alarm: await this.ctx.storage.getAlarm() };
  }

  // What an object looks like that was last used before riders' data could expire.
  seedOld() {
    for (const key of ["minute", "billing", "rideMinute"]) this.ctx.storage.kv.put(key, { window: 1, used: 1 });
    this.ctx.storage.kv.put("regions", {});
  }

  // One place left in the list of blocked riders.
  seedBlocks() {
    for (let i = 0; i < 199; i++) this.ctx.storage.kv.put(`blocked:${i}`, { id: String(i), atMs: 0 });
  }

  async runAlarm() {
    await this.ctx.storage.deleteAlarm();
    await this.alarm();
  }
}

export class RideRoom extends ProductionRideRoom {
  async inspect() {
    const tables = this.ctx.storage.sql.exec<{ name: string }>("SELECT name FROM sqlite_master WHERE type = 'table'").toArray();
    return {
      keys: [...this.ctx.storage.kv.list()].map(([key]) => key),
      tables: tables.map((t) => t.name).filter((name) => !name.startsWith("_cf_")),
      alarm: await this.ctx.storage.getAlarm(),
      sockets: this.ctx.getWebSockets().filter((ws) => ws.readyState === WebSocket.OPEN).length,
    };
  }

  // The runtime takes the alarm away before it calls the handler.
  async runAlarm() {
    await this.ctx.storage.deleteAlarm();
    await this.alarm();
  }

  private headers: string[][] = [];

  override fetch(request: Request) {
    this.headers = [...request.headers];
    return super.fetch(request);
  }

  lastHeaders() {
    return this.headers;
  }

  // Lets the first of the two deletions through and fails the second, as if the room had crashed in between.
  crashBetweenDeletions() {
    const { storage } = this.ctx;
    let calls = 0;
    for (const name of ["deleteAlarm", "deleteAll"] as const) {
      const original = storage[name].bind(storage) as () => Promise<void>;
      Object.defineProperty(storage, name, {
        value: async () => { if (calls++) throw new Error("crashed"); await original(); },
      });
    }
  }
}

const handler = createWorkerHandler({
  attestationVerifier: {
    async verify(request) {
      const account = request.headers.get("Authorization")?.replace("Bearer ", "");
      return account && request.headers.get("X-Firebase-AppCheck") === "app"
        ? { valid: true, riderVerified: true, subjectId: account, provider: "firebase_app_check" }
        : { valid: false };
    },
  },
  playBillingVerifier: {
    async verifyPurchase({ purchaseToken }) {
      if (purchaseToken === "subscription") return { valid: true, tier: "PRO_SUBSCRIPTION" };
      if (purchaseToken === "lifetime") return { valid: true, tier: "PRO_LIFETIME" };
      throw new HttpError(503, "BILLING_UNAVAILABLE", "Play is down");
    },
  },
});

export default {
  async fetch(request: Request, env: Omit<Env, "RIDE_ROOM" | "SUBJECT_QUOTA"> & {
    RIDE_ROOM: DurableObjectNamespace<RideRoom>;
    SUBJECT_QUOTA: DurableObjectNamespace<SubjectQuota>;
  }) {
    const url = new URL(request.url);
    const [, area, command, value] = url.pathname.split("/");
    if (area !== "test") return handler.fetch(request, env as unknown as Env);
    if (command === "clock") offsetMs = Number(value);
    if (command === "logs") return Response.json(logs);
    if (command === "inspect") return Response.json(await env.RIDE_ROOM.getByName(value!).inspect());
    if (command === "alarm") await env.RIDE_ROOM.getByName(value!).runAlarm();
    if (command === "headers") return Response.json(await env.RIDE_ROOM.getByName(value!).lastHeaders());
    if (command === "crash") await env.RIDE_ROOM.getByName(value!).crashBetweenDeletions();
    if (command === "quota") return Response.json(await env.SUBJECT_QUOTA.getByName(value!).inspect());
    if (command === "quota-old") await env.SUBJECT_QUOTA.getByName(value!).seedOld();
    if (command === "quota-blocks") await env.SUBJECT_QUOTA.getByName(value!).seedBlocks();
    if (command === "quota-alarm") await env.SUBJECT_QUOTA.getByName(value!).runAlarm();
    if (command === "quota-erase") await env.SUBJECT_QUOTA.getByName(value!).erase();
    return Response.json(null);
  },
};
