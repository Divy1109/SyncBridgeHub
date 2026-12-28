import { useState } from "react";
import type { z } from "zod";
import {
  list,
  message,
  conflict,
  recon,
  flow,
  governor,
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
  useRoute,
  words,
  go,
} from "../app/ui";
import { useRead, useSession } from "../live/client";
function MessageDetail({ m, dlq }: { m: Message; dlq: boolean }) {
  const path = "hub/" + (dlq ? "dlq" : "inbox-events") + "/" + m.id + "/";
  const eligible = m.eligible && m.kind === "ERP command" && !!m.commandId;
  return (
    <Panel title={m.id + " · " + m.kind} action={<Badge value={m.status} />}>
      <div className="pad stack">
        <strong>{m.code}</strong>
        <p>{m.detail}</p>
        <p>{m.at}</p>
        {m.commandId && (
          <div>
            Original command <Copy value={m.commandId} />
          </div>
        )}
        <Link to={"hub/transactions/" + m.correlationId}>
          Related transaction · {m.correlationId} →
        </Link>
        {m.status === "NEW" && dlq && (
          <div className="row">
            {eligible ? (
              <Action
                primary
                label="Replay"
                intent={{ path: path + "replay" }}
                info={
                  "Reuse original command " +
                  m.commandId +
                  ". Verify the ERP effect separately."
                }
              />
            ) : (
              <p>Replay unavailable · requires a valid ERP command.</p>
            )}
            <Action
              label="Discard"
              intent={{ path: path + "discard" }}
              info={"Discard " + m.id + " without processing it."}
            />
          </div>
        )}
        {m.status === "QUARANTINED" && !dlq && (
          <div className="row">
            {["retry", "skip"].map((op) => (
              <Action
                key={op}
                label={words(op)}
                intent={{ path: path + op }}
                info={words(op) + " this quarantined event."}
              />
            ))}
          </div>
        )}
      </div>
    </Panel>
  );
}
function Compare({ c }: { c: z.infer<typeof conflict> }) {
  const [choice, set] = useState("SALESFORCE"),
    [street, edit] = useState(c.salesforce);
  return (
    <Panel title={c.name} action={<Badge value={c.status} />}>
      <div className="pad stack">
        <p>
          Shipping street · {c.policy} · v{c.version}
        </p>
        <Table
          headers={["Base", "Salesforce", "ERP"]}
          rows={[
            [c.base, <mark>{c.salesforce}</mark>, <mark>{c.erp}</mark>],
            ["Edit time", <Time at={c.at} />, <Time at={c.erpAt} />],
          ]}
        />
        {c.status === "OPEN" && (
          <>
            <label>
              Proposed resolution
              <select value={choice} onChange={(e) => set(e.target.value)}>
                <option value="SALESFORCE">Take Salesforce</option>
                <option value="ERP">Take ERP</option>
                <option value="CUSTOM">Custom</option>
              </select>
            </label>
            {choice === "CUSTOM" && (
              <label>
                Shipping street
                <input value={street} onChange={(e) => edit(e.target.value)} />
              </label>
            )}
            <Action
              primary
              label="Resolve conflict"
              intent={{
                path: "hub/conflicts/" + c.id + "/resolution",
                body: {
                  choice,
                  expectedVersion: c.version,
                  ...(choice === "CUSTOM" ? { street } : {}),
                },
              }}
              info={
                "Apply to both records · " +
                (choice === "CUSTOM"
                  ? street
                  : choice === "ERP"
                    ? c.erp
                    : c.salesforce)
              }
            />
          </>
        )}
        {c.customerId && (
          <Link external to={"erp/customers/" + c.customerId}>
            Verify ERP customer ↗
          </Link>
        )}
      </div>
    </Panel>
  );
}
export function Recovery() {
  const { page, id } = useRoute(),
    focus = !useSession().fixtures && id ? "?focus=" + id : "",
    dlq = page === "dlq";
  const mq = useRead(
    dlq ? "hub/dlq" + focus : page === "inbox" ? "hub/inbox-events" : "",
    list(message),
  );
  const cq = useRead(
      page === "conflicts" ? "hub/conflicts" + focus : "",
      list(conflict),
    ),
    rq = useRead(
      page === "reconciliation" ? "hub/reconciliation-runs" + focus : "",
      list(recon),
    ),
    fq = useRead(page === "flows" ? "hub/flows" : "", list(flow)),
    gq = useRead(page === "governor" ? "hub/governor" : "", governor);
  const [share, set] = useState(20);
  if (dlq || page === "inbox")
    return (
      <Data q={mq}>
        {(d) => (
          <Worklist
            title={dlq ? "Dead letters" : "Inbox events"}
            rows={d.items}
            headers={["ID", "Source", "Code", "Status", "Time"]}
            status={(m) => m.status}
            cells={(m) => [
              <Link to={"hub/" + page + "/" + m.id}>{m.id}</Link>,
              m.kind,
              m.code || "—",
              <Badge value={m.status} />,
              <Time at={m.at} />,
            ]}
            detail={(m) => <MessageDetail m={m} dlq={dlq} />}
          />
        )}
      </Data>
    );
  if (page === "conflicts")
    return (
      <Data q={cq}>
        {(d) => (
          <Worklist
            title="Address conflicts"
            rows={d.items}
            headers={["Case", "Customer", "Status", "Time"]}
            status={(c) => c.status}
            cells={(c) => [
              <Link to={"hub/conflicts/" + c.id}>{c.id}</Link>,
              c.name,
              <Badge value={c.status} />,
              <Time at={c.at} />,
            ]}
            detail={(c) => <Compare c={c} />}
          />
        )}
      </Data>
    );
  if (page === "flows")
    return (
      <Data q={fq}>
        {(d) => (
          <Panel title="Processing flows">
            <Table
              headers={[
                "Flow",
                "State",
                "Version",
                "Actor",
                "Reason",
                "Change",
              ]}
              rows={d.items.map((f) => {
                const on = f.state === "RUNNING";
                return [
                  f.id,
                  <Badge value={f.state} />,
                  f.version,
                  f.actor,
                  f.reason,
                  <Action
                    label={on ? "Pause" : "Resume"}
                    intent={{
                      path: "hub/flows/" + f.id + "/state",
                      method: "PUT",
                      body: {
                        state: on ? "PAUSED" : "RUNNING",
                        expectedVersion: f.version,
                      },
                    }}
                    info={(on ? "Hold processing for " : "Resume ") + f.id}
                  />,
                ];
              })}
            />
          </Panel>
        )}
      </Data>
    );
  if (page === "governor")
    return (
      <Data q={gq}>
        {(g) => (
          <Panel
            title={"Salesforce governor · " + g.sharePercent + "% share"}
            action={<Badge value={g.state} />}
          >
            <Table
              headers={["Lane", "Tokens", "Floor", "State"]}
              rows={g.lanes.map((l) => [
                l.name,
                l.tokens,
                l.floor,
                <Badge value={l.state} />,
              ])}
            />
            <div className="pad">
              <Action
                label="Change share"
                intent={{
                  method: "PUT",
                  path: "hub/governor/share",
                  body: { expectedVersion: g.version, sharePercent: share },
                }}
                info={g.sharePercent + "% → " + share + "%"}
              >
                <label>
                  Share (%)
                  <input
                    type="number"
                    required
                    min={5}
                    max={50}
                    value={share}
                    onChange={(e) => set(Number(e.target.value))}
                  />
                </label>
              </Action>
            </div>
          </Panel>
        )}
      </Data>
    );
  if (page === "reconciliation")
    return (
      <Data q={rq}>
        {(d) => (
          <div className="stack">
            <div>
              <Action
                primary
                label="Run comparison"
                intent={{ path: "hub/reconciliation-runs" }}
                info="Compare the synthetic ERP catalogue and price book."
                after={(id) => go("hub/reconciliation/" + id)}
              />
            </div>
            <Worklist
              title="Reconciliation runs"
              rows={d.items}
              headers={["Run", "Time", "Status", "Differences"]}
              cells={(r) => [
                <Link to={"hub/reconciliation/" + r.id}>{r.id}</Link>,
                <Time at={r.at} />,
                <Badge value={r.status} />,
                r.count ?? r.diffs.length,
              ]}
              detail={(r) => (
                <Panel title={r.id + " · Differences"}>
                  <div className="pad stack">
                    <p>{r.skipped} in-flight records excluded</p>
                    {!r.diffs.length && <p>No differences found.</p>}
                    {r.diffs.map((row) => (
                      <div className="stack" key={row.id}>
                        <strong>
                          {row.name} · {row.field}
                        </strong>
                        <p>
                          Salesforce {row.salesforce} · ERP {row.erp} ·{" "}
                          {row.owner} owns this field
                        </p>
                        <Badge value={row.status} />
                        {row.status === "OPEN" && (
                          <div className="row">
                            {["repair", "dismissal"].map((op) => (
                              <Action
                                key={op}
                                label={op === "repair" ? "Repair" : "Dismiss"}
                                intent={{
                                  path:
                                    "hub/reconciliation-diffs/" +
                                    row.id +
                                    "/" +
                                    op,
                                }}
                                info={
                                  op === "repair"
                                    ? "Apply the ERP value."
                                    : "Leave the mismatch unchanged."
                                }
                              />
                            ))}
                          </div>
                        )}
                      </div>
                    ))}
                  </div>
                </Panel>
              )}
            />
          </div>
        )}
      </Data>
    );
  return <Link to="hub">Return to operations</Link>;
}
