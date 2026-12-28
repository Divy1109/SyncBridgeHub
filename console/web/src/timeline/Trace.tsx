import { useState, useEffect } from "react";
import { history, type Saga, type Entry } from "../../../shared/models";
import { focus, useRead, useSession } from "../live/client";
import {
  Badge,
  Copy,
  Data,
  Icon,
  Link,
  Modal,
  Panel,
  Table,
  Time,
  words,
} from "../app/ui";
export function Steps({ s }: { s: Saga }) {
  const [selected, set] = useState<number>();
  const row = selected === undefined ? undefined : s.steps[selected];
  return (
    <div className="pad stack">
      <div className="steps">
        {["Customer", "Create order", "Reserve", "Confirm", "Write back"].map(
          (name, i) => {
            const code = "S" + (i + 1),
              index = s.steps.findLastIndex((t) => t.id === code),
              item = s.steps[index];
            return (
              <button
                key={name}
                disabled={!item}
                onClick={() => set(index)}
                className={
                  item ? (item.status === "FAILED" ? "bad" : "done") : ""
                }
              >
                <span>
                  {item ? (item.status === "FAILED" ? "×" : "✓") : i + 1}
                </span>
                {name}
                <small>
                  {code}
                  {i === 3 ? " · Pivot" : ""}
                </small>
              </button>
            );
          },
        )}
      </div>
      {s.steps.some((t) => t.id.startsWith("C")) && (
        <div className="row">
          {s.steps.map((t, i) =>
            t.id.startsWith("C") ? (
              <button key={t.id} onClick={() => set(i)}>
                ↶ {t.id} · {t.name}
              </button>
            ) : null,
          )}
        </div>
      )}
      {row && (
        <Modal title={row.name} close={() => set(undefined)}>
          <Badge value={row.status} />
          <p>
            {row.at} · Attempt {row.attempt}
          </p>
          {row.commandId ? (
            <Copy value={row.commandId} />
          ) : (
            <p>No command ID returned.</p>
          )}
        </Modal>
      )}
    </div>
  );
}
export function Trace({ s, record = false }: { s: Saga; record?: boolean }) {
  const session = useSession();
  useEffect(() => {
    if (record) return;
    focus(session, s.correlationId);
    return () => focus(session, null);
  }, [session, record, s.correlationId]);
  const q = useRead(
    record
      ? "hub/sync-records/" + s.recordId + "/timeline"
      : "hub/traces/" + s.correlationId,
    history,
  );
  return (
    <Data q={q}>
      {(d) => <Playback data={d.entries} truncated={d.truncated} />}
    </Data>
  );
}
function Playback({ data, truncated }: { data: Entry[]; truncated: boolean }) {
  const [count, set] = useState<number | null>(null),
    [play, run] = useState(false),
    [speed, pace] = useState(800),
    [entry, inspect] = useState<Entry>();
  // C04 §5 paced playback: while following the latest entry, live arrivals are drawn one at a time at least
  // 400 ms apart, in order and with their real timestamps; reduced motion shows them at once (C07 §5).
  const [shown, show] = useState(data.length);
  useEffect(() => {
    if (count !== null) return;
    const reduced =
      typeof matchMedia === "function" &&
      matchMedia("(prefers-reduced-motion: reduce)").matches;
    if (reduced || shown >= data.length) {
      if (shown !== data.length) show(data.length);
      return;
    }
    const t = setTimeout(() => show(shown + 1), 400);
    return () => clearTimeout(t);
  }, [count, shown, data.length]);
  const visible = count ?? Math.min(shown, data.length);
  useEffect(() => {
    if (play && visible < data.length) {
      const t = setTimeout(() => set(visible + 1), speed);
      return () => clearTimeout(t);
    }
  }, [visible, speed, play, data.length]);
  return (
    <Panel
      title="Timeline"
      icon="clock"
      action={
        <div className="row">
          <small>
            {visible} / {data.length}
          </small>
          <select
            aria-label="Playback speed"
            value={speed}
            onChange={(e) => pace(Number(e.target.value))}
          >
            <option value={1600}>0.5×</option>
            <option value={800}>1×</option>
            <option value={400}>2×</option>
          </select>
          <button
            onClick={() => {
              if (visible >= data.length) {
                set(1);
                run(true);
              } else run(!play);
            }}
          >
            {visible >= data.length ? "Play" : play ? "Pause" : "Resume"}
          </button>
          <button
            id="next"
            disabled={visible >= data.length}
            onClick={() => {
              run(false);
              set(visible + 1);
            }}
          >
            Step
          </button>
          <button
            id="latest"
            onClick={() => {
              run(false);
              set(null);
              show(data.length);
            }}
          >
            Latest
          </button>
        </div>
      }
    >
      {truncated && (
        <div className="warn">
          Incomplete history · earlier or later evidence may be missing.
        </div>
      )}
      <Table
        headers={["Time", "Observation", "Source", "Result", "Evidence"]}
        rows={data
          .slice(0, visible)
          .map((t) => [
            <Time at={t.at} />,
            t.summary,
            words(t.kind),
            <Badge value={t.status} />,
            <button onClick={() => inspect(t)}>Inspect</button>,
          ])}
      />
      {entry && (
        <Modal title={words(entry.kind)} close={() => inspect(undefined)}>
          <p>{entry.summary}</p>
          <Copy value={entry.ref} />
          <pre>{JSON.stringify(entry, null, 2)}</pre>
          {entry.correlationId && (
            <Link to={"hub/transactions/" + entry.correlationId}>
              Open transaction →
            </Link>
          )}
        </Modal>
      )}
    </Panel>
  );
}
export function Outcome({ s }: { s: Saga }) {
  return (
    <div className="pad stack">
      <div className="row">
        Business <Badge value={s.business} /> Integration{" "}
        <Badge value={s.status} />
      </div>
      <p>{s.detail}</p>
    </div>
  );
}
export function Path({
  nodes,
}: {
  nodes: [string, string, string, "cloud" | "inbox" | "hub" | "flow" | "erp"][];
}) {
  return (
    <div className="path">
      {nodes.map(([label, status, to, icon], i) => (
        <Link key={label} to={to}>
          <span className={"node n" + i}>
            <Icon name={icon} size={21} />
          </span>
          <span>
            <b>{label}</b>
            <small>{status}</small>
          </span>
        </Link>
      ))}
    </div>
  );
}
