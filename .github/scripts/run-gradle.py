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
    hits = [l for l in lines if pat.search(l)]
    shown = hits[:40] if hits else lines[-40:]
    for l in shown:
        esc = l.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
        print(f"::error::{esc[:900]}")
sys.exit(code)
