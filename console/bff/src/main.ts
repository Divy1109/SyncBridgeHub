import { config, origin } from "./core.ts";
import { createApp } from "./server.ts";
const cfg = config(process.env);
const server = createApp(cfg);
// Local: loopback only. AWS: the Docker host gateway, so Caddy on the bridge can reach it; the security group
// admits only 80 and 443 (C09 §2).
await server.listen({
  host: process.env.CONSOLE_LISTEN_HOST ?? "127.0.0.1",
  port: 8095,
});
console.info(
  cfg.deployment === "demo" ? "Demo console" : "Local console",
  origin + "/console/",
);
