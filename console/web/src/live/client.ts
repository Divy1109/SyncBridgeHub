import { progress } from "../../../shared/scenarios";
import { createContext, useContext } from "react";
import { QueryClient, useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { result, type Fields, type Session } from "../../../shared/models";
export const client = new QueryClient({
  defaultOptions: {
    queries: {
      retry: false,
      staleTime: 0,
      refetchOnWindowFocus: false,
      gcTime: 0,
    },
    mutations: { retry: false },
  },
});
export const Identity = createContext<Session | null>(null);
export function useSession() {
  const session = useContext(Identity);
  if (!session) throw Error("No session");
  return session;
}
const base = "/console/api/v1/";
export class Problem extends Error {
  constructor(
    public status: number,
    detail: string,
  ) {
    super(detail);
  }
}
export function expire() {
  client.clear();
  window.dispatchEvent(new Event("expired"));
}
let active = false;
for (const event of ["pointerdown", "keydown"])
  window.addEventListener(
    event,
    () => {
      active = true;
    },
    { passive: true },
  );
async function request<T>(
  path: string,
  schema: z.ZodType<T>,
  init: RequestInit,
) {
  const headers = new Headers(init.headers);
  if (active && !document.hidden) {
    headers.set("X-Console-Active", "1");
    active = false;
  }
  if (!headers.has("X-Correlation-Id"))
    headers.set("X-Correlation-Id", crypto.randomUUID());
  const response = await fetch(base + path, {
    ...init,
    headers,
    cache: "no-store",
    credentials: "same-origin",
    redirect: "error",
  });
  if (response.status === 401 && path !== "session") expire();
  if (!response.ok) {
    const issue = z
      .object({ detail: z.string().max(300) })
      .safeParse(await response.json().catch(() => null));
    throw new Problem(
      response.status,
      response.status === 403
        ? "Access denied"
        : response.status === 429
          ? "Rate limit reached. Retry later."
          : response.status >= 500 && init.method
            ? "Outcome unknown · check source"
            : (issue.data?.detail ?? "Source unavailable"),
    );
  }
  return schema.parse(await response.json());
}
export function useRead<T>(path: string, schema: z.ZodType<T>) {
  return useQuery({
    queryKey: [path],
    queryFn: ({ signal }) => request(path, schema, { signal }),
    enabled: !!path,
  });
}
export type Intent = {
  path: string;
  method?: "POST" | "DELETE" | "PUT" | "PATCH";
  body?: Fields;
};
export async function submit(
  session: Session,
  intent: Intent,
  preview = false,
) {
  try {
    const data = await request(
      intent.path + (preview ? "?dryRun=true" : ""),
      result,
      {
        method: intent.method ?? "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Console-CSRF": session.csrfToken,
          "X-Correlation-Id": crypto.randomUUID(),
          "Idempotency-Key": crypto.randomUUID(),
        },
        body: JSON.stringify(intent.body ?? {}),
      },
    );
    if (!preview) await refresh();
    return data;
  } catch (e) {
    if (e instanceof Problem) throw e;
    throw Error("Outcome unknown · check source");
  }
}
export const refresh = () =>
  client.invalidateQueries({ predicate: (q) => q.queryKey[0] !== "session" });
const everything = ["hub/", "erp/", "sim/"];
const prefixes = (e: Event) => {
  const data = z
    .object({ invalidate: z.array(z.string().max(120)).max(10).optional() })
    .safeParse(JSON.parse((e as MessageEvent<string>).data || "{}"));
  return data.success ? (data.data.invalidate ?? everything) : everything;
};
const watched: { stream?: string; correlation: string | null; csrf?: string } =
  {
    correlation: null,
  };
async function sendFocus() {
  if (!watched.stream || !watched.csrf) return;
  await fetch(base + "stream/focus", {
    method: "PUT",
    headers: {
      "Content-Type": "application/json",
      "X-Console-CSRF": watched.csrf,
      "X-Correlation-Id": crypto.randomUUID(),
    },
    body: JSON.stringify({
      streamId: watched.stream,
      correlationId: watched.correlation,
    }),
  }).catch(() => undefined);
}
/** CAPI-06: tells the observer which transaction this tab shows, so its trace is polled faster. */
export function focus(session: Session, correlation: string | null) {
  watched.csrf = session.csrfToken;
  watched.correlation = correlation;
  if (!session.fixtures) void sendFocus();
}
/** CEVT events name the views that changed; the tab re-reads only those through its own session. */
export function subscribe(
  onChange: (prefixes: string[]) => void,
  offline: (value: boolean) => void,
  delayed: (sources: string[]) => void = () => undefined,
) {
  let stream: EventSource,
    retry: ReturnType<typeof setTimeout> | undefined,
    wait = 5000,
    stopped = false;
  function connect() {
    stream = new EventSource(base + "stream");
    const changed = (e: Event) => onChange(prefixes(e));
    for (const event of [
      "changed",
      "status",
      "trace",
      "saga",
      "dlq",
      "conflicts",
      "governor",
      "flows",
      "recon",
      "erp",
      "snapshot",
    ])
      stream.addEventListener(event, changed);
    stream.addEventListener("ready", (e) => {
      const ready = z
        .object({ streamId: z.uuid() })
        .safeParse(JSON.parse((e as MessageEvent<string>).data || "{}"));
      watched.stream = ready.data?.streamId;
      if (watched.correlation) void sendFocus();
    });
    // CEVT-10: a heartbeat names sources whose last read failed; it never refreshes their data (CFR-19).
    stream.addEventListener("health", (e) => {
      const health = z
        .object({
          sources: z.record(
            z.string().max(20),
            z.object({ error: z.string().max(40).nullable() }),
          ),
        })
        .safeParse(JSON.parse((e as MessageEvent<string>).data || "{}"));
      if (health.success)
        delayed(
          Object.entries(health.data.sources)
            .filter(([, v]) => v.error)
            .map(([k, v]) => k + " " + v.error),
        );
    });
    stream.addEventListener("session-expired", expire);
    stream.onerror = () => {
      offline(true);
      // A refused stream (401 after a sign-out, or a BFF restart) is closed for good by the browser:
      // try again with a growing delay so the tab recovers once a session exists again.
      if (stream.readyState === EventSource.CLOSED && !stopped) {
        retry = setTimeout(connect, wait);
        wait = Math.min(wait * 2, 60000);
      }
    };
    stream.onopen = () => {
      wait = 5000;
      offline(false);
      onChange(everything);
    };
  }
  connect();
  return () => {
    stopped = true;
    clearTimeout(retry);
    stream.close();
  };
}
export async function logout(session: Session) {
  const res = await fetch("/console/auth/logout", {
    method: "POST",
    headers: {
      "X-Console-CSRF": session.csrfToken,
      "Idempotency-Key": crypto.randomUUID(),
    },
  });
  if (!res.ok) throw Error("Sign out failed");
  expire();
}

export function checkpoint(session: Session, path: string, index: number) {
  return request(path, progress, {
    method: "POST",
    body: JSON.stringify({ index }),
    headers: {
      "Content-Type": "application/json",
      "X-Console-CSRF": session.csrfToken,
      "X-Correlation-Id": crypto.randomUUID(),
      "Idempotency-Key": crypto.randomUUID(),
    },
  });
}
