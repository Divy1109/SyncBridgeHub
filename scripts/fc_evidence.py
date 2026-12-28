#!/usr/bin/env python3
"""Milestone failure-catalogue evidence (docs/17 §2, docs/20 §3): runs the tests of the named FC and TS rows N times in
a row and writes a docs/evidence file from the failsafe/surefire XML reports, never from memory.

The row -> test mapping is read from docs/17 (FC table: the test column; TS table: the names after the description),
so the evidence always runs what the catalogue names. Tests that are not hub tests (Apex, Jest) are listed as not run
here; a row passes on the hub tests it names.

    python3 scripts/fc_evidence.py --runs 3 --label S4-M2 FC-01..FC-08 FC-12..FC-19 FC-21..FC-27 FC-29 FC-33 FC-34
    python3 scripts/fc_evidence.py --runs 3 --label S5-M3 TS-003..TS-012 TS-029 FC-09..FC-11 FC-20 FC-28 FC-30..FC-32 FC-35
"""
import argparse
import datetime
import pathlib
import platform
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
HUB = ROOT / "syncbridge-hub"
CATALOGUE = ROOT / "docs" / "17-TESTING-STRATEGY.md"
TEST_REF = re.compile(r"`([A-Z][A-Za-z0-9]+)\.([a-z][A-Za-z0-9]+)`")


def expand(args):
    ids = []
    for a in args:
        m = re.fullmatch(r"(FC|TS)-(\d+)\.\.(FC|TS)-(\d+)", a)
        if m:
            width = 2 if m.group(1) == "FC" else 3
            ids += [f"{m.group(1)}-{n:0{width}d}" for n in range(int(m.group(2)), int(m.group(4)) + 1)]
        else:
            ids.append(a)
    return ids


def catalogue(ids):
    rows = {}
    for line in CATALOGUE.read_text(encoding="utf-8").splitlines():
        m = re.match(r"\| ((FC|TS)-\d+) \|", line)
        if m and m.group(1) in ids and m.group(1) not in rows:
            cells = [c.strip() for c in line.split("|")]
            if m.group(2) == "FC":
                title, tests = cells[2], TEST_REF.findall(cells[5])
            else:
                title, _, names = cells[2].partition(" · ")
                tests = TEST_REF.findall(names)
            if not tests:
                sys.exit(f"{m.group(1)} names no test in docs/17")
            rows[m.group(1)] = (title, tests)
    missing = [i for i in ids if i not in rows]
    if missing:
        sys.exit(f"not in the docs/17 FC or TS tables: {', '.join(missing)}")
    return {i: rows[i] for i in ids}


def in_hub(cls):
    return any((HUB / "src" / "test" / "java").rglob(f"{cls}.java"))


def results(classes):
    """testcase name -> passed, per class, from this run's reports."""
    out = {}
    for c in classes:
        reports = list((HUB / "target").glob(f"*-reports/TEST-*.{c}.xml"))
        if not reports:
            out[c] = None
            continue
        cases = {}
        for case in ET.parse(reports[0]).getroot().iter("testcase"):
            failed = any(child.tag in ("failure", "error", "skipped") for child in case)
            cases[case.get("name")] = (not failed, float(case.get("time", "0")))
        out[c] = cases
    return out


def run_once(classes):
    for old in (HUB / "target").glob("*-reports/TEST-*.xml"):
        old.unlink()
    its = sorted(c for c in classes if c.endswith("IT"))
    units = sorted(c for c in classes if not c.endswith("IT"))  # unit tests named by an FC row run in surefire
    cmd = [str(ROOT / "mvnw"), "-q", "-B", "-ntp", "-o", "-pl", "syncbridge-hub", "verify",
           "-Dtest=" + (",".join(units) if units else "none"),
           "-Dsurefire.failIfNoSpecifiedTests=false", "-Dfailsafe.failIfNoSpecifiedTests=false",
           "-Dit.test=" + (",".join(its) if its else "none")]
    started = time.monotonic()
    code = subprocess.run(cmd, cwd=ROOT, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode
    return code, time.monotonic() - started, results(classes)


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--runs", type=int, default=3)
    p.add_argument("--label", required=True, help="evidence file name stem, e.g. S4-M2")
    p.add_argument("ids", nargs="+")
    a = p.parse_args()
    rows = catalogue(expand(a.ids))
    classes = sorted({c for _, tests in rows.values() for c, _ in tests if in_hub(c)})
    runs = []
    for n in range(1, a.runs + 1):
        print(f"run {n}/{a.runs}: {len(classes)} classes", flush=True)
        runs.append(run_once(classes))
        print(f"  mvn exit {runs[-1][0]} in {runs[-1][1] / 60:.1f} min", flush=True)

    lines = []
    all_green = True
    for fc, (title, tests) in rows.items():
        cells = []
        for code, _, res in runs:
            ok = True
            seen = 0
            for c, method in tests:
                if not in_hub(c):
                    continue
                cases = res.get(c)
                if cases is None:
                    ok = False
                    continue
                matched = {k: v for k, v in cases.items() if k == method or k.startswith(method + "(")}
                seen += len(matched)
                ok = ok and bool(matched) and all(v[0] for v in matched.values())
            all_green = all_green and ok and seen > 0
            cells.append(f"{'pass' if ok and seen else 'FAIL'} ({seen})")
        names = ", ".join(f"`{c}.{m}`" + ("" if in_hub(c) else " (not a hub test: not run here)") for c, m in tests)
        lines.append(f"| {fc} | {title} | {names} | " + " | ".join(cells) + " |")

    today = datetime.date.today()
    out = ROOT / "docs" / "evidence" / f"{a.label}-fc-runs-{today:%Y%m%d}.md"
    n = 1
    while out.exists():  # evidence files are never rewritten; a re-run is a new file
        n += 1
        out = out.with_name(f"{a.label}-fc-runs-{today:%Y%m%d}-{n}.md")
    head = " | ".join(f"Run {i}" for i in range(1, a.runs + 1))
    rule = " | ".join("---" for _ in range(a.runs))
    out.write_text(f"""# {a.label} failure-catalogue evidence

**Status:** Evidence · written by `scripts/fc_evidence.py` on {today:%d %b %Y} · never edited after writing
**Command:** `python3 scripts/fc_evidence.py --runs {a.runs} --label {a.label} {' '.join(a.ids)}`
**Machine:** {platform.system()} {platform.machine()}, Python {platform.python_version()}; Testcontainers (PostgreSQL 17,
ElasticMQ, Toxiproxy) as in docs/17 §3
**Result:** {'all FC rows green in every run' if all_green else 'NOT all green: see FAIL cells'}

Each run is one `mvn verify` of the {len(classes)} test classes the rows name (reports cleared before each run). A cell
shows pass or FAIL and, in brackets, how many test cases of that row ran (parameterised cases count one each).

| Row | Failure or scenario | Tests | {head} |
|---|---|---|{rule}|
{chr(10).join(lines)}

| Run | mvn exit | Minutes |
|---|---|---|
""" + "\n".join(f"| {i} | {code} | {secs / 60:.1f} |" for i, (code, secs, _) in enumerate(runs, 1)) + "\n",
                   encoding="utf-8")
    print(f"wrote {out.relative_to(ROOT)}; all green: {all_green}")
    return 0 if all_green else 1


if __name__ == "__main__":
    sys.exit(main())
