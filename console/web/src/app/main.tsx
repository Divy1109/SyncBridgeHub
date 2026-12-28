import {
  Component,
  lazy,
  Suspense,
  useEffect,
  useState,
  type ReactNode,
} from "react";
import { z } from "zod";
import { createRoot } from "react-dom/client";
import { QueryClientProvider, useIsFetching } from "@tanstack/react-query";
import {
  status,
  session,
  id,
  list,
  effect,
  type Session,
} from "../../../shared/models";
import { experiments } from "../../../shared/catalogue";
import {
  client,
  Identity,
  logout,
  Problem,
  refresh,
  subscribe,
  useRead,
} from "../live/client";
import {
  base,
  Flash,
  go,
  Icon,
  Link,
  Location,
  words,
  type SymbolName,
} from "./ui";
import "./style.css";
const Reset = lazy(() =>
  import("../settings/Reset").then((m) => ({ default: m.Reset })),
);
const ERP = lazy(() => import("../erp/App")),
  Hub = lazy(() => import("../hub/App")),
  Play = lazy(() => import("../playground/App")),
  Scenarios = lazy(() => import("../scenarios/App")),
  Experiments = lazy(() => import("../simulator/App"));
const labels: Record<string, string> = {
  hub: "SyncBridge Hub",
  erp: "Mock ERP",
  playground: "Playground",
  scenarios: "Scenarios",
  settings: "Settings",
};
const nav: Record<string, (string | string[])[]> = {
  hub: [
    "operations",
    "transactions",
    "sagas",
    ["Queues", "queues", "inbox", "dlq"],
    ["Recovery", "conflicts", "reconciliation", "flows", "governor"],
    "experiments",
  ],
  erp: [
    "today",
    "orders",
    "inventory",
    "customers",
    "products",
    ["More", "prices", "reservations", "events"],
  ],
  other: ["playground", "scenarios", "settings"],
};
const names: Record<string, string> = {
  dlq: "Dead letters",
  inbox: "Inbox",
  experiments: "Experiments",
};
const title = (v: string) => (Object.hasOwn(names, v) ? names[v] : words(v));
function route() {
  const parts = location.pathname.slice(base.length).split("/").filter(Boolean);
  if (parts[0] === "transactions") parts.unshift("hub");
  if (parts[0] === "proofs") parts.unshift("hub");
  const [root = "", page = "", key = ""] = parts;
  const q = new URLSearchParams(location.search).get("status") ?? "";
  return {
    root,
    page,
    id: key,
    query: /^[A-Z_ ]{1,32}$/.test(q) ? q : "",
    invalid: parts.length > 3 || parts.some((p) => !id.safeParse(p).success),
  };
}
class Boundary extends Component<{ children: ReactNode }> {
  state = { failed: false };
  static getDerivedStateFromError() {
    return { failed: true };
  }
  render() {
    return this.state.failed ? (
      <div className="warn">
        Could not open this page.{" "}
        <button onClick={() => location.reload()}>Reload</button>
      </div>
    ) : (
      this.props.children
    );
  }
}
function Chooser() {
  return (
    <div className="choices">
      {(["erp", "hub", "playground"] as const).map((a, i) => (
        <Link style={"choice " + a} to={a} key={a}>
          <div className="logo">
            <Icon name={a === "playground" ? "play" : a} size={24} />
          </div>
          <h2>{labels[a]}</h2>
          <p>
            {
              [
                "Pick orders, check stock and manage shipments.",
                "Inspect transactions, resolve conflicts and replay commands.",
                "Follow a sale across all three systems.",
              ][i]
            }
          </p>
          <Icon name="arrow" />
        </Link>
      ))}
    </div>
  );
}
function LiveSettings() {
  const hub = useRead("hub/status", status);
  const budget = useRead(
    "salesforce/budget",
    z.object({ remaining: z.number().nullable(), at: z.string().optional() }),
  );
  const settings = hub.data?.settings;
  return (
    <>
      <p>
        Local Hub ·{" "}
        {settings
          ? "command retries after " +
            settings.commandRetrySeconds.join(", ") +
            " seconds. Event retries after " +
            settings.eventRetrySeconds.join(", ") +
            " seconds. Reconciliation settles after " +
            settings.settleSeconds +
            " seconds."
          : "timing unavailable"}
      </p>
      <p>
        Console allowance ·{" "}
        {budget.data?.remaining == null
          ? "unknown"
          : budget.data.remaining + " calls remaining at " + budget.data.at}
      </p>
    </>
  );
}
function Shell({ user }: { user: Session }) {
  const [r, set] = useState(route),
    [searches, save] = useState<Record<string, string>>({}),
    [message, flash] = useState(""),
    [offline, disconnect] = useState(false),
    [delayed, delay] = useState<string[]>([]),
    [now, tick] = useState(Date.now),
    [shortcuts, keys] = useState(true),
    [large, zoom] = useState(false);
  const { root, page, id: key } = r,
    own = root === "erp" || root === "hub",
    home = root === "erp" ? "today" : "operations",
    active = page || home;
  const app = Object.hasOwn(labels, root) ? labels[root] : "SyncBridge",
    heading = own ? title(active) : app;
  const searchKey = root + "/" + active,
    search = searches[searchKey] ?? "";
  const effects = useRead("sim/active", list(effect)),
    busy = useIsFetching() > 0;
  const [updated, read] = useState(Date.now);
  useEffect(() => {
    if (!busy) read(Date.now());
  }, [busy]);
  useEffect(() => {
    const back = () => {
      set(route());
      document
        .querySelectorAll("details[open]")
        .forEach((d) => d.removeAttribute("open"));
    };
    const click = (e: MouseEvent) =>
      document.querySelectorAll("details[open]").forEach((d) => {
        if (!d.contains(e.target as Node)) d.removeAttribute("open");
      });
    const timer = setInterval(() => tick(Date.now()), 1000);
    window.addEventListener("popstate", back);
    window.addEventListener("click", click);
    // A hidden tab keeps the changed views and re-reads them once it is visible again.
    const missed = new Set<string>();
    const apply = (prefixes: string[]) => {
      if (user.fixtures) void refresh();
      else
        void client.invalidateQueries({
          predicate: (q) =>
            prefixes.some((p) => String(q.queryKey[0]).startsWith(p)),
        });
    };
    const visible = () => {
      if (document.hidden || !missed.size) return;
      apply([...missed]);
      missed.clear();
    };
    document.addEventListener("visibilitychange", visible);
    const stop = subscribe(
      (prefixes) => {
        if (document.hidden) prefixes.forEach((p) => missed.add(p));
        else apply(prefixes);
      },
      disconnect,
      delay,
    );
    return () => {
      clearInterval(timer);
      document.removeEventListener("visibilitychange", visible);
      stop?.();
      window.removeEventListener("popstate", back);
      window.removeEventListener("click", click);
    };
  }, [user.fixtures]);
  useEffect(() => {
    if (!message) return;
    const timer = setTimeout(() => flash(""), 5500);
    return () => clearTimeout(timer);
  }, [message]);
  useEffect(() => {
    document.title = (key || heading) + " · " + (own ? app : "SyncBridge");
    const keyboard = (e: KeyboardEvent) => {
      if (e.key === "Escape")
        document
          .querySelectorAll("details[open]")
          .forEach((d) => d.removeAttribute("open"));
      if (
        !shortcuts ||
        e.altKey ||
        e.ctrlKey ||
        e.metaKey ||
        document.querySelector("dialog[open]") ||
        (e.target as Element).matches("input,textarea,select")
      )
        return;
      const k = e.key.toLowerCase();
      if (k === "f") {
        e.preventDefault();
        document.querySelector<HTMLInputElement>("#find")?.focus();
      }
      if (k === "?")
        flash("F · Find     N · Next step     R · Latest     Esc · Close");
      if (k === "r")
        document.querySelector<HTMLButtonElement>("#latest")?.click();
      if (k === "n")
        document.querySelector<HTMLButtonElement>("#next")?.click();
    };
    window.addEventListener("keydown", keyboard);
    return () => window.removeEventListener("keydown", keyboard);
  }, [app, key, heading, shortcuts, own]);
  const setSearch = (value: string) =>
    save((old) => ({ ...old, [searchKey]: value }));
  const link = (v: string) => (
    <Link
      key={v}
      style={(own ? active : root) === v ? "current" : ""}
      to={own ? root + (v === home ? "" : "/" + v) : v}
    >
      {title(v)}
    </Link>
  );
  const mark: SymbolName = root === "erp" ? "erp" : "hub";
  const current = effects.data?.items[0];
  const screen = r.invalid ? (
    <p>Invalid link</p>
  ) : root === "erp" ? (
    <ERP />
  ) : root === "hub" ? (
    ["experiments", "proofs"].includes(page) ? (
      <Experiments />
    ) : (
      <Hub />
    )
  ) : root === "playground" ? (
    <Play />
  ) : root === "scenarios" ? (
    user.fixtures ? (
      <Scenarios />
    ) : (
      <div className="panel pad stack">
        Guided scenarios require an exclusive writer.{" "}
        <Link to="hub/experiments">Explore local ERP controls →</Link>
      </div>
    )
  ) : root === "settings" ? (
    <div className="columns">
      <section className="panel pad stack">
        <h3>Workspace</h3>
        <p>
          {user.fixtures
            ? "Synthetic records are shared between local tabs. Restarting the fixture server restores its starting data."
            : "Session active"}{" "}
          · {user.role}
        </p>
        {user.fixtures ? (
          <p>
            Lab {user.lab ? "enabled" : "off"} · Timing preset unavailable · Org
            allowance unknown
          </p>
        ) : (
          <LiveSettings />
        )}
        <label>
          <input
            type="checkbox"
            checked={large}
            onChange={(e) => zoom(e.target.checked)}
          />{" "}
          Presentation mode
        </label>
        <label>
          <input
            type="checkbox"
            checked={shortcuts}
            onChange={(e) => keys(e.target.checked)}
          />{" "}
          Keyboard shortcuts · F search · R latest · N next step · ? help
        </label>
        {current && (
          <Link to="hub/experiments">
            Review and stop the active experiment
          </Link>
        )}
      </section>
      {user.fixtures && <Reset active={current} />}
    </div>
  ) : (
    <Chooser />
  );
  return (
    <Identity.Provider value={user}>
      <Location.Provider value={{ ...r, search, setSearch, offline }}>
        <Flash.Provider value={flash}>
          <div
            className={
              (root === "erp" ? "erp " : "hub ") +
              (large ? "large " : "") +
              (root === "playground" ? "showroom" : "")
            }
          >
            <div className="top">
              <div className="bar">
                <Link style="brand" to={own ? root : ""}>
                  <span className="logo">
                    <Icon name={mark} size={22} />
                  </span>
                  <h1>{own ? app : "SyncBridge"}</h1>
                </Link>
                <nav>
                  {(nav[own ? root : "other"] ?? []).map((v) =>
                    typeof v === "string" ? (
                      link(v)
                    ) : (
                      <details key={v[0]}>
                        <summary
                          className={v.includes(active) ? "current" : ""}
                        >
                          {v[0]} <Icon name="down" size={14} />
                        </summary>
                        <div className="menu">{v.slice(1).map(link)}</div>
                      </details>
                    ),
                  )}
                </nav>
                <details className="switch">
                  <summary>
                    <Icon name="switch" />
                    Switch app <Icon name="down" size={14} />
                  </summary>
                  <div className="menu right">
                    {Object.entries(labels).map(([k, v]) => (
                      <Link key={k} to={k}>
                        {v}
                      </Link>
                    ))}
                    {!user.fixtures && (
                      <button
                        onClick={() =>
                          void logout(user).catch(() =>
                            flash("Sign out failed"),
                          )
                        }
                      >
                        Sign out
                      </button>
                    )}
                  </div>
                </details>
                <Link to="settings" style="avatar">
                  {user.user.username.slice(0, 2).toUpperCase()}
                </Link>
              </div>
            </div>
            <main>
              <div className="toolbar">
                <div>
                  <div className="meta">
                    <span className="tag">
                      {user.fixtures ? "Local fixtures" : user.mode}
                    </span>
                    {offline
                      ? "Disconnected · stale"
                      : busy
                        ? "Reading…"
                        : "Read " +
                          Math.max(0, Math.floor((now - updated) / 1000)) +
                          "s ago"}{" "}
                    · {user.role}
                  </div>
                  <h2>{heading}</h2>
                </div>
                <div className="row">
                  {root === "playground" && (
                    <button aria-pressed={large} onClick={() => zoom(!large)}>
                      {large ? "Exit presentation" : "Present"}
                    </button>
                  )}
                  {own && (
                    <label className="search">
                      <Icon name="search" />
                      <input
                        type="search"
                        id="find"
                        aria-label="Search"
                        placeholder={
                          root === "erp"
                            ? "Search orders, customers, SKUs"
                            : "Find a record or correlation"
                        }
                        value={search}
                        maxLength={96}
                        onChange={(e) => setSearch(e.target.value)}
                        onKeyDown={(e) => {
                          if (e.key === "Enter" && !page && search) {
                            const to =
                              root === "erp" ? "orders" : "transactions";
                            save((old) => ({
                              ...old,
                              [root + "/" + to]: search,
                            }));
                            go(root + "/" + to);
                          }
                        }}
                      />
                      <kbd>F</kbd>
                    </label>
                  )}
                  <button onClick={() => void refresh()}>
                    <Icon name="refresh" />
                    Refresh
                  </button>
                </div>
              </div>
              {current && (
                <div className="warn">
                  <Icon name="bolt" />
                  {experiments.find((e) => e.id === current.simId)?.name ??
                    "External ERP rule"}{" "}
                  ·{" "}
                  {Math.max(
                    0,
                    Math.ceil((Date.parse(current.expiresAt) - now) / 1000),
                  )}
                  s left <Link to="hub/experiments">Review experiment</Link>
                </div>
              )}
              {offline && (
                <div className="warn" role="alert">
                  Updates disconnected. Changes blocked until reconnected.
                </div>
              )}
              {!offline && delayed.length > 0 && (
                <div className="warn" role="status">
                  Live updates delayed · {delayed.join(", ")}. Shown values may
                  be stale.
                </div>
              )}
              <Boundary key={root}>
                <Suspense fallback={<p role="status">Opening {app}…</p>}>
                  <div key={root + "/" + page + "/" + key}>{screen}</div>
                </Suspense>
              </Boundary>
            </main>
            <div role="status" className={message ? "toast" : ""}>
              {message}
            </div>
          </div>
        </Flash.Provider>
      </Location.Provider>
    </Identity.Provider>
  );
}
function App() {
  const [expired, end] = useState(false),
    q = useRead(expired ? "" : "session", session);
  useEffect(() => {
    const stop = () => end(true);
    window.addEventListener("expired", stop);
    return () => window.removeEventListener("expired", stop);
  }, []);
  if (q.data && !expired) return <Shell user={q.data} />;
  const denied = q.error instanceof Problem && q.error.status === 403;
  return (
    <main className="stack">
      <h1>SyncBridge</h1>
      {q.isPending && !expired ? (
        <p>Checking session…</p>
      ) : (
        <>
          <h2>
            {denied
              ? "Access denied"
              : "Follow an order from Salesforce to fulfilment"}
          </h2>
          <p>
            {denied
              ? "A SyncBridge permission set is required."
              : "Inspect the integration, resolve failures and manage shipments in a shared workspace."}
          </p>
          {!denied && (
            <a
              className="primary"
              href={
                "/console/auth/login?returnTo=" +
                encodeURIComponent(route().invalid ? base : location.pathname)
              }
            >
              Sign in with Salesforce
            </a>
          )}
          {q.isError && (
            <button onClick={() => void q.refetch()}>Retry session</button>
          )}
        </>
      )}
    </main>
  );
}
const host = document.getElementById("root");
if (!host) throw Error("Missing root");
createRoot(host).render(
  <QueryClientProvider client={client}>
    <App />
  </QueryClientProvider>,
);
