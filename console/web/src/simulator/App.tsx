import { useState } from "react";
import { control, effect, event, list } from "../../../shared/models";
import {
  Action,
  Data,
  Link,
  Panel,
  Table,
  go,
  matches,
  useRoute,
} from "../app/ui";
import { useRead, useSession } from "../live/client";
export default function Simulator() {
  const { page, id, search } = useRoute(),
    user = useSession();
  const enabled = user.fixtures || user.capabilities.includes("faults");
  const active = useRead("sim/active", list(effect)),
    events = useRead(
      id === "SIM-08" || id === "SIM-09" ? "erp/events?limit=100" : "",
      list(event),
    );
  const [ttl, set] = useState(300),
    [eventId, pick] = useState("");
  const catalogue = useRead("sim/catalogue", list(control));
  const experiments = catalogue.data?.items ?? [];
  const item = experiments.find((e) => e.id === id);
  if (!catalogue.data || catalogue.isError)
    return <Data q={catalogue}>{() => null}</Data>;
  if (page === "proofs")
    return (
      <Panel title={item?.name ?? "Recorded proof"}>
        <div className="pad stack">
          <strong>Recorded · not live</strong>
          <p>
            Evidence pending · {item?.mechanism}. No dated, scrubbed recording
            is available for playback.
          </p>
          <Link to="hub/experiments">← Experiments</Link>
        </div>
      </Panel>
    );
  const eventRequired = ["SIM-08", "SIM-09"].includes(id),
    temporary = [
      "SIM-01",
      "SIM-02",
      "SIM-03",
      "SIM-04",
      "SIM-05",
      "SIM-06",
      "SIM-12",
      "SIM-14",
    ].includes(id);
  const next: Record<string, string> = {
    "SIM-07": "hub/experiments/SIM-07",
    "SIM-10": "hub/conflicts",
    "SIM-11": "hub/reconciliation",
    "SIM-13": "hub/dlq",
    "SIM-14": "hub/governor",
    "SIM-08": "hub/transactions",
    "SIM-09": "hub/transactions",
  };
  return (
    <div className="stack">
      {!user.fixtures && (
        <div className="note">
          {user.capabilities.includes("salesforce")
            ? "Rules affect new local order requests."
            : "Read-only window. Each test calls the isolated ERP product endpoint and shows its actual response. No order is submitted."}{" "}
          Rules expire in the ERP.
        </div>
      )}
      {!item && user.fixtures && (
        <div className="row">
          <b>Presets</b>
          {["01", "07", "06", "14"].map((n, i) => (
            <Link key={n} style="button" to={"hub/experiments/SIM-" + n}>
              {
                ["ERP down", "Stock shortage", "Lost in the post", "Busy org"][
                  i
                ]
              }
            </Link>
          ))}
        </div>
      )}
      <Data q={active}>
        {(d) => (
          <>
            {d.items.map((e) => (
              <Panel key={e.id} title={"Active · " + e.simId}>
                <div className="pad between">
                  <span>
                    {e.owned
                      ? user.fixtures
                        ? "This fixture workspace"
                        : "Your local ERP rule"
                      : "External"}{" "}
                    · expires {e.expiresAt}
                    {e.observation && <strong> · {e.observation}</strong>}
                  </span>
                  <Link external to="playground">
                    {user.fixtures
                      ? "Try an order in Playground ↗"
                      : "Open Playground ↗"}
                  </Link>
                  {e.owned && enabled && (
                    <Action
                      label="Stop experiment"
                      intent={{
                        method: "DELETE",
                        path: "sim/controls/" + e.id,
                      }}
                      info={
                        "Remove only " + e.id + ". Pending orders may resume."
                      }
                    />
                  )}
                </div>
              </Panel>
            ))}
            {item && (
              <Panel
                title={item.name}
                action={<Link to="hub/experiments">All controls</Link>}
              >
                <div className="pad stack">
                  <p>
                    {item.mechanism} · {item.description}
                  </p>
                  {user.fixtures && id === "SIM-10" && (
                    <p>
                      Review the open fixture conflict first. A new conflict is
                      created only after resolution.
                    </p>
                  )}
                  {user.fixtures && id === "SIM-07" && (
                    <p>
                      Sets on-hand stock for SKU-SEAL-005 to six. Create an
                      order for ten seals in{" "}
                      <Link external to="playground">
                        Playground ↗
                      </Link>
                      .
                    </p>
                  )}
                  {item.tier === "Recorded" ? (
                    <Link to={"hub/proofs/" + id}>Review evidence →</Link>
                  ) : item.tier === "Lab" ? (
                    <p>Unavailable · requires an isolated Toxiproxy lab.</p>
                  ) : (
                    <>
                      {temporary && (
                        <label>
                          Expiry in seconds (30–1,800)
                          <input
                            type="number"
                            min={30}
                            max={1800}
                            value={ttl}
                            onChange={(e) => set(Number(e.target.value))}
                          />
                        </label>
                      )}
                      {eventRequired && (
                        <Data q={events}>
                          {(data) => (
                            <label>
                              Order event
                              <select
                                value={eventId}
                                onChange={(e) => pick(e.target.value)}
                              >
                                <option value="">Select an event</option>
                                {data.items
                                  .filter((e) => e.aggregate.startsWith("SO-"))
                                  .map((e) => (
                                    <option key={e.id} value={e.id}>
                                      {e.id} · {e.aggregate} v{e.version}
                                    </option>
                                  ))}
                              </select>
                            </label>
                          )}
                        </Data>
                      )}
                      <Action
                        primary
                        label="Run simulation"
                        blocked={
                          !enabled || !item.available
                            ? "Live control requires approved isolation."
                            : d.items.length
                              ? "Stop the current experiment first."
                              : eventRequired && !eventId
                                ? "Choose an event."
                                : temporary &&
                                    (!Number.isInteger(ttl) ||
                                      ttl < 30 ||
                                      ttl > 1800)
                                  ? "Check expiry."
                                  : undefined
                        }
                        intent={{
                          path: "sim/controls/" + id,
                          body: { ttlSeconds: ttl, eventId },
                        }}
                        info={
                          <>
                            <b>
                              {user.fixtures
                                ? "Local fixture only"
                                : user.capabilities.includes("salesforce")
                                  ? "Isolated local ERP · POST /orders"
                                  : "Isolated local ERP · GET product"}{" "}
                              · {item.name}
                            </b>
                            <p>{item.description}</p>
                            <p>
                              {temporary
                                ? "Expires after " + ttl + "s or on stop."
                                : "One-time change. Fixture records are retained."}
                            </p>
                          </>
                        }
                        after={() => go(next[id] ?? "hub/experiments")}
                      />
                    </>
                  )}
                </div>
              </Panel>
            )}
          </>
        )}
      </Data>
      {!item &&
        ["Live", "Lab", "Recorded"].map((tier) => (
          <Panel
            key={tier}
            title={tier === "Live" ? "Live controls · simulated locally" : tier}
            icon="bolt"
          >
            <Table
              headers={[
                "Control",
                "Mechanism",
                "What to watch",
                "Availability",
              ]}
              rows={experiments
                .filter(
                  (e) =>
                    e.tier === tier &&
                    matches(search, e.id, e.name, e.mechanism),
                )
                .map((e) => [
                  <Link to={"hub/experiments/" + e.id}>
                    {e.id} · {e.name}
                  </Link>,
                  e.mechanism,
                  e.description,
                  e.available && enabled
                    ? user.fixtures
                      ? "Fixture only"
                      : "Local ERP"
                    : tier === "Recorded"
                      ? "Evidence pending"
                      : "Unavailable",
                ])}
            />
          </Panel>
        ))}
    </div>
  );
}
