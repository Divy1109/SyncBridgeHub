import { useState } from "react";
import {
  list,
  saga,
  status,
  message,
  conflict,
  type Saga,
  type Message,
} from "../../../shared/models";
import {
  Action,
  Badge,
  Copy,
  Data,
  Link,
  Panel,
  Table,
  Time,
  Worklist,
  matches,
  useRoute,
  words,
} from "../app/ui";
import { useRead, useSession } from "../live/client";
import { Outcome, Path, Steps, Trace } from "../timeline/Trace";
import { Recovery } from "./Recovery";
const tx = (s: Saga) => "hub/transactions/" + s.correlationId;
function Transactions({ home = false }: { home?: boolean }) {
  const { page, id, search } = useRoute();
  const q = useRead(
    "hub/sagas" + (!useSession().fixtures && id ? "?focus=" + id : ""),
    list(saga),
  );
  const [tab, set] = useState("Overview");
  const heads = [
    "Transaction",
    "Account",
    "Order",
    "Business",
    "Integration",
    "Time",
  ];
  const cells = (s: Saga) => [
    <Link style="mono" to={page === "sagas" ? "hub/sagas/" + s.id : tx(s)}>
      {page === "sagas" ? s.id : s.correlationId}
    </Link>,
    s.name,
    s.orderId ?? "Unknown",
    <Badge value={s.business} />,
    <Badge value={s.status} />,
    <Time at={s.at} />,
  ];
  return (
    <Data q={q}>
      {({ items }) => {
        if (home)
          return (
            <Table
              headers={heads}
              rows={items
                .filter((s) => matches(search, JSON.stringify(s)))
                .slice(0, 7)
                .map(cells)}
            />
          );
        if (!id)
          return (
            <Worklist
              title={page === "sagas" ? "Order sagas" : "Transaction history"}
              rows={items}
              headers={heads}
              cells={cells}
              status={(s) => s.status}
            />
          );
        const record = page === "records",
          s = items.find(
            (r) =>
              (record
                ? r.recordId
                : page === "sagas"
                  ? r.id
                  : r.correlationId) === id,
          );
        if (!s)
          return (
            <p>
              Record unavailable.{" "}
              <Link to="hub/transactions">Return to transactions</Link>
            </p>
          );
        return (
          <div className="stack">
            <div className="between">
              <Link to={page === "sagas" ? "hub/sagas" : "hub/transactions"}>
                ← Back to worklist
              </Link>
              <div className="row">
                {s.orderId && (
                  <Link external to={"erp/orders/" + s.orderId}>
                    Open ERP ↗
                  </Link>
                )}
                {s.recordId && (
                  <Link to={"hub/records/" + s.recordId}>Record history</Link>
                )}
                <Link to={"hub/sagas/" + s.id}>Saga {s.id}</Link>
              </div>
            </div>
            <Panel
              title={s.name + " · " + s.businessKey}
              action={<Copy value={id} />}
            >
              <Outcome s={s} />
              {s.status === "NEEDS_ATTENTION" &&
                !s.orderId &&
                !s.steps.some(
                  (t) => t.id === "S4" && t.status === "SUCCEEDED",
                ) && (
                  <div className="row pad">
                    {["retry", "compensation"].map((op) => (
                      <Action
                        key={op}
                        primary={op === "retry"}
                        label={
                          op === "retry" ? "Retry step" : "Force compensation"
                        }
                        intent={{
                          path: "hub/sagas/" + s.id + "/" + op,
                          body: { expectedVersion: s.version },
                        }}
                        info={
                          op === "retry"
                            ? "Retry with the previous command ID."
                            : "Cancel before the confirmation pivot and report failure to Salesforce."
                        }
                      />
                    ))}
                  </div>
                )}
              <div className="tabs">
                {["Overview", "Steps", "Messages", "Changes", "Evidence"].map(
                  (k) => (
                    <button
                      key={k}
                      aria-pressed={tab === k}
                      onClick={() => set(k)}
                    >
                      {k}
                    </button>
                  ),
                )}
              </div>
              {tab === "Overview" && <Steps s={s} />}
              {tab === "Steps" && (
                <Table
                  headers={[
                    "Step",
                    "Action",
                    "Attempt",
                    "Command ID",
                    "Time",
                    "State",
                  ]}
                  rows={s.steps.map((t) => [
                    t.id,
                    t.name,
                    t.attempt,
                    t.commandId ? <Copy value={t.commandId} /> : "Unavailable",
                    <Time at={t.at} />,
                    <Badge value={t.status} />,
                  ])}
                />
              )}
              {tab === "Messages" && <Related s={s} />}
              {tab === "Changes" && s.recordId && (
                <div className="pad stack">
                  <p>
                    Sync record <Copy value={s.recordId} /> · Opportunity{" "}
                    <Copy value={s.businessKey} />
                  </p>
                  <Action
                    label="Resync record"
                    intent={{
                      path: "hub/sync-records/" + s.recordId + "/resync",
                    }}
                    info={"Request a fresh read for " + s.businessKey + "."}
                  />
                </div>
              )}
              {tab === "Evidence" && <pre>{JSON.stringify(s, null, 2)}</pre>}
            </Panel>
            {record && tab !== "Changes" && (
              <div className="row">
                <Action
                  label="Resync record"
                  intent={{
                    path: "hub/sync-records/" + s.recordId + "/resync",
                  }}
                  info={"Request a fresh read for " + s.businessKey + "."}
                />
              </div>
            )}
            <Trace s={s} record={record} />
          </div>
        );
      }}
    </Data>
  );
}
function Related({ s }: { s: Saga }) {
  const dlq = useRead("hub/dlq", list(message)),
    inbox = useRead("hub/inbox-events", list(message));
  return (
    <>
      {[inbox, dlq].map((q, i) => (
        <Data q={q} key={i}>
          {(d) => (
            <Table
              headers={[i ? "Dead letters" : "Inbox", "Type", "Status"]}
              rows={d.items
                .filter((m) => m.correlationId === s.correlationId)
                .map((m) => [
                  <Link to={"hub/" + (i ? "dlq" : "inbox") + "/" + m.id}>
                    {m.id}
                  </Link>,
                  m.kind,
                  <Badge value={m.status} />,
                ])}
            />
          )}
        </Data>
      ))}
    </>
  );
}
function Operations({ queues = false }: { queues?: boolean }) {
  const q = useRead("hub/status", status),
    dlq = useRead("hub/dlq", list(message)),
    inbox = useRead("hub/inbox-events", list(message)),
    cases = useRead(queues ? "" : "hub/conflicts", list(conflict));
  const { search } = useRoute();
  const sagas = useRead(queues ? "" : "hub/sagas", list(saga));
  const issues = (rows: Message[], path: string) =>
    rows
      .filter(
        (m) =>
          ["NEW", "QUARANTINED"].includes(m.status) &&
          matches(search, m.id, m.kind, m.code),
      )
      .map((m) => ({
        id: m.id,
        title: m.kind,
        detail: m.code,
        at: m.at,
        path: "hub/" + path + "/" + m.id,
      }));
  const work = [
    ...(sagas.data?.items ?? [])
      .filter(
        (s) =>
          s.status === "NEEDS_ATTENTION" && matches(search, JSON.stringify(s)),
      )
      .map((s) => ({
        id: s.id,
        title: "Saga timed out",
        detail: s.name,
        at: s.at,
        path: "hub/sagas/" + s.id,
      })),
    ...issues(dlq.data?.items ?? [], "dlq"),
    ...issues(inbox.data?.items ?? [], "inbox"),
    ...(cases.data?.items ?? [])
      .filter(
        (c) =>
          c.status === "OPEN" &&
          matches(search, c.name, c.id, "address conflict"),
      )
      .map((c) => ({
        id: c.id,
        title: "Address conflict",
        detail: c.name,
        at: c.at,
        path: "hub/conflicts/" + c.id,
      })),
  ].sort((a, b) => a.at.localeCompare(b.at));
  return (
    <div className="stack">
      <Panel
        title={queues ? "Queue backlogs" : "System health"}
        icon="activity"
        action={<Link to="hub/governor">Governor →</Link>}
      >
        <Data q={q}>
          {(s) =>
            queues ? (
              <div className="metrics">
                {Object.entries(s.backlogs).map(([k, v]) => (
                  <Link
                    key={k}
                    to={
                      k.startsWith("inbox") ? "hub/inbox" : "hub/transactions"
                    }
                  >
                    <span>{words(k.replace(/([A-Z])/g, " $1"))}</span>
                    <strong>
                      {k.endsWith("Visible") ? "≈ " : ""}
                      {v ?? "Unknown"}
                    </strong>
                  </Link>
                ))}
              </div>
            ) : (
              <>
                <Path
                  nodes={[
                    ["Listener", s.listener ?? "Unknown", "hub/inbox", "cloud"],
                    [
                      "Inbox",
                      s.backlogs.inboxPending + " pending",
                      "hub/inbox",
                      "inbox",
                    ],
                    ["Order saga", "View steps", "hub/sagas", "hub"],
                    [
                      "Outbox",
                      s.backlogs.outboxPending + " pending",
                      "hub/queues",
                      "flow",
                    ],
                    ["ERP circuit", s.circuit ?? "Unknown", "hub/flows", "erp"],
                  ]}
                />
                <div className="health">
                  {[
                    [s.dlq.open + " dead letters", "dlq"],
                    [
                      s.conflicts.open +
                        (s.conflicts.open === 1 ? " conflict" : " conflicts"),
                      "conflicts",
                    ],
                    [s.flowsPaused + " flows paused", "flows"],
                    ["Governor · " + s.governor, "governor"],
                    [
                      "Last reconciliation · " +
                        (s.lastReconciliation
                          ? new Date(s.lastReconciliation).toLocaleTimeString()
                          : "Unknown"),
                      "reconciliation",
                    ],
                  ].map(([label, to]) => (
                    <Link key={to} to={"hub/" + to}>
                      {label}
                    </Link>
                  ))}
                </div>
              </>
            )
          }
        </Data>
      </Panel>
      <div className={queues ? "stack" : "desk"}>
        <Panel
          title="Needs attention"
          icon="alert"
          action={<small>{work.length} loaded</small>}
        >
          {[dlq, inbox, ...(queues ? [] : [cases, sagas])].map((row, i) =>
            row.isError ? (
              <div className="warn" key={i}>
                Source unavailable{" "}
                <button onClick={() => void row.refetch()}>Retry</button>
              </div>
            ) : null,
          )}
          {work.map((w) => (
            <Link style="issue" key={w.id} to={w.path}>
              <span
                className={"flag " + (w.id.startsWith("CF") ? "amber" : "red")}
              >
                {w.id.startsWith("CF") ? "⇄" : "!"}
              </span>
              <span>
                <b>{w.title}</b>
                <small>
                  {w.detail} · {w.id}
                </small>
              </span>
              <span>›</span>
            </Link>
          ))}
          {!work.length && (
            <p className="pad">No matching work in this result</p>
          )}
        </Panel>
        {queues ? (
          <div className="row">
            <Link style="button" to="hub/inbox">
              Open inbox →
            </Link>
            <Link style="button" to="hub/dlq">
              Open dead letters →
            </Link>
          </div>
        ) : (
          <Panel
            title="Recent transactions"
            icon="clock"
            action={<Link to="hub/transactions">View all →</Link>}
          >
            <Transactions home />
          </Panel>
        )}
      </div>
    </div>
  );
}
export default function Hub() {
  const { page } = useRoute();
  if (!page || page === "operations" || page === "queues")
    return <Operations queues={page === "queues"} />;
  if (["transactions", "sagas", "records"].includes(page))
    return <Transactions />;
  return <Recovery />;
}
