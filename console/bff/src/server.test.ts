import { generateKeyPairSync, randomUUID } from "node:crypto";
import { exportJWK, SignJWT, jwtVerify } from "jose";
import { afterEach, expect, it, vi } from "vitest";
import { createApp } from "./server.ts";
import { callback, login, origin, type Config } from "./core.ts";
import { simulation } from "./erp.ts";
import { context } from "./core.ts";

const rsa = () => generateKeyPairSync("rsa", { modulusLength: 2048 });
const provider = rsa(),
  key = rsa();
const cfg: Config = {
  key: key.privateKey,
  accounts: [],
  org: "00DJ0000000NwTrMAK",
  presenter: "Presenter",
  instance: "https://northwind.develop.my.salesforce.com",
  clientId: "console",
  secret: "test",
  deployment: "local",
  isolated: true,
  act: true,
  faults: true,
  writes: false,
  erpKey: "test",
  codes: false,
  multi: false,
};
const actor = "005J0000000NwTrIAK";
const headers = { host: "localhost:8095" };
const app = createApp(cfg);
let state = "",
  nonce = "",
  deny = false,
  revoked = false;
const calls: string[] = [];
afterEach(() => {
  vi.unstubAllGlobals();
  deny = false;
  revoked = false;
  calls.length = 0;
});
async function upstream(input: URL | string, init: RequestInit) {
  const url = new URL(input);
  const h = new Headers(init.headers);
  calls.push(url.pathname);
  if (url.origin === login) {
    expect(h.get("Sforce-Call-Options")).toBe("client=SBConsole");
    if (url.pathname === "/id/keys")
      return Response.json({
        keys: [
          {
            ...(await exportJWK(provider.publicKey)),
            kid: "test",
            alg: "RS256",
          },
        ],
      });
    if (url.pathname === "/services/oauth2/revoke") return new Response();
    const id = await new SignJWT({ nonce })
      .setProtectedHeader({ alg: "RS256", kid: "test" })
      .setIssuer(login)
      .setAudience(cfg.clientId)
      .setSubject(login + "/id/" + cfg.org + "/" + actor)
      .setIssuedAt()
      .setExpirationTime("5m")
      .sign(provider.privateKey);
    return Response.json({
      access_token: "delegated-test",
      token_type: "Bearer",
      id_token: id,
      instance_url: cfg.instance,
    });
  }
  if (url.origin === cfg.instance) {
    expect(h.get("Sforce-Call-Options")).toBe("client=SBConsole");
    expect(h.get("authorization")).toBe("Bearer delegated-test");
    return Response.json({
      orgId: cfg.org,
      userId: actor,
      role: revoked ? "viewer" : "operator",
      username: cfg.presenter,
    });
  }
  if (url.pathname.startsWith("/internal/")) {
    const { payload } = await jwtVerify(
      String(h.get("authorization")).slice(7),
      key.publicKey,
      { issuer: "syncbridge-console", audience: "syncbridge-console-governor" },
    );
    expect(payload.sub).toBe("console-service");
    const body = JSON.parse(String(init.body));
    return deny
      ? new Response(null, { status: 429 })
      : url.pathname.endsWith("permit")
        ? Response.json({ requestId: body.requestId, remaining: 999 })
        : new Response(null, { status: 204 });
  }
  throw Error("unapproved upstream");
}
async function start() {
  vi.stubGlobal("fetch", upstream);
  const r = await app.inject({
    url: "/console/auth/login?returnTo=/console/erp",
    headers,
  });
  expect(r.statusCode).toBe(302);
  const u = new URL(String(r.headers.location));
  expect(u.searchParams.get("code_challenge_method")).toBe("S256");
  expect(u.searchParams.get("redirect_uri")).toBe(callback);
  state = String(u.searchParams.get("state"));
  nonce = String(u.searchParams.get("nonce"));
  const cookie = String(r.headers["set-cookie"]).split(";")[0] ?? "";
  return () =>
    app.inject({
      url: "/console/auth/callback?state=" + state + "&code=test",
      headers: { ...headers, cookie },
    });
}
// CTS-001, CTS-003, CTS-030. State, strict session, CSRF and role revocation.
it("refuses callback replay, cross-origin actions and a revoked operator", async () => {
  const finish = await start();
  const r = await finish();
  expect(r.headers.location).toBe("/console/erp");
  expect((await finish()).statusCode).toBe(403);
  const cookie = r.cookies.find((k) => k.name === "sbc_session");
  const h = { ...headers, cookie: "sbc_session=" + cookie?.value };
  const session = await app.inject({
    url: "/console/api/v1/session",
    headers: h,
  });
  expect(session.statusCode).toBe(200);
  expect(session.body).not.toContain("delegated-test");
  expect(calls.slice(-3)).toEqual([
    "/internal/console/permit",
    "/services/apexrest/syncbridge/console/me",
    "/internal/console/feedback",
  ]);
  const change = (from: string) =>
    app.inject({
      url: "/console/api/v1/sim/controls/SIM-01",
      method: "POST",
      headers: {
        ...h,
        origin: from,
        "x-console-csrf": session.json().csrfToken,
        "idempotency-key": randomUUID(),
      },
      payload: { ttlSeconds: 60 },
    });
  expect((await change("https://other.invalid")).statusCode).toBe(403);
  revoked = true;
  expect((await change(origin)).statusCode).toBe(401);
  expect(
    (await app.inject({ url: "/console/api/v1/session", headers: h }))
      .statusCode,
  ).toBe(401);
});
// CTS-039, CTS-052. No Salesforce data request after permit refusal.
it("fails sign-in closed on denied governor charge", async () => {
  const finish = await start();
  deny = true;
  expect((await finish()).statusCode).toBe(403);
  expect(calls).toContain("/internal/console/permit");
  expect(calls).not.toContain("/services/apexrest/syncbridge/console/me");
});
// CTS-004, CTS-005. Reject off-site and encoded return paths before redirect.
it("rejects unsafe return targets and requests without a session", async () => {
  for (const path of [
    "//external.invalid",
    "/console/auth/login",
    "/console/../",
    "/console/%2F",
  ]) {
    expect(
      (
        await app.inject({
          url: "/console/auth/login?returnTo=" + encodeURIComponent(path),
          headers,
        })
      ).statusCode,
    ).toBe(400);
  }
  expect(
    (await app.inject({ url: "/console/api/v1/hub/status", headers }))
      .statusCode,
  ).toBe(401);
});
// CTS-033, CTS-055. No broad resets or intervention on shared ERP targets.
it("refuses shared targets, network cuts and deletion of unknown rules before dispatch", async () => {
  const fetcher = vi.fn();
  vi.stubGlobal("fetch", fetcher);
  const c = context(cfg, {
    id: actor,
    role: "operator",
    username: cfg.presenter,
    access: "",
  });
  await expect(
    simulation({ ...c, path: "sim/controls/SIM-15", method: "POST" }),
  ).rejects.toMatchObject({ status: 403 });
  await expect(
    simulation({
      ...c,
      path: "sim/controls/" + randomUUID(),
      method: "DELETE",
    }),
  ).rejects.toMatchObject({ status: 403 });
  await expect(
    simulation({
      ...c,
      cfg: { ...cfg, isolated: false, act: false, faults: false },
      path: "sim/controls/SIM-01",
      method: "POST",
    }),
  ).rejects.toMatchObject({ status: 403 });
  // Beside the AWS hub the console may act and write, but never arm ERP faults (the owner, 18 Dec 2026).
  await expect(
    simulation({
      ...c,
      cfg: {
        ...cfg,
        deployment: "demo",
        isolated: false,
        act: true,
        faults: false,
        writes: true,
      },
      path: "sim/controls/SIM-01",
      method: "POST",
    }),
  ).rejects.toMatchObject({ status: 403 });
  expect(fetcher).not.toHaveBeenCalled();
});

// CTS-006, CTS-039. The Monitor user can read SKU, but not the integration-only product field.
it("reads the Salesforce price book using only presenter fields and reports the charge", async () => {
  const { sales } = await import("./salesforce.ts");
  vi.stubGlobal("fetch", async (input: string, init: RequestInit) => {
    const url = new URL(input);
    if (url.origin !== cfg.instance) return upstream(input, init);
    expect(url.searchParams.get("q")).toContain("Product2.ProductCode IN");
    expect(url.searchParams.get("q")).not.toContain("SB_ERP_Product_Id__c");
    expect(new Headers(init.headers).get("Sforce-Call-Options")).toBe(
      "client=SBConsole",
    );
    return Response.json({
      done: true,
      records: [
        {
          Id: "01uJ0000000NwTrIAK",
          Pricebook2Id: "01sJ0000000NwTrIAK",
          UnitPrice: 12500,
          Product2: { ProductCode: "SKU-PUMP-100", Name: "Pump" },
        },
      ],
    });
  });
  const c = context(cfg, {
    id: actor,
    username: cfg.presenter,
    role: "operator",
    access: "delegated-test",
  });
  const result = await sales({ ...c, path: "salesforce/products" });
  expect(result).toMatchObject({
    items: [{ sku: "SKU-PUMP-100", listPriceMinor: 1250000 }],
  });
  expect(calls).toEqual([
    "/internal/console/permit",
    "/internal/console/feedback",
  ]);
});
// CTS-026, CTS-055. ERPADM-02 returns an array. Preserve ownership and limit disarm to the created rule.
it("probes the fixed product read and disarms only its returned UUID", async () => {
  const c = context(cfg, {
    id: actor,
    username: cfg.presenter,
    role: "operator",
    access: "",
  });
  const id = randomUUID();
  const called: string[] = [];
  vi.stubGlobal("fetch", async (input: string, init: RequestInit) => {
    const url = new URL(input);
    called.push((init.method ?? "GET") + " " + url.pathname);
    if (url.pathname === "/erp/admin/faults" && init.method === "GET")
      return Response.json([]);
    if (init.method === "POST") {
      expect(JSON.parse(String(init.body))).toMatchObject({
        httpMethod: "GET",
        endpointPattern: "/products/P-000101",
        ttlSeconds: 60,
        faultType: "HTTP_503",
      });
      return Response.json({ id });
    }
    if (init.method === "DELETE") return new Response(null, { status: 204 });
    return new Response(null, { status: 503 });
  });
  const result = await simulation({
    ...c,
    path: "sim/controls/SIM-01",
    method: "POST",
    body: { ttlSeconds: 60 },
  });
  expect(result).toMatchObject({
    id,
    message: expect.stringContaining("HTTP 503"),
  });
  await simulation({ ...c, path: "sim/controls/" + id, method: "DELETE" });
  expect(called).toEqual([
    "GET /erp/admin/faults",
    "POST /erp/admin/faults",
    "GET /erp/v1/products/P-000101",
    "DELETE /erp/admin/faults/" + id,
  ]);
});
// CTS-018, CAPI-05/06. A stream announces its handle; only its own session may focus it, with CSRF.
it("lets only the owning session focus a live stream", async () => {
  const signIn = async () => {
    const r = await (await start())();
    const value = r.cookies.find((k) => k.name === "sbc_session")?.value;
    const h = { ...headers, cookie: "sbc_session=" + value };
    const s = await app.inject({ url: "/console/api/v1/session", headers: h });
    return { h, csrf: String(s.json().csrfToken) };
  };
  const owner = await signIn(),
    other = await signIn();
  await app.listen({ port: 0, host: "127.0.0.1" });
  const address = app.server.address();
  const port = typeof address === "object" && address ? address.port : 0;
  const { request } = await import("node:http");
  let open: { destroy(): void } | undefined;
  const streamId = await new Promise<string>((resolve, reject) => {
    const req = request(
      { port, path: "/console/api/v1/stream", headers: owner.h },
      (res) => {
        expect(res.headers["content-type"]).toBe("text/event-stream");
        res.setEncoding("utf8");
        res.on("data", (chunk: string) => {
          const ready = /event: ready\ndata: (.*)\n/.exec(chunk);
          if (ready?.[1]) {
            resolve(JSON.parse(ready[1]).streamId);
          }
        });
      },
    );
    req.on("error", reject);
    req.end();
    open = req;
  });
  const focus = (who: typeof owner, csrf = who.csrf, id = streamId) =>
    app.inject({
      url: "/console/api/v1/stream/focus",
      method: "PUT",
      headers: { ...who.h, origin, "x-console-csrf": csrf },
      payload: { streamId: id, correlationId: randomUUID() },
    });
  expect((await focus(owner, "wrong")).statusCode).toBe(403);
  expect((await focus(other)).statusCode).toBe(404);
  expect((await focus(owner, owner.csrf, randomUUID())).statusCode).toBe(404);
  const focused = await focus(owner);
  expect(focused.statusCode).toBe(200);
  expect(focused.json()).toEqual({ generation: 1 });
  open?.destroy();
  await app.close();
});
