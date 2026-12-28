import { type Effect } from "../../../shared/models";
import { Action, Link, Panel } from "../app/ui";
export function Reset({ active }: { active?: Effect }) {
  return (
    <Panel title="Restore temporary settings">
      <div className="pad stack">
        <p>
          Orders, stock edits, prices, address changes, cases and message
          history stay in place. Each guided exercise starts with its own copy
          of the starting data.
        </p>
        {active?.owned ? (
          <Action
            label="Review reset"
            intent={{ method: "DELETE", path: "sim/controls/" + active.id }}
            info={
              <>
                <p>
                  Stop {active.simId} · {active.id} only. Expires at{" "}
                  {active.expiresAt}.
                </p>
                <div className="note">
                  {active.simId === "SIM-14"
                    ? "Restore the previous governor share."
                    : active.simId === "SIM-12"
                      ? "Resume ERP dispatch. Pending commands can proceed."
                      : "Remove this temporary fault. Pending commands may resume."}
                </div>
                <p>Retain all business records and manual changes.</p>
              </>
            }
          />
        ) : (
          <p>
            {active
              ? "External effect · cannot reset"
              : "No temporary fixture settings to restore."}
          </p>
        )}
        <Link to="hub/experiments">Review experiments →</Link>
      </div>
    </Panel>
  );
}
