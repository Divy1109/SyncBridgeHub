import { required } from "./required.ts";
import { describe, it, expect } from "vitest";
import { Store } from "./store.ts";
import { Run } from "./scenarios.ts";
import { scenarios } from "../shared/scenarios";
import { order, list, history } from "../shared/models";
const reason = "Fixture source verified";
describe("Northwind fixtures", () => {
  // CTS-011, CTS-043 · no duplicate deductions
  it("rejects repeat shipments and never consumes a hold twice", () => {
    const db = new Store(),
      o = required(list(order).parse(db.read("erp/orders")).items[0]),
      p = required(
        db.products.find((p) => p.id === required(o.lines[0]).productId),
      );
    const before = p.onHand,
      held = p.reserved;
    const ship = () =>
      db.write("erp/orders/" + o.id + "/fulfilment", "POST", {
        status: "SHIPPED",
      });
    ship();
    expect(ship).toThrow();
    expect(p.reserved).toBe(held - required(o.lines[0]).quantity);
    expect(p.onHand).toBe(before - required(o.lines[0]).quantity);
    expect(order.parse(db.read("erp/orders/" + o.id)).reservation?.status).toBe(
      "CONSUMED",
    );
  });
  // CTS-047 · unavailable units cannot be sold
  it("refuses stock below open reservations", () => {
    const db = new Store();
    expect(() =>
      db.write("erp/stock/P-000101", "PUT", { onHand: 0 }),
    ).toThrow();
  });
  // CTS-044, CTS-054 · review and version guard
  it("keeps reviews side-effect free and refuses stale resolutions", () => {
    const db = new Store(),
      c = required(db.conflicts[0]),
      path = "hub/conflicts/" + c.id + "/resolution";
    const body = { choice: "ERP", expectedVersion: c.version, reason };
    db.write(path, "POST", body, true);
    expect(c.status).toBe("OPEN");
    db.write(path, "POST", body);
    expect(() => db.write(path, "POST", body)).toThrow();
    expect(required(db.accounts[0]).shippingAddress.street).toBe(c.erp);
    expect(() =>
      db.write("hub/flows/erp-dispatch/state", "PUT", { reason }, true),
    ).toThrow();
  });
  // CTS-054 · dead-letter eligibility
  it("refuses event replay and retains the original command on a valid replay", () => {
    const db = new Store(),
      m = required(db.dlq[0]),
      key = m.commandId;
    expect(() =>
      db.write("hub/dlq/DLQ-090/replay", "POST", { reason }),
    ).toThrow();
    db.write("hub/dlq/" + m.id + "/replay", "POST", { reason });
    expect(
      history.parse(db.read("hub/traces/" + m.correlationId)).entries.at(-1)
        ?.ref,
    ).toBe(key);
  });
  // CTS-025, CTS-055 · exclusive control and scope
  it("expires a pause without deleting business records or extending it", () => {
    let now = 1000000000;
    const db = new Store(() => now),
      count = db.orders.length;
    db.write("sim/controls/SIM-12", "POST", { ttlSeconds: 30 });
    expect(() =>
      db.write("sim/controls/SIM-01", "POST", { ttlSeconds: 30 }),
    ).toThrow();
    expect(() => db.write("sim/controls/other", "DELETE", {})).toThrow();
    now += 30000;
    expect(db.expire()).toBe(true);
    expect(required(db.flows[0]).state).toBe("RUNNING");
    expect(db.orders).toHaveLength(count);
  });
  // CTS-027, CTS-028, CTS-056 · checkpoint failure cannot be bypassed
  it.each(scenarios)(
    "$id refuses skipped steps and checks each fixture outcome",
    ({ id, steps }) => {
      const run = new Run(id);
      expect(() => run.advance(1)).toThrow();
      steps.forEach((_, i) =>
        expect(run.advance(i).observations).toHaveLength(i + 1),
      );
      expect(run.state().finished).toBe(true);
    },
  );
});
// CTS-043 · a paused writer must not manufacture a downstream update
it("resumes the writer without creating a second ERP order", () => {
  const db = new Store();
  const toggle = (state: string, expectedVersion: number) =>
    db.write("hub/flows/sf-write/state", "PUT", {
      state,
      reason,
      expectedVersion,
    });
  toggle("PAUSED", 1);
  const draft = required(db.deals[0]);
  db.write("salesforce/opportunities/" + draft.id + "/closed-won", "POST", {});
  expect(draft.orderId).toBeNull();
  expect(draft.status).toBe("PENDING");
  toggle("RUNNING", 2);
  expect(draft.status).toBe("SYNCED");
  expect(db.orders.filter((o) => o.externalRef === draft.id)).toHaveLength(1);
});
// CTS-054 · retries retain receiver identity and compensation cannot cross the pivot
it("retries a timed out customer step with the same key and rejects post-pivot cancellation", () => {
  const db = new Store(),
    s = required(db.sagas.find((r) => r.status === "NEEDS_ATTENTION")),
    path = "hub/sagas/" + s.id;
  const key = required(s.steps[0]).commandId;
  db.write(path + "/retry", "POST", { expectedVersion: s.version, reason });
  expect(s.steps[1]).toMatchObject({
    commandId: key,
    attempt: 2,
    status: "SUCCEEDED",
  });
  expect(() =>
    db.write(path + "/compensation", "POST", {
      expectedVersion: s.version,
      reason,
    }),
  ).toThrow();
  expect(s.status).toBe("COMPLETED");
});
// CTS-054 · no phantom holds on forced compensation
it("compensates before creation without inserting an ERP order", () => {
  const db = new Store(),
    s = required(db.sagas.find((r) => r.status === "NEEDS_ATTENTION"));
  db.write("hub/sagas/" + s.id + "/compensation", "POST", {
    expectedVersion: s.version,
    reason,
  });
  expect(s.status).toBe("COMPENSATED");
  expect(db.orders.some((o) => o.externalRef === s.businessKey)).toBe(false);
});
