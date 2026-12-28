import { defineConfig } from "@playwright/test";
export default defineConfig({
  testDir: "e2e",
  workers: 1,
  timeout: 30000,
  use: {
    launchOptions: { timeout: 20000 },
    baseURL: "http://127.0.0.1:5198/console/",
    viewport: { width: 1360, height: 860 },
  },
  webServer: {
    command: "npm run dev -- --port 5198 --bypass-lock",
    url: "http://127.0.0.1:5198/console/",
    reuseExistingServer: false,
  },
});
