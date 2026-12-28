import { required } from "./required.ts";
import { Store } from "./store.ts";
import { scenarios } from "../shared/scenarios.ts";
import type { Fields } from "../shared/models.ts";
export class Run {
  private data = new Store();
  readonly id = crypto.randomUUID();
  observations: string[] = [];
  private eventId = "";
  constructor(readonly scenario: string) {}
  get definition() {
    return required(scenarios.find((s) => s.id === this.scenario));
  }
  state() {
    return {
      id: this.id,
      observations: this.observations,
      finished: this.observations.length === this.definition.steps.length,
    };
  }
  advance(index: unknown) {
    if (index !== this.observations.length || this.state().finished)
      throw Error("Checkpoint changed");
    const db = this.data;
    const post = (path: string, fields: Fields = {}, method = "POST") =>
      db.write(path, method, {
        ...fields,
        reason: "Guided fixture checkpoint",
      });
    const simulate = (id: string) =>
      post("sim/controls/SIM-" + id, {
        ttlSeconds: 300,
        eventId: this.eventId,
      });
    const stop = () =>
      post("sim/controls/" + required(db.effects[0]).id, {}, "DELETE");
    const win = () =>
      post(
        "salesforce/opportunities/" + required(db.deals[0]).id + "/closed-won",
      );
    const ship = (status: string) =>
      post("erp/orders/" + required(db.orders[0]).id + "/fulfilment", {
        status,
      });
    const verify = (ok: boolean, result: string) => {
      if (!ok)
        throw Error("Checkpoint inconclusive. Inspect the fixture state.");
      this.observations.push(result);
    };
    const d = required(db.deals[0]),
      c = required(db.conflicts[0]),
      m = required(db.dlq[0]),
      o = required(db.orders[0]);
    const complete = () =>
      verify(
        db.sagas[0]?.status === "COMPLETED" &&
          d.status === "SYNCED" &&
          db.orders[0]?.reservation?.status === "HELD",
        d.orderId + " · confirmed, inventory held and Salesforce synced.",
      );
    switch (this.scenario + "-" + index) {
      case "SCN-01-0":
      case "SCN-03-0": {
        const shortage = this.scenario === "SCN-03";
        post("salesforce/opportunities", {
          accountId: "AC-001",
          lines: [
            {
              pricebookEntryId: shortage ? "P-000103" : "P-000101",
              quantity: shortage ? 10 : 2,
            },
          ],
        });
        const draft = required(db.deals[0]);
        verify(
          draft.stage === "Draft" && !draft.orderId && !draft.correlationId,
          draft.id + " · draft only. No submission yet.",
        );
        break;
      }
      case "SCN-01-1":
      case "SCN-02-0":
        win();
        complete();
        break;
      case "SCN-02-1":
        ship("SHIPPED");
        verify(
          o.reservation?.status === "CONSUMED" && d.orderStatus === "SHIPPED",
          o.id + " · hold consumed and Opportunity updated.",
        );
        break;
      case "SCN-03-1":
        win();
        verify(
          d.status === "FAILED" &&
            d.orderStatus === "CANCELLED" &&
            db.sagas[0]?.status === "COMPENSATED",
          required(db.sagas[0]).detail,
        );
        break;
      case "SCN-04-0":
      case "SCN-04-1": {
        const street = index ? "4 Canal Lane" : "8 Canal Lane",
          customer = required(db.customers[1]),
          account = required(db.accounts[1]);
        post(
          (index
            ? "erp/customers/" + customer.id
            : "salesforce/accounts/" + account.id) + "/shipping-address",
          { ...customer.shippingAddress, street },
          "PATCH",
        );
        verify(
          customer.shippingAddress.street === street &&
            account.shippingAddress.street === street,
          "Both addresses match · " + street,
        );
        break;
      }
      case "SCN-05-0":
        simulate("12");
        verify(db.flows[0]?.state === "PAUSED", "ERP dispatch paused.");
        break;
      case "SCN-09-0":
        simulate("01");
        verify(
          db.effects[0]?.simId === "SIM-01",
          "ERP fixture will return 503.",
        );
        break;
      case "SCN-05-1":
      case "SCN-09-1":
        win();
        verify(
          d.status === "PENDING" && !d.orderId,
          required(db.sagas[0]).detail,
        );
        break;
      case "SCN-05-2":
      case "SCN-09-2":
        stop();
        complete();
        break;
      case "SCN-06-0":
        verify(
          m.status === "NEW" && m.eligible,
          m.id + " · " + m.code + " · " + m.commandId,
        );
        break;
      case "SCN-06-1": {
        const original = m.commandId;
        post("hub/dlq/" + m.id + "/replay");
        verify(
          m.status === "REPLAYED" && original === m.commandId,
          "Replayed " + original + ". Downstream outcome unverified.",
        );
        break;
      }
      case "SCN-07-0":
        verify(
          c.status === "OPEN" && c.erp !== c.salesforce,
          c.salesforce + " versus " + c.erp,
        );
        break;
      case "SCN-07-1":
        post("hub/conflicts/" + c.id + "/resolution", {
          choice: "SALESFORCE",
          expectedVersion: c.version,
        });
        verify(
          required(db.customers[0]).shippingAddress.street === c.salesforce,
          "Both records use " + c.salesforce,
        );
        break;
      case "SCN-08-0": {
        const diff = required(required(db.runs[0]).diffs[0]);
        verify(
          diff.erp !== diff.salesforce,
          diff.name + " · " + diff.salesforce + " → " + diff.erp + " paise",
        );
        break;
      }
      case "SCN-08-1":
        post(
          "hub/reconciliation-diffs/" +
            required(required(db.runs[0]).diffs[0]).id +
            "/repair",
        );
        post("hub/reconciliation-runs");
        verify(
          !required(db.runs[0]).diffs.length,
          "No price differences on the next comparison.",
        );
        break;
      case "SCN-10-0":
        simulate("06");
        verify(
          db.effects[0]?.simId === "SIM-06",
          "The next creation loses its response.",
        );
        break;
      case "SCN-10-1": {
        win();
        const logs = required(db.sagas[0]).steps.filter((t) => t.id === "S2");
        verify(
          logs.length === 2 &&
            required(logs[0]).commandId === required(logs[1]).commandId &&
            db.orders.filter((r) => r.externalRef === d.id).length === 1,
          "Two fixture attempts · " +
            required(logs[0]).commandId +
            " · one order " +
            d.orderId,
        );
        break;
      }
      case "SCN-11-0":
        ship("SHIPPED");
        this.eventId = required(db.events[0]).id;
        simulate("08");
        verify(
          o.status === "SHIPPED",
          this.eventId + " redelivered. Order remains shipped.",
        );
        break;
      case "SCN-11-1":
        ship("DELIVERED");
        simulate("09");
        verify(
          o.status === "DELIVERED",
          "Older event deduplicated. Order remains delivered.",
        );
        break;
      case "SCN-12-0":
        simulate("14");
        verify(db.share === 10, "10% share · backfill waits.");
        break;
      case "SCN-12-1":
        stop();
        verify(db.share === 30, "Original 30% share restored.");
        break;
      default:
        throw Error("Scenario unavailable");
    }
    return this.state();
  }
}
