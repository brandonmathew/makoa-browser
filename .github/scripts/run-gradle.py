#!/usr/bin/env python3
"""Run a Gradle task; on failure surface key error lines as GitHub
annotations so failures are diagnosable from the public API
(job logs require auth). Does not alter the exit code."""
import re
import subprocess
import sys

cmd = ["./gradlew", *sys.argv[1:]]
proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
lines = []
for line in proc.stdout:
    sys.stdout.write(line)
    lines.append(line.rstrip("\n"))
code = proc.wait()
if code != 0:
    pat = re.compile(r"(^e: |error:|FAILED|What went wrong|Could not|Unresolved reference|Lint found|Execution failed|Caused by:|requires|Dependency |^\s*\d+\.|minCompile|compile against)")
    # Lint details live in the report file, not stdout.
    import glob
    for report in glob.glob("app/build/reports/lint-results-*.txt"):
        try:
            for l in open(report, errors="ignore"):
                if "Error:" in l or "Warning:" in l:
                    lines.append("LINT " + l.rstrip())
        except OSError:
            pass
    # Unit-test failure detail lives in JUnit XML reports.
    import xml.etree.ElementTree as ET
    for report in glob.glob("app/build/test-results/**/TEST-*.xml", recursive=True):
        try:
            for case in ET.parse(report).getroot().iter("testcase"):
                for fail in list(case):
                    if fail.tag in ("failure", "error"):
                        detail = (fail.get("message") or "") + " " + (fail.text or "")
                        first = " ".join(detail.split())[:700]
                        lines.append(f"TEST {case.get('classname')} {case.get('name')}: {first}")
        except Exception:
            pass
    hits = [l for l in lines if pat.search(l) or l.startswith(("LINT ", "TEST "))]
    # Annotation display is capped; lint detail lines first.
    lint_hits = [l for l in hits if l.startswith("TEST ") or (l.startswith("LINT ") and " Error:" in l)]
    shown = (lint_hits + [l for l in hits if l not in lint_hits])[:40] if hits else lines[-40:]
    for l in shown:
        esc = l.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
        print(f"::error::{esc[:900]}")
sys.exit(code)
