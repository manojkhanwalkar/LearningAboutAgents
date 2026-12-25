#!/usr/bin/env python3
"""Pick the tests a pull request needs, so PR CI is fast and `main` CI stays the full gate.

Usage: select_tests.py BASE_SHA HEAD_SHA

Prints three lines for $GITHUB_OUTPUT: `mode=full|selected|none`, `reason=...` and, for
`selected`, `tests=<comma-separated surefire patterns>`.

The rule is deliberately coarse and fails towards running more:
  * `full`: anything that could change many tests (pom, .mvn, resources, checkstyle, this script,
    the workflow, any file outside src/main/java, src/test/java and docs), a change in the shared
    `llm` package or the root package, or an unreadable diff.
  * `none`: only documentation changed.
  * `selected`: the tests of every top-level package under com/learning/agents that changed, plus
    every package whose main or test code imports one of them (one hop).
Only package names matching [a-z0-9_]+ ever reach the output, so a file name cannot inject
anything into the Maven command line.
"""

import re
import subprocess
import sys
from pathlib import Path

ROOT_PACKAGE = "com/learning/agents"
SHARED = {"llm"}  # used by nearly every sample: a change here runs everything
NAME = re.compile(r"[a-z0-9_]+")
DOC_PREFIXES = ("docs/",)
DOC_FILES = {"README.md", "AGENTS.md", "CLAUDE.md", "SECURITY.md", "LICENSE"}


def changed_files(base: str, head: str) -> list[str]:
    out = subprocess.run(
        ["git", "diff", "--name-only", "--no-renames", f"{base}...{head}"],
        check=True, capture_output=True, text=True).stdout
    return [line for line in out.splitlines() if line]


def is_doc(path: str) -> bool:
    return path.startswith(DOC_PREFIXES) or path in DOC_FILES


def segment(path: str) -> str | None:
    """Top-level package under com/learning/agents for a Java file, '' for the root package."""
    for root in ("src/main/java/", "src/test/java/"):
        if path.startswith(root + ROOT_PACKAGE + "/") and path.endswith(".java"):
            rest = path[len(root + ROOT_PACKAGE) + 1:].split("/")
            return rest[0] if len(rest) > 1 else ""
    return None


def importers(changed: set[str]) -> set[str]:
    """Top-level packages whose Java files import a package in `changed` (one hop)."""
    found: set[str] = set()
    for root in ("src/main/java", "src/test/java"):
        for java in Path(root, ROOT_PACKAGE).rglob("*.java"):
            parts = java.relative_to(Path(root, ROOT_PACKAGE)).parts
            if len(parts) < 2:
                continue
            text = java.read_text(encoding="utf-8", errors="replace")
            for seg in changed:
                if f"com.learning.agents.{seg}." in text:
                    found.add(parts[0])
    return found


def main() -> int:
    base, head = sys.argv[1], sys.argv[2]
    try:
        files = changed_files(base, head)
    except (subprocess.CalledProcessError, OSError):
        print("mode=full\nreason=could not read the diff")
        return 0
    if not files:
        print("mode=full\nreason=empty diff")
        return 0
    code = [f for f in files if not is_doc(f)]
    if not code:
        print("mode=none\nreason=only documentation changed")
        return 0
    segments: set[str] = set()
    for path in code:
        seg = segment(path)
        if seg is None:
            print(f"mode=full\nreason=non-Java file changed ({len(code)} code files)")
            return 0
        if seg == "" or seg in SHARED:
            print("mode=full\nreason=shared or root package changed")
            return 0
        if not NAME.fullmatch(seg):
            print("mode=full\nreason=unexpected package name")
            return 0
        segments.add(seg)
    selected = segments | importers(segments)
    selected = {s for s in selected if NAME.fullmatch(s)}
    patterns = ",".join(f"{ROOT_PACKAGE}/{s}/**/*Test" for s in sorted(selected))
    print("mode=selected")
    print(f"reason=packages {' '.join(sorted(selected))}")
    print(f"tests={patterns}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
