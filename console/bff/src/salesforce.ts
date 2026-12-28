import { randomUUID } from "node:crypto";
import { z } from "zod";
import { address, session } from "../../shared/models.ts";
import {
  accountId,
  check,
  Issue,
  local,
  masked,
  now,
  object,
  rows,
  salesforceClient,
  type Context,
} from "./core.ts";
const version = "/services/data/v66.0";
const budgets = new WeakMap<
  Context["cfg"],
  { remaining: number; at: string }
>();
export async function salesforce(
  c: Context,
  operation: "ROLE" | "QUERY" | "WRITE",
  path: string,
  method = "GET",
  body?: unknown,
) {
  const requestId = randomUUID(),
    orgId = c.cfg.org,
    start = now();
  const grant = z
    .object({
      requestId: z.literal(requestId),
      remaining: z.int().min(0).max(999),
    })
    .parse(
      await local(c, "/internal/console/permit", "POST", {
        requestId,
        orgId,
        operation,
      }),
    );
  check(now() - start < 5000, 503, "Permit expired");
  budgets.set(c.cfg, {
    remaining: grant.remaining,
    at: new Date().toISOString(),
  });
  let status = 0,
    usage = "",
    limited = false;
  try {
    const r = await fetch(c.cfg.instance + path, {
      method,
      redirect: "error",
      signal: AbortSignal.timeout(12000),
      headers: {
        Authorization: "Bearer " + c.actor.access,
        "Sforce-Call-Options": salesforceClient,
        "Content-Type": "application/json",
      },
      body: JSON.stringify(body),
    });
    status = r.status;
    usage = r.headers.get("sforce-limit-info") ?? "";
    const data: unknown = r.status === 204 ? {} : await r.json();
    limited =
      status === 403 &&
      Array.isArray(data) &&
      data.some((e) => e?.errorCode === "REQUEST_LIMIT_EXCEEDED");
    if (!r.ok)
      throw new Issue(
        status === 401
          ? 401
          : limited
            ? 429
            : status === 403
              ? 403
              : status === 400
                ? 400
                : 502,
        "Salesforce refused the request",
      );
    return object.parse(data);
  } finally {
    await local(c, "/internal/console/feedback", "POST", {
      requestId,
      orgId,
      status,
      usage,
      limited,
    }).catch(() => {
      throw new Issue(502, "Usage confirmation unavailable");
    });
  }
}
export async function identity(c: Context) {
  const me = await salesforce(
    c,
    "ROLE",
    "/services/apexrest/syncbridge/console/me",
  );
  check(
    me.orgId === c.cfg.org &&
      me.userId === c.actor.id &&
      me.username === c.cfg.presenter,
    403,
  );
  return {
    username: z
      .string()
      .regex(/^[!-~]{1,255}$/)
      .parse(me.username),
    role: session.shape.role.parse(me.role),
  };
}
async function query(c: Context, soql: string) {
  const data = await salesforce(
    c,
    "QUERY",
    version + "/query?q=" + encodeURIComponent(soql),
  );
  check(data.done === true, 502, "Incomplete Salesforce response");
  return rows.parse(data.records);
}
const pbe = z.string().regex(/^01u[A-Za-z0-9]{15}$/);
const opportunity = z.string().regex(/^006[A-Za-z0-9]{15}$/);
const seeds: Record<string, string> = {
  "P-000101": "SKU-PUMP-100",
  "P-000102": "SKU-VALVE-020",
  "P-000103": "SKU-SEAL-005",
};
const minor = (n: unknown) => {
  const [units, frac = ""] = z
    .string()
    .regex(/^\d+(\.\d{1,2})?$/)
    .parse(String(n))
    .split(".");
  return z
    .int()
    .nonnegative()
    .parse(Number(units + frac.padEnd(2, "0")));
};
const caches = new WeakMap<
  Context["actor"],
  { until: number; items: Awaited<ReturnType<typeof products>> }
>();
// Monitor users can read ProductCode even when the integration-only external ID is hidden.
// Never infer the authoritative external ID for a write.
function productLink(c: Context, p: Record<string, unknown>) {
  if (c.cfg.writes) return p.SB_ERP_Product_Id__c;
  return Object.entries(seeds).find(([, code]) => code === p.ProductCode)?.[0];
}
async function products(c: Context) {
  const entries = await query(
    c,
    "SELECT Id,Pricebook2Id,Product2.Name,Product2.ProductCode" +
      (c.cfg.writes ? ",Product2.SB_ERP_Product_Id__c" : "") +
      ",UnitPrice FROM PricebookEntry WHERE IsActive=true AND Product2.IsActive=true AND Pricebook2.IsStandard=true AND Pricebook2.IsActive=true AND " +
      (c.cfg.writes
        ? "Product2.SB_ERP_Product_Id__c IN ('P-000101','P-000102','P-000103')"
        : "Product2.ProductCode IN ('SKU-PUMP-100','SKU-VALVE-020','SKU-SEAL-005')") +
      (c.cfg.multi ? " AND CurrencyIsoCode='INR'" : "") +
      " LIMIT 50",
  );
  return entries.map((e) => {
    const product = object.parse(e.Product2);
    check(
      seeds[String(productLink(c, product))] === product.ProductCode,
      409,
      "Unexpected Northwind SKU",
    );
    return {
      id: pbe.parse(e.Id),
      book: z
        .string()
        .regex(/^01s\w{15}$/)
        .parse(e.Pricebook2Id),
      sku: product.ProductCode,
      name: product.Name,
      active: true,
      currency: "INR",
      listPriceMinor: minor(e.UnitPrice),
    };
  });
}
function accountFilter(c: Context) {
  check(c.cfg.accounts.length, 403, "No approved Northwind accounts");
  return "IN ('" + c.cfg.accounts.join("','") + "')";
}
async function deals(c: Context, id?: string) {
  const filter = accountFilter(c);
  const records = await query(
    c,
    "SELECT Id,Name,AccountId,StageName,IsClosed,SB_Sync_Status__c,SB_ERP_Order_Id__c,SB_Correlation_Id__c,SB_ERP_Order_Status__c,(SELECT Quantity,UnitPrice,Product2.ProductCode" +
      (c.cfg.writes ? ",Product2.SB_ERP_Product_Id__c" : "") +
      " FROM OpportunityLineItems) FROM Opportunity WHERE AccountId " +
      filter +
      (id ? " AND Id='" + opportunity.parse(id) + "'" : "") +
      (c.cfg.multi ? " AND CurrencyIsoCode='INR'" : "") +
      " ORDER BY LastModifiedDate DESC LIMIT 50",
  );
  return records.map((d) => ({
    id: d.Id,
    name: masked(c.actor, d.Name),
    accountId: d.AccountId,
    stage: d.StageName,
    status: d.SB_Sync_Status__c ?? "Not submitted",
    orderId: d.SB_ERP_Order_Id__c,
    correlationId: d.SB_Correlation_Id__c,
    orderStatus: d.SB_ERP_Order_Status__c,
    lines: d.OpportunityLineItems
      ? rows.parse(object.parse(d.OpportunityLineItems).records).map((l) => {
          const p = object.parse(l.Product2);
          return {
            productId: productLink(c, p) ?? "unmapped",
            sku: p.ProductCode ?? "unknown",
            quantity: l.Quantity,
            unitPriceMinor: minor(l.UnitPrice),
          };
        })
      : [],
  }));
}
export async function sales(c: Context) {
  const { path, method, cfg } = c;
  const suffix = cfg.codes ? "Code" : "";
  if (method === "GET") {
    if (path === "salesforce/budget") {
      const b = budgets.get(cfg);
      return b && now() - Date.parse(b.at) < 60000 ? b : { remaining: null };
    }
    if (path === "salesforce/accounts") {
      if (!cfg.accounts.length && !cfg.writes) {
        const approved = await query(
          c,
          "SELECT Id FROM Account WHERE Name IN ('Northwind Traders','Northwind Traders (synthetic)','Demo Pumps Pvt Ltd (synthetic)') ORDER BY Name LIMIT 50",
        );
        cfg.accounts = approved.map((a) => accountId.parse(a.Id));
        if (!cfg.accounts.length) return { items: [] };
      }
      const accounts = await query(
        c,
        "SELECT Id,Name,ShippingStreet,ShippingCity,ShippingState" +
          suffix +
          ",ShippingPostalCode,ShippingCountry" +
          suffix +
          " FROM Account WHERE Id " +
          accountFilter(c) +
          " ORDER BY Name LIMIT 50",
      );
      return {
        items: accounts.map((a) => ({
          id: a.Id,
          externalRef: a.Id,
          name: masked(c.actor, a.Name),
          shippingAddress: Object.fromEntries(
            Object.entries({
              street: a.ShippingStreet,
              city: a.ShippingCity,
              stateCode: a["ShippingState" + suffix],
              postalCode: a.ShippingPostalCode,
              countryCode: a["ShippingCountry" + suffix],
            }).map(([k, v]) => [k, masked(c.actor, v)]),
          ),
        })),
      };
    }
    if (path === "salesforce/opportunities")
      return { items: cfg.accounts.length ? await deals(c) : [] };
    if (path === "salesforce/products") {
      const cached = caches.get(c.actor);
      if (cached && cached.until > now()) return { items: cached.items };
      const items = await products(c);
      caches.set(c.actor, { items, until: now() + 300000 });
      return { items };
    }
    throw new Issue(404, "Unknown Salesforce operation");
  }
  check(cfg.writes, 403);
  const [, resource, id, action] = path.split("/");
  if (
    method === "PATCH" &&
    resource === "accounts" &&
    action === "shipping-address" &&
    path === "salesforce/accounts/" + id + "/shipping-address"
  ) {
    check(cfg.accounts.includes(accountId.parse(id)), 403);
    const a = address.strict().parse(c.body);
    await salesforce(c, "WRITE", version + "/sobjects/Account/" + id, "PATCH", {
      ShippingStreet: a.street,
      ShippingCity: a.city,
      ["ShippingState" + suffix]: a.stateCode,
      ShippingPostalCode: a.postalCode,
      ["ShippingCountry" + suffix]: a.countryCode,
    });
    return { message: "Salesforce address saved" };
  }
  if (
    method === "POST" &&
    resource === "opportunities" &&
    action === "closed-won" &&
    path === "salesforce/opportunities/" + id + "/closed-won"
  ) {
    const [d] = await deals(c, opportunity.parse(id));
    check(
      d &&
        d.stage === "Prospecting" &&
        !d.orderId &&
        !d.correlationId &&
        d.lines.length &&
        d.lines.every((l) => seeds[String(l.productId)] === l.sku),
      409,
      "Select a mapped draft",
    );
    await salesforce(
      c,
      "WRITE",
      version + "/sobjects/Opportunity/" + id,
      "PATCH",
      { StageName: "Closed Won" },
    );
    return { message: "Won in Salesforce. Awaiting Hub ingestion." };
  }
  if (path === "salesforce/opportunities" && method === "POST") {
    const draft = z
      .strictObject({
        accountId,
        lines: z
          .array(
            z.strictObject({
              pricebookEntryId: pbe,
              quantity: z.int().min(1).max(100),
            }),
          )
          .min(1)
          .max(3),
      })
      .parse(c.body);
    check(cfg.accounts.includes(draft.accountId), 403);
    const fresh = await products(c);
    const lines = draft.lines.map((l, i) => {
      const item = fresh.find((p) => p.id === l.pricebookEntryId);
      check(
        item && item.book === fresh[0]?.book,
        409,
        "Refresh product prices",
      );
      const cents = String(item.listPriceMinor).padStart(3, "0");
      return {
        method: "POST",
        url: version + "/sobjects/OpportunityLineItem",
        referenceId: "line" + i,
        body: {
          OpportunityId: "@{sale.id}",
          PricebookEntryId: item.id,
          Quantity: l.quantity,
          UnitPrice: cents.slice(0, -2) + "." + cents.slice(-2),
        },
      };
    });
    const result = await salesforce(
      c,
      "WRITE",
      version + "/composite",
      "POST",
      {
        allOrNone: true,
        compositeRequest: [
          {
            method: "POST",
            url: version + "/sobjects/Opportunity",
            referenceId: "sale",
            body: {
              AccountId: draft.accountId,
              Name: "Northwind · " + c.key,
              StageName: "Prospecting",
              CloseDate: new Date().toISOString().slice(0, 10),
              Pricebook2Id: fresh[0]?.book,
              ...(cfg.multi ? { CurrencyIsoCode: "INR" } : {}),
            },
          },
          ...lines,
        ],
      },
    );
    const replies = rows.parse(result.compositeResponse);
    check(
      replies.length === lines.length + 1 &&
        replies.every((r) => r.httpStatusCode === 201),
      409,
      "Salesforce declined the draft",
    );
    return {
      id: opportunity.parse(object.parse(replies[0]?.body).id),
      message: "Draft created in Salesforce",
    };
  }
  throw new Issue(404, "Unknown Salesforce operation");
}
