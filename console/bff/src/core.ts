import { SignJWT } from "jose";
import { z } from "zod";
import { createPrivateKey, randomBytes, randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import type { Session } from "../../shared/models.ts";

/**
 * Where browsers reach the console: loopback for a local window, the TLS domain behind Caddy on AWS (C09 §2).
 * Upstreams: the loopback ports of the local window, or the host-network ports of the AWS host.
 */
export const origin = new URL(
  process.env.CONSOLE_PUBLIC_ORIGIN ?? "http://localhost:8095",
).origin;
export const upstream = {
  hub: new URL(process.env.CONSOLE_HUB_URL ?? "http://127.0.0.1:18080").origin,
  erp: new URL(process.env.CONSOLE_ERP_URL ?? "http://127.0.0.1:18090").origin,
};
export const login = "https://login.salesforce.com";
export const callback = origin + "/console/auth/callback";
/**
 * Sforce-Call-Options for every console call to Salesforce. It must not contain `client=SyncBridge`: the hub
 * treats that tag as a sign of its own writes (EchoPolicy), so a presenter edit carrying it could be ignored.
 */
export const salesforceClient = "client=SBConsole";
export const uuid = z.uuid();
export const accountId = z.string().regex(/^001[A-Za-z0-9]{15}$/);
export const userId = z.string().regex(/^005[A-Za-z0-9]{15}$/);
export const orgId = z.string().regex(/^00D[A-Za-z0-9]{15}$/);
export const token = () => randomBytes(32).toString("base64url");
export const now = () => Date.now();
export class Issue extends Error {
  status: number;
  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}
export function check(
  condition: unknown,
  status = 400,
  message = "Invalid request",
): asserts condition {
  if (!condition) throw new Issue(status, message);
}
export function config(env: NodeJS.ProcessEnv) {
  const key = createPrivateKey(
    readFileSync(z.string().min(1).parse(env.CONSOLE_SIGNING_KEY)),
  );
  check(
    key.asymmetricKeyType === "rsa" &&
      (key.asymmetricKeyDetails?.modulusLength ?? 0) >= 2048,
  );
  const accounts = z
    .array(accountId)
    .max(50)
    .parse(env.NORTHWIND_ACCOUNT_IDS?.split(",").filter(Boolean) ?? []);
  // local: a separate hub and ERP on this machine; the AWS hub stays the org's writer unless this window is
  // the exclusive writer. demo: the console beside the AWS hub, which is the only writer; no fault controls
  // there (the owner, 18 Dec 2026: faults only on an isolated ERP).
  const demo = env.CONSOLE_DEPLOYMENT === "demo";
  check(
    !demo || origin.startsWith("https://"),
    400,
    "The demo console needs an https origin",
  );
  const isolated = !demo && env.CONSOLE_ISOLATED_ERP === "northwind-local";
  return {
    key,
    accounts,
    deployment: demo ? ("demo" as const) : ("local" as const),
    isolated,
    /** May act on the hub and ERP it reads (edits, fulfilment, flow changes). */
    act: isolated || demo,
    /** May arm ERP fault rules. */
    faults: isolated,
    writes:
      demo ||
      (isolated && env.CONSOLE_ISOLATED_ORG === "exclusive-local-writer"),
    org: orgId.parse(env.SF_ORG_ID),
    presenter: z.string().min(1).parse(env.SF_PRESENTER_USERNAME),
    instance: z
      .string()
      .regex(/^https:\/\/[a-z0-9-]+\.develop\.my\.salesforce\.com$/)
      .parse(env.SF_INSTANCE_URL),
    clientId: z.string().min(1).parse(env.SF_CLIENT_ID),
    secret: z.string().min(1).parse(env.SF_CLIENT_SECRET),
    erpKey: z.string().min(16).parse(env.ERP_API_KEY),
    codes: env.SF_ADDRESS_CODES === "true",
    multi: env.SF_MULTI_CURRENCY === "true",
  };
}
export type Config = ReturnType<typeof config>;
export type Actor = {
  id: string;
  username: string;
  role: Session["role"];
  access: string;
};
export type Context = {
  cfg: Config;
  actor: Actor;
  correlation: string;
  key?: string;
  method: string;
  path: string;
  body: unknown;
  query: URLSearchParams;
};
export const object = z.record(z.string(), z.unknown());
export const rows = z.array(object);
export const listOf = (v: unknown) => rows.parse(object.parse(v).items);
export function masked(a: Actor, v: unknown) {
  return a.role === "viewer" ? "•••" : String(v ?? "");
}
export async function signed(cfg: Config, a: Actor, service = false) {
  return new SignJWT({ actor: a.id, ...(service ? {} : { name: a.username }) })
    .setProtectedHeader({ alg: "RS256" })
    .setIssuer("syncbridge-console")
    .setAudience(service ? "syncbridge-console-governor" : "syncbridge-ops-api")
    .setSubject(service ? "console-service" : "sb-" + a.role)
    .setIssuedAt()
    .setExpirationTime("2m")
    .sign(cfg.key);
}
export async function local(
  c: Context,
  path: string,
  method = "GET",
  body?: unknown,
) {
  const service = path.startsWith("/internal/console/");
  const erp = path.startsWith("/erp/");
  const headers = new Headers({ "X-Correlation-Id": c.correlation });
  if (erp) headers.set("X-ERP-Api-Key", c.cfg.erpKey);
  else {
    headers.set(
      "Authorization",
      "Bearer " + (await signed(c.cfg, c.actor, service)),
    );
    if (!service) {
      headers.set("X-SB-Actor-Id", c.actor.id);
      headers.set("X-SB-Actor-Name", c.actor.username);
      if (c.key) headers.set("Idempotency-Key", c.key);
    }
  }
  if (body !== undefined) headers.set("Content-Type", "application/json");
  const response = await fetch((erp ? upstream.erp : upstream.hub) + path, {
    method,
    headers,
    redirect: "error",
    signal: AbortSignal.timeout(10000),
    body: JSON.stringify(body),
  });
  if (!response.ok) {
    const code = response.status;
    throw new Issue(
      [400, 403, 404, 409, 422, 429].includes(code) ? code : 502,
      code === 409
        ? "State changed or action blocked. Refresh before reviewing."
        : code === 429
          ? "Allowance exhausted"
          : "Upstream request refused",
    );
  }
  return response.status === 204 ? null : ((await response.json()) as unknown);
}
export function context(cfg: Config, actor: Actor): Context {
  return {
    cfg,
    actor,
    correlation: randomUUID(),
    path: "",
    method: "GET",
    query: new URLSearchParams(),
    body: {},
  };
}
