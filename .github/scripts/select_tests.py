#!/usr/bin/env python3
"""Pick the tests a pull request needs, so PR CI is fast and `main` CI stays the full gate.

Usage: select_tests.py BASE_SHA HEAD_SHA

Prints lines for $GITHUB_OUTPUT: `mode=full|selected|none`, `reason=...` and, for
`selected`, `tests=<comma-separated test class names>`.

The rule is deliberately coarse and fails towards running more:
  * `full`: anything that could change many tests (pom, .mvn, shared resources, checkstyle, this
    script, the workflow, any file outside src/main/java, src/test/java and docs), an unreadable
    diff, or a selection that would hold more than MAX_TESTS test classes.
  * `none`: only documentation changed.
  * `selected`: every test class that mentions a changed class, directly or through the classes
    that mention it (the reverse dependency closure, matched by class name, so a name shared by
    two classes only runs more tests). A resource in the harness or traces folders counts as a change to
    every class whose source names that folder.
Only names matching [A-Za-z0-9_]+ ever reach the output, so a file name cannot inject anything
into the Maven command line.
"""

import re
import subprocess
import sys
from pathlib import Path

JAVA_ROOTS = ("src/main/java/", "src/test/java/")
PACKAGE = "com/learning/agents"
MAX_TESTS = 400
NAME = re.compile(r"[A-Za-z0-9_]+")
# Surefire's default test class patterns.
SUREFIRE_TEST = re.compile(r"Test.*|.*Tests?|.*TestCase")
IDENT = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")
# Resource roots. A resource counts as a change to every Java class whose source names its folder
# (the first two path segments below the root, for example `harness/agents` or `traces`); a resource
# no class names, or one outside these roots (corpus, skills, logging config), runs everything.
RESOURCE_ROOTS = ("src/main/resources/", "src/test/resources/")
DOC_PREFIXES = ("docs/",)
DOC_FILES = {"README.md", "AGENTS.md", "CLAUDE.md", "SECURITY.md", "LICENSE"}


def changed_files(base: str, head: str) -> list[str]:
    out = subprocess.run(
        ["git", "diff", "--name-only", "--no-renames", f"{base}...{head}"],
        check=True, capture_output=True, text=True).stdout
    return [line for line in out.splitlines() if line]


def is_doc(path: str) -> bool:
    return path.startswith(DOC_PREFIXES) or path in DOC_FILES


def java_stem(path: str) -> str | None:
    """Class name of a Java file under the sample packages, else None."""
    for root in JAVA_ROOTS:
        if path.startswith(root + PACKAGE + "/") and path.endswith(".java"):
            return Path(path).stem
    return None


def resource_needle(path: str) -> str | None:
    """Folder a resource lives in, as Java code would name it, or None outside the resource roots."""
    for root in RESOURCE_ROOTS:
        if path.startswith(root):
            parts = path[len(root):].split("/")[:-1][:2]
            if parts and path[len(root):].split("/")[0] in {"harness", "traces"}:
                return "/".join(parts)
    return None


def classes_naming(needle: str) -> set[str]:
    return {j.stem for root in JAVA_ROOTS for j in Path(root, PACKAGE).rglob("*.java")
            if needle in j.read_text(encoding="utf-8", errors="replace")}


def load_sources() -> dict[str, tuple[str, set[str]]]:
    """Class name -> (is_test, identifiers used) for every Java file. Same names merge."""
    sources: dict[str, tuple[bool, set[str]]] = {}
    for root in JAVA_ROOTS:
        for java in Path(root, PACKAGE).rglob("*.java"):
            ids = set(IDENT.findall(java.read_text(encoding="utf-8", errors="replace")))
            is_test = root.endswith("test/java/")
            old = sources.get(java.stem)
            sources[java.stem] = (is_test or (old[0] if old else False), ids | (old[1] if old else set()))
    return sources


def closure(changed: set[str], sources) -> set[str]:
    """Every class that mentions a class in the set, repeated until nothing is added."""
    seen = set(changed)
    frontier = set(changed)
    while frontier:
        nxt = {name for name, (_, ids) in sources.items()
               if name not in seen and ids & frontier}
        seen |= nxt
        frontier = nxt
    return seen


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
    changed: set[str] = set()
    for path in code:
        stem = java_stem(path)
        needle = resource_needle(path)
        named = classes_naming(needle) if needle else set()
        if stem is not None:
            changed.add(stem)
        elif named:
            changed |= named
        else:
            print(f"mode=full\nreason=shared or non-Java file changed ({len(code)} code files)")
            return 0
    if not all(NAME.fullmatch(c) for c in changed):
        print("mode=full\nreason=unexpected class name")
        return 0
    sources = load_sources()
    reach = closure(changed, sources)
    tests = sorted(n for n in reach if n in sources and sources[n][0] and SUREFIRE_TEST.fullmatch(n))
    if not all(NAME.fullmatch(t) for t in tests):
        print("mode=full\nreason=unexpected test class name")
        return 0
    if len(tests) > MAX_TESTS:
        print(f"mode=full\nreason={len(tests)} test classes selected")
        return 0
    if not tests:
        print(f"mode=selected\nreason={len(changed)} changed classes, no test mentions them\ntests=NoTestSelected")
        return 0
    print("mode=selected")
    print(f"reason={len(changed)} changed classes reach {len(tests)} test classes")
    print(f"tests={','.join(tests)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
