import {
  useEffect,
  useRef,
  useState,
  type ReactNode,
  createContext,
  useContext,
} from "react";
import type { UseQueryResult } from "@tanstack/react-query";
import { submit, refresh, useSession, type Intent } from "../live/client";
export const base = "/console/";
export const Location = createContext({
  root: "",
  page: "",
  id: "",
  query: "",
  search: "",
  setSearch: (_value: string) => {},
  offline: false,
});
export const useRoute = () => useContext(Location);
export function go(to: string, replace = false) {
  const url = base + to;
  if (replace) history.replaceState(null, "", url);
  else history.pushState(null, "", url);
  window.dispatchEvent(new Event("popstate"));
  window.scrollTo(0, 0);
}
export function Link({
  to,
  children,
  style = "",
  external = false,
}: {
  to: string;
  children: ReactNode;
  style?: string;
  external?: boolean;
}) {
  const { root, page, query } = useRoute();
  const parent = root + "/" + page;
  if (
    query &&
    !to.includes("?") &&
    (to === parent || to.startsWith(parent + "/"))
  ) {
    to += "?status=" + encodeURIComponent(query);
  }
  return (
    <a
      className={style}
      href={base + to}
      target={external ? "_blank" : undefined}
      rel="noreferrer"
      onClick={(e) => {
        if (external || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey)
          return;
        e.preventDefault();
        go(to);
      }}
    >
      {children}
    </a>
  );
}
const icons = {
  hub: "M3 7l9-5 9 5-9 5z M3 12l9 5 9-5 M3 17l9 5 9-5",
  erp: "M3 7l9-5 9 5v10l-9 5-9-5z M3 7l9 5 9-5 M12 12v10 M7.5 4.5l9 5",
  switch: "M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z",
  refresh: "M20 10a8 8 0 1 0-1 7 M20 4v6h-6",
  play: "M6 3l14 9-14 9z",
  search: "M17 10a7 7 0 1 1-14 0 7 7 0 1 1 14 0 M15 15l6 6",
  alert: "M12 3L2 21h20z M12 9v5 M12 17v.4",
  bolt: "M14 2L4 14h7l-1 8 10-13h-7z",
  cloud: "M6 18a4 4 0 1 1 0-8 6 6 0 1 1 12-1 4.5 4.5 0 1 1 0 9z",
  inbox: "M3 13l4-9h10l4 9v7H3z M3 13h5l2 3h4l2-3h5",
  flow: "M6 7v9m12-9v2a3 3 0 0 1-3 3H9a3 3 0 0 0-3 3 M9 5a3 3 0 1 1-6 0 3 3 0 1 1 6 0 M9 19a3 3 0 1 1-6 0 3 3 0 1 1 6 0 M21 5a3 3 0 1 1-6 0 3 3 0 1 1 6 0",
  activity: "M2 12h5l3-9 4 18 3-9h5",
  clock: "M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0 M12 6v6l4 2",
  copy: "M9 9h12v12H9z M15 6V3H3v12h3",
  down: "M6 9l6 6 6-6",
  arrow: "M4 12h16m-6-6 6 6-6 6",
  close: "M6 6l12 12 M18 6L6 18",
  check: "M4 12l5 5L20 6",
  truck:
    "M2 16V5h12v11H8m6-8h4l4 5v3h-2m-6 0h2 M8 17a2 2 0 1 1-4 0 2 2 0 1 1 4 0 M20 17a2 2 0 1 1-4 0 2 2 0 1 1 4 0",
};
export type SymbolName = keyof typeof icons;
export function Icon({ name, size = 17 }: { name: SymbolName; size?: number }) {
  return (
    <svg
      aria-hidden="true"
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.8"
      strokeLinecap="round"
      strokeLinejoin="round"
    >
      <path d={icons[name]} />
    </svg>
  );
}
export const words = (v: string) =>
  v
    .replaceAll("_", " ")
    .toLowerCase()
    .replace(/^./, (c) => c.toUpperCase());
export const money = (minor: number) =>
  new Intl.NumberFormat("en-IN", {
    style: "currency",
    currency: "INR",
    minimumFractionDigits: minor % 100 ? 2 : 0,
  }).format(minor / 100);
export function Time({ at }: { at: string }) {
  return (
    <time title={at} dateTime={at}>
      {new Date(at).toLocaleTimeString("en-IN", { hour12: false })}
    </time>
  );
}
export function Badge({ value }: { value?: string | null }) {
  const v = value?.toUpperCase() ?? "UNKNOWN";
  const [tone, symbol] = /INACTIVE/.test(v)
    ? ["gray", "–"]
    : /FAILED|CANCELLED|REJECTED|QUARANTINED|NEEDS_ATTENTION|^NEW$|DISCARDED/.test(
          v,
        )
      ? ["red", "×"]
      : /COMPENSAT|DUPLICATE|REPLAYED/.test(v)
        ? ["purple", "↶"]
        : /WAIT|PENDING|PAUSED|OPEN|LIMIT|RETRY|PICKING|HELD|DELAY|LOW/.test(v)
          ? ["amber", "◷"]
          : /DRAFT|UNKNOWN|SKIPPED|NOT SUBMITTED|DISMISSED/.test(v)
            ? ["gray", "–"]
            : ["green", "✓"];
  return (
    <span className={"badge " + tone}>
      {symbol} {words(v)}
    </span>
  );
}
export function Copy({ value }: { value: string }) {
  const [label, set] = useState("Copy");
  return (
    <button
      className="ghost mono"
      title={value}
      aria-label={label + " " + value}
      onClick={() =>
        navigator.clipboard.writeText(value).then(
          () => set("Copied"),
          () => set("Select manually"),
        )
      }
    >
      {value.length > 22 ? value.slice(0, 8) + "…" + value.slice(-4) : value}
      {label === "Copy" ? <Icon name="copy" size={13} /> : label}
    </button>
  );
}
export function Panel({
  title,
  icon,
  action,
  children,
  style = "",
}: {
  title: string;
  icon?: SymbolName;
  action?: ReactNode;
  children: ReactNode;
  style?: string;
}) {
  return (
    <section className={"panel " + style}>
      <header>
        <h3>
          {icon && <Icon name={icon} />}
          {title}
        </h3>
        {action}
      </header>
      {children}
    </section>
  );
}
export function Data<T>({
  q,
  children,
}: {
  q: UseQueryResult<T>;
  children: (data: T) => ReactNode;
}) {
  return (
    <>
      {q.isPending && (
        <div className="pad skeleton" role="status">
          Loading records…
        </div>
      )}
      {q.isError && (
        <div className="warn" role="alert">
          {q.data ? "Stale · " : ""}
          {q.error.message}{" "}
          <button onClick={() => void q.refetch()}>Retry</button>
        </div>
      )}
      {q.data !== undefined && (
        <fieldset disabled={q.isError} className={q.isError ? "stale" : ""}>
          {children(q.data)}
        </fieldset>
      )}
    </>
  );
}
export function Table({
  headers,
  rows,
  empty = "No matching work in this result",
}: {
  headers: string[];
  rows: ReactNode[][];
  empty?: string;
}) {
  return (
    <div className="scroll">
      <table>
        <thead>
          <tr>
            {headers.map((h, i) => (
              <th key={i}>{h}</th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((row, i) => (
            <tr key={i}>
              {row.map((cell, j) => (
                <td key={j}>{cell}</td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
      {!rows.length && <p className="pad">{empty}</p>}
    </div>
  );
}
export function matches(search: string, ...values: unknown[]) {
  return values.join(" ").toLowerCase().includes(search.trim().toLowerCase());
}
export function Modal({
  title,
  children,
  close,
  busy = false,
}: {
  title: string;
  children: ReactNode;
  close: () => void;
  busy?: boolean;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const d = ref.current;
    if (!d) return;
    d.showModal();
    return () => d.close();
  }, []);
  return (
    <dialog
      ref={ref}
      aria-label={title}
      onCancel={(e) => {
        e.preventDefault();
        if (!busy) close();
      }}
    >
      <header>
        <h3>{title}</h3>
        <button
          className="ghost"
          aria-label="Close"
          disabled={busy}
          onClick={close}
        >
          <Icon name="close" />
        </button>
      </header>
      <div className="pad stack">{children}</div>
    </dialog>
  );
}
export const Flash = createContext((_s: string) => {});
type ActionProps = {
  label: string;
  intent: Intent;
  info: ReactNode;
  children?: ReactNode;
  primary?: boolean;
  blocked?: string;
  after?: (id?: string) => void;
};
export function Action({
  label,
  intent,
  info,
  children,
  primary,
  blocked,
  after,
}: ActionProps) {
  const user = useSession(),
    { offline } = useRoute(),
    flash = useContext(Flash);
  const [open, set] = useState(false),
    [reason, setReason] = useState(""),
    [busy, wait] = useState(false),
    [error, fail] = useState(""),
    [preview, show] = useState("");
  const hub = intent.path.startsWith("hub/"),
    dry =
      hub &&
      /\/(replay|discard|resolution|repair|resync|retry|skip|compensation)$/.test(
        intent.path,
      );
  const admin = /discard$|governor\/share|SIM-14/.test(intent.path);
  const lock =
    blocked ||
    (!user.fixtures &&
    ((intent.path.startsWith("salesforce/") &&
      !user.capabilities.includes("salesforce")) ||
      (hub &&
        !intent.path.startsWith("hub/flows/") &&
        !user.capabilities.includes("recovery")) ||
      (intent.path.startsWith("erp/") && !user.capabilities.includes("erp")))
      ? "Read-only window"
      : "") ||
    (offline
      ? "Updates disconnected"
      : user.role === "viewer"
        ? "Read only"
        : admin && user.role !== "admin"
          ? "Admin only"
          : "");
  const close = () => {
    set(false);
    setReason("");
    show("");
    fail("");
  };
  const start = useRef("");
  // Editable fields change locally. Keep the target and optimistic version fixed.
  const signature = JSON.stringify(
    children ? [intent.path, intent.body?.expectedVersion] : intent,
  );
  const stale = open && start.current !== signature;
  async function run() {
    if (busy || lock || stale || error) return;
    wait(true);
    try {
      const data = await submit(
        user,
        {
          ...intent,
          body: { ...intent.body, ...(hub ? { reason: reason.trim() } : {}) },
        },
        dry && !preview,
      );
      if (dry && !preview) show(data.message + " " + (data.risk ?? ""));
      else {
        flash(data.message);
        close();
        after?.(data.id);
      }
    } catch (e) {
      fail((e as Error).message);
      void refresh();
    } finally {
      wait(false);
    }
  }
  return (
    <>
      <button
        className={primary ? "primary" : ""}
        disabled={!!lock}
        onClick={() => {
          start.current = signature;
          set(true);
        }}
      >
        {label}
      </button>
      {lock && <small>{lock}</small>}
      {open && (
        <Modal title={label} busy={busy} close={close}>
          <form
            className="stack"
            onSubmit={(e) => {
              e.preventDefault();
              void run();
            }}
          >
            <fieldset disabled={busy || !!preview} className="stack">
              {children}
              {info}
              {hub && (
                <>
                  <small>
                    {dry
                      ? "Hub preview required"
                      : "Review only · no Hub preview available"}
                    {intent.body?.expectedVersion !== undefined
                      ? " · v" + intent.body.expectedVersion
                      : ""}
                  </small>
                  <label>
                    Reason
                    <textarea
                      required
                      minLength={10}
                      maxLength={500}
                      placeholder="Explain this action in at least 10 characters"
                      value={reason}
                      onChange={(e) => setReason(e.target.value)}
                    />
                  </label>
                </>
              )}
            </fieldset>
            {preview && <div className="note">{preview}</div>}
            {(error || stale || lock) && (
              <div className="warn" role="alert">
                {error || lock || "State changed. Close and review again."}
              </div>
            )}
            <div className="row end">
              <button type="button" disabled={busy} onClick={close}>
                Cancel
              </button>
              <button
                className="primary"
                disabled={
                  !!lock ||
                  busy ||
                  !!error ||
                  stale ||
                  (hub && reason.trim().length < 10)
                }
              >
                {busy
                  ? "Checking…"
                  : dry && !preview
                    ? "Preview"
                    : "Confirm " + label.toLowerCase()}
              </button>
            </div>
          </form>
        </Modal>
      )}
    </>
  );
}
export function Worklist<T extends { id: string }>({
  title,
  rows,
  headers,
  cells,
  status,
  filter,
  detail,
}: {
  title: string;
  rows: T[];
  headers: string[];
  cells: (r: T) => ReactNode[];
  status?: (r: T) => string;
  filter?: (r: T) => string;
  detail?: (r: T) => ReactNode;
}) {
  const { search, id, query, root, page, setSearch } = useRoute();
  const selected = rows.find((r) => r.id === id);
  const shown = rows.filter(
    (r) =>
      (!query || status?.(r) === query) &&
      matches(search, filter ? filter(r) : JSON.stringify(r)),
  );
  const path = root + "/" + page;
  const list = (
    <Panel
      title={title}
      action={
        <div className="row">
          <small>
            {shown.length} of {rows.length} loaded
          </small>
          {status && (
            <select
              aria-label="Filter status"
              value={query}
              onChange={(e) =>
                go(path + (e.target.value ? "?status=" + e.target.value : ""))
              }
            >
              <option value="">All states</option>
              {[
                ...new Set([...rows.map(status), ...(query ? [query] : [])]),
              ].map((v) => (
                <option key={v} value={v}>
                  {words(v)}
                </option>
              ))}
            </select>
          )}
        </div>
      }
    >
      <Table headers={headers} rows={shown.map(cells)} />
      {!shown.length && (
        <div className="pad">
          <button
            onClick={() => {
              setSearch("");
              go(path);
            }}
          >
            Clear filters
          </button>
        </div>
      )}
    </Panel>
  );
  return (
    <div className={id && detail ? "split" : ""}>
      {list}
      {id && detail && (
        <div className="stack">
          <Link to={path + (query ? "?status=" + query : "")}>
            ← Back to worklist
          </Link>
          {selected ? (
            detail(selected)
          ) : (
            <p>Record unavailable in this result.</p>
          )}
        </div>
      )}
    </div>
  );
}
