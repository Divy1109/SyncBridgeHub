import { required } from "./required.ts";
import { z } from "zod";
import {
  address,
  type Customer,
  type Product,
  type Order,
  type Deal,
  type Saga,
  type Entry,
  type Effect,
  type Fields,
  type Message,
  type step,
  type event,
  type flow,
  type conflict,
  type recon,
} from "../shared/models.ts";
import { experiments } from "../shared/catalogue.ts";
const items = <T>(items: T[]) => ({ items });
function check(
  condition: unknown,
  detail = "State changed. Refresh and review again.",
): asserts condition {
  if (!condition) throw new Error(detail);
}
function find<T extends { id: string }>(rows: T[], id: unknown) {
  const r = rows.find((row) => row.id === id);
  check(r, "Record unavailable");
  return r;
}
const integer = (min = 0, max = 100000000) => z.int().min(min).max(max);
const text = z.string().trim().min(1).max(255);
const methods: Record<string, string> = {
  "erp/stock": "PUT",
  "erp/prices": "PUT",
  "erp/products": "PATCH",
  "erp/customers": "PATCH",
  "salesforce/accounts": "PATCH",
  "hub/flows": "PUT",
  "hub/governor": "PUT",
};
export class Store {
  private seq = 100;
  products: Product[] = [
    {
      id: "P-000101",
      sku: "SKU-PUMP-100",
      name: "Centrifugal pump 100",
      onHand: 50,
      listPriceMinor: 1250000,
      active: true,
      currency: "INR",
      version: 1,
      reserved: 0,
    },
    {
      id: "P-000102",
      sku: "SKU-VALVE-020",
      name: "Gate valve 20 mm",
      onHand: 200,
      listPriceMinor: 180000,
      active: true,
      currency: "INR",
      version: 1,
      reserved: 0,
    },
    {
      id: "P-000103",
      sku: "SKU-SEAL-005",
      name: "Mechanical seal 5",
      onHand: 6,
      listPriceMinor: 25000,
      active: true,
      currency: "INR",
      version: 1,
      reserved: 0,
    },
  ];
  accounts: Customer[] = [
    "Northwind Traders",
    "Alpine Works",
    "Meridian Supply",
    "Juniper Industries",
    "Cedar & Co.",
  ].map((name, i) => ({
    name,
    id: "AC-00" + (i + 1),
    externalRef: "CU-00" + (i + 1),
    version: 1,
    shippingAddress: {
      street: 12 + i + " Industrial Road",
      city: "Pune",
      stateCode: "MH",
      postalCode: "411001",
      countryCode: "IN",
    },
  }));
  customers = this.accounts.map((a) => ({
    ...structuredClone(a),
    id: a.externalRef,
    externalRef: a.id,
  }));
  orders: Order[] = [];
  deals: Deal[] = [];
  sagas: Saga[] = [];
  traces = new Map<string, Entry[]>();
  events: z.infer<typeof event>[] = [];
  dlq: Message[] = [];
  inbox: Message[] = [];
  conflicts: z.infer<typeof conflict>[] = [];
  runs: z.infer<typeof recon>[] = [];
  flows: z.infer<typeof flow>[] = [
    "erp-dispatch",
    "sf-write",
    "erp-events",
    "sf-ingest",
  ].map((id) => ({
    id,
    state: "RUNNING",
    version: 1,
    reason: "Baseline",
    actor: "System",
  }));
  share = 30;
  governorVersion = 1;
  effects: Effect[] = [];
  private deferred = new Map<string, Set<string>>();
  private originalShare = 30;
  private paused(id: string) {
    return find(this.flows, id).state === "PAUSED";
  }
  private defer(id: string, s: Saga) {
    const ids = this.deferred.get(id) ?? new Set<string>();
    ids.add(s.id);
    this.deferred.set(id, ids);
  }
  private flush() {
    for (const [id, ids] of this.deferred) {
      if (this.paused(id)) continue;
      for (const sagaId of ids) {
        const s = find(this.sagas, sagaId);
        if (id === "sf-ingest") {
          this.advance(s);
          continue;
        }
        if (this.paused("sf-write")) {
          this.defer("sf-write", s);
          continue;
        }
        const d = find(this.deals, s.businessKey);
        if (!s.orderId) continue;
        const o = find(this.orders, s.orderId);
        d.orderId = o.id;
        d.orderStatus = o.status;
        d.status = o.status === "CANCELLED" ? "FAILED" : "SYNCED";
        if (s.status === "RUNNING") {
          s.status = d.status === "FAILED" ? "COMPENSATED" : "COMPLETED";
          s.detail = "Salesforce write resumed and verified.";
          s.steps.push({
            id: d.status === "FAILED" ? "C0" : "S5",
            name: "Write back",
            status: "SUCCEEDED",
            attempt: 1,
            at: this.iso(),
            commandId: null,
          });
        }
        this.log(
          s,
          "SF_WRITE",
          d.id,
          "Salesforce updated · " + o.status,
          "SUCCEEDED",
        );
      }
      ids.clear();
    }
  }

  private sfPrices = this.products.map((p) => p.listPriceMinor);
  constructor(private clock: () => number = Date.now) {
    for (let i = 0; i < 9; i++) {
      const d = this.draft(required(this.accounts[i % 5]).id, [
        {
          pricebookEntryId: required(this.products[i === 5 ? 2 : i % 2]).id,
          quantity: i === 5 ? 10 : (i % 3) + 1,
        },
      ]);
      const at = this.clock() - (10 - i) * 143000;
      this.win(d, at);
      if (i < 4) this.fulfil(required(this.orders[0]), "SHIPPED", at + 20000);
      if (i < 3) this.fulfil(required(this.orders[0]), "DELIVERED", at + 40000);
      if (i === 6) this.fulfil(required(this.orders[0]), "PICKING", at + 20000);
    }
    // A pre-pivot timeout makes both operator paths reachable at first launch.
    const blocked = this.draft("AC-001", [
      { pricebookEntryId: "P-000102", quantity: 1 },
    ]);
    required(this.flows[0]).state = "PAUSED";
    this.win(blocked, this.clock() - 60000);
    required(this.flows[0]).state = "RUNNING";
    const pending = required(this.sagas[0]);
    pending.status = "NEEDS_ATTENTION";
    blocked.status = "NEEDS_ATTENTION";
    pending.detail =
      "The customer check timed out before order creation. Retry the same command or cancel the sale.";
    const commandId = this.next("CMD");
    pending.steps.push({
      id: "S1",
      name: "Ensure customer",
      attempt: 1,
      commandId,
      status: "FAILED",
      at: pending.at,
    });
    this.log(
      pending,
      "SAGA_STEP",
      commandId,
      "Customer check timed out",
      "FAILED",
      this.clock() - 59000,
    );
    this.draft("AC-001", [{ pricebookEntryId: "P-000101", quantity: 2 }]);
    this.dead(required(this.sagas[2]), this.clock() - 45000);
    this.dlq.push({
      ...required(this.dlq[0]),
      id: "DLQ-090",
      kind: "ERP event",
      eligible: false,
      code: "DESERIALIZATION_FAILED",
      commandId: null,
      detail: "Malformed event. No replayable command.",
    });
    this.inbox.unshift({
      ...required(this.dlq[0]),
      id: "IN-080",
      kind: "Customer update",
      status: "QUARANTINED",
      commandId: null,
      code: "MAPPING_MISSING",
      detail: "Customer mapping was missing at receipt.",
    });
    this.dispute(this.clock() - 460000);
    required(this.products[1]).listPriceMinor += 5000;
    this.reconcile(this.clock() - 270000);
  }
  private iso(ms = this.clock()) {
    return new Date(ms).toISOString();
  }
  private next(prefix: string) {
    return prefix + "-" + ++this.seq;
  }
  private draft(accountId: unknown, raw: unknown) {
    const a = find(this.accounts, accountId);
    const lines = z
      .array(z.object({ pricebookEntryId: text, quantity: integer(1, 100) }))
      .min(1)
      .max(3)
      .parse(raw)
      .map((l) => {
        const p = find(this.products, l.pricebookEntryId);
        check(p.active, "Product inactive");
        return {
          productId: p.id,
          sku: p.sku,
          quantity: l.quantity,
          unitPriceMinor: required(this.sfPrices[this.products.indexOf(p)]),
        };
      });
    check(
      new Set(lines.map((l) => l.productId)).size === lines.length,
      "Choose each product once",
    );
    const d: Deal = {
      id: this.next("OP"),
      accountId: a.id,
      name: a.name,
      stage: "Draft",
      lines,
      status: "Not submitted",
      orderId: null,
      correlationId: null,
      orderStatus: null,
    };
    this.deals.unshift(d);
    return d;
  }
  private log(
    s: Saga,
    kind: string,
    ref: string,
    summary: string,
    status: string,
    at = this.clock(),
  ) {
    required(this.traces.get(s.correlationId)).push({
      kind,
      ref,
      summary,
      status,
      at: this.iso(at),
      correlationId: s.correlationId,
    });
  }
  private win(d: Deal, at = this.clock()) {
    check(d.stage === "Draft");
    d.stage = "Closed Won";
    d.status = "PENDING";
    d.correlationId = this.next("TX");
    const s: Saga = {
      id: this.next("SG"),
      recordId: this.next("SR"),
      businessKey: d.id,
      name: d.name,
      correlationId: d.correlationId,
      orderId: null,
      at: this.iso(at),
      status: "RUNNING",
      business: "Pending",
      detail: "Waiting for ERP dispatch.",
      version: 1,
      steps: [],
    };
    this.sagas.unshift(s);
    this.traces.set(s.correlationId, []);
    const id = this.next("IN");
    this.inbox.unshift({
      id,
      kind: "Order submitted",
      at: s.at,
      correlationId: s.correlationId,
      status: "PROCESSED",
      code: "",
      detail: d.id,
      commandId: null,
      eligible: false,
    });
    this.log(
      s,
      "INBOX",
      id,
      "Order submitted",
      this.paused("sf-ingest") ? "PENDING" : "PROCESSED",
      at,
    );
    if (this.paused("sf-ingest")) {
      this.defer("sf-ingest", s);
      s.detail = "Salesforce intake paused.";
      required(this.inbox[0]).status = "PENDING";
      return;
    }
    this.advance(s, at);
  }
  private advance(s: Saga, at = this.clock()) {
    const sim = this.effects[0]?.simId;
    const input = this.inbox.find(
      (m) => m.correlationId === s.correlationId && m.status === "PENDING",
    );
    if (input) {
      input.status = "PROCESSED";
      this.log(s, "INBOX", input.id, "Processing resumed", "PROCESSED", at);
    }
    if (required(this.flows[0]).state === "PAUSED" || sim === "SIM-01") {
      s.detail =
        sim === "SIM-01"
          ? "ERP returned 503. Waiting for recovery."
          : "Dispatch paused. Resume to continue.";
      this.log(s, "COMMAND_PUBLISHED", s.id, s.detail, "PENDING", at);
      return;
    }
    const d = find(this.deals, s.businessKey);
    const shortage = d.lines.find((l) => {
      const p = find(this.products, l.productId);
      return l.quantity > p.onHand - p.reserved;
    });
    const oid = this.next("SO");
    const record = (
      id: string,
      name: string,
      status = "SUCCEEDED",
      attempt = 1,
      commandId: string | null = this.next("CMD"),
    ) => {
      const row: z.infer<typeof step> = {
        id,
        name,
        status,
        attempt,
        commandId,
        at: this.iso(at),
      };
      s.steps.push(row);
      this.log(s, "SAGA_STEP", id, name, status, at);
    };
    const prior = s.steps.findLast((t) => t.id === "S1");
    record(
      "S1",
      "Ensure customer",
      "SUCCEEDED",
      (prior?.attempt ?? 0) + 1,
      prior?.commandId ?? this.next("CMD"),
    );
    const key = this.next("CMD");
    this.log(s, "COMMAND_PUBLISHED", key, "Create ERP order", "PUBLISHED", at);
    const retry = sim && ["SIM-02", "SIM-03", "SIM-04", "SIM-06"].includes(sim);
    if (retry) {
      record(
        "S2",
        required(experiments.find((e) => e.id === sim)).name,
        "RETRYING",
        1,
        key,
      );
    }
    record("S2", "Create order", "SUCCEEDED", retry ? 2 : 1, key);
    if (sim === "SIM-05")
      this.log(s, "ERP", key, "Slow response simulated", "DELAYED", at);
    if (sim && ["SIM-02", "SIM-03", "SIM-04", "SIM-05", "SIM-06"].includes(sim))
      this.effects = [];
    d.orderId = s.orderId = oid;
    const o: Order = {
      id: oid,
      externalRef: d.id,
      customer: d.name,
      customerId: find(this.accounts, d.accountId).externalRef,
      at: this.iso(at),
      status: shortage ? "CANCELLED" : "CONFIRMED",
      currency: "INR",
      version: 1,
      lines: d.lines,
      totalMinor: d.lines.reduce(
        (t, l) => t + l.quantity * l.unitPriceMinor,
        0,
      ),
      correlationId: s.correlationId,
      reservation: shortage
        ? null
        : { id: this.next("RS"), status: "HELD", lines: d.lines },
    };
    this.orders.unshift(o);
    d.orderStatus = o.status;
    if (shortage) {
      const p = find(this.products, shortage.productId);
      record("S3", "Reserve stock", "FAILED");
      record("C2", "Cancel order");
      record("C0", "Report failure", "SUCCEEDED", 1, null);
      s.business = "Rejected";
      s.status = "COMPENSATED";
      s.detail =
        shortage.sku +
        " · " +
        shortage.quantity +
        " requested, " +
        (p.onHand - p.reserved) +
        " available. ERP cancelled the order. Salesforce shows Failed.";
      d.status = "FAILED";
    } else {
      for (const l of o.lines)
        find(this.products, l.productId).reserved += l.quantity;
      record("S3", "Reserve stock");
      record("S4", "Confirm order");
      record("S5", "Write back", "SUCCEEDED", 1, null);
      s.business = "Confirmed";
      s.status = "COMPLETED";
      s.detail =
        "The ERP confirmed the order and Salesforce received the order number.";
      d.status = "SYNCED";
    }
    if (this.paused("sf-write")) {
      s.steps.pop();
      required(this.traces.get(s.correlationId)).pop();
      s.status = "RUNNING";
      s.detail = "Waiting for Salesforce writer to resume.";
      d.status = "PENDING";
      d.orderId = null;
      d.orderStatus = null;
      this.defer("sf-write", s);
      this.log(s, "SF_WRITE", d.id, "Writer paused", "PENDING", at);
    } else
      this.log(
        s,
        "SF_WRITE",
        d.id,
        "Salesforce updated · " + d.status,
        "SUCCEEDED",
        at,
      );
    s.version++;
  }
  private publish(
    aggregate: string,
    type: string,
    version: number,
    at = this.clock(),
  ) {
    this.events.unshift({
      id: this.next("EV"),
      aggregate,
      type,
      version,
      at: this.iso(at),
      status: "PUBLISHED",
    });
  }
  private fulfil(o: Order, status: unknown, at = this.clock()) {
    check(
      (status === "PICKING" && o.status === "CONFIRMED") ||
        (status === "SHIPPED" && ["PICKING", "CONFIRMED"].includes(o.status)) ||
        (status === "DELIVERED" && o.status === "SHIPPED"),
    );
    if (status === "SHIPPED") {
      check(o.reservation?.status === "HELD");
      for (const l of o.lines) {
        const p = find(this.products, l.productId);
        p.onHand -= l.quantity;
        p.reserved -= l.quantity;
        p.version++;
      }
      o.reservation.status = "CONSUMED";
    }
    o.status = status;
    o.version++;
    o.at = this.iso(at);
    this.publish(o.id, "SalesOrderStatusChanged", o.version, at);
    const d = find(this.deals, o.externalRef);
    const s = required(
      this.sagas.find((row) => row.correlationId === o.correlationId),
    );
    s.business = status[0] + status.slice(1).toLowerCase();
    this.log(
      s,
      "ERP_EVENT",
      required(this.events[0]).id,
      "ERP order " + status,
      "PUBLISHED",
      at,
    );
    if (this.paused("erp-events") || this.paused("sf-write")) {
      this.defer(this.paused("erp-events") ? "erp-events" : "sf-write", s);
      this.log(s, "SF_WRITE", d.id, "Status update paused", "PENDING", at);
    } else {
      d.orderStatus = status;
      this.log(
        s,
        "SF_WRITE",
        d.id,
        "Opportunity status " + status,
        "SUCCEEDED",
        at,
      );
    }
  }
  private dead(s: Saga, at = this.clock()) {
    const m = {
      id: this.next("DLQ"),
      kind: "ERP command",
      at: this.iso(at),
      correlationId: s.correlationId,
      status: "NEW",
      code: "ERP_5XX",
      detail: "Customer address update exhausted its retries.",
      commandId: this.next("CMD"),
      eligible: true,
    };
    this.dlq.unshift(m);
    this.log(s, "DLQ", m.id, m.detail, "NEW", at);
  }
  private dispute(at = this.clock()) {
    check(
      !this.conflicts.some((c) => c.status === "OPEN"),
      "Resolve the existing case first.",
    );
    const c = required(this.customers[0]),
      a = required(this.accounts[0]),
      base = c.shippingAddress.street;
    c.shippingAddress.street = this.seq + " Warehouse Lane";
    a.shippingAddress.street = this.seq + " Market Road";
    a.version++;
    c.version++;
    this.conflicts.unshift({
      id: this.next("CF"),
      customerId: c.id,
      name: c.name,
      at: this.iso(at),
      erpAt: this.iso(at - 1000),
      version: 1,
      policy: "Manual review",
      base,
      salesforce: a.shippingAddress.street,
      erp: c.shippingAddress.street,
      status: "OPEN",
    });
  }
  private reconcile(at = this.clock()) {
    const diffs = this.products.flatMap((p, i) =>
      p.listPriceMinor === this.sfPrices[i]
        ? []
        : [
            {
              id: this.next("DF"),
              productId: p.id,
              name: p.name,
              status: "OPEN",
              owner: "ERP",
              field: "List price (paise)",
              salesforce: String(this.sfPrices[i]),
              erp: String(p.listPriceMinor),
            },
          ],
    );
    this.runs.unshift({
      id: this.next("RC"),
      at: this.iso(at),
      status: "COMPLETED",
      diffs,
      skipped: 0,
    });
  }
  private stop() {
    const active = this.effects.shift();
    if (active?.simId === "SIM-12") {
      required(this.flows[0]).state = "RUNNING";
      required(this.flows[0]).version++;
    }
    if (active?.simId === "SIM-14") {
      this.share = this.originalShare;
      this.governorVersion++;
    }
    this.resume();
  }
  private resume() {
    this.flush();
    if (
      required(this.flows[0]).state === "RUNNING" &&
      !this.effects.some((e) => e.simId === "SIM-01")
    )
      for (const s of this.sagas
        .filter(
          (r) =>
            r.status === "RUNNING" && !r.orderId && !this.paused("sf-ingest"),
        )
        .reverse())
        this.advance(s);
  }
  expire() {
    if (
      this.effects[0] &&
      Date.parse(this.effects[0].expiresAt) <= this.clock()
    ) {
      this.stop();
      return true;
    }
    return false;
  }
  private simulate(simId: string, body: Fields) {
    check(!this.effects.length, "Stop the current experiment first.");
    check(experiments.some((e) => e.id === simId && e.tier === "Live"));
    if (simId === "SIM-07") {
      const p = required(this.products[2]);
      check(
        p.reserved === 0,
        "Seals already reserved. Ship held orders first.",
      );
      p.onHand = 6;
      p.version++;
      return;
    }
    if (simId === "SIM-10") {
      if (!this.conflicts.some((c) => c.status === "OPEN")) this.dispute();
      return;
    }
    if (simId === "SIM-11") {
      const p = required(this.products[1]);
      p.listPriceMinor += 1000;
      p.version++;
      return this.reconcile();
    }
    if (simId === "SIM-13") return this.dead(required(this.sagas[0]));
    if (simId === "SIM-08" || simId === "SIM-09") {
      const e = find(this.events, body.eventId),
        o = find(this.orders, e.aggregate);
      check(
        simId === "SIM-08" || o.version > e.version,
        "Choose an older event.",
      );
      this.log(
        required(this.sagas.find((s) => s.orderId === o.id)),
        "DUPLICATE_BLOCKED",
        e.id,
        "Redelivery ignored · " + o.status,
        "DUPLICATE",
      );
      return;
    }
    const ttl = integer(30, 1800).parse(body.ttlSeconds);
    if (simId === "SIM-12") {
      check(required(this.flows[0]).state === "RUNNING");
      required(this.flows[0]).state = "PAUSED";
      required(this.flows[0]).version++;
    }
    if (simId === "SIM-14") {
      this.originalShare = this.share;
      this.share = 10;
      this.governorVersion++;
    }
    this.effects.push({
      id: this.next("ARM"),
      simId,
      expiresAt: this.iso(this.clock() + ttl * 1000),
      owned: true,
    });
  }
  read(path: string) {
    const [area, key, id] = path.split("/");
    const kind = area + "/" + key;
    const pending = this.sagas.filter(
      (s) => s.status === "RUNNING" && !s.orderId && !this.paused("sf-ingest"),
    ).length;
    switch (kind) {
      case "erp/catalogue":
        return items(this.products);
      case "erp/events":
        return items(this.events.slice(0, 100));
      case "erp/orders":
        return id ? find(this.orders, id) : items(this.orders);
      case "erp/customers":
        return id ? find(this.customers, id) : items(this.customers);
      case "salesforce/accounts":
        return items(this.accounts);
      case "salesforce/opportunities":
        return items(this.deals);
      case "salesforce/products":
        return items(
          this.products.map((p, i) => ({
            ...p,
            listPriceMinor: this.sfPrices[i],
          })),
        );
      case "hub/status":
        return {
          listener: "Connected",
          circuit: this.effects[0]?.simId === "SIM-01" ? "Open" : "Closed",
          governor: this.share <= 10 ? "Limited" : "Normal",
          lastReconciliation: this.runs[0]?.at ?? null,
          flowsPaused: this.flows.filter((f) => f.state === "PAUSED").length,
          backlogs: {
            inboxPending: this.inbox.filter((m) => m.status === "PENDING")
              .length,
            inboxQuarantined: this.inbox.filter(
              (m) => m.status === "QUARANTINED",
            ).length,
            outboxPending: pending,
            erpCommandsVisible: pending,
            erpEventsVisible: 0,
          },
          dlq: { open: this.dlq.filter((m) => m.status === "NEW").length },
          conflicts: {
            open: this.conflicts.filter((c) => c.status === "OPEN").length,
          },
        };
      case "hub/sagas":
        return id ? find(this.sagas, id) : items(this.sagas);
      case "hub/dlq":
        return id ? find(this.dlq, id) : items(this.dlq);
      case "hub/inbox-events":
        return items(this.inbox);
      case "hub/conflicts":
        return id ? find(this.conflicts, id) : items(this.conflicts);
      case "hub/reconciliation-runs":
        return id ? find(this.runs, id) : items(this.runs);
      case "hub/flows":
        return items(this.flows);
      case "hub/governor":
        return {
          state: this.share <= 10 ? "Constrained" : "Normal",
          sharePercent: this.share,
          version: this.governorVersion,
          lanes: ["LIVE", "REPAIR", "BACKFILL"].map((name, i) => ({
            name,
            tokens: 2 * this.share,
            floor: [0, 15, 25][i],
            state: this.share <= 10 && i === 2 ? "Waiting" : "Ready",
          })),
        };
      case "hub/sync-records":
      case "hub/traces": {
        const s = this.sagas.find((r) =>
          key === "traces" ? r.correlationId === id : r.recordId === id,
        );
        check(s, "History unavailable");
        return {
          entries: this.traces
            .get(s.correlationId)
            ?.slice()
            .sort((a, b) => a.at.localeCompare(b.at)),
          truncated: false,
        };
      }
      case "sim/catalogue":
        return items(
          experiments.map((e) => ({ ...e, available: e.tier === "Live" })),
        );
      case "sim/active":
        return items(this.effects);
      default:
        throw new Error("Unavailable fixture route");
    }
  }
  write(path: string, method: string, body: Fields, preview = false) {
    const [area, key, id = "", op] = path.split("/"),
      kind = area + "/" + key;
    const done = (message: string, id?: string) => ({ message, id });
    check(
      method ===
        (kind === "sim/controls" && method === "DELETE"
          ? "DELETE"
          : (methods[kind] ?? "POST")),
    );
    const version = (v: number) => check(body.expectedVersion === v);
    const dry = [
      "replay",
      "discard",
      "resolution",
      "repair",
      "resync",
      "retry",
      "skip",
      "compensation",
    ].includes(op ?? "");
    check(!preview || dry);
    if (area === "hub") {
      check(
        z.string().trim().min(10).max(500).safeParse(body.reason).success,
        "Give a reason of 10–500 characters.",
      );
      if (preview) {
        if (["sagas", "conflicts"].includes(key ?? ""))
          version(
            key === "sagas"
              ? find(this.sagas, id).version
              : find(this.conflicts, id).version,
          );
        if (op === "replay") {
          const m = find(this.dlq, id);
          check(
            m.eligible &&
              m.status === "NEW" &&
              m.commandId &&
              m.kind === "ERP command",
          );
        }
        return {
          message:
            "Review " +
            op +
            " for " +
            id +
            ". " +
            (op === "replay"
              ? "Reuse the original command ID."
              : "Recheck the selected record on confirmation."),
          risk: "This may affect linked records.",
        };
      }
    }
    switch (kind) {
      case "salesforce/opportunities":
        if (!id) {
          const d = this.draft(body.accountId, body.lines);
          return done("Draft created", d.id);
        } else {
          check(op === "closed-won");
          this.win(find(this.deals, id));
          return done("Closed Won · inspect the transaction", id);
        }
      case "erp/orders":
        check(op === "fulfilment");
        this.fulfil(find(this.orders, id), body.status);
        return done("Fulfilment updated · check order and stock");
      case "erp/customers":
      case "salesforce/accounts": {
        const a =
            area === "erp" ? find(this.customers, id) : find(this.accounts, id),
          other =
            area === "erp"
              ? find(this.accounts, a.externalRef)
              : find(this.customers, a.externalRef);
        check(
          !this.conflicts.some(
            (c) =>
              c.customerId === (area === "erp" ? id : a.externalRef) &&
              c.status === "OPEN",
          ),
          "Resolve the open address conflict first.",
        );
        const next = address.parse(body);
        check(
          Object.values(next).every((v) => v.trim().length > 0) &&
            /^[A-Z]{2}$/.test(next.countryCode) &&
            /^[A-Z]{2,3}$/.test(next.stateCode),
          "Enter complete address codes.",
        );
        a.shippingAddress = next;
        other.shippingAddress = { ...next };
        a.version++;
        other.version++;
        if (area === "erp")
          this.publish(a.id, "CustomerAddressChanged", a.version);
        break;
      }
      case "erp/products":
      case "erp/prices":
      case "erp/stock": {
        const p = find(this.products, id.split(":")[0]);
        if (key === "stock") {
          p.onHand = integer(p.reserved).parse(body.onHand);
          p.version++;
          return done("Inventory updated · no sync event");
        }
        if (key === "prices") {
          p.listPriceMinor = integer().parse(body.listPriceMinor);
          this.sfPrices[this.products.indexOf(p)] = p.listPriceMinor;
        } else {
          const edit = z
            .object({ name: text, active: z.boolean() })
            .parse(body);
          Object.assign(p, edit);
        }
        this.publish(
          p.id,
          key === "prices" ? "PriceChanged" : "ProductChanged",
          ++p.version,
        );
        break;
      }
      case "hub/sagas": {
        const s = find(this.sagas, id);
        version(s.version);
        check(
          s.status === "NEEDS_ATTENTION" &&
            !s.orderId &&
            !s.steps.some((t) => t.id === "S4" && t.status === "SUCCEEDED"),
        );
        check(op === "retry" || op === "compensation");
        check(
          !this.effects.length &&
            !this.paused("erp-dispatch") &&
            !this.paused("sf-write"),
          "Resume processing and stop experiments before recovery.",
        );
        this.log(s, "AUDIT", id, op + " · " + body.reason, "ACCEPTED");
        if (op === "retry") {
          this.advance(s);
          return done("Retried with the original command ID");
        }
        s.status = "COMPENSATED";
        s.business = "Cancelled";
        s.version++;
        s.detail =
          "Cancelled before order creation. No stock was held. Salesforce shows Failed.";
        s.steps.push({
          id: "C0",
          name: "Report failure",
          status: "SUCCEEDED",
          attempt: 1,
          commandId: null,
          at: this.iso(),
        });
        find(this.deals, s.businessKey).status = "FAILED";
        this.log(
          s,
          "SAGA_STEP",
          "C0",
          "Reported cancellation before pivot",
          "SUCCEEDED",
        );
        return done("Compensation complete");
      }
      case "hub/dlq":
      case "hub/inbox-events": {
        const dlq = key === "dlq",
          m = find(dlq ? this.dlq : this.inbox, id);
        check(
          dlq
            ? m.status === "NEW" &&
                (op === "discard" ||
                  (op === "replay" &&
                    m.eligible &&
                    m.kind === "ERP command" &&
                    m.commandId))
            : m.status === "QUARANTINED" &&
                ["retry", "skip"].includes(op ?? ""),
        );
        m.status =
          op === "discard"
            ? "DISCARDED"
            : op === "replay"
              ? "REPLAYED"
              : op === "retry"
                ? "PROCESSED"
                : "SKIPPED";
        this.log(
          required(this.sagas.find((r) => r.correlationId === m.correlationId)),
          "AUDIT",
          m.commandId ?? id,
          op + " · " + body.reason,
          m.status,
        );
        return done(m.status + " · inspect downstream evidence separately");
      }
      case "hub/conflicts": {
        const c = find(this.conflicts, id);
        version(c.version);
        check(c.status === "OPEN" && op === "resolution");
        const street =
          body.choice === "ERP"
            ? c.erp
            : body.choice === "SALESFORCE"
              ? c.salesforce
              : text.parse(body.street);
        const erp = find(this.customers, c.customerId),
          sf = find(this.accounts, erp.externalRef);
        for (const a of [erp, sf]) {
          a.shippingAddress.street = street;
          a.version++;
        }
        c.status = "RESOLVED";
        c.version++;
        return done("Resolved · " + street);
      }
      case "hub/reconciliation-runs":
        this.reconcile();
        return done("Comparison finished", required(this.runs[0]).id);
      case "hub/reconciliation-diffs": {
        const d = find(
          this.runs.flatMap((r) => r.diffs),
          id,
        );
        check(d.status === "OPEN" && (op === "repair" || op === "dismissal"));
        const p = find(this.products, d.productId);
        if (op === "repair") {
          check(p.listPriceMinor === Number(d.erp));
          this.sfPrices[this.products.indexOf(p)] = p.listPriceMinor;
        }
        d.status = op === "repair" ? "REPAIRED" : "DISMISSED";
        break;
      }
      case "hub/flows": {
        const f = find(this.flows, id);
        version(f.version);
        check(!this.effects.length);
        f.state = z.enum(["RUNNING", "PAUSED"]).parse(body.state);
        f.reason = String(body.reason);
        f.actor = "Local operator";
        f.version++;
        this.resume();
        break;
      }
      case "hub/governor":
        version(this.governorVersion);
        check(!this.effects.length);
        this.share = integer(5, 50).parse(body.sharePercent);
        this.governorVersion++;
        break;
      case "hub/sync-records": {
        const s = this.sagas.find((r) => r.recordId === id);
        check(s && op === "resync");
        this.log(
          s,
          "AUDIT",
          id,
          "Local operator requested resync · " + body.reason,
          "ACCEPTED",
        );
        this.log(s, "RESYNC", id, "Opportunity re-read", "COMPLETED");
        return done("Resync complete · see record history");
      }
      case "sim/controls":
        if (method === "DELETE") {
          find(this.effects, id);
          this.stop();
        } else this.simulate(id, body);
        break;
      default:
        throw new Error("Action unavailable");
    }
    return done("Updated in the local workspace");
  }
}
