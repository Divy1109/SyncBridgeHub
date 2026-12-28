// CTS-006, CTS-026, CTS-055. Exercise only loopback, using the real private ERP rule registry.
import { config, context, check } from "./src/core.ts";
import { hub } from "./src/hub.ts";
import { erp, simulation } from "./src/erp.ts";
import * as m from "../shared/models.ts";
const cfg = config(process.env);
check(cfg.isolated && !cfg.writes);
const c = context(cfg, {
  id: "005J0000000NwTrIAK",
  username: "Smoke",
  role: "admin",
  access: "",
});
for (const [name, model] of Object.entries({
  "hub/status": m.status,
  "hub/sagas": m.list(m.saga),
  "hub/flows": m.list(m.flow),
  "hub/governor": m.governor,
  "hub/dlq": m.list(m.message),
  "hub/conflicts": m.list(m.conflict),
  "hub/inbox-events": m.list(m.message),
  "hub/reconciliation-runs": m.list(m.recon),
  "erp/catalogue": m.list(m.product),
  "erp/events": m.list(m.event),
  "erp/orders": m.list(m.order),
  "erp/customers": m.list(m.customer),
})) {
  c.path = name;
  const data = await (name.startsWith("hub") ? hub(c) : erp(c));
  const s = model.safeParse(data);
  console.log(
    name,
    s.success ? "OK" : s.error.issues.map((e) => e.path.join(".")),
  );
  check(s.success);
}
const outcomes = [
  "HTTP 503",
  "HTTP 500",
  "HTTP 429",
  "Read timed out",
  "HTTP 200",
];
for (const [index, expected] of outcomes.entries()) {
  const result = m.result.parse(
    await simulation({
      ...c,
      method: "POST",
      path: "sim/controls/SIM-0" + (index + 1),
      body: { ttlSeconds: 60 },
    }),
  );
  try {
    console.log(result.message);
    check(result.message.startsWith(expected));
  } finally {
    await simulation({
      ...c,
      method: "DELETE",
      path: "sim/controls/" + result.id,
    });
  }
  check(
    m.list(m.effect).parse(await simulation({ ...c, path: "sim/active" })).items
      .length === 0,
  );
}
