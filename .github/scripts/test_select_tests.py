"""Tests for select_tests.py: build a throw-away git repo, commit a change, ask what to run."""

import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("select_tests.py").resolve()
MAIN = "src/main/java/com/learning/agents"
TEST = "src/test/java/com/learning/agents"


def git(cwd, *args):
    subprocess.run(["git", *args], cwd=cwd, check=True, capture_output=True,
                   env={**os.environ, "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@t",
                        "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@t"})


def write(root, rel, text="class X {}\n"):
    path = Path(root, rel)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)


class SelectTests(unittest.TestCase):
    def run_for(self, changes, base_files=None):
        with tempfile.TemporaryDirectory() as root:
            git(root, "init", "-q")
            write(root, f"{MAIN}/harness/A.java", "package com.learning.agents.harness;\n")
            write(root, f"{MAIN}/ops/Uses.java",
                  "import com.learning.agents.harness.A;\n")
            write(root, f"{MAIN}/rag/Alone.java", "package com.learning.agents.rag;\n")
            write(root, "README.md", "x\n")
            for rel, text in (base_files or {}).items():
                write(root, rel, text)
            git(root, "add", "-A")
            git(root, "commit", "-q", "-m", "base")
            base = subprocess.run(["git", "rev-parse", "HEAD"], cwd=root, check=True,
                                  capture_output=True, text=True).stdout.strip()
            for rel, text in changes.items():
                write(root, rel, text)
            git(root, "add", "-A")
            git(root, "commit", "-q", "-m", "change")
            out = subprocess.run([sys.executable, "-I", str(SCRIPT), base, "HEAD"], cwd=root,
                                 check=True, capture_output=True, text=True).stdout
            return dict(line.split("=", 1) for line in out.splitlines())

    def test_docs_only_runs_no_tests(self):
        result = self.run_for({"docs/part1.md": "y\n", "README.md": "z\n"})
        self.assertEqual("none", result["mode"])

    def test_one_package_runs_that_package_and_its_importers(self):
        result = self.run_for({f"{MAIN}/harness/A.java": "package com.learning.agents.harness;\n// x\n"})
        self.assertEqual("selected", result["mode"])
        self.assertEqual(
            "com/learning/agents/harness/**/*Test,com/learning/agents/ops/**/*Test", result["tests"])

    def test_an_unrelated_package_runs_only_itself(self):
        result = self.run_for({f"{TEST}/rag/AloneTest.java": "package com.learning.agents.rag;\n// x\n"})
        self.assertEqual("com/learning/agents/rag/**/*Test", result["tests"])

    def test_a_subpackage_counts_as_its_top_level_package(self):
        result = self.run_for({f"{MAIN}/rag/deep/Inner.java": "package com.learning.agents.rag.deep;\n"})
        self.assertEqual("com/learning/agents/rag/**/*Test", result["tests"])

    def test_pom_or_workflow_or_resources_run_everything(self):
        for rel in ("pom.xml", ".github/workflows/ci.yml", "src/main/resources/corpus/a.txt"):
            with self.subTest(rel=rel):
                self.assertEqual("full", self.run_for({rel: "y\n"})["mode"])

    def test_shared_llm_package_and_root_package_run_everything(self):
        for rel in (f"{MAIN}/llm/Helper.java", f"{MAIN}/OllamaConfig.java"):
            with self.subTest(rel=rel):
                self.assertEqual("full", self.run_for({rel: "class Y {}\n"})["mode"])

    def test_code_plus_docs_still_selects(self):
        result = self.run_for({f"{MAIN}/rag/Alone.java": "// y\n", "docs/a.md": "y\n"})
        self.assertEqual("selected", result["mode"])

    def test_an_unreadable_diff_runs_everything(self):
        with tempfile.TemporaryDirectory() as root:
            git(root, "init", "-q")
            out = subprocess.run([sys.executable, "-I", str(SCRIPT), "nope", "HEAD"], cwd=root,
                                 check=True, capture_output=True, text=True).stdout
            self.assertIn("mode=full", out)

    def test_a_hostile_package_name_never_reaches_the_command_line(self):
        result = self.run_for({f"{MAIN}/Bad$(x)/Evil.java": "class E {}\n"})
        self.assertEqual("full", result["mode"])


if __name__ == "__main__":
    unittest.main()
