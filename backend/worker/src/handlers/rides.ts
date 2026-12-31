import { base64UrlDecodeToBytes, sha256Bytes } from "../crypto.js";
import { isStadiaProTier, reserveNewRide } from "../quota.js";
import type {
  MemberAction, NamedPlace, RideAnswer, RideErrorCode, RideRefusal, SharedItems, SharedKind,
} from "../ride-room.js";
import { HttpError, MAX_RIDE_NUMBER, type AuthContext, type Env } from "../types.js";
import { parseJsonBodyLimited, readBodyLimited } from "../validation.js";

const MAX_BODY_BYTES = 64 * 1024;
const MAX_ROUTE_PACKAGE_BYTES = 512 * 1024;
const MAX_PREVIEW_BYTES = 1024;
const MAX_REQUEST_BYTES = 512;
const MAX_BOX_BYTES = 512;
const MAX_ITEM_BYTES = { roster: 16 * 1024, invite: 1024, regroup: 1024, checkin: 1024 };

// 16 bytes in base64url. The last character holds two bits, so each ID has exactly one spelling.
const ID_PATTERN = /^[A-Za-z0-9_-]{21}[AQgw]$/;
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;
const MEMBER_PATTERN = /^(0|[1-9]\d{0,2})$/;

export interface RideRoute {
  pattern: string;
  methods: string[];
  id?: string;
  target?: string;
}

const RIDE_ROUTES: Array<[RegExp, string, string[]]> = [
  [/^\/v1\/rides$/, "/v1/rides", ["POST"]],
  [/^\/v1\/rides\/([^/]+)\/preview$/, "/v1/rides/:id/preview", ["GET"]],
  [/^\/v1\/rides\/([^/]+)\/join$/, "/v1/rides/:id/join", ["POST"]],
  [/^\/v1\/rides\/([^/]+)\/members\/([^/]+)$/, "/v1/rides/:id/members/:n", ["POST"]],
  [/^\/v1\/rides\/([^/]+)\/state$/, "/v1/rides/:id/state", ["POST"]],
  [/^\/v1\/rides\/([^/]+)\/invite$/, "/v1/rides/:id/invite", ["POST"]],
  [/^\/v1\/rides\/([^/]+)\/me$/, "/v1/rides/:id/me", ["POST"]],
  [/^\/v1\/rides\/([^/]+)\/leave$/, "/v1/rides/:id/leave", ["POST"]],
  [/^\/v1\/rides\/([^/]+)\/route$/, "/v1/rides/:id/route", ["GET", "PUT"]],
  [/^\/v1\/rides\/([^/]+)\/items\/([^/]+)$/, "/v1/rides/:id/items/:kind", ["PUT"]],
  [/^\/v1\/rides\/([^/]+)\/live$/, "/v1/rides/:id/live", ["GET"]],
  [/^\/v1\/blocks$/, "/v1/blocks", ["GET"]],
  [/^\/v1\/blocks\/([^/]+)$/, "/v1/blocks/:id", ["DELETE"]],
];

export function matchRideRoute(pathname: string): RideRoute | null {
  for (const [regex, pattern, methods] of RIDE_ROUTES) {
    const match = regex.exec(pathname);
    if (match) return { pattern, methods, id: match[1], target: match[2] };
  }
  return null;
}

const REFUSALS: Record<RideErrorCode, [number, string]> = {
  RIDE_NOT_FOUND: [404, "This ride does not exist"],
  RIDE_REMOVED: [403, "This account was removed from the ride"],
  RIDE_DECLINED: [403, "This request to join was declined"],
  NOT_ACCEPTED: [403, "The leader has not accepted this rider yet"],
  NOT_LEADER: [403, "Only the leader can do this"],
  RIDE_EXISTS: [409, "This ride ID is in use"],
  RIDE_FULL: [409, "The ride is full"],
  REQUESTS_FULL: [409, "Too many riders are waiting to join"],
  JOIN_LIMIT: [409, "This ride takes no more requests from this account"],
  ALREADY_IN_RIDE: [409, "This account already has a place in the ride"],
  WRONG_MEMBER_STATE: [409, "This is not possible for that member now"],
  HAND_OVER_FIRST: [409, "The leader must hand over first"],
  LEADER_PRESENT: [409, "The leader has been connected recently"],
  SWEEP_PRESENT: [409, "The sweep is connected and may take over"],
  KEY_MISMATCH: [409, "Wrong key number"],
  KEY_CHANGE_INCOMPLETE: [409, "Key boxes or shared items are missing"],
  RIDE_NOT_STARTED: [409, "The leader has not started the ride"],
  ROUTE_MISSING: [409, "The route has not been uploaded yet"],
  ROUTE_LOCKED: [409, "The route cannot change after the start"],
  RIDE_HAS_BLOCKED: [409, "An account that this one has blocked is in the ride"],
  RIDER_BLOCKED: [409, "This rider cannot be in a ride with one of the riders"],
  BLOCK_LIMIT: [409, "This account cannot block more accounts"],
};

function refused({ code, details }: RideRefusal): HttpError {
  const [status, message] = REFUSALS[code];
  return new HttpError(status, code, message, details);
}

function unwrap<T>(answer: RideAnswer<T>): T {
  if ("refused" in answer) throw refused(answer.refused);
  return answer.value;
}

function invalid(message: string): HttpError {
  return new HttpError(400, "INVALID_REQUEST", message);
}

function asObject(value: unknown, name: string): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) throw invalid(`${name} must be a JSON object`);
  return value as Record<string, unknown>;
}

function oneOf<T extends string>(value: unknown, allowed: readonly T[], name: string): T {
  if (!allowed.includes(value as T)) throw invalid(`${name} must be one of: ${allowed.join(", ")}`);
  return value as T;
}

function byteNumber(value: unknown, name: string): number {
  if (!Number.isInteger(value) || (value as number) < 0 || (value as number) > MAX_RIDE_NUMBER) {
    throw invalid(`${name} must be a whole number from 0 to ${MAX_RIDE_NUMBER}`);
  }
  return value as number;
}

// Ciphertext is stored and passed on as the text the phone sent. Only its alphabet and size are checked.
function sealed(value: unknown, maxBytes: number, name: string): string {
  if (typeof value !== "string" || !/^[A-Za-z0-9_-]+$/.test(value) || value.length % 4 === 1) {
    throw invalid(`${name} must be base64url without padding`);
  }
  if (Math.floor(value.length * 3 / 4) > maxBytes) {
    throw new HttpError(413, "PAYLOAD_TOO_LARGE", `${name} must be at most ${maxBytes} bytes`);
  }
  return value;
}

function tokenHash(value: unknown): Uint8Array {
  if (typeof value !== "string" || !TOKEN_PATTERN.test(value)) {
    throw invalid("joinTokenHash must be 32 bytes in base64url without padding");
  }
  return base64UrlDecodeToBytes(value);
}

function sharedItems(value: unknown): SharedItems {
  const items: SharedItems = {};
  for (const [name, data] of Object.entries(asObject(value ?? {}, "items"))) {
    const kind = oneOf<SharedKind>(name, ["roster", "invite", "regroup"], "items");
    items[kind] = sealed(data, MAX_ITEM_BYTES[kind], `items.${kind}`);
  }
  return items;
}

function memberAction(body: Record<string, unknown>): MemberAction | { action: "block"; id: string } {
  const action = oneOf(body.action, ["accept", "decline", "remove", "role", "block"], "action");
  switch (action) {
    case "block":
      return { action, id: newId(body.id) };
    case "decline":
      return { action };
    case "role": {
      const role = oneOf(body.role, ["leader", "sweep", "rider"], "role");
      return role === "leader" ? { action: "lead" } : { action, role };
    }
    case "accept": {
      const items = sharedItems(body.items);
      // Later leaders get the public keys of all riders from the roster alone.
      if (!items.roster) throw invalid("items.roster is required");
      return { action, key: byteNumber(body.key, "key"), box: sealed(body.box, MAX_BOX_BYTES, "box"), items };
    }
    case "remove": {
      if (!Array.isArray(body.boxes)) throw invalid("boxes must be an array");
      const boxes = body.boxes.map((entry) => {
        const box = asObject(entry, "boxes");
        return { member: byteNumber(box.member, "boxes.member"), box: sealed(box.box, MAX_BOX_BYTES, "boxes.box") };
      });
      return { action, key: byteNumber(body.key, "key"), boxes, items: sharedItems(body.items) };
    }
  }
}

function newId(value: unknown): string {
  if (typeof value !== "string" || !ID_PATTERN.test(value)) throw invalid("id must be 16 bytes in base64url without padding");
  return value;
}

function namedPlace(body: Record<string, unknown>): NamedPlace {
  if (body.number === undefined && body.request !== undefined) return { request: sealed(body.request, MAX_REQUEST_BYTES, "request") };
  return { number: byteNumber(body.number, "number") };
}

// A missing or malformed token gets the same answer as a wrong one.
async function presentedTokenHash(request: Request): Promise<Uint8Array> {
  const token = request.headers.get("X-Ride-Join-Token")?.trim() ?? "";
  if (!TOKEN_PATTERN.test(token)) throw refused({ code: "RIDE_NOT_FOUND" });
  return sha256Bytes(base64UrlDecodeToBytes(token));
}

function roomOf(env: Env, id: unknown) {
  if (typeof id !== "string" || !ID_PATTERN.test(id)) throw refused({ code: "RIDE_NOT_FOUND" });
  return env.RIDE_ROOM.getByName(id);
}

async function createRide(request: Request, ctx: AuthContext, env: Env, nowMs: number): Promise<Response> {
  if (!isStadiaProTier(ctx.tier)) {
    throw new HttpError(403, "SUBSCRIPTION_REQUIRED", "Leading a group ride needs the subscription");
  }
  const body = asObject(await parseJsonBodyLimited(request, MAX_BODY_BYTES), "Request body");
  const id = newId(body.id);
  const hash = tokenHash(body.joinTokenHash);
  const preview = sealed(body.preview, MAX_PREVIEW_BYTES, "preview");
  const { livePositions = false } = body;
  if (typeof livePositions !== "boolean") throw invalid("livePositions must be true or false");
  const room = roomOf(env, id);

  const existing = unwrap(await room.findCreated(ctx.subjectHash));
  if (existing) return Response.json({ number: 0, ride: existing });
  const { refund } = await reserveNewRide(ctx, env, nowMs);
  let created = false;
  try {
    const answer = unwrap(await room.create(ctx.subjectHash, hash, preview, livePositions));
    created = answer.created;
    return Response.json({ number: 0, ride: answer.ride }, { status: created ? 201 : 200 });
  } finally {
    // The room can fail, and of two copies of the same request only one makes the ride.
    if (!created) await refund();
  }
}

export async function handleRide(
  request: Request,
  route: RideRoute,
  ctx: AuthContext,
  env: Env,
  nowMs: number
): Promise<Response> {
  if (route.pattern === "/v1/rides") return createRide(request, ctx, env, nowMs);

  const subject = ctx.subjectHash;
  const account = env.SUBJECT_QUOTA.getByName(subject);
  if (route.pattern === "/v1/blocks") return Response.json({ blocks: await account.blocks() });
  if (route.pattern === "/v1/blocks/:id") {
    await account.unblock(newId(route.id));
    return new Response(null, { status: 204 });
  }

  const room = roomOf(env, route.id);
  const readBody = async () => asObject(await parseJsonBodyLimited(request, MAX_BODY_BYTES), "Request body");

  switch (route.pattern) {
    case "/v1/rides/:id/preview":
      return Response.json(unwrap(await room.preview(subject, await presentedTokenHash(request))));
    case "/v1/rides/:id/join": {
      const hash = await presentedTokenHash(request);
      const sealedRequest = sealed((await readBody()).request, MAX_REQUEST_BYTES, "request");
      return Response.json(unwrap(await room.join(subject, hash, sealedRequest)));
    }
    case "/v1/rides/:id/members/:n": {
      if (!MEMBER_PATTERN.test(route.target!)) throw invalid("Unknown member number");
      const number = byteNumber(Number(route.target), "Member number");
      const action = memberAction(await readBody());
      if (action.action === "block") {
        const target = unwrap(await room.accountOf(subject, number));
        if (!await account.block(subject, target.account, action.id, nowMs)) throw refused({ code: "BLOCK_LIMIT" });
        return Response.json({ number: target.now });
      }
      unwrap(await room.act(subject, number, action));
      break;
    }
    case "/v1/rides/:id/state":
      unwrap(await room.setState(subject, oneOf((await readBody()).state, ["riding", "ended"], "state")));
      break;
    case "/v1/rides/:id/invite": {
      const body = await readBody();
      unwrap(await room.replaceInvite(
        subject, tokenHash(body.joinTokenHash), sealed(body.preview, MAX_PREVIEW_BYTES, "preview")
      ));
      break;
    }
    case "/v1/rides/:id/me": {
      const body = await readBody();
      unwrap(await room.setOwnState(subject, byteNumber(body.number, "number"), oneOf(body.state, ["started", "arrived"], "state")));
      break;
    }
    case "/v1/rides/:id/leave":
      unwrap(await room.leave(subject, namedPlace(await readBody())));
      break;
    case "/v1/rides/:id/items/:kind": {
      const kind = oneOf(route.target, ["roster", "invite", "regroup", "checkin"], "Item kind");
      const body = await readBody();
      unwrap(await room.putItem(subject, kind, byteNumber(body.key, "key"), sealed(body.data, MAX_ITEM_BYTES[kind], "data")));
      break;
    }
    case "/v1/rides/:id/route": {
      if (request.method === "GET") {
        const { version, route: bytes } = unwrap(await room.getRoute(subject));
        return new Response(bytes as BodyInit, {
          headers: { "Content-Type": "application/octet-stream", "X-Ride-Route-Version": String(version) },
        });
      }
      const bytes = await readBodyLimited(request, MAX_ROUTE_PACKAGE_BYTES);
      if (!bytes.byteLength) throw new HttpError(400, "EMPTY_BODY", "Request body must not be empty");
      unwrap(await room.putRoute(subject, bytes));
      break;
    }
    case "/v1/rides/:id/live": {
      if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
        throw new HttpError(426, "UPGRADE_REQUIRED", "Use a WebSocket", undefined, { Upgrade: "websocket" });
      }
      // A new request keeps the caller's tokens out of the room and stops a caller from naming another account.
      const response = await room.fetch("https://ride/live", {
        headers: { Upgrade: "websocket", "X-Subject-Hash": subject },
      });
      if (response.status !== 101) throw refused(await response.json<RideRefusal>());
      return response;
    }
  }
  return new Response(null, { status: 204 });
}
