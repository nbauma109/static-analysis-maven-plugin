#!/usr/bin/env python3
"""Convert sequential Gradle diagnostics to the shared parity log format."""
import re
import sys
from pathlib import Path

TASK = re.compile(r"^> Task :(.+):staticAnalysis(?:Tests)?(?:\s.*)?$")
FINDING = re.compile(r"^(src/\S+\.java):(\d+) \[(java:S\d+)\]")
CLEANUP = re.compile(r"^(?:\S*?/)?(src/\S+\.java):(\d+):\d+ \[eclipse:cleanup\.array_with_curly\]")

module = None
for line in Path(sys.argv[1]).read_text(encoding="utf-8").splitlines():
    task = TASK.match(line)
    if task:
        module = task.group(1).replace(":", "/")
    elif line.startswith("> Task "):
        module = None
    elif module:
        match = FINDING.match(line)
        if match:
            source, number, rule = match.groups()
            print(f"[WARNING] {module}/{source}:{number} [{rule}]")
        else:
            cleanup = CLEANUP.match(line)
            if cleanup:
                source, number = cleanup.groups()
                print(f"[WARNING] {module}/{source}:{number} [java:S9439]")
