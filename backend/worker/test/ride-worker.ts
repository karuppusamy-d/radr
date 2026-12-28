// Runs inside workerd: the real handler and room, with stub sign-in, a clock that tests can move, and captured logs.
import { RideRoom as ProductionRideRoom } from "../src/ride-room.js";
import { HttpError, type Env } from "../src/types.js";
import { createWorkerHandler } from "../src/worker.js";

export { SubjectQuota } from "../src/subject-quota.js";

let offsetMs = 0;
const realNow = Date.now.bind(Date);
Date.now = () => realNow() + offsetMs;

const logs: string[] = [];
for (const level of ["log", "info", "warn", "error", "debug"] as const) {
  console[level] = (...args: unknown[]) => void logs.push(args.map(String).join(" "));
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

  runAlarm() {
    return this.alarm();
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
  async fetch(request: Request, env: Omit<Env, "RIDE_ROOM"> & { RIDE_ROOM: DurableObjectNamespace<RideRoom> }) {
    const url = new URL(request.url);
    const [, area, command, value] = url.pathname.split("/");
    if (area !== "test") return handler.fetch(request, env as unknown as Env);
    if (command === "clock") offsetMs = Number(value);
    if (command === "logs") return Response.json(logs);
    if (command === "inspect") return Response.json(await env.RIDE_ROOM.getByName(value!).inspect());
    if (command === "alarm") await env.RIDE_ROOM.getByName(value!).runAlarm();
    return Response.json(null);
  },
};
