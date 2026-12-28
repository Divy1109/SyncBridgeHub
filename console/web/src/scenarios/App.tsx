import { useState } from "react";
import type { z } from "zod";
import { scenarios, type progress } from "../../../shared/scenarios";
import { checkpoint, submit, useSession } from "../live/client";
import { Badge, Link, Panel, useRoute } from "../app/ui";
export default function Scenarios() {
  const { page } = useRoute(),
    user = useSession(),
    story = scenarios.find((s) => s.id === page);
  const [run, set] = useState<z.infer<typeof progress>>(),
    [busy, wait] = useState(false),
    [error, fail] = useState("");
  if (!story)
    return (
      <div className="choices">
        {scenarios.map((s) => (
          <Link key={s.id} style="choice" to={"scenarios/" + s.id}>
            <small>
              {s.id} · {s.minutes} min ·{" "}
              {s.id === "SCN-12" ? "Admin" : "Operator"}
            </small>
            <h3>{s.name}</h3>
            <p>{s.steps.join(" → ")}</p>
          </Link>
        ))}
      </div>
    );
  const step = run?.observations.length ?? 0;
  async function advance(stop = false) {
    wait(true);
    fail("");
    try {
      if (stop && run) {
        await submit(user, {
          path: "scenario-runs/" + run.id,
          method: "DELETE",
        });
        set(undefined);
      } else
        set(
          await checkpoint(
            user,
            run && !run.finished
              ? "scenario-runs/" + run.id + "/advance"
              : "scenarios/" + page + "/runs",
            step,
          ),
        );
    } catch (e) {
      fail((e as Error).message);
    } finally {
      wait(false);
    }
  }
  return (
    <div className="stack">
      <Link to="scenarios">← All scenarios</Link>
      <Panel
        title={story.name}
        action={
          <Badge
            value={run?.finished ? "Completed" : run ? "Running" : "Ready"}
          />
        }
      >
        <div className="pad stack">
          <p>
            Isolated fixture exercise · starts with a separate Northwind
            dataset. Each step checks the resulting records.
          </p>
          {story.steps.map((name, i) => (
            <div key={name} className={i === step ? "note" : "pad"}>
              <b>
                {i + 1}. {name}
              </b>
              <p>{run?.observations[i]}</p>
            </div>
          ))}
          <h4>Why it works</h4>
          <p>{story.why}</p>
          <Link external to={"hub/" + story.related}>
            Explore related work in the shared Hub ↗
          </Link>
          {error && <div className="warn">{error}</div>}
          <div className="row">
            <button
              id="next"
              className="primary"
              onClick={() => void advance()}
              disabled={
                busy ||
                !!error ||
                !user.fixtures ||
                user.role === "viewer" ||
                (page === "SCN-12" && user.role !== "admin")
              }
            >
              {!run
                ? "Start scenario"
                : run.finished
                  ? "Run again"
                  : "Next step"}
            </button>
            {run && (
              <button disabled={busy} onClick={() => void advance(true)}>
                Stop
              </button>
            )}
            {run?.finished && (
              <a
                download={page + ".md"}
                href={
                  "data:text/markdown;charset=utf-8," +
                  encodeURIComponent(
                    "# " +
                      story.name +
                      " · Local fixture exercise\n\n" +
                      run.observations
                        .map((o, i) => "- " + story.steps[i] + " — " + o)
                        .join("\n"),
                  )
                }
              >
                Export summary
              </a>
            )}
          </div>
        </div>
      </Panel>
    </div>
  );
}
