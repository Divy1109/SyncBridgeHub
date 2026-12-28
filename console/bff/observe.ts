// CTS-016, CTS-017 against the local stack: run the observer for 40 s with one tab, read-only, and print what it sent.
import { config, context, check, local } from "./src/core.ts";
import { hub } from "./src/hub.ts";
import { observer, type Frame } from "./src/observer.ts";
const cfg = config(process.env);
check(cfg.isolated);
const c = () =>
  context(cfg, {
    id: "005J0000000NwTrIAK",
    username: "Observer check",
    role: "viewer",
    access: "",
  });
const watch = observer({
  status: () => hub({ ...c(), path: "hub/status" }),
  hub: (path) => local(c(), "/api/v1/" + path),
  erp: (path) => local(c(), path),
});
const frames: Frame[] = [];
const start = Date.now();
watch.open((f) => {
  frames.push(f);
  const d = f.data as Record<string, unknown>;
  console.log(
    String(Math.round((Date.now() - start) / 1000)).padStart(3) + "s",
    f.id,
    f.event,
    d.source ?? "",
    "count" in d ? "count=" + String(d.count) : "",
    f.event === "health"
      ? JSON.stringify(d.sources) + " reads=" + String(d.readsLastMinute)
      : "",
  );
});
const loop = setInterval(() => void watch.tick(), 500);
await new Promise((r) => setTimeout(r, 40000));
clearInterval(loop);
const h = watch.health();
console.log("reads in the last minute:", h.readsLastMinute, "of", h.readLimit);
const failed = Object.entries(h.sources).filter(([, s]) => s.error);
console.log(
  failed.length ? "FAILED " + JSON.stringify(failed) : "all sources answered",
);
check(failed.length === 0 && h.readsLastMinute <= h.readLimit);
