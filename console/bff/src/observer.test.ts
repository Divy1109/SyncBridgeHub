import { describe, expect, it } from "vitest";
import { Issue } from "./core.ts";
import {
  observer,
  READS_PER_MINUTE,
  type Frame,
  type Upstream,
} from "./observer.ts";

function harness(change: () => unknown = () => 1) {
  let t = 1_000_000;
  const hubReads: number[] = [];
  const paths: string[] = [];
  const upstream: Upstream = {
    status: async () => {
      hubReads.push(t);
      paths.push("status");
      return { dlq: change() };
    },
    hub: async (path) => {
      hubReads.push(t);
      paths.push(path);
      return { items: [{ id: path, v: change() }] };
    },
    erp: async () => [{ id: 1 }],
  };
  const o = observer(upstream, () => t);
  return {
    o,
    hubReads,
    paths,
    advance: async (ms: number) => {
      for (let end = t + ms; t < end; t += 500) await o.tick();
    },
    maxPerMinute() {
      let max = 0;
      for (const start of hubReads)
        max = Math.max(
          max,
          hubReads.filter((x) => x >= start && x < start + 60000).length,
        );
      return max;
    },
  };
}
const collect = () => {
  const frames: Frame[] = [];
  return { frames, send: (f: Frame) => frames.push(f) };
};

describe("observer", () => {
  // CTS-016: the observer never exceeds 55 ops-api reads a minute with 1, 5 or 20 browsers
  it.each([1, 5, 20])(
    "stays within the read budget with %i focused tabs",
    async (tabs) => {
      let n = 0;
      const h = harness(() => n++);
      for (let i = 0; i < tabs; i++) {
        const id = h.o.open(() => {});
        h.o.focus(id, "00000000-0000-4000-8000-00000000000" + (i % 10));
      }
      await h.advance(5 * 60000);
      expect(h.maxPerMinute()).toBeLessThanOrEqual(READS_PER_MINUTE);
      expect(h.paths).toContain("status");
      expect(h.paths.some((p) => p.startsWith("traces/"))).toBe(true);
      for (const p of [
        "sagas",
        "dlq-messages",
        "inbox-events",
        "conflicts",
        "governor",
        "flows",
        "reconciliation-runs",
      ])
        expect(h.paths).toContain(p);
    },
  );

  // CTS-017: unchanged data yields only freshness heartbeats
  it("sends only heartbeats while nothing changes", async () => {
    const h = harness(() => "same");
    const tab = collect();
    h.o.open(tab.send);
    await h.advance(60000);
    tab.frames.length = 0;
    await h.advance(60000);
    expect(new Set(tab.frames.map((f) => f.event))).toEqual(
      new Set(["health"]),
    );
    expect(tab.frames.length).toBeGreaterThanOrEqual(5);
  });

  // CTS-019: no hidden polling when unused
  it("reads nothing while no tab is open and stops when the last one closes", async () => {
    const h = harness();
    await h.advance(120000);
    expect(h.hubReads).toHaveLength(0);
    const id = h.o.open(() => {});
    await h.advance(10000);
    h.o.close(id);
    const before = h.hubReads.length;
    await h.advance(120000);
    expect(h.hubReads.length).toBe(before);
  });

  // CTS-018: a reconnecting browser receives missed events, or a snapshot when the buffer has moved on
  it("replays missed frames on resume and sends a snapshot after a gap", async () => {
    let n = 0;
    const h = harness(() => n++);
    const first = collect();
    h.o.open(() => {}); // another tab keeps the observer polling while this one reconnects
    const id = h.o.open(first.send);
    await h.advance(20000);
    const last =
      first.frames
        .filter((f) => f.event !== "ready" && f.event !== "snapshot")
        .at(-1)?.id ?? 0;
    h.o.close(id);
    await h.advance(20000);
    const resumed = collect();
    h.o.open(resumed.send, last);
    expect(resumed.frames[0]).toMatchObject({
      event: "ready",
      data: { resumed: true },
    });
    expect(resumed.frames.slice(1).every((f) => f.id > last)).toBe(true);
    expect(resumed.frames.length).toBeGreaterThan(1);

    const stale = collect();
    h.o.open(stale.send, -5);
    expect(stale.frames.map((f) => f.event)).toEqual(["ready", "snapshot"]);
  });

  it("sends a focused trace only to the tab that focused it", async () => {
    let n = 0;
    const h = harness(() => n++);
    const a = collect(),
      b = collect();
    const ida = h.o.open(a.send);
    h.o.open(b.send);
    h.o.focus(ida, "11111111-1111-4111-8111-111111111111");
    await h.advance(10000);
    expect(a.frames.some((f) => f.event === "trace")).toBe(true);
    expect(b.frames.some((f) => f.event === "trace")).toBe(false);
    const trace = a.frames.find((f) => f.event === "trace");
    expect(Object.keys(trace?.data ?? {})).not.toContain("summary");
    expect(trace?.data.invalidate).toContain(
      "hub/traces/11111111-1111-4111-8111-111111111111",
    );
  });

  it("backs a rate-limited source off for a minute and reports it", async () => {
    let t = 0;
    let calls = 0;
    const o = observer(
      {
        status: async () => {
          calls++;
          throw new Issue(429, "Allowance exhausted");
        },
        hub: async () => ({ items: [] }),
        erp: async () => [],
      },
      () => t,
    );
    o.open(() => {});
    for (; t < 50000; t += 500) await o.tick();
    expect(calls).toBe(1);
    expect(o.health().sources.status).toMatchObject({ error: "rate-limited" });
  });

  // C04 §5: ERP changes that emit no event (stock edits, holds) still reach open tabs.
  it("notices an ERP stock change that emits no event", async () => {
    let t = 0,
      onHand = 200;
    const o = observer(
      {
        status: async () => ({}),
        hub: async () => ({ items: [] }),
        erp: async (path) =>
          path.includes("stock") ? [{ onHand }] : [{ id: 1 }],
      },
      () => t,
    );
    const tab = collect();
    o.open(tab.send);
    for (; t < 6000; t += 500) await o.tick();
    tab.frames.length = 0;
    onHand = 199;
    for (; t < 12000; t += 500) await o.tick();
    expect(tab.frames.filter((f) => f.event === "erp")).toHaveLength(1);
  });

  it("announces a confirmed action to every open tab at once", () => {
    const h = harness();
    const a = collect(),
      b = collect();
    h.o.open(a.send);
    h.o.open(b.send);
    h.o.announce(["erp/"]);
    for (const tab of [a, b])
      expect(tab.frames.at(-1)).toMatchObject({
        event: "changed",
        data: { invalidate: ["erp/"] },
      });
  });
});
