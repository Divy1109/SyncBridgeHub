import { z } from "zod";
import {
  check,
  Issue,
  listOf,
  local,
  masked,
  object,
  rows,
  uuid,
  type Context,
} from "./core.ts";
const steps = [
  "ENSURE_CUSTOMER",
  "CREATE_ORDER",
  "RESERVE_STOCK",
  "CONFIRM_ORDER",
  "WRITE_BACK",
];
function code(name: string) {
  const i = steps.indexOf(name);
  return i >= 0
    ? "S" + (i + 1)
    : name === "CANCEL_ORDER"
      ? "C2"
      : name === "RELEASE_STOCK"
        ? "C3"
        : name;
}
function map(v: unknown) {
  return object.safeParse(v).data ?? {};
}
export async function hub(c: Context) {
  const path = c.path.slice(4);
  if (c.method !== "GET") return mutate(c, path);
  const read = (p: string) =>
    local(c, "/api/v1/" + p).then((v) => object.parse(v));
  const list = (p: string) => read(p).then(listOf);
  switch (path) {
    case "status": {
      const d = await read("status"),
        b = map(d.backlogs);
      return {
        listener: map(d.listener).leader ?? null,
        circuit: map(d.erpCircuit).state ?? null,
        backlogs: { ...b, outboxPending: b.outboxUnpublished },
        dlq: d.dlq,
        conflicts: d.conflicts,
        governor: map(d.governor).state,
        lastReconciliation: map(d.lastReconciliation).completedAt ?? null,
        flowsPaused: rows.parse(d.flows).filter((f) => f.state === "PAUSED")
          .length,
        settings: d.settings,
      };
    }
    case "governor": {
      const d = await read(path);
      return {
        state: d.state,
        sharePercent: d.sharePercent,
        version: d.version ?? 0,
        lanes: rows.parse(d.lanes).map((l) => ({
          name: l.lane,
          tokens: Math.floor(Number(l.tokens)),
          floor: 0,
          state: l.acquiring ? "OPEN" : "PAUSED",
        })),
      };
    }
    case "flows":
      return {
        items: (await list(path)).map((f) => ({
          id: f.flowId,
          reason: f.reason ?? "",
          state: f.state,
          version: f.version,
          actor: masked(c.actor, f.changedBy),
        })),
      };
    case "sagas": {
      const key = c.query.get("businessKey");
      const focus = c.query.get("focus");
      const filter = key
        ? "?businessKey=" +
          z
            .string()
            .regex(/^006\w{15}$/)
            .parse(key)
        : "";
      const [sagas, records] = await Promise.all([
        list(path + filter),
        list("sync-records?entity=opportunity" + (key ? "&sfId=" + key : "")),
      ]);
      return {
        items: await Promise.all(
          sagas.map(async (s) => {
            const r = records.find((r) => r.sfId === s.businessKey);
            const detail =
              key || (focus && [s.id, r?.id, s.correlationId].includes(focus))
                ? await read("sagas/" + uuid.parse(s.id))
                : s;
            const ctx = map(detail.context);
            return {
              id: s.id,
              businessKey: s.businessKey,
              recordId: r?.id ?? null,
              correlationId: s.correlationId,
              name: masked(
                c.actor,
                map(ctx.order).customerName ?? s.businessKey,
              ),
              orderId: ctx.erpOrderId ?? r?.erpId ?? null,
              status: s.status,
              business:
                s.status === "COMPENSATED"
                  ? "Cancelled"
                  : s.pivotPassed
                    ? "Confirmed"
                    : "Pending",
              detail: masked(
                c.actor,
                s.failureReason ?? s.currentStep ?? s.status,
              ),
              version: s.version,
              at: s.updatedAt,
              steps: rows.parse(detail.steps ?? []).map((t) => ({
                id: code(String(t.step)),
                name: t.step,
                status: t.status,
                attempt: t.attempt,
                commandId: t.commandId ?? null,
                at: t.completedAt ?? t.dispatchedAt ?? s.updatedAt,
              })),
            };
          }),
        ),
      };
    }
    case "dlq":
    case "inbox-events": {
      const dlq = path === "dlq",
        source = dlq ? "dlq-messages" : path;
      return {
        items: await Promise.all(
          (await list(source)).map(async (m) => {
            const command = dlq && m.queue === "commands";
            const d =
              command && c.query.get("focus") === m.id
                ? await read(source + "/" + uuid.parse(m.id))
                : m;
            return {
              id: String(m.id),
              kind: command ? "ERP command" : (m.messageType ?? m.eventType),
              status: m.status,
              at: m.ingestedAt ?? m.receivedAt,
              correlationId: m.correlationId,
              code: m.lastFailureCode ?? m.lastErrorCode ?? "",
              commandId: d.commandId ?? null,
              eligible: command && m.status === "NEW",
              detail: masked(
                c.actor,
                m.outcomeNote ?? m.messageType ?? m.entity ?? "",
              ),
            };
          }),
        ),
      };
    }
    case "conflicts":
      return {
        items: await Promise.all(
          (await list(path)).map(async (r) => {
            const d =
              c.query.get("focus") === r.id
                ? await read("conflicts/" + uuid.parse(r.id))
                : r;
            const show = (v: unknown) =>
              masked(c.actor, JSON.stringify(v ?? null));
            return {
              id: r.id,
              name: r.caseType,
              status: r.status,
              version: r.version,
              base: show(d.base),
              salesforce: show(d.salesforce),
              erp: show(d.erp),
              policy: r.strategyApplied ?? r.fieldGroup ?? "",
              at: map(d.salesforce).sourceTs ?? r.createdAt,
              erpAt: map(d.erp).sourceTs ?? r.createdAt,
              customerId: null,
            };
          }),
        ),
      };
    case "reconciliation-runs":
      return {
        items: await Promise.all(
          (await list(path)).map(async (r) => {
            const diffs =
              c.query.get("focus") === r.id
                ? await list(path + "/" + uuid.parse(r.id) + "/diffs")
                : [];
            return {
              id: r.id,
              status: r.status,
              at: r.startedAt,
              count: r.diffsFound,
              skipped: r.skippedInFlight ?? 0,
              diffs: diffs.map((d) => ({
                id: d.id,
                name: d.diffType,
                status: d.status,
                owner: d.repairAction ?? "",
                salesforce: masked(
                  c.actor,
                  JSON.stringify(map(d.details).salesforce),
                ),
                erp: masked(c.actor, JSON.stringify(map(d.details).erp)),
                field: d.fieldGroup ?? d.entity,
                productId: d.erpId ?? null,
              })),
            };
          }),
        ),
      };
    default: {
      const [, id] = path.split("/");
      if (
        path === "traces/" + id ||
        path === "sync-records/" + id + "/timeline"
      ) {
        uuid.parse(id);
        const d = await read(path);
        return {
          truncated: d.truncated ?? false,
          entries: rows.parse(d.entries).map((e) => ({
            at: e.at,
            kind: e.kind,
            ref: e.ref,
            summary: masked(c.actor, e.summary),
            status: e.status,
            correlationId: e.correlationId ?? undefined,
          })),
        };
      }
      throw new Issue(404, "Unknown Hub read");
    }
  }
}
async function mutate(c: Context, path: string) {
  const [kind, id, op, ...extra] = path.split("/");
  check(kind && !extra.length && c.cfg.act, 403);
  const b = object.parse(c.body);
  const body: Record<string, unknown> = {
    reason: z.string().trim().min(10).max(500).parse(b.reason),
  };
  const version = () => z.int().nonnegative().parse(b.expectedVersion);
  const preview = c.query.get("dryRun") === "true";
  let target = path;
  if (
    c.method === "PUT" &&
    kind === "flows" &&
    op === "state" &&
    id &&
    /^[a-z0-9-]{1,50}$/.test(id)
  ) {
    Object.assign(body, {
      state: z.enum(["PAUSED", "RUNNING"]).parse(b.state),
      expectedVersion: version(),
    });
  } else if (c.method === "PUT" && path === "governor/share") {
    check(c.actor.role === "admin" && c.cfg.writes, 403);
    Object.assign(body, {
      sharePercent: z.int().min(5).max(50).parse(b.sharePercent),
      expectedVersion: version(),
    });
  } else {
    check(c.method === "POST" && c.cfg.writes, 403);
    if (path === "reconciliation-runs") body.scope = ["product", "price"];
    else if (
      kind === "inbox-events" &&
      id &&
      /^\d+$/.test(id) &&
      (op === "retry" || op === "skip")
    )
      target = path;
    else {
      uuid.parse(id);
      if (kind === "dlq" && (op === "replay" || op === "discard")) {
        check(op !== "discard" || c.actor.role === "admin", 403);
        target = "dlq-messages/" + id + "/" + op;
      } else if (kind === "sagas" && (op === "retry" || op === "compensation"))
        body.expectedVersion = version();
      else if (kind === "sync-records" && op === "resync")
        body.direction = "SF_TO_ERP";
      else if (kind === "conflicts" && op === "resolution") {
        body.expectedVersion = version();
        body.resolution =
          "TAKE_" + z.enum(["SALESFORCE", "ERP"]).parse(b.choice);
      } else if (!(
        kind === "reconciliation-diffs" &&
        (op === "repair" || op === "dismissal")
      ))
        throw new Issue(404, "Unknown action");
    }
  }
  check(!preview || (c.method === "POST" && op && op !== "dismissal"));
  const result = object.parse(
    await local(
      c,
      "/api/v1/" + target + (preview ? "?dryRun=true" : ""),
      c.method,
      body,
    ),
  );
  if (preview) {
    check(result.allowed === true, 409, "Hub blocked the action");
    return {
      message: z.array(z.string()).parse(result.effects).join(" "),
      risk: String(result.risk ?? ""),
    };
  }
  return {
    message: String(
      result.warning ??
        result.status ??
        result.state ??
        "Hub accepted the request",
    ),
    id: result.id ?? result.runId,
  };
}
