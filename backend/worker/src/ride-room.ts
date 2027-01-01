import { DurableObject } from "cloudflare:workers";
import { base64UrlEncodeBytes } from "./crypto.js";
import type { Apart } from "./subject-quota.js";
import { MAX_RIDE_NUMBER, type Env } from "./types.js";

const MAX_RIDERS = 20;
const MAX_REQUESTS = 20;
const MAX_REQUESTS_PER_ACCOUNT = 10;
const LOBBY_MS = 7 * 86_400_000;
const RIDING_MS = 12 * 3_600_000;
const TAKEOVER_MS = 15 * 60_000;

// Format version (1), key number (1), member number (1) and time in seconds (4), then what the server cannot read.
const POSITION_BYTES = 79;
const POSITION_VERSION = 1;
const MAX_POSITION_AHEAD_MS = 60_000;
const POSITION_EVERY_MS = 1000;
// 120 at once. A phone that sends every 2 seconds can write about 35 into a dead connection before it notices, and dropping any would lose the newest.
const POSITION_FLOOD_MS = 120 * POSITION_EVERY_MS;

const CLOSE_LEFT = 1000;
const CLOSE_UNSUPPORTED = 1003;
const CLOSE_REMOVED = 4001;
const CLOSE_ENDED = 4002;
const CLOSE_REPLACED = 4003;
const CLOSE_DECLINED = 4004;

export type RideErrorCode =
  | "RIDE_NOT_FOUND" | "RIDE_REMOVED" | "RIDE_DECLINED" | "NOT_ACCEPTED" | "NOT_LEADER"
  | "RIDE_EXISTS" | "RIDE_FULL" | "REQUESTS_FULL" | "JOIN_LIMIT" | "ALREADY_IN_RIDE"
  | "WRONG_MEMBER_STATE" | "HAND_OVER_FIRST" | "LEADER_PRESENT" | "SWEEP_PRESENT"
  | "KEY_MISMATCH" | "KEY_CHANGE_INCOMPLETE"
  | "RIDE_NOT_STARTED" | "ROUTE_MISSING" | "ROUTE_LOCKED"
  | "RIDE_HAS_BLOCKED" | "RIDER_BLOCKED" | "BLOCK_LIMIT";

export interface RideRefusal {
  code: RideErrorCode;
  details?: { [name: string]: string | number | null | string[] | number[] };
}

// Own properties of an Error are lost between Worker and room, so a refusal travels as a value.
export type RideAnswer<T> = { value: T } | { refused: RideRefusal };

type Role = "leader" | "sweep" | "rider";
type MemberState = "pending" | "joined" | "started" | "arrived" | "left" | "removed" | "declined";
export type SharedKind = "roster" | "invite" | "regroup";
export type SharedItems = { [kind in SharedKind]?: string };

interface Member {
  number: number;
  subject: string;
  role: Role;
  state: MemberState;
  askedAt: number;
  // Null until the leader accepts, so it also tells a cancelled request from a rider who left.
  joinedAt: number | null;
  request?: string;
}

interface Item {
  kind: SharedKind | "checkin";
  member?: number;
  key: number;
  data: string;
}

interface Ride {
  state: "lobby" | "riding";
  livePositions: boolean;
  tokenHash: Uint8Array;
  preview: string;
  key: number;
  members: Member[];
  items: Item[];
  routeVersion: number;
  startedAt: number | null;
  expiresAt: number;
  leaderAwaySince: number | null;
}

interface KeyBox {
  key: number;
  box: string;
}

interface Attachment {
  number: number;
  heardAt: number;
  // Each position record moves this 1 s on, so it runs ahead of the clock when a phone sends too many.
  paidUntil: number;
  // Lost with the connection, so it goes into storage before that.
  position?: Uint8Array;
}

export type MemberAction =
  | { action: "accept"; key: number; box: string; items: SharedItems }
  | { action: "decline" }
  | { action: "remove"; key: number; boxes: Array<{ member: number; box: string }>; items: SharedItems }
  | { action: "lead" }
  | { action: "role"; role: "sweep" | "rider" };

// Which place a phone means. One that never got the answer to its request to join knows only the request.
export type NamedPlace = { number: number } | { request: string };

const NOBODY: Apart = { blocked: [], blockedBy: [] };

export interface RideView {
  state: "lobby" | "riding";
  livePositions: boolean;
  key: number;
  routeVersion: number;
  startedAtMs: number | null;
  expiresAtMs: number;
  leaderAwaySinceMs: number | null;
}

class Refused extends Error {
  constructor(readonly refusal: RideRefusal) {
    super(refusal.code);
  }
}

function refuse(code: RideErrorCode, details?: RideRefusal["details"]): never {
  throw new Refused(details ? { code, details } : { code });
}

const isActive = (m: Member) => m.state === "joined" || m.state === "started" || m.state === "arrived";
const isSharing = (m: Member) => m.state === "started" || m.state === "arrived";
const isPending = (m: Member) => m.state === "pending";
const activeOf = (ride: Ride) => ride.members.filter(isActive);
const leaderOf = (ride: Ride) => ride.members.find((m) => m.role === "leader")!;

function placeOf(ride: Ride, subject: string): Member | undefined {
  const own = ride.members.filter((m) => m.subject === subject);
  // A removal counts for the whole ride, whatever number the account had last.
  return own.find((m) => m.state === "removed") ?? own.at(-1);
}

function checkNotBlocked(place: Member | undefined): void {
  if (place?.state === "removed") refuse("RIDE_REMOVED");
  if (place?.state === "declined") refuse("RIDE_DECLINED");
}

// The caller's place while waiting or in the ride. For any other account the ride does not exist.
function placeInRide(ride: Ride, subject: string): Member {
  const place = placeOf(ride, subject);
  checkNotBlocked(place);
  if (!place || place.state === "left") refuse("RIDE_NOT_FOUND");
  return place;
}

function riderIn(ride: Ride, subject: string): Member {
  const place = placeInRide(ride, subject);
  if (isPending(place)) refuse("NOT_ACCEPTED");
  return place;
}

function requireLeader(ride: Ride, subject: string): void {
  if (riderIn(ride, subject).role !== "leader") refuse("NOT_LEADER");
}

function checkToken(ride: Ride, tokenHash: Uint8Array): void {
  if (!crypto.subtle.timingSafeEqual(ride.tokenHash, tokenHash)) refuse("RIDE_NOT_FOUND");
}

// Only the rider's own block is named. Somebody blocked learns no more than from a ride that does not exist.
function checkApart(ride: Ride, { blocked, blockedBy }: Apart): void {
  const riders = activeOf(ride).map((m) => m.subject);
  if (riders.some((subject) => blocked.includes(subject))) refuse("RIDE_HAS_BLOCKED");
  if (riders.some((subject) => blockedBy.includes(subject))) refuse("RIDE_NOT_FOUND");
}

function memberView(m: Member) {
  return {
    number: m.number, role: m.role, state: m.state, joinedAtMs: m.joinedAt,
    ...(isPending(m) ? { askedAtMs: m.askedAt, request: m.request } : {}),
  };
}

function positionHeader(record: Uint8Array) {
  const view = new DataView(record.buffer, record.byteOffset, record.byteLength);
  return { key: view.getUint8(1), member: view.getUint8(2), timeMs: view.getUint32(3) * 1000 };
}

function putSharedItems(ride: Ride, key: number, items: SharedItems): Item[] {
  const added = Object.entries(items).map(([kind, data]) => ({ kind: kind as SharedKind, key, data }));
  ride.items = [...ride.items.filter((old) => !added.some((item) => item.kind === old.kind)), ...added];
  return added;
}

// One object per ride. Every command reads, checks and writes storage in one synchronous turn, so two requests cannot interleave.
export class RideRoom extends DurableObject<Env> {
  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    // Answered by the runtime without waking the room. It also records when a phone was last heard.
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  // Lets the Worker recognize a repeated create before it counts a new ride.
  findCreated(subject: string): Promise<RideAnswer<RideView | null>> {
    return this.answer(() => this.createdBy(subject));
  }

  create(
    subject: string, tokenHash: Uint8Array, preview: string, livePositions: boolean
  ): Promise<RideAnswer<{ created: boolean; ride: RideView }>> {
    return this.answer(async () => {
      const stored = this.stored();
      if (stored && stored.expiresAt <= Date.now()) await this.end();
      const existing = this.createdBy(subject);
      if (existing) return { created: false, ride: existing };

      const now = Date.now();
      const ride: Ride = {
        state: "lobby", livePositions, tokenHash, preview, key: 0,
        members: [{ number: 0, subject, role: "leader", state: "joined", askedAt: now, joinedAt: now }],
        items: [], routeVersion: 0, startedAt: null, expiresAt: now + LOBBY_MS, leaderAwaySince: now,
      };
      this.save(ride);
      await this.ctx.storage.setAlarm(ride.expiresAt);
      return { created: true, ride: this.rideView(ride) };
    });
  }

  preview(subject: string, tokenHash: Uint8Array) {
    return this.answer(async () => {
      const apart = await this.apartOf(subject);
      const ride = this.load();
      checkToken(ride, tokenHash);
      const place = placeOf(ride, subject);
      checkNotBlocked(place);
      if (!place || !isActive(place)) checkApart(ride, apart);
      return {
        preview: ride.preview, state: ride.state, livePositions: ride.livePositions,
        freePlaces: MAX_RIDERS - activeOf(ride).length,
      };
    });
  }

  join(subject: string, tokenHash: Uint8Array, request: string): Promise<RideAnswer<{ number: number; state: MemberState }>> {
    return this.answer(async () => {
      const apart = await this.apartOf(subject);
      const ride = this.load();
      const place = placeOf(ride, subject);
      const inRide = place !== undefined && (isActive(place) || isPending(place));
      // Checked before the token: the leader may have accepted the rider and replaced the link since.
      if (inRide && place.request === request) return { number: place.number, state: place.state };
      checkToken(ride, tokenHash);
      if (inRide) refuse("ALREADY_IN_RIDE", { number: place.number, state: place.state });
      checkNotBlocked(place);
      checkApart(ride, apart);
      if (activeOf(ride).length >= MAX_RIDERS) refuse("RIDE_FULL");
      if (ride.members.filter(isPending).length >= MAX_REQUESTS) refuse("REQUESTS_FULL");
      const number = ride.members.length;
      if (number > MAX_RIDE_NUMBER ||
          ride.members.filter((m) => m.subject === subject).length >= MAX_REQUESTS_PER_ACCOUNT) refuse("JOIN_LIMIT");

      const member: Member = {
        number, subject, role: "rider", state: "pending", askedAt: Date.now(), joinedAt: null, request,
      };
      ride.members.push(member);
      this.save(ride);
      this.announce(ride, member);
      return { number, state: member.state };
    });
  }

  act(subject: string, number: number, action: MemberAction): Promise<RideAnswer<null>> {
    return this.answer(async () => {
      // Two riders who are apart can both wait, so it counts again when the leader lets one in.
      const guest = action.action === "accept" ? this.stored()?.members.find((m) => m.number === number && isPending(m)) : undefined;
      const { blocked, blockedBy } = guest ? await this.apartOf(guest.subject) : NOBODY;
      const ride = this.load();
      const caller = riderIn(ride, subject);
      const target = ride.members.find((m) => m.number === number);
      const wrongState = () => refuse("WRONG_MEMBER_STATE", { state: target?.state ?? null });

      if (action.action === "lead") {
        if (target?.role === "leader") return null;
        if (caller.role !== "leader") {
          if (target !== caller) refuse("NOT_LEADER");
          this.checkTakeover(ride, caller);
        }
        if (!target || !isActive(target)) return wrongState();
        this.promote(ride, target);
        return null;
      }

      if (caller.role !== "leader") refuse("NOT_LEADER");
      if (!target) return wrongState();
      switch (action.action) {
        case "accept":
          if (isActive(target)) return null;
          if (!isPending(target)) return wrongState();
          if (activeOf(ride).some((m) => blocked.includes(m.subject) || blockedBy.includes(m.subject))) refuse("RIDER_BLOCKED");
          this.accept(ride, target, action);
          return null;
        case "decline":
          if (target.state === "declined") return null;
          if (!isPending(target)) return wrongState();
          target.state = "declined";
          target.request = undefined;
          this.save(ride);
          this.drop(number, CLOSE_DECLINED, "declined");
          this.announce(ride, target);
          return null;
        case "role":
          if (target.role === "leader") refuse("HAND_OVER_FIRST");
          if (!isActive(target)) return wrongState();
          if (target.role === action.role) return null;
          this.setRole(ride, target, action.role);
          return null;
        case "remove":
          if (target.state === "removed") return null;
          if (target.role === "leader") refuse("HAND_OVER_FIRST");
          await this.remove(ride, target, action);
          return null;
      }
    });
  }

  // The account behind a member number, for a rider who blocks it, and the number it has now if it left and came back.
  // Only the leader knows of those who were never let in.
  accountOf(subject: string, number: number): Promise<RideAnswer<{ account: string; now: number | null }>> {
    return this.answer(() => {
      const ride = this.load();
      const caller = riderIn(ride, subject);
      const target = ride.members.find((m) => m.number === number);
      if (!target || target.subject === subject || (target.joinedAt === null && caller.role !== "leader")) {
        refuse("WRONG_MEMBER_STATE", { state: null });
      }
      const now = ride.members.find((m) => m.subject === target.subject && (isActive(m) || (isPending(m) && caller.role === "leader")));
      return { account: target.subject, now: now?.number ?? null };
    });
  }

  setState(subject: string, state: "riding" | "ended"): Promise<RideAnswer<null>> {
    return this.answer(async () => {
      const ride = this.load();
      requireLeader(ride, subject);
      if (state === "ended") {
        await this.end();
      } else if (ride.state === "lobby") {
        ride.state = "riding";
        ride.startedAt = Date.now();
        ride.expiresAt = ride.startedAt + RIDING_MS;
        this.save(ride);
        this.broadcastState(ride);
        await this.ctx.storage.setAlarm(ride.expiresAt);
      }
      return null;
    });
  }

  replaceInvite(subject: string, tokenHash: Uint8Array, preview: string): Promise<RideAnswer<null>> {
    return this.answer(() => {
      const ride = this.load();
      requireLeader(ride, subject);
      ride.preview = preview;
      const cancelled: Member[] = [];
      // A repeat must not cancel requests that came in through the new link.
      if (!crypto.subtle.timingSafeEqual(ride.tokenHash, tokenHash)) {
        ride.tokenHash = tokenHash;
        for (const m of ride.members) {
          if (isPending(m)) cancelled.push(m);
          if (isPending(m) || m.state === "declined") m.state = "left";
          if (m.joinedAt === null) m.request = undefined;
        }
      }
      this.save(ride);
      for (const m of cancelled) {
        this.drop(m.number, CLOSE_ENDED, "invite replaced");
        this.announce(ride, m);
      }
      return null;
    });
  }

  setOwnState(subject: string, number: number, state: "started" | "arrived"): Promise<RideAnswer<null>> {
    return this.answer(async () => {
      const ride = this.load();
      const member = placeInRide(ride, subject);
      // Sent late by a phone whose place is gone. The account has a newer one now, on another phone.
      if (member.number !== number) return null;
      if (isPending(member)) refuse("NOT_ACCEPTED");
      if (ride.state !== "riding") refuse("RIDE_NOT_STARTED");
      // A late repeat of "started" must not undo "arrived".
      if (member.state === state || member.state === "arrived") return null;
      member.state = state;
      this.save(ride);
      this.announce(ride, member);
      await this.endIfDone(ride);
      return null;
    });
  }

  leave(subject: string, named: NamedPlace): Promise<RideAnswer<null>> {
    return this.answer(async () => {
      const ride = this.load();
      const place = placeOf(ride, subject);
      if (!place) refuse("RIDE_NOT_FOUND");
      if ("number" in named ? place.number !== named.number : place.request !== named.request) return null;
      if (!isActive(place) && !isPending(place)) return null;

      const wasLeader = place.role === "leader";
      this.takeOut(ride, place, "left");
      this.save(ride);
      this.drop(place.number, CLOSE_LEFT, "left");
      if (await this.endIfDone(ride)) return null;
      this.announce(ride, place);
      if (wasLeader) {
        const riders = activeOf(ride);
        const longest = riders.reduce<Member | undefined>((a, b) => (a && a.joinedAt! <= b.joinedAt! ? a : b), undefined);
        const next = riders.find((m) => m.role === "sweep") ?? longest;
        if (next) this.promote(ride, next);
      }
      return null;
    });
  }

  putRoute(subject: string, route: Uint8Array): Promise<RideAnswer<null>> {
    return this.answer(() => {
      const ride = this.load();
      requireLeader(ride, subject);
      const old = this.ctx.storage.kv.get<Uint8Array>("route");
      if (old?.byteLength === route.byteLength && crypto.subtle.timingSafeEqual(old, route)) return null;
      if (old && ride.state === "riding") refuse("ROUTE_LOCKED");
      ride.routeVersion++;
      this.ctx.storage.kv.put("route", route);
      this.save(ride);
      this.broadcast(ride, { type: "route", version: ride.routeVersion });
      return null;
    });
  }

  getRoute(subject: string): Promise<RideAnswer<{ version: number; route: Uint8Array }>> {
    return this.answer(() => {
      const ride = this.load();
      riderIn(ride, subject);
      const route = this.ctx.storage.kv.get<Uint8Array>("route") ?? refuse("ROUTE_MISSING");
      return { version: ride.routeVersion, route };
    });
  }

  putItem(subject: string, kind: Item["kind"], key: number, data: string): Promise<RideAnswer<null>> {
    return this.answer(() => {
      const ride = this.load();
      const caller = riderIn(ride, subject);
      if (kind !== "checkin" && caller.role !== "leader") refuse("NOT_LEADER");
      if (key !== ride.key) refuse("KEY_MISMATCH", { key: ride.key });
      const item: Item = kind === "checkin" ? { kind, member: caller.number, key, data } : { kind, key, data };
      const old = ride.items.find((i) => i.kind === kind && i.member === item.member);
      if (old?.key === key && old.data === data) return null;
      ride.items = [...ride.items.filter((i) => i !== old), item];
      this.save(ride);
      this.broadcast(ride, { type: "item", ...item });
      return null;
    });
  }

  // Only for the WebSocket, which cannot be passed on as a method result.
  override async fetch(request: Request): Promise<Response> {
    const subject = request.headers.get("X-Subject-Hash") ?? "";
    const opened = await this.answer(() => {
      const ride = this.load();
      const member = placeInRide(ride, subject);
      const { 0: client, 1: server } = new WebSocketPair();
      this.storePosition(member.number);
      this.drop(member.number, CLOSE_REPLACED, "opened on another phone");
      this.ctx.acceptWebSocket(server);
      server.serializeAttachment({ number: member.number, heardAt: Date.now(), paidUntil: 0 } satisfies Attachment);
      this.sendHello(ride, member);
      if (member.role === "leader") this.broadcastState(ride, member.number);
      return client;
    });
    if ("refused" in opened) return Response.json(opened.refused, { status: 409 });
    return new Response(null, { status: 101, webSocket: opened.value });
  }

  // Only position records. "ping" never gets here.
  override webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): void {
    const attachment = ws.deserializeAttachment() as Attachment | null;
    // Closed here already, and this was still on its way.
    if (!attachment) return;
    const now = Date.now();
    attachment.heardAt = now;
    attachment.paidUntil = Math.max(attachment.paidUntil, now) + POSITION_EVERY_MS;
    ws.serializeAttachment(attachment);

    const record = typeof message === "string" ? null : new Uint8Array(message);
    const ride = this.current();
    if (!ride) return;
    if (!ride.livePositions || record?.byteLength !== POSITION_BYTES || record[0] !== POSITION_VERSION ||
        record[2] !== attachment.number || attachment.paidUntil - now > POSITION_FLOOD_MS) {
      ws.close(CLOSE_UNSUPPORTED, "unsupported message");
      this.disconnected(ws);
      return;
    }
    if (this.isNews(ride, record, now)) {
      ws.serializeAttachment({ ...attachment, position: record } satisfies Attachment);
      this.broadcastPosition(ride, attachment.number, record);
    }
  }

  override webSocketClose(ws: WebSocket): void {
    // Finishes the closing handshake, which this compatibility date leaves to the room.
    ws.close();
    this.disconnected(ws);
  }

  override webSocketError(ws: WebSocket): void {
    this.disconnected(ws);
  }

  override async alarm(): Promise<void> {
    const ride = this.stored();
    if (!ride) return;
    if (ride.expiresAt > Date.now()) await this.ctx.storage.setAlarm(ride.expiresAt);
    else await this.end();
  }

  private async answer<T>(work: () => T | Promise<T>): Promise<RideAnswer<T>> {
    try {
      return { value: await work() };
    } catch (err) {
      if (err instanceof Refused) return { refused: err.refusal };
      throw err;
    }
  }

  // Asked before the ride is read, so that reading, checking and writing it stay in one turn.
  private apartOf(subject: string): Promise<Apart> {
    return this.env.SUBJECT_QUOTA.getByName(subject).apart();
  }

  private stored(): Ride | undefined {
    return this.ctx.storage.kv.get<Ride>("ride");
  }

  // Reads never create anything, so asking for a ride that does not exist leaves nothing behind.
  private load(): Ride {
    return this.current() ?? refuse("RIDE_NOT_FOUND");
  }

  private current(): Ride | null {
    const ride = this.stored();
    if (!ride || ride.expiresAt <= Date.now()) return null;
    // Silence brings no event, so each request is a chance to tell the riders whether the leader is there.
    const before = ride.leaderAwaySince;
    if (this.leaderAwaySince(ride) !== before) this.broadcastState(ride);
    return ride;
  }

  private save(ride: Ride): void {
    this.ctx.storage.kv.put("ride", ride);
  }

  private boxes(number: number): KeyBox[] {
    return this.ctx.storage.kv.get<KeyBox[]>(`boxes:${number}`) ?? [];
  }

  private addBox(number: number, box: KeyBox): void {
    this.ctx.storage.kv.put(`boxes:${number}`, [...this.boxes(number), box]);
  }

  private createdBy(subject: string): RideView | null {
    const ride = this.current();
    if (!ride) return null;
    const creator = ride.members[0]!;
    if (creator.subject !== subject || !isActive(creator)) refuse("RIDE_EXISTS");
    return this.rideView(ride);
  }

  // What does not count is dropped without a word: a phone can be a little early, late or behind on the key.
  private isNews(ride: Ride, record: Uint8Array, now: number): boolean {
    const { key, member, timeMs } = positionHeader(record);
    const rider = ride.members.find((m) => m.number === member);
    if (!rider || !isSharing(rider)) return false;
    if (key > ride.key || timeMs > now + MAX_POSITION_AHEAD_MS) return false;
    const last = this.positionOf(member);
    if (!last) return true;
    const before = positionHeader(last);
    return timeMs > before.timeMs && key >= before.key;
  }

  // The newest record of a member. The one with the connection is never older than the stored one.
  private positionOf(number: number): Uint8Array | undefined {
    return this.livePositionOf(number) ?? this.ctx.storage.kv.get<Uint8Array>(`position:${number}`);
  }

  private livePositionOf(number: number): Uint8Array | undefined {
    return this.sockets(number).map((ws) => (ws.deserializeAttachment() as Attachment).position).find((p) => p !== undefined);
  }

  private storePosition(number: number): void {
    const position = this.livePositionOf(number);
    if (position) this.ctx.storage.kv.put(`position:${number}`, position);
  }

  private accept(ride: Ride, member: Member, { key, box, items }: MemberAction & { action: "accept" }): void {
    if (activeOf(ride).length >= MAX_RIDERS) refuse("RIDE_FULL");
    if (key !== ride.key) refuse("KEY_MISMATCH", { key: ride.key });
    member.state = "joined";
    member.joinedAt = Date.now();
    const added = putSharedItems(ride, key, items);
    this.addBox(member.number, { key, box });
    this.save(ride);
    this.sendHello(ride, member);
    this.broadcast(ride, { type: "member", member: memberView(member) }, member.number);
    for (const item of added) this.broadcast(ride, { type: "item", ...item }, member.number);
  }

  private async remove(ride: Ride, member: Member, { key, boxes, items }: MemberAction & { action: "remove" }): Promise<void> {
    // A rider who left still has the key, so the leader may remove them too, unless they came back under a new number.
    const cameBack = ride.members.some((m) => m !== member && m.subject === member.subject && (isActive(m) || isPending(m)));
    if (cameBack || !(isActive(member) || (member.state === "left" && member.joinedAt !== null))) {
      refuse("WRONG_MEMBER_STATE", { state: member.state });
    }
    // Each change uses up one member number, so the key number stays within its byte as well.
    if (key !== ride.key + 1) refuse("KEY_MISMATCH", { key: ride.key });
    const remaining = activeOf(ride).filter((m) => m !== member);
    const byMember = new Map(boxes.map((b) => [b.member, b.box]));
    const members = remaining.filter((m) => !byMember.has(m.number)).map((m) => m.number);
    // An item left behind under the old key could not be opened by riders who join later.
    const kinds = ride.items.filter((i) => i.kind !== "checkin" && !items[i.kind]).map((i) => i.kind);
    if (members.length || kinds.length) refuse("KEY_CHANGE_INCOMPLETE", { members, items: kinds });

    this.takeOut(ride, member, "removed");
    ride.key = key;
    const added = putSharedItems(ride, key, items);
    for (const m of remaining) this.addBox(m.number, { key, box: byMember.get(m.number)! });
    this.save(ride);
    this.drop(member.number, CLOSE_REMOVED, "removed");
    this.announce(ride, member);
    for (const m of remaining) this.send(m.number, { type: "key", key, box: byMember.get(m.number)! });
    for (const item of added) this.broadcast(ride, { type: "item", ...item });
    await this.endIfDone(ride);
  }

  private takeOut(ride: Ride, member: Member, state: "left" | "removed"): void {
    member.state = state;
    member.role = "rider";
    member.request = undefined;
    ride.items = ride.items.filter((i) => i.member !== member.number);
    this.ctx.storage.kv.delete(`boxes:${member.number}`);
    this.ctx.storage.kv.delete(`position:${member.number}`);
  }

  private checkTakeover(ride: Ride, caller: Member): void {
    if (ride.state !== "riding") refuse("RIDE_NOT_STARTED");
    const now = Date.now();
    const since = this.leaderAwaySince(ride);
    if (since === null || now - since < TAKEOVER_MS) {
      refuse("LEADER_PRESENT", { leaderAwaySinceMs: since });
    }
    const sweep = activeOf(ride).find((m) => m.role === "sweep");
    const heard = sweep && sweep !== caller ? this.heardAt(sweep.number) : null;
    if (heard !== null && now - heard < TAKEOVER_MS) refuse("SWEEP_PRESENT");
  }

  private promote(ride: Ride, next: Member): void {
    const old = ride.members.find((m) => m.role === "leader");
    if (old) old.role = "rider";
    next.role = "leader";
    ride.leaderAwaySince = null;
    this.save(ride);
    if (old) this.announce(ride, old);
    this.broadcast(ride, { type: "member", member: memberView(next) }, next.number);
    // A new leader also needs the waiting requests, which only the leader sees.
    this.sendHello(ride, next);
    this.broadcastState(ride, next.number);
  }

  private setRole(ride: Ride, member: Member, role: "sweep" | "rider"): void {
    const old = role === "sweep" ? ride.members.find((m) => m.role === "sweep") : undefined;
    if (old) old.role = "rider";
    member.role = role;
    this.save(ride);
    if (old) this.announce(ride, old);
    this.announce(ride, member);
  }

  private async endIfDone(ride: Ride): Promise<boolean> {
    // With nobody left this is true as well.
    const done = activeOf(ride).every((m) => m.state === "arrived");
    if (done) await this.end();
    return done;
  }

  private async end(): Promise<void> {
    for (const ws of this.sockets()) this.closeSocket(ws, CLOSE_ENDED, "ended");
    // At this compatibility date deleteAll keeps the alarm. It goes last, so that after a crash in between it still comes.
    await this.ctx.storage.deleteAll();
    await this.ctx.storage.deleteAlarm();
  }

  private sockets(number?: number): WebSocket[] {
    // A socket closed here stays in the list until the phone answers. Its attachment is cleared, so it no longer counts.
    return this.ctx.getWebSockets().filter((ws) => {
      const attachment = ws.deserializeAttachment() as Attachment | null;
      return attachment !== null && (number === undefined || attachment.number === number);
    });
  }

  private closeSocket(ws: WebSocket, code: number, reason: string): void {
    ws.serializeAttachment(null);
    ws.close(code, reason);
  }

  private drop(number: number, code: number, reason: string): void {
    for (const ws of this.sockets(number)) this.closeSocket(ws, code, reason);
  }

  private disconnected(ws: WebSocket): void {
    const attachment = ws.deserializeAttachment() as Attachment | null;
    if (!attachment) return;
    const ride = this.stored();
    const wasLeader = ride && leaderOf(ride).number === attachment.number;
    // Read while the socket still counts, so that the end of a long silence does not start the time again.
    if (wasLeader) this.leaderAwaySince(ride);
    this.storePosition(attachment.number);
    ws.serializeAttachment(null);
    if (wasLeader) this.broadcastState(ride);
  }

  // When the member's open connection last showed a sign of life, or null without one.
  private heardAt(number: number): number | null {
    const times = this.sockets(number).map((ws) => Math.max(
      (ws.deserializeAttachment() as Attachment).heardAt,
      this.ctx.getWebSocketAutoResponseTimestamp(ws)?.getTime() ?? 0
    ));
    return times.length ? Math.max(...times) : null;
  }

  // A socket can stay open long after a phone lost its signal, so an old one does not count as a connection.
  // A restart drops sockets without an event. The time then starts when the room notices.
  private leaderAwaySince(ride: Ride): number | null {
    const now = Date.now();
    const heard = this.heardAt(leaderOf(ride).number);
    // Nobody can take over in the lobby, so time away there does not count after the start.
    const last = Math.max(heard ?? ride.leaderAwaySince ?? now, ride.startedAt ?? 0);
    const since = heard !== null && now - last < TAKEOVER_MS ? null : last;
    if (since !== ride.leaderAwaySince) {
      ride.leaderAwaySince = since;
      this.save(ride);
    }
    return since;
  }

  private rideView(ride: Ride): RideView {
    return {
      state: ride.state, livePositions: ride.livePositions, key: ride.key, routeVersion: ride.routeVersion,
      startedAtMs: ride.startedAt, expiresAtMs: ride.expiresAt, leaderAwaySinceMs: this.leaderAwaySince(ride),
    };
  }

  private sendHello(ride: Ride, member: Member): void {
    const { number, role, state } = member;
    const hello = { type: "hello", serverTimeMs: Date.now(), you: { number, role, state } };
    if (isPending(member)) return this.send(number, hello);
    const keys = this.boxes(number);
    // The creator made key 0, so there is no box for it.
    const firstKey = number === 0 ? 0 : keys[0]!.key;
    this.send(number, {
      ...hello,
      ride: this.rideView(ride),
      members: ride.members
        .filter((m) => m.joinedAt !== null || (role === "leader" && isPending(m)))
        .map(memberView),
      keys,
      items: ride.items.filter((i) => i.key >= firstKey),
      ...(ride.livePositions ? { positions: this.positionsFor(ride, number, firstKey) } : {}),
    });
  }

  private positionsFor(ride: Ride, number: number, firstKey: number): string[] {
    return activeOf(ride)
      .filter((m) => m.number !== number)
      .map((m) => this.positionOf(m.number))
      .filter((position) => position !== undefined && positionHeader(position).key >= firstKey)
      .map((position) => base64UrlEncodeBytes(position!));
  }

  private broadcastPosition(ride: Ride, from: number, record: Uint8Array): void {
    const riders = new Set(activeOf(ride).map((m) => m.number));
    riders.delete(from);
    for (const ws of this.sockets()) {
      if (riders.has((ws.deserializeAttachment() as Attachment).number)) this.sendTo(ws, record);
    }
  }

  private send(number: number, event: object): void {
    for (const ws of this.sockets(number)) this.sendTo(ws, JSON.stringify(event));
  }

  private sendTo(ws: WebSocket, message: string | Uint8Array): void {
    try {
      ws.send(message);
    } catch {
      // The connection broke before its close event arrived. The phone gets a new hello when it reconnects.
    }
  }

  private broadcast(ride: Ride, event: object, except?: number): void {
    for (const m of activeOf(ride)) if (m.number !== except) this.send(m.number, event);
  }

  private broadcastState(ride: Ride, except?: number): void {
    this.broadcast(ride, { type: "state", ride: this.rideView(ride) }, except);
  }

  // Requests to join are the leader's business only.
  private announce(ride: Ride, member: Member): void {
    const event = { type: "member", member: memberView(member) };
    if (member.joinedAt !== null) this.broadcast(ride, event);
    else this.send(leaderOf(ride).number, event);
  }
}
