import { z } from "zod";
import { address } from "../../shared/models.ts";
import { experiments } from "../../shared/catalogue.ts";
import {
  check,
  Issue,
  listOf,
  local,
  upstream,
  masked,
  now,
  object,
  rows,
  uuid,
  type Context,
} from "./core.ts";

const products = z.enum(["P-000101", "P-000102", "P-000103"]);
const orderId = z.string().regex(/^SO-\d+$/);
const customerId = z.string().regex(/^C-\d+$/);
async function all(
  c: Context,
  name: "customers" | "products" | "orders" | "prices",
) {
  const items: Record<string, unknown>[] = [];
  let cursor: string | null = null;
  do {
    const data = object.parse(
      await local(
        c,
        "/erp/v1/" +
          name +
          "?limit=200" +
          (cursor ? "&cursor=" + encodeURIComponent(cursor) : ""),
      ),
    );
    items.push(...rows.parse(data.items));
    cursor = z.string().nullable().parse(data.nextCursor);
    check(
      !cursor || items.length < 2000,
      502,
      "ERP export exceeds local bound",
    );
  } while (cursor);
  return items;
}
async function catalogue(c: Context) {
  const [inventory, prices, stock] = await Promise.all([
    all(c, "products"),
    all(c, "prices"),
    local(c, "/erp/admin/stock").then(listOf),
  ]);
  return inventory
    .filter((p) => products.safeParse(p.id).success)
    .map((p) => {
      const s = stock.find((s) => s.productId === p.id),
        price = prices.find(
          (r) => r.productId === p.id && r.currency === "INR",
        );
      check(s && price && p.sku === s.sku, 502, "Incomplete ERP catalogue");
      return {
        ...p,
        onHand: s.onHand,
        reserved: s.reserved,
        currency: price.currency,
        listPriceMinor: price.listPriceMinor,
      };
    });
}
async function customers(c: Context) {
  return (await all(c, "customers")).map((r) => {
    const a = object.parse(r.shippingAddress);
    return {
      id: r.id,
      externalRef: r.externalRef,
      version: r.version,
      name: masked(c.actor, r.name),
      shippingAddress: {
        street: masked(c.actor, a.street),
        city: masked(c.actor, a.city),
        stateCode: masked(c.actor, a.state),
        countryCode: masked(c.actor, a.country),
        postalCode: masked(c.actor, a.postalCode),
      },
    };
  });
}
async function orders(c: Context, id?: string) {
  const [sales, people] = await Promise.all([all(c, "orders"), customers(c)]);
  const items = sales.reverse().filter((o) => !id || o.id === id);
  if (id) check(items.length === 1, 404, "Unknown local order");
  const detail = id
    ? object.parse(await local(c, "/erp/v1/orders/" + orderId.parse(id)))
    : null;
  return items.map((summary) => {
    const o = detail ?? summary;
    const res = o.reservation ? object.parse(o.reservation) : null;
    const person = people.find((p) => p.id === o.customerId);
    check(!detail || detail.version === summary.version, 409, "Order changed");
    return {
      id: o.id,
      externalRef: o.externalRef,
      customerId: o.customerId,
      customer: person?.name ?? o.customerId,
      status: o.status,
      currency: o.currency,
      totalMinor: o.totalMinor,
      version: o.version,
      at: summary.updatedAt,
      lines: o.lines ?? [],
      reservation: res
        ? {
            id: res.reservationId ?? res.id,
            status: res.status,
            lines: res.lines ?? [],
          }
        : null,
      correlationId: null,
    };
  });
}
export async function erp(c: Context) {
  const { path, method, body } = c;
  const parts = path.split("/"),
    id = parts[2];
  if (method === "GET") {
    if (path === "erp/catalogue") return { items: await catalogue(c) };
    if (path === "erp/orders") return { items: await orders(c) };
    if (path === "erp/customers") return { items: await customers(c) };
    if (path === "erp/orders/" + id)
      return (await orders(c, orderId.parse(id)))[0];
    if (path === "erp/events") {
      const limit = z.coerce
        .number()
        .int()
        .min(1)
        .max(100)
        .parse(c.query.get("limit") ?? 50);
      return {
        items: listOf(await local(c, "/erp/admin/events?limit=" + limit)).map(
          (e) => ({
            id: e.eventId,
            aggregate: e.aggregate,
            type: e.type,
            status: e.publishedAt ? "PUBLISHED" : "PENDING",
            at: e.createdAt,
            version: e.version,
          }),
        ),
      };
    }
    throw new Issue(404, "Unknown ERP operation");
  }
  check(c.cfg.act, 403);
  const n = z.int().min(0).max(100000000);
  if (path === "erp/stock/" + id && method === "PUT")
    await local(
      c,
      "/erp/admin/stock/" + products.parse(id),
      method,
      z.strictObject({ onHand: n }).parse(body),
    );
  else if (
    path === "erp/prices/" + id &&
    method === "PUT" &&
    id?.endsWith(":INR")
  )
    await local(
      c,
      "/erp/admin/prices/" + products.parse(id.slice(0, -4)) + ":INR",
      method,
      z.strictObject({ listPriceMinor: n }).parse(body),
    );
  else if (path === "erp/products/" + id && method === "PATCH")
    await local(
      c,
      "/erp/admin/products/" + products.parse(id),
      method,
      z
        .strictObject({
          name: z.string().trim().min(1).max(120),
          active: z.boolean(),
        })
        .parse(body),
    );
  else if (path === "erp/orders/" + id + "/fulfilment" && method === "POST")
    await local(
      c,
      "/erp/admin/orders/" + orderId.parse(id) + "/fulfilment",
      method,
      z
        .strictObject({ status: z.enum(["PICKING", "SHIPPED", "DELIVERED"]) })
        .parse(body),
    );
  else if (
    path === "erp/customers/" + id + "/shipping-address" &&
    method === "PATCH"
  ) {
    const { stateCode, countryCode, ...other } = address.strict().parse(body);
    await local(c, "/erp/admin/customers/" + customerId.parse(id), method, {
      shippingAddress: { ...other, state: stateCode, country: countryCode },
    });
  } else throw new Issue(404, "Unknown ERP operation");
  return { message: "Local ERP updated" };
}

const rules: Record<string, [string, number, number]> = {
  "SIM-01": ["HTTP_503", 0, 50],
  "SIM-02": ["HTTP_500", 0, 3],
  "SIM-03": ["HTTP_429", 0, 3],
  "SIM-04": ["TIMEOUT", 8000, 1],
  "SIM-05": ["DELAY", 1500, 1],
  "SIM-06": ["COMMIT_THEN_DROP", 8000, 1],
};
const owners = new Map<
  string,
  { actor: string; simId: string; observation?: string }
>();
let changing = false;
async function active(c: Context) {
  const faults = rows.parse(await local(c, "/erp/admin/faults"));
  return faults
    .filter(
      (f) =>
        f.active &&
        f.remainingCount !== 0 &&
        (!f.expiresAt || Date.parse(String(f.expiresAt)) > now()),
    )
    .map((f) => {
      const owner = owners.get(String(f.id));
      return {
        id: uuid.parse(f.id),
        owned: owner?.actor === c.actor.id,
        simId: owner?.simId ?? "external",
        expiresAt: f.expiresAt,
        observation: owner?.observation,
      };
    });
}
export async function simulation(c: Context) {
  const probe = !c.cfg.writes;
  const enabled = c.cfg.faults && c.actor.role !== "viewer";
  if (c.method === "GET" && c.path === "sim/catalogue")
    return {
      items: experiments.map((e) => ({
        ...e,
        available:
          enabled &&
          Object.hasOwn(rules, e.id) &&
          (!probe || e.id !== "SIM-06"),
        ...(probe && Object.hasOwn(rules, e.id) && e.id !== "SIM-06"
          ? {
              description:
                "Run a controlled read of SKU-PUMP-100. Observe the ERP response and elapsed time without submitting an order.",
            }
          : {}),
      })),
    };
  if (c.method === "GET" && c.path === "sim/active")
    return { items: c.cfg.faults ? await active(c) : [] };
  check(enabled, 403);
  const id = c.path.split("/")[2];
  check(id && c.path === "sim/controls/" + id);
  check(!changing, 409, "Another simulation is changing");
  changing = true;
  try {
    if (c.method === "DELETE") {
      check(owners.get(uuid.parse(id))?.actor === c.actor.id, 403);
      await local(c, "/erp/admin/faults/" + id, "DELETE");
      owners.delete(id);
      return { message: "Owned fault removed" };
    }
    check(
      c.method === "POST" &&
        Object.hasOwn(rules, id) &&
        (!probe || id !== "SIM-06"),
      403,
    );
    const rule = rules[id];
    check(rule);
    const [faultType, delayMs, remainingCount] = rule;
    const { ttlSeconds } = z
      .strictObject({
        ttlSeconds: z.int().min(30).max(1800),
        eventId: z.literal("").optional(),
      })
      .parse(c.body);
    check(!(await active(c)).length, 409, "Another ERP rule is active");
    const created = object.parse(
      await local(c, "/erp/admin/faults", "POST", {
        endpointPattern: probe ? "/products/P-000101" : "/orders",
        httpMethod: probe ? "GET" : "POST",
        faultType,
        remainingCount: probe ? 2 : remainingCount,
        ttlSeconds,
        delayMs,
        probability: 1,
      }),
    );
    const key = uuid.parse(created.id);
    owners.set(key, { actor: c.actor.id, simId: id });
    if (!probe) return { message: "Local ERP rule armed", id: key };
    const start = now();
    let outcome: string;
    try {
      const response = await fetch(upstream.erp + "/erp/v1/products/P-000101", {
        redirect: "error",
        signal: AbortSignal.timeout(5000),
        headers: {
          "X-ERP-Api-Key": c.cfg.erpKey,
          "X-Correlation-Id": c.correlation,
        },
      });
      await response.body?.cancel();
      outcome = "HTTP " + response.status;
    } catch (e) {
      if (!(e instanceof Error && e.name === "TimeoutError")) throw e;
      outcome = "Read timed out";
    }
    const message = outcome + " · " + (now() - start) + " ms · SKU-PUMP-100";
    owners.set(key, { actor: c.actor.id, simId: id, observation: message });
    return { message, id: key };
  } finally {
    changing = false;
  }
}
