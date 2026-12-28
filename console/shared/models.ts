import { z } from "zod";
export const id = z.string().regex(/^[a-zA-Z0-9_-]{1,96}$/);
const s = z.string(),
  n = z.int().nonnegative(),
  b = z.boolean(),
  time = z.iso.datetime();
export const session = z.object({
  user: z.object({ id, username: s }),
  role: z.enum(["viewer", "operator", "admin"]),
  mode: z.enum(["local", "demo"]),
  lab: b,
  csrfToken: s,
  capabilities: z.array(s),
  fixtures: b.default(false),
});
export const address = z.object({
  street: s,
  city: s,
  stateCode: s,
  postalCode: s,
  countryCode: s,
});
export const customer = z.object({
  id,
  externalRef: id,
  name: s,
  shippingAddress: address,
  version: n,
});
export const product = z.object({
  id,
  sku: id,
  name: s,
  active: b,
  version: n,
  onHand: n,
  reserved: n,
  listPriceMinor: n,
  currency: z.literal("INR"),
});
export const line = z.object({
  productId: id,
  sku: id,
  quantity: n,
  unitPriceMinor: n,
});
export const order = z.object({
  id,
  externalRef: id,
  customerId: id,
  customer: s,
  status: s,
  currency: z.literal("INR"),
  totalMinor: n,
  version: n,
  lines: z.array(line),
  reservation: z
    .object({
      id,
      status: s,
      lines: z.array(z.object({ productId: id, quantity: n })),
    })
    .nullable(),
  at: time,
  correlationId: id.nullable(),
});
export const event = z.object({
  id,
  aggregate: z.string().max(128),
  type: s,
  version: n,
  status: s,
  at: time,
});
export const entry = z.object({
  at: time,
  kind: s,
  ref: s,
  summary: s,
  status: s,
  correlationId: id.optional(),
});
export const step = z.object({
  id,
  name: s,
  status: s,
  attempt: n,
  commandId: id.nullable(),
  at: time,
});
export const saga = z.object({
  id,
  recordId: id.nullable(),
  correlationId: id,
  businessKey: id,
  name: s,
  orderId: id.nullable(),
  status: s,
  business: s,
  detail: s,
  version: n,
  at: time,
  steps: z.array(step),
});
export const history = z.object({ entries: z.array(entry), truncated: b });
export const message = z.object({
  id,
  kind: s,
  status: s,
  at: time,
  correlationId: id,
  code: s,
  commandId: id.nullable(),
  eligible: b,
  detail: s,
});
export const conflict = z.object({
  id,
  name: s,
  status: s,
  version: n,
  base: s,
  salesforce: s,
  erp: s,
  policy: s,
  at: time,
  erpAt: time,
  customerId: id.nullable(),
});
export const diff = z.object({
  id,
  name: s,
  status: s,
  owner: s,
  salesforce: s,
  erp: s,
  field: s,
  productId: s.nullable(),
});
export const recon = z.object({
  id,
  status: s,
  at: time,
  diffs: z.array(diff),
  skipped: n,
  count: n.optional(),
});
export const flow = z.object({ id, state: s, version: n, reason: s, actor: s });
export const governor = z.object({
  sharePercent: n,
  state: s,
  version: n,
  lanes: z.array(z.object({ name: s, tokens: n, floor: n, state: s })),
});
export const status = z.object({
  listener: s.nullable(),
  circuit: s.nullable(),
  backlogs: z.object({
    inboxPending: n,
    inboxQuarantined: n,
    outboxPending: n,
    erpCommandsVisible: n.nullable(),
    erpEventsVisible: n.nullable(),
  }),
  dlq: z.object({ open: n }),
  conflicts: z.object({ open: n }),
  governor: s,
  lastReconciliation: time.nullable(),
  flowsPaused: n,
  settings: z
    .object({
      commandRetrySeconds: z.array(n),
      eventRetrySeconds: z.array(n),
      settleSeconds: n,
    })
    .optional(),
});
export const account = customer.omit({ version: true });
export const priceEntry = product.omit({
  onHand: true,
  reserved: true,
  version: true,
});
export const deal = z.object({
  id,
  accountId: id,
  name: s,
  stage: s,
  status: s,
  lines: z.array(line),
  orderId: id.nullable(),
  correlationId: id.nullable(),
  orderStatus: s.nullable(),
});
export const effect = z.object({
  id,
  simId: id,
  expiresAt: time,
  owned: b,
  observation: s.optional(),
});
export const result = z.object({
  message: s,
  id: id.optional(),
  risk: s.optional(),
});
export const list = <T extends z.ZodType>(schema: T) =>
  z.object({ items: z.array(schema) });
export type Product = z.infer<typeof product>;
export type Customer = z.infer<typeof customer>;
export type Order = z.infer<typeof order>;
export type Saga = z.infer<typeof saga>;
export type Deal = z.infer<typeof deal>;
export type Entry = z.infer<typeof entry>;
export type Session = z.infer<typeof session>;
export type Effect = z.infer<typeof effect>;
export type Message = z.infer<typeof message>;
export type Fields = Record<string, unknown>;

export const control = z.object({
  id,
  name: s,
  mechanism: s,
  description: s,
  tier: z.enum(["Live", "Lab", "Recorded"]),
  available: b,
});
