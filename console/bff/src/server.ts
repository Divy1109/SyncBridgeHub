import fastify, { type FastifyRequest } from "fastify";
import { createHash, randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import { z } from "zod";
import { auth, uiRoute } from "./auth.ts";
import {
  check,
  context,
  Issue,
  local,
  now,
  origin,
  uuid,
  type Config,
  type Context,
} from "./core.ts";
import { erp, simulation } from "./erp.ts";
import { hub } from "./hub.ts";
import { sales } from "./salesforce.ts";
import { observer, type Frame } from "./observer.ts";

const base = "/console/api/v1/";
const secure = origin.startsWith("https://") ? "; Secure" : "";
const cookie = (r: FastifyRequest, name = "sbc_session") =>
  r.headers.cookie
    ?.split("; ")
    .find((x) => x.startsWith(name + "="))
    ?.slice(name.length + 1) ?? "";
const assetRoot = new URL("../../web/dist/", import.meta.url);
const url = (r: FastifyRequest) => new URL(r.url, origin);
function csrf(r: FastifyRequest, expected: string) {
  check(
    r.headers.origin === origin && r.headers["x-console-csrf"] === expected,
    403,
    "CSRF check failed",
  );
}
async function dispatch(c: Context): Promise<unknown> {
  switch (c.path.split("/")[0]) {
    case "hub":
      return hub(c);
    case "erp":
      return erp(c);
    case "salesforce":
      return sales(c);
    case "sim":
      return simulation(c);
    default:
      throw new Issue(404, "Unknown route");
  }
}
export function createApp(cfg: Config) {
  const server = fastify({
    bodyLimit: 16384,
    logger: false,
    // On AWS, Caddy on the Docker bridge is the only client (C09 §2): take the browser address from it.
    trustProxy: cfg.deployment === "demo" ? "172.16.0.0/12" : false,
    exposeHeadRoutes: false,
    genReqId: (r) =>
      uuid.safeParse(r.headers["x-correlation-id"]).data ?? randomUUID(),
  });
  const sessions = auth(cfg);
  const actions = new Map<
    string,
    { hash: string; until: number; result: Promise<unknown> }
  >();
  const limits = new Map<string, { count: number; until: number }>();
  function rate(key: string, max: number) {
    let value = limits.get(key);
    if (!value || value.until <= now()) {
      value = { count: 0, until: now() + 60000 };
      limits.set(key, value);
    }
    check(++value.count <= max, 429, "Rate limit reached");
  }
  // CCMP-14: one observer for every tab. It reads as sb-viewer on behalf of a signed-in presenter whose
  // stream is open, so its hub bucket (sb-viewer|actor) is separate from an operator's or admin's own reads.
  const owners = new Map<string, string>();
  const observerContext = () => {
    for (const key of owners.values()) {
      const s = sessions.sessions.get(key);
      if (s) return context(cfg, { ...s.actor, role: "viewer" });
    }
    throw new Issue(503, "No observer principal");
  };
  const watch = observer({
    status: () => hub({ ...observerContext(), path: "hub/status" }),
    hub: (path) => local(observerContext(), "/api/v1/" + path),
    erp: (path) =>
      cfg.act ? local(observerContext(), path) : Promise.resolve(null),
  });
  const loop = setInterval(
    () => void watch.tick().catch(() => {}),
    500,
  ).unref();
  const timer = setInterval(() => {
    sessions.clean();
    for (const map of [limits, actions])
      for (const [key, v] of map) if (v.until <= now()) map.delete(key);
  }, 5000).unref();
  server.addHook("onClose", async () => {
    clearInterval(timer);
    clearInterval(loop);
  });
  server.addHook("onRequest", async (r, reply) => {
    reply.headers({
      "Cache-Control": "no-store",
      "X-Correlation-Id": r.id,
      "X-Content-Type-Options": "nosniff",
      "Referrer-Policy": "no-referrer",
      "Cross-Origin-Opener-Policy": "same-origin",
      "Permissions-Policy": "camera=(), microphone=(), geolocation=()",
      "Content-Security-Policy":
        "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self' https://login.salesforce.com",
    });
    check(
      r.headers.host === new URL(origin).host && r.url.startsWith("/console/"),
      403,
    );
    if (r.url.startsWith("/console/auth/")) rate("auth:" + r.ip, 20);
  });
  server.addHook("onResponse", async (r, reply) => {
    const path = url(r).pathname;
    if (
      path === "/console/auth/callback" ||
      /^\/console\/api\/v1\/salesforce\/(accounts|opportunities|products)$/.test(
        path,
      )
    ) {
      console.info("source", r.id, path, reply.statusCode);
    }
  });
  server.setErrorHandler((err, r, reply) => {
    const status =
      err instanceof Issue
        ? err.status
        : err instanceof z.ZodError
          ? 400
          : err &&
              typeof err === "object" &&
              "statusCode" in err &&
              err.statusCode === 413
            ? 413
            : 502;
    if (status === 401) void sessions.end(cookie(r));
    if (status === 429) reply.header("Retry-After", "60");
    const detail =
      err instanceof Issue
        ? err.message
        : status === 400
          ? "Invalid fields"
          : "Upstream unavailable";
    reply
      .status(status)
      .type("application/problem+json")
      .send({ status, detail, correlationId: r.id });
  });
  server.get("/console/healthz", async () => ({ ok: true }));
  server.get("/console/auth/login", async (r, reply) => {
    const { key, url: redirect } = await sessions.start(
      url(r).searchParams.get("returnTo") ?? "/console/",
    );
    reply.header(
      "Set-Cookie",
      "sbc_pre=" +
        key +
        "; HttpOnly" +
        secure +
        "; SameSite=Lax; Path=/console/auth; Max-Age=300",
    );
    return reply.redirect(redirect);
  });
  server.get("/console/auth/callback", async (r, reply) => {
    reply.header(
      "Set-Cookie",
      "sbc_pre=; Max-Age=0; HttpOnly" +
        secure +
        "; SameSite=Lax; Path=/console/auth",
    );
    try {
      const { session, returnTo } = await sessions.finish(
        cookie(r, "sbc_pre"),
        url(r),
      );
      reply.header(
        "Set-Cookie",
        "sbc_session=" +
          session +
          "; HttpOnly" +
          secure +
          "; SameSite=Strict; Path=/console; Max-Age=28800",
      );
      return reply.redirect(returnTo);
    } catch (e) {
      const reason =
        e instanceof Issue
          ? e.message
          : e instanceof Error
            ? // An OAuth error response names its code (e.g. invalid_grant); log it, never tokens or bodies.
              [
                e.name,
                "status" in e ? e.status : "",
                "error" in e ? e.error : "",
                "error_description" in e
                  ? String(e.error_description).slice(0, 200)
                  : "",
              ]
                .filter(Boolean)
                .join(" ")
            : "Invalid response";
      console.warn("Sign-in refused", r.id, reason);
      return reply
        .status(403)
        .type("text/html")
        .send(
          '<h1>Salesforce sign-in failed</h1><p>Check the presenter account, Monitor permission and local Hub.</p><a href="/console/">Try again</a>',
        );
    }
  });
  server.post("/console/auth/logout", async (r, reply) => {
    const key = cookie(r),
      s = sessions.sessions.get(key);
    if (s) csrf(r, s.csrf);
    await sessions.end(key);
    return reply
      .header(
        "Set-Cookie",
        "sbc_session=; Path=/console; Max-Age=0; HttpOnly" +
          secure +
          "; SameSite=Strict",
      )
      .status(204)
      .send();
  });
  server.get(base + "stream", async (r, reply) => {
    const key = cookie(r);
    await sessions.verify(key);
    rate(key + ":stream", 10);
    reply.hijack();
    reply.raw.writeHead(200, {
      "Content-Type": "text/event-stream",
      "Cache-Control": "no-store",
      "X-Accel-Buffering": "no",
    });
    const write = (f: Frame) =>
      reply.raw.write(
        "id: " +
          f.id +
          "\nevent: " +
          f.event +
          "\ndata: " +
          JSON.stringify(f.data) +
          "\n\n",
      );
    const last = Number(r.headers["last-event-id"]);
    const id = watch.open(write, Number.isSafeInteger(last) ? last : undefined);
    owners.set(id, key);
    const interval = setInterval(async () => {
      try {
        await sessions.verify(key);
      } catch {
        reply.raw.end("event: session-expired\ndata: {}\n\n");
      }
    }, 10000);
    reply.raw.on("close", () => {
      clearInterval(interval);
      watch.close(id);
      owners.delete(id);
    });
  });
  // CAPI-06: focus one correlation for this tab's stream.
  server.put(base + "stream/focus", async (r) => {
    const key = cookie(r),
      s = sessions.sessions.get(key);
    check(s, 401, "Sign in");
    csrf(r, s.csrf);
    rate(key + ":focus", 60);
    const body = z
      .object({ streamId: uuid, correlationId: uuid.nullable() })
      .parse(r.body);
    check(owners.get(body.streamId) === key, 404, "Unknown stream");
    return { generation: watch.focus(body.streamId, body.correlationId) };
  });
  server.route({
    method: ["GET", "POST", "PATCH", "PUT", "DELETE"],
    url: base + "*",
    handler: async (r) => {
      const key = cookie(r),
        write = r.method !== "GET";
      const s = sessions.sessions.get(key);
      check(s, 401, "Sign in");
      rate(key + String(write), write ? 30 : 120);
      const path = url(r).pathname.slice(base.length);
      check(/^[A-Za-z0-9_:/-]+$/.test(path) && !path.includes("//"));
      if (write) {
        csrf(r, s.csrf);
        check(s.actor.role !== "viewer" && cfg.act, 403);
        if (path.startsWith("salesforce/")) check(cfg.writes, 403);
      }
      const c: Context = {
        ...context(cfg, s.actor),
        method: r.method,
        path,
        query: url(r).searchParams,
        body: r.body,
        correlation: r.id,
      };
      if (!write) {
        await sessions.verify(key);
        if (path === "session")
          return {
            user: { id: s.actor.id, username: s.actor.username },
            role: s.actor.role,
            mode: cfg.deployment,
            lab: false,
            fixtures: false,
            csrfToken: s.csrf,
            capabilities: [
              ...(cfg.act ? ["erp"] : []),
              ...(cfg.faults ? ["faults"] : []),
              ...(cfg.writes ? ["salesforce", "recovery"] : []),
            ],
          };
        if (r.headers["x-console-active"] === "1") s.idle = now() + 1800000;
        return dispatch(c);
      }
      c.key = uuid.parse(r.headers["idempotency-key"]);
      const action = s.actor.id + ":" + c.key;
      const hash = createHash("sha256")
        .update(JSON.stringify([r.method, r.url, r.body]))
        .digest("hex");
      const found = actions.get(action);
      if (found) {
        check(hash === found.hash, 409, "Action key reused");
        return found.result;
      }
      const result = sessions.verify(key, true).then(() => {
        s.idle = now() + 1800000;
        return dispatch(c);
      });
      actions.set(action, { hash, result, until: now() + 1800000 });
      try {
        const data = await result;
        console.info("action", r.id, s.actor.id, c.key, path, "confirmed");
        watch.announce(
          path.startsWith("hub/") ? ["hub/"] : ["erp/", "sim/", "hub/status"],
        );
        return data;
      } catch (e) {
        console.warn(
          "action",
          r.id,
          s.actor.id,
          c.key,
          path,
          e instanceof Issue && e.status < 500 ? "refused" : "unknown",
        );
        throw e;
      }
    },
  });
  server.get("/console/*", async (r, reply) => {
    const path = url(r).pathname;
    const asset = /^\/console\/assets\/[a-zA-Z0-9_-]+\.(css|js)$/.test(path);
    check(asset || uiRoute.test(path), 404, "Unknown page");
    const file = asset ? path.slice("/console/".length) : "index.html";
    const data = await readFile(new URL(file, assetRoot)).catch(() => {
      throw new Issue(404, "Missing asset");
    });
    return reply
      .type(
        asset
          ? file.endsWith(".css")
            ? "text/css"
            : "text/javascript"
          : "text/html",
      )
      .send(data);
  });
  return server;
}
