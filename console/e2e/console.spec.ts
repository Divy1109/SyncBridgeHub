import { test, expect } from "@playwright/test";
import { createRequire } from "node:module";
const require = createRequire(import.meta.url);
// CTS-049, CTS-046 · sibling isolation and accessible workspaces
for (const app of ["hub", "erp"])
  test(app + " does not fetch its sibling", async ({ page }) => {
    const other = app === "erp" ? "hub" : "erp",
      calls: string[] = [];
    page.on("request", (r) => calls.push(r.url()));
    await page.goto(app);
    await expect(page.locator("table").first()).toBeVisible();
    await page.screenshot({
      path: test.info().outputPath(app + ".png"),
      fullPage: true,
    });
    expect(
      calls.filter(
        (s) =>
          s.includes("/src/" + other + "/") ||
          s.includes("/api/v1/" + other + "/"),
      ),
    ).toEqual([]);
    await page.addScriptTag({ path: require.resolve("axe-core/axe.min.js") });
    const errors = await page.evaluate(async () => {
      const result = await (
        window as Window &
          typeof globalThis & { axe: typeof import("axe-core") }
      ).axe.run();
      return result.violations
        .filter((v) => ["serious", "critical"].includes(v.impact ?? ""))
        .map((v) => [v.id, v.nodes.map((n) => n.target)]);
    });
    expect(errors).toEqual([]);
  });
// CTS-047 · shipment requires review and consumes a held reservation
test("ERP survives a direct reload and consumes stock only on confirmation", async ({
  page,
}) => {
  await page.goto("erp/orders?status=CONFIRMED");
  await page.getByRole("link", { name: /SO-/ }).first().click();
  await page.reload();
  await page.getByRole("button", { name: "Ship", exact: true }).click();
  await page.getByRole("button", { name: "Cancel" }).click();
  await page.getByRole("button", { name: "Ship", exact: true }).click();
  await page.getByRole("button", { name: "Confirm ship" }).click();
  await expect(page.locator("#reservation")).toContainText("Consumed");
  await page.getByText("Back to worklist", { exact: false }).click();
  await expect(page.getByLabel("Filter status")).toHaveValue("CONFIRMED");
});
// CTS-044, CTS-048 · verify preview and execution are separate
test("Hub replays an eligible command only after a reason and preview", async ({
  page,
}) => {
  await page.goto("hub/dlq");
  await page.getByRole("link", { name: /DLQ-/ }).first().click();
  await page.getByRole("button", { name: "Replay", exact: true }).click();
  await page
    .getByRole("textbox", { name: "Reason" })
    .fill("Service is available again");
  await page.getByRole("button", { name: "Preview" }).click();
  await page.getByRole("button", { name: "Confirm replay" }).click();
  await expect(
    page.locator(".split header .badge").filter({ hasText: "Replayed" }),
  ).toBeVisible();
});
// CTS-014, CTS-056 · no order exists at draft, shortage cancels before pivot
test("draft is separate from submission and a shortage compensates", async ({
  page,
}) => {
  await page.goto("playground");
  await page.getByRole("button", { name: "Create order", exact: true }).click();
  await page.getByLabel("SKU-SEAL-005").fill("10");
  await page.getByRole("button", { name: "Confirm create order" }).click();
  await expect(page.getByText("No linked order yet.")).toBeVisible();
  await page.getByRole("button", { name: "Closed Won" }).click();
  await page.getByRole("button", { name: "Confirm closed won" }).click();
  await expect(page.getByText(/10 requested, 6 available/)).toBeVisible();
  await expect(page.locator(".triple .erp")).toContainText("Cancelled");
  await page.screenshot({
    path: test.info().outputPath("playground.png"),
    fullPage: true,
  });
});
// CTS-048 · read-back of resolution and repair
test("case and diff actions refresh their selected record", async ({
  page,
}) => {
  for (const [path, label, status] of [
    ["conflicts", "Resolve conflict", "Resolved"],
    ["reconciliation", "Repair", "Repaired"],
  ] as const) {
    await page.goto("hub/" + path);
    await page.locator("tbody a").first().click();
    await page.getByRole("button", { name: label, exact: true }).click();
    await page.getByLabel("Reason").fill("Check both fixture records");
    await page.getByRole("button", { name: "Preview" }).click();
    await page
      .getByRole("button", { name: "Confirm " + label.toLowerCase() })
      .click();
    await expect(page.locator(".split>.stack")).toContainText(status);
  }
});
// CTS-047 · integer stock, prices and current product values
test("inventory price and product edits are read back after reload", async ({
  page,
}) => {
  for (const [path, label, input, value, expected] of [
    ["inventory", "Adjust stock", "On hand", "55", "55 on hand"],
    ["prices", "Edit price", "List price", "1200000", "12,000"],
    ["products", "Edit product", "Name", "Pump 101", "Pump 101"],
  ] as const) {
    await page.goto("erp/" + path + "/P-000101");
    await page.getByRole("button", { name: label, exact: true }).click();
    await page.getByRole("dialog").getByLabel(input).fill(value);
    await page
      .getByRole("button", { name: "Confirm " + label.toLowerCase() })
      .click();
    await expect(page.getByRole("dialog")).toHaveCount(0);
    await page.reload();
    await expect(page.locator(".split>.stack")).toContainText(expected);
  }
});
// CTS-027 · UI should wait on the exercise checkpoint
test("lost response exercise checks one order after both attempts", async ({
  page,
}) => {
  await page.goto("scenarios/SCN-10");
  await page.getByText("Start scenario").click();
  await page.getByText("Next step").click();
  await page.getByText("Next step").click();
  await expect(page.getByText(/Two fixture attempts/)).toBeVisible();
});
// CTS-049, CTS-058 · update the linked record in an independent tab
test("ERP delivery reaches the selected Hub record without redirecting the operator", async ({
  page,
  context,
}) => {
  await page.goto("erp/orders?status=SHIPPED");
  await page.locator("tbody a").first().click();
  const hub = await context.newPage();
  const url = await page
    .getByText(/View related transaction/)
    .getAttribute("href");
  if (!url) throw Error("Missing verified link");
  await hub.goto(url);
  await expect(hub.locator(".panel").first()).toContainText("Shipped");
  await page.getByRole("button", { name: "Deliver", exact: true }).click();
  await page.getByRole("button", { name: "Confirm deliver" }).click();
  await expect(hub.locator(".panel").first()).toContainText("Delivered");
  await expect(hub).toHaveURL(new URL(url, page.url()).href);
});
// CTS-048, CTS-054 · resync visible in the history of the selected record
test("a selected record can be resynced and inspected in Hub alone", async ({
  page,
}) => {
  await page.goto("hub/transactions");
  await page.locator("tbody a").first().click();
  await page.getByText("Record history").click();
  await page.getByRole("button", { name: "Resync record" }).click();
  await page.getByLabel("Reason").fill("Recheck the selected opportunity");
  await page.getByRole("button", { name: "Preview" }).click();
  await page.getByRole("button", { name: "Confirm resync record" }).click();
  await expect(page.getByText("Opportunity re-read")).toBeVisible();
});
// CTS-024, CTS-025 · only the selected temporary fault can be stopped
test("an ERP outage can be armed and stopped from Hub", async ({ page }) => {
  await page.goto("hub/experiments");
  await page.getByText("ERP down", { exact: true }).click();
  await page.getByRole("button", { name: "Run simulation" }).click();
  await page.getByRole("button", { name: "Confirm run simulation" }).click();
  await expect(page).toHaveURL(/console\/hub\/experiments$/);
  await page.getByText("Review experiment").click();
  await page.getByRole("button", { name: "Stop experiment" }).click();
  await page.getByRole("button", { name: "Confirm stop experiment" }).click();
  await expect(page.getByText("Review experiment")).toHaveCount(0);
});
// CTS-046, CTS-049 · no page-level horizontal clipping at laptop width
test("both application maps open directly at laptop width", async ({
  page,
}) => {
  await page.setViewportSize({ width: 1280, height: 720 });
  for (const path of [
    "erp",
    "erp/customers",
    "erp/products",
    "erp/prices",
    "erp/reservations",
    "erp/events",
    "hub",
    "hub/inbox",
    "hub/queues",
    "hub/sagas",
    "hub/flows",
    "hub/governor",
    "hub/experiments",
    "playground",
    "scenarios",
    "settings",
  ]) {
    await page.goto(path);
    await expect(
      page.locator("main .panel,main .choice").first(),
    ).toBeVisible();
    await expect(page.locator("[role=alert]")).toHaveCount(0);
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth),
      path,
    ).toBeLessThanOrEqual(1280);
    if (path === "playground")
      await page.screenshot({ path: test.info().outputPath("laptop.png") });
  }
});
// CTS-053 · independently verify the fixture transport deduplicates the same intent
test("one intent creates one draft and refuses a changed body", async ({
  request,
  baseURL,
}) => {
  const session = await (await request.get("api/v1/session")).json();
  const headers = {
    "X-Console-CSRF": session.csrfToken,
    "Idempotency-Key": crypto.randomUUID(),
    Origin: new URL(String(baseURL)).origin,
  };
  const create = (quantity: number) =>
    request.post("api/v1/salesforce/opportunities", {
      headers,
      data: {
        accountId: "AC-001",
        lines: [{ pricebookEntryId: "P-000101", quantity }],
      },
    });
  const a = await create(1),
    b = await create(1);
  expect(a.ok() && b.ok()).toBe(true);
  expect(await a.json()).toEqual(await b.json());
  expect((await create(2)).status()).toBe(409);
});
// CTS-047 · addresses and product data survive independent page loads
test("ERP customer edits are visible in the matching sales panel", async ({
  page,
}) => {
  await page.goto("erp/customers/CU-002");
  await page.getByRole("button", { name: "Edit address" }).click();
  await page.getByLabel("Street").fill("17 Fixture Avenue");
  await page.getByRole("button", { name: "Confirm edit address" }).click();
  await expect(page.locator(".split>.stack")).toContainText(
    "17 Fixture Avenue",
  );
  await page.goto("playground/AC-002");
  await expect(page.locator(".sky")).toContainText("17 Fixture Avenue");
});
// CTS-049 · one failed read must not obscure unrelated warehouse work
test("stock failure leaves the ERP fulfilment queue accessible", async ({
  page,
}) => {
  await page.route("**/api/v1/erp/catalogue", (r) =>
    r.fulfill({ status: 503, json: { detail: "Stock unavailable" } }),
  );
  await page.goto("erp");
  await expect(page.getByRole("alert")).toContainText("Stock unavailable");
  await expect(
    page.getByText("View order", { exact: false }).first(),
  ).toBeVisible();
  await page.unroute("**/api/v1/erp/catalogue");
  await page.getByRole("button", { name: "Retry" }).click();
  await expect(page.getByText("SKU-SEAL-005")).toBeVisible();
});
// CTS-049 · both direct links and returning from details must keep worklist filters
test("Hub and ERP preserve filtered worklists after reload", async ({
  page,
}) => {
  for (const [path, status] of [
    ["hub/sagas", "COMPLETED"],
    ["erp/reservations", "HELD"],
  ] as const) {
    await page.goto(path);
    await page.getByLabel("Filter status").selectOption(status);
    await page.locator("tbody a").first().click();
    await page.reload();
    await page.getByText("Back to worklist", { exact: false }).click();
    await expect(page.getByLabel("Filter status")).toHaveValue(status);
  }
});
// CTS-053 · a dropped response never resends a mutation
test("ambiguous address write leaves the review in an unknown state", async ({
  page,
}) => {
  let writes = 0;
  await page.route(
    "**/api/v1/erp/customers/*/shipping-address",
    async (route) => {
      writes++;
      await route.abort();
    },
  );
  await page.goto("erp/customers/CU-003");
  await page.getByRole("button", { name: "Edit address" }).click();
  await page.getByLabel("Street").fill("8 Example Lane");
  await page.getByRole("button", { name: "Confirm edit address" }).click();
  await expect(page.getByRole("alert")).toContainText("Outcome unknown");
  await expect(
    page.getByRole("button", { name: "Confirm edit address" }),
  ).toBeDisabled();
  await page.reload();
  await expect(
    page.getByRole("button", { name: "Edit address" }),
  ).toBeVisible();
  expect(writes).toBe(1);
});
