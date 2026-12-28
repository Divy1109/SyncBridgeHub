import { defineConfig } from "vite";
export default defineConfig(async ({ mode, command }) => ({
  base: "/console/",
  server: { host: "127.0.0.1", port: 5173, strictPort: true, open: false },
  plugins:
    command === "serve" && mode === "fixtures"
      ? [(await import("../fixtures/plugin.ts")).fixturePlugin()]
      : [],
}));
