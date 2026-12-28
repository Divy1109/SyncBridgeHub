export const experiments = [
  ["ERP unavailable", "HTTP 503", "Hold new orders until service resumes."],
  ["Server error", "HTTP 500", "Review the failed attempt and retry."],
  ["Throttled", "HTTP 429", "Watch the command back off before retrying."],
  ["Response timeout", "TIMEOUT", "Inspect a timed-out attempt and its retry."],
  ["Slow ERP", "DELAY", "Compare the order creation and reservation times."],
  [
    "Lost response after commit",
    "COMMIT_THEN_DROP",
    "One ERP order survives a repeated create request.",
  ],
  [
    "Insufficient inventory",
    "ERPADM-07",
    "Request ten seals against six available. The order is cancelled.",
  ],
  [
    "Duplicate event",
    "ERPADM-06",
    "Redeliver a published event with its original ID.",
  ],
  ["Late delivery", "ERPADM-06", "Redeliver a prior shipment after delivery."],
  [
    "Address conflict",
    "ERPADM-05 + CDC",
    "Compare two edits to the same shipping street.",
  ],
  [
    "Silent drift",
    "ERPADM-08",
    "Change a price without publishing an event. Compare both systems.",
  ],
  [
    "Pause processing",
    "API-20",
    "Hold new orders at ERP dispatch until resumed.",
  ],
  [
    "Exhaust retries",
    "HTTP 500",
    "Move an address command to dead letters for review.",
  ],
  ["Quota pressure", "API-35", "Inspect the governor at a reduced share."],
  [
    "Queue unreachable",
    "TS-113",
    "Inspect pending outbox work during a network cut.",
  ],
  [
    "Database unreachable",
    "TS-114",
    "Observe readiness during a database outage.",
  ],
  ["ERP partition", "Toxiproxy", "Observe connection errors and recovery."],
  [
    "Hub crash mid-saga",
    "TS-101",
    "Resume the saga from the last committed step.",
  ],
  [
    "Salesforce redelivery",
    "Inbox deduplication",
    "Compare the replay and event IDs.",
  ],
  ["Replay ID expired", "TS-111", "Inspect gap detection and backfill."],
  [
    "Org API limit reached",
    "TS-115–117",
    "Follow a limit pause through recovery.",
  ],
].map(([name = "", mechanism = "", description = ""], i) => ({
  id: "SIM-" + String(i + 1).padStart(2, "0"),
  name,
  mechanism,
  description,
  tier: i < 14 ? "Live" : i < 17 ? "Lab" : "Recorded",
}));
