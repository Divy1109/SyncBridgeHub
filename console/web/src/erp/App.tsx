import {
  customer,
  event,
  list,
  order,
  product,
  type Order,
} from "../../../shared/models";
import {
  Badge,
  Copy,
  Data,
  Link,
  Panel,
  Table,
  Time,
  useRoute,
  Worklist,
  matches,
  money,
  words,
} from "../app/ui";
import { useRead } from "../live/client";
import { Address, EditProduct, OrderDetail } from "./records";
const available = (p: { onHand: number; reserved: number }) =>
  p.onHand - p.reserved;
export default function ERP() {
  const { page, id, search, query } = useRoute();
  const home = !page || page === "today",
    orders = ["orders", "reservations"].includes(page),
    catalogue = ["inventory", "prices", "products"].includes(page);
  const oq = useRead(
    home || orders || page === "customers" || (page === "events" && !!id)
      ? "erp/orders"
      : "",
    list(order),
  );
  const pq = useRead(
    home || catalogue || orders ? "erp/catalogue" : "",
    list(product),
  );
  const eq = useRead(
    home || page === "events" ? "erp/events?limit=100" : "",
    list(event),
  );
  const cq = useRead(
    page === "customers" ? "erp/customers" : "",
    list(customer),
  );
  const detail = useRead(id && orders ? "erp/orders/" + id : "", order);
  const ref = (o: Order) => (
    <Link
      style="mono"
      to={
        (page === "reservations" ? "erp/reservations/" : "erp/orders/") + o.id
      }
    >
      {o.id}
    </Link>
  );
  const cells = (o: Order) => [
    ref(o),
    o.customer,
    <Badge value={o.status} />,
    o.reservation ? words(o.reservation.status) : "No hold",
    money(o.totalMinor),
  ];
  const heads = ["Order", "Customer", "Status", "Reservation", "Total"];
  if (home)
    return (
      <div className="stack">
        <Data q={oq}>
          {({ items }) => (
            <div className="metrics">
              {["CONFIRMED", "PICKING", "SHIPPED", "DELIVERED"].map(
                (status, i) => (
                  <Link key={status} to={"erp/orders?status=" + status}>
                    <span>
                      {
                        ["Ready to pick", "Picking", "In transit", "Delivered"][
                          i
                        ]
                      }
                    </span>
                    <strong>
                      {items.filter((o) => o.status === status).length}
                    </strong>
                    <small>Loaded orders →</small>
                  </Link>
                ),
              )}
            </div>
          )}
        </Data>
        <Panel
          title="Work to fulfil"
          icon="truck"
          action={<Link to="erp/orders">All orders →</Link>}
        >
          <Data q={oq}>
            {({ items }) => (
              <Table
                headers={[...heads, "Next action"]}
                rows={items
                  .filter(
                    (o) =>
                      ["CONFIRMED", "PICKING"].includes(o.status) &&
                      matches(search, JSON.stringify(o)),
                  )
                  .map((o) => [
                    ...cells(o),
                    <Link style="button" to={"erp/orders/" + o.id}>
                      {o.status === "PICKING"
                        ? "Review shipment"
                        : "View order"}{" "}
                      →
                    </Link>,
                  ])}
              />
            )}
          </Data>
        </Panel>
        <div className="columns">
          <Panel
            title="Stock overview"
            icon="erp"
            action={<Link to="erp/inventory">Inventory →</Link>}
          >
            <Data q={pq}>
              {(d) => (
                <Table
                  headers={["SKU", "On hand", "Held", "Available"]}
                  rows={d.items
                    .filter((p) => matches(search, p.sku, p.name))
                    .sort((a, b) => available(a) - available(b))
                    .map((p) => [
                      <Link to={"erp/inventory/" + p.id}>{p.sku}</Link>,
                      p.onHand,
                      p.reserved,
                      <strong className={available(p) < 10 ? "low" : ""}>
                        {available(p)}
                      </strong>,
                    ])}
                />
              )}
            </Data>
          </Panel>
          <Panel
            title="Recent outbound events"
            icon="activity"
            action={<Link to="erp/events">All events →</Link>}
          >
            <Data q={eq}>
              {(d) => (
                <Table
                  headers={["Time", "Aggregate", "Version", "State"]}
                  rows={d.items
                    .filter((e) => matches(search, e.aggregate, e.id))
                    .slice(0, 3)
                    .map((e) => [
                      <Time at={e.at} />,
                      <Link to={"erp/events/" + e.id}>{e.aggregate}</Link>,
                      e.version,
                      <Badge value={e.status} />,
                    ])}
                />
              )}
            </Data>
          </Panel>
        </div>
      </div>
    );
  if (orders)
    return (
      <Data q={oq}>
        {(d) => (
          <Worklist
            title={page === "orders" ? "Sales orders" : "Stock reservations"}
            rows={d.items.filter((o) => page === "orders" || o.reservation)}
            headers={heads}
            cells={cells}
            status={(o) =>
              page === "orders"
                ? o.status
                : (o.reservation?.status ?? "UNKNOWN")
            }
            detail={() => (
              <Data q={detail}>
                {(o) => (
                  <OrderDetail
                    key={o.version}
                    o={o}
                    products={pq.data?.items ?? []}
                  />
                )}
              </Data>
            )}
          />
        )}
      </Data>
    );
  if (catalogue)
    return (
      <Data q={pq}>
        {(d) => (
          <Worklist
            title={words(page)}
            rows={d.items}
            status={(p) =>
              page === "inventory"
                ? available(p) < 10
                  ? "LOW"
                  : "AVAILABLE"
                : p.active
                  ? "ACTIVE"
                  : "INACTIVE"
            }
            headers={[
              "SKU",
              "Product",
              ...(page === "inventory"
                ? ["On hand", "Reserved", "Available"]
                : ["Unit price", "Status"]),
            ]}
            cells={(p) => [
              <Link
                to={
                  "erp/" + page + "/" + p.id + (query ? "?status=" + query : "")
                }
              >
                {p.sku}
              </Link>,
              p.name,
              ...(page === "inventory"
                ? [p.onHand, p.reserved, available(p)]
                : [
                    money(p.listPriceMinor),
                    <Badge value={p.active ? "Active" : "Inactive"} />,
                  ]),
            ]}
            detail={(p) => (
              <EditProduct key={p.id + p.version} p={p} page={page} />
            )}
          />
        )}
      </Data>
    );
  if (page === "customers")
    return (
      <Data q={cq}>
        {(d) => (
          <Worklist
            title="Customer directory"
            rows={d.items}
            headers={["Customer", "ID", "City", "Version"]}
            cells={(c) => [
              <Link to={"erp/customers/" + c.id}>{c.name}</Link>,
              c.id,
              c.shippingAddress.city,
              c.version,
            ]}
            detail={(c) => (
              <Panel title={c.name}>
                <div className="pad stack">
                  <Copy value={c.externalRef} />
                  <p>{Object.values(c.shippingAddress).join(", ")}</p>
                  <Address key={c.version} row={c} />
                  <h4>Related orders</h4>
                  <Data q={oq}>
                    {(r) =>
                      r.items
                        .filter((o) => o.customerId === c.id)
                        .map((o) => (
                          <div className="between" key={o.id}>
                            {ref(o)}
                            <Badge value={o.status} />
                          </div>
                        ))
                    }
                  </Data>
                </div>
              </Panel>
            )}
          />
        )}
      </Data>
    );
  if (page === "events")
    return (
      <Data q={eq}>
        {(d) => (
          <Worklist
            title="Outbound events · latest 100"
            rows={d.items}
            headers={["Event", "Aggregate", "Version", "Time", "Status"]}
            cells={(e) => [
              <Link to={"erp/events/" + e.id}>{e.id}</Link>,
              e.aggregate,
              e.version,
              <Time at={e.at} />,
              <Badge value={e.status} />,
            ]}
            status={(e) => e.status}
            detail={(e) => (
              <Panel title={e.type}>
                <div className="pad stack">
                  <Copy value={e.id} />
                  <p>
                    {e.aggregate} · Version {e.version} · {e.at}
                  </p>
                  {oq.data?.items.some((o) => o.id === e.aggregate) && (
                    <Link to={"erp/orders/" + e.aggregate}>Open order</Link>
                  )}
                </div>
              </Panel>
            )}
          />
        )}
      </Data>
    );
  return <Link to="erp">Return to Today</Link>;
}
