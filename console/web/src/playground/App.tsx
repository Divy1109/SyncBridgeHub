import { useState } from "react";
import {
  account,
  priceEntry,
  deal,
  list,
  order,
  product,
  saga,
  type Product,
  type Customer,
  type Deal,
} from "../../../shared/models";
import {
  Action,
  Badge,
  Data,
  Link,
  money,
  Panel,
  go,
  useRoute,
  words,
} from "../app/ui";
import { useRead, useSession } from "../live/client";
import { Address, Fulfilment } from "../erp/records";
import { Outcome, Path, Steps, Trace } from "../timeline/Trace";
function Draft({
  products,
  account,
}: {
  products: Omit<Product, "onHand" | "reserved" | "version">[];
  account: Omit<Customer, "version">;
}) {
  const [counts, set] = useState<Record<string, number>>({});
  const lines = products
    .filter((p) => p.active && counts[p.id])
    .map((p) => ({ pricebookEntryId: p.id, quantity: counts[p.id] ?? 0 }));
  return (
    <Action
      label="Create order"
      intent={{
        path: "salesforce/opportunities",
        body: { accountId: account.id, lines },
      }}
      after={(id) => go("playground/" + id)}
      info={
        <p>
          Creates a draft for {account.name}. Choose at least one product before
          confirming.
        </p>
      }
    >
      {products
        .filter((p) => p.active)
        .map((p, i) => (
          <label key={p.id}>
            {p.name} · {money(p.listPriceMinor)}
            <input
              aria-label={p.sku}
              type="number"
              required={i === 0 && !lines.length}
              min={1}
              max={100}
              placeholder="Quantity"
              value={counts[p.id] || ""}
              onChange={(e) =>
                set({ ...counts, [p.id]: Number(e.target.value) })
              }
            />
          </label>
        ))}
    </Action>
  );
}
function Focus({
  a,
  d,
  audience,
}: {
  a: Omit<Customer, "version">;
  d?: Deal;
  audience: string;
}) {
  const [sales, showSales] = useState(true),
    [erp, showERP] = useState(true);

  const session = useSession(),
    live = !session.fixtures,
    isolated = live && !session.capabilities.includes("salesforce");
  const sq = useRead(
      d?.correlationId && !isolated
        ? "hub/sagas" + (live ? "?businessKey=" + d.id : "")
        : "",
      list(saga),
    ),
    oq = useRead(
      d?.orderId && !isolated ? "erp/orders/" + d.orderId : "",
      order,
    ),
    pq = useRead("erp/catalogue", list(product)),
    products = useRead("salesforce/products", list(priceEntry));
  const s = sq.data?.items.find(
    (r) => r.correlationId === d?.correlationId && r.businessKey === d?.id,
  );
  return (
    <div className="stack playbody">
      {isolated && (
        <div className="note">
          Salesforce is read-only while the AWS demo is running. Local Hub and
          ERP records are separate. Faults exercise local product reads.
        </div>
      )}
      <div
        className={
          "triple " + (!sales ? "hide-sales " : "") + (!erp ? "hide-erp" : "")
        }
      >
        <div className="expand">
          <button onClick={() => showSales(!sales)}>
            {sales ? "Hide" : "Show"} Salesforce
          </button>
          <button onClick={() => showERP(!erp)}>
            {erp ? "Hide" : "Show"} ERP
          </button>
        </div>
        {sales && (
          <>
            <Panel
              title={
                live ? "Salesforce · Developer Edition" : "Salesforce · fixture"
              }
              icon="cloud"
              style="sky"
            >
              <div className="pad stack">
                <strong>{a.name}</strong>
                <small>
                  {a.shippingAddress.street}, {a.shippingAddress.city}
                </small>
                {d && (
                  <>
                    {live && <strong>{d.name}</strong>}
                    <div className="between">
                      {d.id}
                      <Badge value={d.stage} />
                    </div>
                    {d.lines.map((l) => (
                      <div key={l.sku} className="between">
                        {l.sku} × {l.quantity}
                        <b>{money(l.quantity * l.unitPriceMinor)}</b>
                      </div>
                    ))}
                    <div className="between">
                      Sync <Badge value={d.status} />
                    </div>
                    {isolated && d.orderId && (
                      <p>Order in Salesforce · {d.orderId}</p>
                    )}
                    {d.orderStatus && (
                      <p>ERP status · {words(d.orderStatus)}</p>
                    )}
                  </>
                )}
                {isolated ? (
                  <details>
                    <summary>Salesforce price book</summary>
                    <Data q={products}>
                      {(r) =>
                        r.items.map((p) => (
                          <div className="between" key={p.id}>
                            <span>{p.sku}</span>
                            <b>{money(p.listPriceMinor)}</b>
                          </div>
                        ))
                      }
                    </Data>
                  </details>
                ) : (
                  <div className="row">
                    {(d?.stage === "Draft" || d?.stage === "Prospecting") && (
                      <Action
                        primary
                        label="Closed Won"
                        intent={{
                          path:
                            "salesforce/opportunities/" + d.id + "/closed-won",
                        }}
                        info={"Submit " + d.id + " for ERP processing."}
                      />
                    )}
                    <Data q={products}>
                      {(r) => <Draft products={r.items} account={a} />}
                    </Data>
                    <Address key={a.id} row={a} sales />
                  </div>
                )}
              </div>
            </Panel>
          </>
        )}
        <Panel
          title="SyncBridge Hub"
          icon="hub"
          action={
            s && (
              <Link external to={"hub/transactions/" + s.correlationId}>
                Inspect ↗
              </Link>
            )
          }
        >
          {isolated ? (
            <p className="pad">
              Local listener off. <Link to="hub">Inspect Hub status</Link>
            </p>
          ) : !d?.correlationId ? (
            <p className="pad">
              Not synced yet. Win the draft to start an order saga.
            </p>
          ) : (
            <Data q={sq}>
              {() =>
                s ? (
                  <>
                    <Outcome s={s} />
                    {audience === "Guided" && (
                      <div className="note">
                        {s.status === "COMPENSATED"
                          ? "Why was the order cancelled? Stock could not be held before confirmation. The Hub undid the earlier work."
                          : "Select a step to see its evidence. Confirmation is the pivot. After that, delivery continues forward."}
                      </div>
                    )}
                    <Steps s={s} />
                    {audience !== "Business" && (
                      <Path
                        nodes={[
                          [
                            "Order",
                            s.businessKey,
                            "hub/transactions/" + s.correlationId,
                            "cloud",
                          ],
                          ["Saga", s.id, "hub/sagas/" + s.id, "hub"],
                          [
                            "ERP",
                            s.orderId ?? "Unknown",
                            "hub/transactions/" + s.correlationId,
                            "erp",
                          ],
                        ]}
                      />
                    )}
                  </>
                ) : (
                  <p className="pad">No linked transaction yet.</p>
                )
              }
            </Data>
          )}
        </Panel>
        {erp && (
          <Panel
            title="Mock ERP"
            icon="erp"
            style="erp"
            action={
              !isolated &&
              d?.orderId && (
                <Link external to={"erp/orders/" + d.orderId}>
                  Open ↗
                </Link>
              )
            }
          >
            <div className="pad stack">
              {isolated ? (
                <Link to="erp/orders">Open local orders →</Link>
              ) : !d?.orderId ? (
                <p>No linked order yet.</p>
              ) : (
                <Data q={oq}>
                  {(o) => (
                    <>
                      <div className="between">
                        <strong>{o.id}</strong>
                        <Badge value={o.status} />
                      </div>
                      <div className="between">
                        Reservation{" "}
                        {o.reservation ? (
                          <Badge value={o.reservation.status} />
                        ) : (
                          "None"
                        )}
                      </div>
                      <Fulfilment order={o} />
                    </>
                  )}
                </Data>
              )}
              <hr />
              <h4>Available stock</h4>
              <Data q={pq}>
                {(r) =>
                  r.items.map((p) => (
                    <div key={p.id} className="between">
                      <Link external to={"erp/inventory/" + p.id}>
                        {p.sku} ↗
                      </Link>
                      <b>{p.onHand - p.reserved}</b>
                    </div>
                  ))
                }
              </Data>
            </div>
          </Panel>
        )}
      </div>
      <div className="between panel pad">
        <b>Failure simulator</b>
        <div className="row">
          {(live
            ? ["01", "02", "03", "05", "04"]
            : ["01", "06", "07", "10"]
          ).map((n, i) => (
            <Link key={n} style="button" to={"hub/experiments/SIM-" + n}>
              {
                [
                  "ERP outage",
                  live ? "Server error" : "Lost response",
                  live ? "Throttling" : "Out of stock",
                  live ? "Slow ERP" : "Address conflict",
                  "Timeout",
                ][i]
              }
            </Link>
          ))}
          <Link to="hub/experiments">All controls →</Link>
        </div>
      </div>
      {s && <Trace s={s} />}
    </div>
  );
}
export default function Playground() {
  const [audience, choose] = useState("Developer");
  const aq = useRead("salesforce/accounts", list(account)),
    dq = useRead(
      aq.data?.items.length ? "salesforce/opportunities" : "",
      list(deal),
    ),
    { page } = useRoute();
  return (
    <Data q={aq}>
      {(accounts) =>
        !accounts.items.length ? (
          <Panel title="Salesforce · Developer Edition">
            <div className="pad stack">
              <p>
                No approved Northwind accounts are visible to this presenter.
              </p>
              <Link to="hub/experiments">Local ERP failure simulator →</Link>
              <Link to="erp/inventory">View local stock →</Link>
            </div>
          </Panel>
        ) : (
          <Data q={dq}>
            {(deals) => {
              const d = page
                ? deals.items.find((d) => d.id === page)
                : (deals.items.find(
                    (d) => d.orderId && d.status === "SYNCED",
                  ) ?? deals.items[0]);
              const a =
                !page && !d
                  ? accounts.items[0]
                  : accounts.items.find((a) => a.id === (d?.accountId ?? page));
              if (!a)
                return (
                  <Link to="playground">Return to a linked opportunity</Link>
                );
              return (
                <div className="stack play">
                  <div className="row">
                    <select
                      aria-label="Account"
                      value={a.id}
                      onChange={(e) => go("playground/" + e.target.value)}
                    >
                      {accounts.items.map((row) => (
                        <option key={row.id} value={row.id}>
                          {row.name}
                        </option>
                      ))}
                    </select>
                    <select
                      aria-label="Opportunity"
                      value={d?.id ?? ""}
                      onChange={(e) => go("playground/" + e.target.value)}
                    >
                      <option value="" disabled>
                        Select opportunity
                      </option>
                      {deals.items
                        .filter((r) => r.accountId === a.id)
                        .map((r) => (
                          <option key={r.id} value={r.id}>
                            {r.id} · {r.stage} · {r.orderId ?? "No order"}
                          </option>
                        ))}
                    </select>
                    <select
                      aria-label="Audience"
                      value={audience}
                      onChange={(e) => choose(e.target.value)}
                    >
                      <option>Business</option>
                      <option>Developer</option>
                      <option>Guided</option>
                    </select>
                    <Link to="scenarios">Guided scenarios →</Link>
                  </div>
                  <Focus a={a} d={d} audience={audience} />
                </div>
              );
            }}
          </Data>
        )
      }
    </Data>
  );
}
