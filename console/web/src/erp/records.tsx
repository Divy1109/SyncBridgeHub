import { useState } from "react";
import {
  type Customer,
  type Order,
  type Product,
  list,
  event,
} from "../../../shared/models";
import {
  Action,
  Badge,
  Copy,
  Data,
  Link,
  money,
  Panel,
  Time,
  words,
} from "../app/ui";
import { useRead } from "../live/client";
export function Address({
  row,
  sales = false,
}: {
  row: Omit<Customer, "version">;
  sales?: boolean;
}) {
  const [a, set] = useState(row.shippingAddress);
  return (
    <Action
      label="Edit address"
      intent={{
        method: "PATCH",
        path:
          (sales ? "salesforce/accounts/" : "erp/customers/") +
          row.id +
          "/shipping-address",
        body: a,
      }}
      info={
        <div className="note">
          {Object.values(row.shippingAddress).join(", ")} →{" "}
          {Object.values(a).join(", ")}
        </div>
      }
    >
      {Object.entries(a).map(([k, v]) => (
        <label key={k}>
          {words(k.replace(/([A-Z])/g, " $1"))}
          <input
            required
            pattern={
              k === "countryCode"
                ? "[A-Z]{2}"
                : k === "stateCode"
                  ? "[A-Z]{2,3}"
                  : undefined
            }
            value={v}
            onChange={(e) => set({ ...a, [k]: e.target.value })}
          />
        </label>
      ))}
    </Action>
  );
}
export function Fulfilment({ order: o }: { order: Order }) {
  const states =
    o.status === "CONFIRMED"
      ? ["PICKING", "SHIPPED"]
      : o.status === "PICKING"
        ? ["SHIPPED"]
        : o.status === "SHIPPED"
          ? ["DELIVERED"]
          : [];
  return (
    <div className="row">
      {states.map((status) => (
        <Action
          key={status}
          label={
            status === "SHIPPED"
              ? "Ship"
              : status === "PICKING"
                ? "Start picking"
                : "Deliver"
          }
          primary={status !== "PICKING"}
          blocked={
            status === "SHIPPED" && o.reservation?.status !== "HELD"
              ? "Requires held stock"
              : undefined
          }
          intent={{
            path: "erp/orders/" + o.id + "/fulfilment",
            body: { status },
          }}
          info={
            <>
              <strong>
                {o.id} · {o.customer}
              </strong>
              <p>
                {words(o.status)} → {words(status)}
              </p>
              {o.lines.map((l) => (
                <p key={l.sku}>
                  {l.sku} × {l.quantity} · held{" "}
                  {o.reservation?.lines.find((h) => h.productId === l.productId)
                    ?.quantity ?? "unknown"}
                </p>
              ))}
              {status === "SHIPPED" && (
                <div className="warn">
                  Shipping consumes the stock reservation. Delivery is a
                  separate action.
                </div>
              )}
            </>
          }
        />
      ))}
    </div>
  );
}
export function OrderDetail({
  o,
  products,
}: {
  o: Order;
  products: Product[];
}) {
  const q = useRead("erp/events?limit=100", list(event));
  return (
    <Panel title={"Sales order · " + o.id} action={<Badge value={o.status} />}>
      <div className="pad stack">
        <div className="between">
          <Link to={"erp/customers/" + o.customerId}>{o.customer}</Link>
          <Copy value={o.externalRef} />
        </div>
        {o.lines.map((l) => (
          <div className="between" key={l.sku}>
            <Link to={"erp/inventory/" + l.productId}>{l.sku}</Link>
            <span>
              {l.quantity} × {money(l.unitPriceMinor)}
            </span>
          </div>
        ))}
        <div className="between">
          <b>Order total</b>
          <strong>{money(o.totalMinor)}</strong>
        </div>
        <hr />
        <div className="between" id="reservation">
          <b>Reservation {o.reservation?.id}</b>
          {o.reservation ? (
            <Badge value={o.reservation.status} />
          ) : (
            <span>No hold</span>
          )}
        </div>
        {o.reservation?.lines.map((l) => {
          const p = products.find((x) => x.id === l.productId);
          return (
            <p key={l.productId}>
              {p?.sku} · {l.quantity} units ·{" "}
              {p ? p.onHand - p.reserved : "unknown"} available now
            </p>
          );
        })}
        <Fulfilment order={o} />
        {o.correlationId && (
          <Link external to={"hub/transactions/" + o.correlationId}>
            View related transaction ↗
          </Link>
        )}
        <hr />
        <h4>Outbound events</h4>
        <Data q={q}>
          {(data) => {
            const found = data.items.filter((e) => e.aggregate === o.id);
            return found.length ? (
              found.map((e) => (
                <div className="between" key={e.id}>
                  <Time at={e.at} />
                  <Link to={"erp/events/" + e.id}>
                    {e.id} · v{e.version}
                  </Link>
                  <Badge value={e.status} />
                </div>
              ))
            ) : (
              <p>No related events in this window.</p>
            );
          }}
        </Data>
      </div>
    </Panel>
  );
}
export function EditProduct({ p, page }: { p: Product; page: string }) {
  const price = page === "prices",
    stock = page === "inventory";
  const [name, set] = useState(p.name),
    [active, toggle] = useState(p.active),
    [value, change] = useState(stock ? p.onHand : p.listPriceMinor);
  return (
    <Panel
      title={p.name}
      action={<Badge value={p.active ? "Active" : "Inactive"} />}
    >
      <div className="pad stack">
        <Copy value={p.sku} />
        <p>
          {p.onHand} on hand − {p.reserved} reserved ={" "}
          <b>{p.onHand - p.reserved} available</b>
        </p>
        <strong>{money(p.listPriceMinor)} per unit</strong>
        <Action
          primary
          label={stock ? "Adjust stock" : price ? "Edit price" : "Edit product"}
          intent={{
            method: stock || price ? "PUT" : "PATCH",
            path:
              "erp/" +
              (stock ? "stock" : page) +
              "/" +
              p.id +
              (price ? ":INR" : ""),
            body: stock
              ? { onHand: value }
              : price
                ? { listPriceMinor: value }
                : { name, active },
          }}
          info={
            <div className="note">
              {stock
                ? p.onHand +
                  " → " +
                  value +
                  " on hand · " +
                  (value - p.reserved) +
                  " available. No sync event will be emitted."
                : price
                  ? money(p.listPriceMinor) + " → " + money(value)
                  : p.name +
                    " (" +
                    (p.active ? "active" : "inactive") +
                    ") → " +
                    name +
                    " (" +
                    (active ? "active" : "inactive") +
                    ")"}
            </div>
          }
        >
          {price || stock ? (
            <label>
              {stock ? "On hand" : "List price in paise (INR)"}
              <input
                required
                type="number"
                min={stock ? p.reserved : 0}
                max={100000000}
                value={Number.isNaN(value) ? "" : value}
                onChange={(e) => change(e.target.valueAsNumber)}
              />
            </label>
          ) : (
            <>
              <label>
                Name
                <input
                  required
                  maxLength={255}
                  value={name}
                  onChange={(e) => set(e.target.value)}
                />
              </label>
              <label>
                <input
                  type="checkbox"
                  checked={active}
                  onChange={(e) => toggle(e.target.checked)}
                />{" "}
                Active
              </label>
            </>
          )}
        </Action>
        <div className="row">
          {["inventory", "products", "prices"]
            .filter((k) => page !== k)
            .map((k) => (
              <Link key={k} to={"erp/" + k + "/" + p.id}>
                {words(k)} →
              </Link>
            ))}
        </div>
      </div>
    </Panel>
  );
}
