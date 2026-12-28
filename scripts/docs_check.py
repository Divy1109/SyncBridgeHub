#!/usr/bin/env python3
"""Documentation quality gate (run by CI): G2 links and anchors, G3 header blocks, G4 IDs defined once,
G5 IDs resolve, G6 traceability, G8 personal data in docs.
Standard library only. Exit code 1 when any check fails. Usage: scripts/docs_check.py"""
import os
import re
import sys
import unicodedata

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PREFIXES = ["ADR-\\d{4}", "ALR-\\d{2}", "API-\\d{2}", "MGMT-\\d{2}", "ASM-\\d{2}", "BR-\\d{2}", "CMP-\\d{2}",
            "CR-\\d{2}", "DEV-\\d{2}", "ENT-\\d{2}", "ERP-\\d{2}", "ERPAPI-\\d{2}", "ERPADM-\\d{2}", "FC-\\d{2}",
            "FM-\\d{2}", "FR-\\d{2}", "NFR-\\d{2}", "INT-\\d{2}", "INV-\\d{2}", "RC-\\d{2}", "TX-\\d{2}",
            "LIM-\\d{2}", "TO-\\d{2}", "MSG-\\d{2}", "QUE-\\d{2}", "NT-\\d{2}", "OQ-\\d{2}", "RB-\\d{2}",
            "RSK-\\d{2}", "SLO-\\d{2}", "THR-\\d{2}", "TS-\\d{3}", "UC-\\d{2}", "WF-\\d{2}", "T-\\d\\.\\d+"]
ID_RE = re.compile(r"(?<![A-Za-z0-9_\-/.])(" + "|".join(PREFIXES) + r")(?![0-9A-Za-z])")
LINK_RE = re.compile(r"(?<!!)\[[^\]]*\]\(([^)\s]+)\)")
EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
PLACEHOLDER_DOMAINS = ("example.com", "example.org", "example.net", "users.noreply.github.com")
SECRET_RES = [re.compile(p) for p in (r"AKIA[0-9A-Z]{16}", r"-----BEGIN [A-Z ]*PRIVATE KEY-----",
                                       r"ghp_[A-Za-z0-9]{36}", r"xox[baprs]-[A-Za-z0-9-]{10,}")]


def markdown_files():
    out = []
    for base, dirs, files in os.walk(ROOT):
        dirs[:] = [d for d in dirs if d not in (".git", "target", "node_modules", ".terraform", ".sf", ".sfdx")]
        out += [os.path.join(base, f) for f in files if f.endswith(".md")]
    return sorted(out)


def rel(p):
    return os.path.relpath(p, ROOT)


def strip_code(text):
    """Removes fenced code blocks and inline code, keeping line numbers."""
    text = re.sub(r"```.*?```", lambda m: "\n" * m.group(0).count("\n"), text, flags=re.S)
    return re.sub(r"`[^`\n]*`", "", text)


def slug(heading):
    h = re.sub(r"<[^>]+>", "", heading).strip().lower()
    h = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", h).replace("`", "").replace("*", "")
    h = "".join(c for c in h if c.isalnum() or c in " -_" or unicodedata.category(c).startswith("L"))
    return h.replace(" ", "-")


def anchors(text):
    seen, out = {}, set()
    for line in re.sub(r"```.*?```", "", text, flags=re.S).splitlines():
        m = re.match(r"^(#{1,6})\s+(.*?)\s*#*\s*$", line)
        if m:
            s = slug(m.group(2))
            n = seen.get(s, 0)
            out.add(s if n == 0 else f"{s}-{n}")
            seen[s] = n + 1
    out.update(re.findall(r"<a\s+(?:id|name)=\"([^\"]+)\"", text))
    return out


def check_links(files, texts, errors):
    anchor_cache = {}
    for f in files:
        for n, line in enumerate(strip_code(texts[f]).splitlines(), 1):
            for target in LINK_RE.findall(line):
                if re.match(r"^[a-z]+:", target):
                    continue
                path, _, frag = target.partition("#")
                dest = os.path.normpath(os.path.join(os.path.dirname(f), path)) if path else f
                if not os.path.exists(dest):
                    errors.append(f"G2 {rel(f)}:{n} broken link {target}")
                    continue
                if frag and dest.endswith(".md"):
                    if dest not in anchor_cache:
                        anchor_cache[dest] = anchors(open(dest, encoding="utf-8").read())
                    if frag.lower() not in anchor_cache[dest]:
                        errors.append(f"G2 {rel(f)}:{n} missing anchor {target}")


def check_headers(files, texts, errors):
    for f in files:
        r = rel(f)
        head = texts[f][:3000]
        if re.match(r"docs/\d{2}-", r):
            for label in ("Status", "Owner role", "Source of truth", "Related"):
                if f"**{label}" not in head:
                    errors.append(f"G3 {r} header lacks {label}")
        elif re.match(r"docs/adr/\d{4}-", r):
            for label in ("Status", "Date", "Deciders", "Supersedes", "Related"):
                if label not in head:
                    errors.append(f"G3 {r} ADR header lacks {label}")


def id_homes(texts):
    """Prefix -> set of home documents, parsed from docs/24 §3."""
    glossary = texts[os.path.join(ROOT, "docs/24-GLOSSARY.md")]
    homes = {}
    section = glossary.split("## 3. ID prefixes", 1)[1].split("\n## ", 1)[0]
    for row in section.splitlines():
        cells = [c.strip() for c in row.strip().strip("|").split("|")]
        if len(cells) < 4 or not cells[0] or cells[0].startswith(("Prefix", "---")):
            continue
        docs = {os.path.normpath(os.path.join(ROOT, "docs", t.split("#")[0])) for t in
                re.findall(r"\]\(([^)]+)\)", cells[3])}
        if "`adr/`" in cells[3]:
            docs.add(os.path.join(ROOT, "docs/adr"))
        for p in re.findall(r"([A-Z]+)-", cells[0]):
            homes.setdefault(p, set()).update(docs)
    return homes


def definitions(files, texts):
    """ID -> set of files where it is a table row key or starts a heading."""
    defs = {}
    tests_doc = os.path.join(ROOT, "docs/17-TESTING-STRATEGY.md")
    for f in files:
        for line in strip_code(texts[f]).splitlines():
            found = []
            m = re.match(r"^\|\s*\**\s*(?:<a [^>]*></a>\s*)?([A-Z]+-[\d.]+)", line)
            if m:
                found.append(m.group(1))
            if re.match(r"^#{1,6}\s+[A-Z]+-[\d.]+", line):  # a heading that starts with IDs defines them
                found += ID_RE.findall(line)
            if f == tests_doc and line.startswith("|"):  # failure proofs: "TS-1nn `ClassIT.method`" cells
                found += re.findall(r"\|\s*(TS-\d{3})\b", line)
            for i in found:
                if ID_RE.fullmatch(i):
                    defs.setdefault(i, set()).add(f)
    for f in files:  # ADR files define their own ID
        m = re.match(r".*/docs/adr/(\d{4})-", f)
        if m:
            defs.setdefault("ADR-" + m.group(1), set()).add(f)
    return defs


def check_ids(files, texts, errors):
    docs = [f for f in files if rel(f).startswith("docs/") and "/evidence/" not in f]
    homes = id_homes(texts)
    defs = definitions(docs, texts)
    exempt = {os.path.join(ROOT, "docs/23-REQUIREMENTS-TRACEABILITY.md"),
              os.path.join(ROOT, "docs/13-BUSINESS-LOGIC-AND-WORKFLOWS.md")}
    exempt |= {f for f in docs if "/docs/adr/" in f}  # ADRs tabulate the IDs they decide on
    for i, where in sorted(defs.items()):
        prefix = i.split("-")[0]
        home = homes.get(prefix, set())
        for f in sorted(where - exempt):
            if not any(f == h or f.startswith(h + os.sep) for h in home):
                errors.append(f"G4 {i} defined in {rel(f)}, home is {', '.join(sorted(rel(h) for h in home))}")
    for f in docs:
        for n, line in enumerate(strip_code(texts[f]).splitlines(), 1):
            for i in ID_RE.findall(line):
                if i not in defs:
                    errors.append(f"G5 {rel(f)}:{n} {i} is not defined anywhere")
    trace = texts.get(os.path.join(ROOT, "docs/23-REQUIREMENTS-TRACEABILITY.md"), "")
    roadmap = texts.get(os.path.join(ROOT, "docs/20-IMPLEMENTATION-ROADMAP.md"), "")
    for i in sorted(defs):
        if re.match(r"(FR|NFR|TS)-", i) and not re.search(rf"(?<![A-Za-z-]){re.escape(i)}(?!\d)", trace):
            errors.append(f"G6 {i} is absent from docs/23")
        if i.startswith("T-") and i not in roadmap:
            errors.append(f"G6 {i} is absent from docs/20")


def check_personal_data(files, texts, errors):
    for f in files:
        for n, line in enumerate(texts[f].splitlines(), 1):
            for e in EMAIL_RE.findall(line):
                if not e.lower().endswith(PLACEHOLDER_DOMAINS) and not e.startswith("git@"):
                    errors.append(f"G8 {rel(f)}:{n} e-mail address {e}")
            for r in SECRET_RES:
                if r.search(line):
                    errors.append(f"G8 {rel(f)}:{n} looks like a secret ({r.pattern})")


def main():
    files = markdown_files()
    texts = {f: open(f, encoding="utf-8").read() for f in files}
    errors = []
    check_links(files, texts, errors)
    check_headers(files, texts, errors)
    check_ids(files, texts, errors)
    check_personal_data(files, texts, errors)
    for e in errors:
        print(e)
    print(f"docs-check: {len(files)} files, {len(errors)} problem(s)")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
