import { required } from "./required.ts";
import type { Plugin } from "vite";
import type { ServerResponse } from "node:http";
import { Run } from "./scenarios.ts";
import { scenarios } from "../shared/scenarios.ts";
import { Store } from "./store.ts";
import { z } from "zod";
export function fixturePlugin(): Plugin {
  return {
    name: "isolated-local-console",
    apply: "serve",
    configureServer(server) {
      const runs = new Map<string, Run>();
      const store = new Store(),
        streams = new Set<ServerResponse>(),
        csrfToken = crypto.randomUUID();
      const results = new Map<string, { intent: string; result: unknown }>();
      function notify() {
        for (const res of streams) res.write("event: changed\ndata: {}\n\n");
      }
      const timer = setInterval(() => {
        if (store.expire()) notify();
      }, 1000);
      server.httpServer?.once("close", () => clearInterval(timer));
      server.middlewares.use("/console/api/v1", async (req, res) => {
        const url = new URL(required(req.url), "http://localhost"),
          path = url.pathname.slice(1);
        res.setHeader("Content-Type", "application/json");
        res.setHeader("Cache-Control", "no-store");
        try {
          if (store.expire()) notify();
          if (req.method === "GET") {
            if (path === "session")
              return void res.end(
                JSON.stringify({
                  user: { id: "local", username: "Local operator" },
                  role: "admin",
                  capabilities: ["fixtures"],
                  lab: false,
                  mode: "local",
                  fixtures: true,
                  csrfToken,
                }),
              );
            if (path === "stream") {
              res.setHeader("Content-Type", "text/event-stream");
              res.write(": ready\n\n");
              streams.add(res);
              res.on("close", () => streams.delete(res));
              return;
            }
            return void res.end(JSON.stringify(store.read(path)));
          }
          if (
            req.headers["x-console-csrf"] !== csrfToken ||
            req.headers.origin !== "http://" + req.headers.host
          ) {
            res.statusCode = 403;
            res.end("{}");
            return;
          }
          let raw = "";
          for await (const chunk of req) {
            raw += chunk;
            if (raw.length > 65536) throw Error("Request too large");
          }
          const body = z.record(z.string(), z.unknown()).parse(JSON.parse(raw)),
            key = z.uuid().parse(req.headers["idempotency-key"]);
          const intent = req.method + url.href + raw,
            previous = results.get(key);
          if (previous) {
            if (previous.intent !== intent) throw Error("Intent changed");
            res.end(JSON.stringify(previous.result));
            return;
          }
          const dry = url.searchParams.get("dryRun") === "true";
          let result: unknown;
          const [group, code = "", action] = path.split("/");
          if (
            group === "scenarios" &&
            action === "runs" &&
            scenarios.some((s) => s.id === code)
          ) {
            const run = new Run(code);
            runs.set(run.id, run);
            if (runs.size > 20) runs.delete(required(runs.keys().next().value));
            result = run.state();
          } else if (group === "scenario-runs" && runs.has(code)) {
            if (req.method === "DELETE") {
              runs.delete(code);
              result = { message: "Run stopped" };
            } else result = required(runs.get(code)).advance(body.index);
          } else result = store.write(path, required(req.method), body, dry);
          results.set(key, { intent, result: structuredClone(result) });
          if (results.size > 500)
            results.delete(required(results.keys().next().value));
          res.end(JSON.stringify(result));
          if (!dry) notify();
        } catch (e) {
          res.statusCode = 409;
          res.end(
            JSON.stringify({
              detail:
                e instanceof Error && !(e instanceof z.ZodError)
                  ? e.message
                  : "Check the input and review again.",
            }),
          );
        }
      });
    },
  };
}
