import { createHash, randomUUID } from "node:crypto";
import { Issue } from "./core.ts";

/**
 * CCMP-14 observer (C04 §5, ADR-0023). One poll loop for every open tab. It reads the hub as `sb-viewer`
 * within {@link READS_PER_MINUTE}, compares each answer with the previous one and sends typed CEVT frames
 * naming what changed. Frames carry counts, states and fingerprints only, never names, addresses or
 * summaries: each tab re-reads changed views through its own authorised REST calls.
 */
export const READS_PER_MINUTE = 55;
const STATUS_MS = 5000,
  SLOT_MS = 5000,
  FOCUS_MS = 2000,
  FOCUS_SLOW_MS = 5000,
  FOCUS_QUIET_MS = 60000,
  ERP_MS = 5000,
  HEARTBEAT_MS = 10000,
  BACKOFF_MS = 60000,
  RING = 500;

/** Rotating detail: one source per slot (C04 §5). */
const ROTATION = [
  { source: "sagas", event: "saga", path: "sagas", invalidate: ["hub/sagas"] },
  {
    source: "dlq",
    event: "dlq",
    path: "dlq-messages",
    invalidate: ["hub/dlq"],
  },
  {
    source: "inbox",
    event: "dlq",
    path: "inbox-events",
    invalidate: ["hub/inbox-events"],
  },
  {
    source: "conflicts",
    event: "conflicts",
    path: "conflicts",
    invalidate: ["hub/conflicts"],
  },
  {
    source: "governor",
    event: "governor",
    path: "governor",
    invalidate: ["hub/governor"],
  },
  { source: "flows", event: "flows", path: "flows", invalidate: ["hub/flows"] },
  {
    source: "recon",
    event: "recon",
    path: "reconciliation-runs",
    invalidate: ["hub/reconciliation-runs"],
  },
] as const;

export type Frame = {
  id: number;
  event: string;
  /** Present only on frames for one focused correlation; never replayed to another stream. */
  correlation?: string;
  data: Record<string, unknown>;
};
export type Upstream = {
  /** API-01 projected to the console status shape (role-safe). */
  status(): Promise<unknown>;
  /** One ops-api read under `/api/v1/`. */
  hub(path: string): Promise<unknown>;
  /** One isolated mock ERP read. */
  erp(path: string): Promise<unknown>;
};
type Source = {
  fingerprint?: string;
  fetchedAt?: number;
  error?: string;
  due: number;
  busy: boolean;
};
type Stream = {
  id: string;
  focus?: string;
  generation: number;
  send(frame: Frame): void;
};

const fingerprint = (v: unknown) =>
  createHash("sha256")
    .update(JSON.stringify(v))
    .digest("base64url")
    .slice(0, 16);
const items = (v: unknown) =>
  v && typeof v === "object" && Array.isArray((v as { items?: unknown }).items)
    ? (v as { items: unknown[] }).items
    : Array.isArray((v as { entries?: unknown })?.entries)
      ? (v as { entries: unknown[] }).entries
      : null;

export function observer(upstream: Upstream, now: () => number = Date.now) {
  const streams = new Map<string, Stream>();
  const sources = new Map<string, Source>();
  const focus = new Map<string, Source & { changedAt: number }>();
  const reads: number[] = [];
  const ring: Frame[] = [];
  let sequence = 0,
    slot = 0,
    nextSlot = 0,
    heartbeat = 0,
    focusTurn = 0,
    status: unknown = null;

  const source = (name: string) => {
    let s = sources.get(name);
    if (!s) sources.set(name, (s = { due: 0, busy: false }));
    return s;
  };
  function budget() {
    const t = now();
    while ((reads[0] ?? Infinity) <= t - 60000) reads.shift();
    if (reads.length >= READS_PER_MINUTE) return false;
    reads.push(t);
    return true;
  }
  function emit(
    event: string,
    data: Record<string, unknown>,
    correlation?: string,
  ) {
    const frame: Frame = {
      id: ++sequence,
      event,
      data,
      ...(correlation ? { correlation } : {}),
    };
    ring.push(frame);
    if (ring.length > RING) ring.shift();
    for (const s of streams.values())
      if (!correlation || s.focus === correlation) s.send(frame);
  }
  async function poll(
    s: Source,
    read: () => Promise<unknown>,
    interval: number,
    changed: (value: unknown, fetchedAt: number) => void,
    counted = true,
  ) {
    if (s.busy || s.due > now()) return;
    if (counted && !budget()) return;
    s.busy = true;
    try {
      const value = await read();
      const print = fingerprint(value);
      s.fetchedAt = now();
      s.error = undefined;
      s.due = now() + interval;
      if (print !== s.fingerprint) {
        s.fingerprint = print;
        changed(value, s.fetchedAt);
      }
    } catch (e) {
      const limited = e instanceof Issue && e.status === 429;
      s.error = limited ? "rate-limited" : "unavailable";
      s.due = now() + (limited ? BACKOFF_MS : interval);
    } finally {
      s.busy = false;
    }
  }
  function health() {
    const t = now();
    const age = (s?: Source) =>
      s?.fetchedAt === undefined ? null : Math.round((t - s.fetchedAt) / 1000);
    while ((reads[0] ?? Infinity) <= t - 60000) reads.shift();
    return {
      sources: Object.fromEntries(
        [...sources].map(([k, s]) => [
          k,
          { ageSeconds: age(s), error: s.error ?? null },
        ]),
      ),
      readsLastMinute: reads.length,
      readLimit: READS_PER_MINUTE,
      streams: streams.size,
    };
  }

  /** One scheduler step; the server calls it every 500 ms, tests call it with a fake clock. */
  async function tick() {
    if (streams.size === 0) return;
    const work: Promise<void>[] = [];
    work.push(
      poll(source("status"), upstream.status, STATUS_MS, (value, fetchedAt) => {
        status = value;
        emit("status", {
          source: "status",
          fetchedAt,
          status: value,
          invalidate: ["hub/status"],
        });
      }),
    );
    const focused = [
      ...new Set([...streams.values()].map((s) => s.focus).filter(Boolean)),
    ] as string[];
    for (const id of focus.keys()) if (!focused.includes(id)) focus.delete(id);
    if (focused.length) {
      const id = focused[focusTurn++ % focused.length] ?? "";
      let f = focus.get(id);
      if (!f) focus.set(id, (f = { due: 0, busy: false, changedAt: now() }));
      const quiet = now() - f.changedAt > FOCUS_QUIET_MS;
      work.push(
        poll(
          f,
          () => upstream.hub("traces/" + id),
          quiet ? FOCUS_SLOW_MS : FOCUS_MS,
          (value, fetchedAt) => {
            f.changedAt = fetchedAt;
            const entries = (items(value) ?? []) as {
              status?: unknown;
              at?: unknown;
            }[];
            emit(
              "trace",
              {
                source: "trace",
                fetchedAt,
                correlationId: id,
                entries: entries.length,
                lastAt: entries.at(-1)?.at ?? null,
                statuses: entries.map((e) => String(e.status ?? "")),
                invalidate: [
                  "hub/traces/" + id,
                  "hub/sync-records/",
                  "hub/sagas",
                ],
              },
              id,
            );
          },
        ),
      );
    }
    if (now() >= nextSlot) {
      // One rotating source per slot; a source in back-off keeps its turn's slot unused.
      nextSlot = now() + SLOT_MS;
      const turn = ROTATION[slot++ % ROTATION.length] ?? ROTATION[0];
      const rotating = source(turn.source);
      work.push(
        poll(
          rotating,
          () => upstream.hub(turn.path),
          0,
          (value, fetchedAt) => {
            const list = items(value);
            emit(turn.event, {
              source: turn.source,
              fetchedAt,
              count: list ? list.length : null,
              fingerprint: rotating.fingerprint,
              invalidate: turn.invalidate,
            });
          },
        ),
      );
    }
    work.push(
      poll(
        source("erp"),
        // Stock edits and holds emit no ERP event, so the event head alone misses them.
        () =>
          Promise.all([
            upstream.erp("/erp/admin/events?limit=20"),
            upstream.erp("/erp/admin/stock"),
          ]),
        ERP_MS,
        (value, fetchedAt) => {
          const [events] = value as unknown[];
          emit("erp", {
            source: "erp",
            fetchedAt,
            count: Array.isArray(events)
              ? events.length
              : (items(events)?.length ?? null),
            invalidate: ["erp/", "sim/"],
          });
        },
        false,
      ),
    );
    await Promise.all(work);
    if (now() - heartbeat >= HEARTBEAT_MS) {
      heartbeat = now();
      emit("health", { source: "health", fetchedAt: heartbeat, ...health() });
    }
  }

  return {
    tick,
    health,
    /** Opens a stream. Replays frames after `lastEventId` when the ring still holds them, else a snapshot. */
    open(send: (frame: Frame) => void, lastEventId?: number) {
      const stream: Stream = { id: randomUUID(), generation: 0, send };
      streams.set(stream.id, stream);
      const oldest = ring[0]?.id ?? sequence + 1;
      const resumable =
        lastEventId !== undefined &&
        lastEventId <= sequence &&
        lastEventId >= oldest - 1;
      send({
        id: sequence,
        event: "ready",
        data: { streamId: stream.id, resumed: resumable },
      });
      if (resumable) {
        for (const f of ring) if (f.id > lastEventId && !f.correlation) send(f);
      } else {
        send({
          id: sequence,
          event: "snapshot",
          data: { status, ...health(), invalidate: ["hub/", "erp/", "sim/"] },
        });
      }
      return stream.id;
    },
    close(id: string) {
      streams.delete(id);
    },
    /** CAPI-06: focus one correlation for this stream only; null clears it. */
    focus(id: string, correlation: string | null) {
      const s = streams.get(id);
      if (!s) throw new Issue(404, "Unknown stream");
      s.focus = correlation ?? undefined;
      s.generation++;
      return s.generation;
    },
    owns: (id: string) => streams.has(id),
    /** A confirmed console action: tell every tab at once instead of waiting for the next poll. */
    announce(invalidate: string[]) {
      emit("changed", { source: "action", fetchedAt: now(), invalidate });
    },
  };
}
export type Observer = ReturnType<typeof observer>;
