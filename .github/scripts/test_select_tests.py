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
            write(root, f"{MAIN}/harness/A.java", "class A {}\n")
            write(root, f"{MAIN}/ops/Uses.java", "class Uses { A a; }\n")
            write(root, f"{MAIN}/rag/Alone.java", "class Alone {}\n")
            write(root, f"{MAIN}/harness/Reader.java", 'class Reader { String p = "harness/agents/x.md"; }\n')
            write(root, f"{TEST}/harness/ATest.java", "class ATest { A a; }\n")
            write(root, f"{TEST}/ops/UsesTest.java", "class UsesTest { Uses u; }\n")
            write(root, f"{TEST}/rag/AloneTest.java", "class AloneTest { Alone a; }\n")
            write(root, f"{TEST}/harness/ReaderTest.java", "class ReaderTest { Reader r; }\n")
            write(root, f"{TEST}/harness/Helper.java", "class Helper { A a; }\n")
            write(root, f"{TEST}/harness/ViaHelperTest.java", "class ViaHelperTest { Helper h; }\n")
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

    def test_a_changed_class_runs_its_test_and_every_test_that_reaches_it(self):
        result = self.run_for({f"{MAIN}/harness/A.java": "class A { int x; }\n"})
        self.assertEqual("selected", result["mode"])
        self.assertEqual("ATest,UsesTest,ViaHelperTest", result["tests"])

    def test_an_unrelated_class_runs_only_its_own_test(self):
        result = self.run_for({f"{MAIN}/rag/Alone.java": "class Alone { int x; }\n"})
        self.assertEqual("AloneTest", result["tests"])

    def test_a_changed_test_runs_itself_and_tests_that_use_it(self):
        result = self.run_for({f"{TEST}/harness/Helper.java": "class Helper { A a; int x; }\n"})
        self.assertEqual("ViaHelperTest", result["tests"])

    def test_a_resource_runs_the_classes_that_name_its_folder(self):
        result = self.run_for({"src/main/resources/harness/agents/a.md": "x\n"})
        self.assertEqual("selected", result["mode"])
        self.assertEqual("ReaderTest", result["tests"])

    def test_a_resource_no_class_names_runs_everything(self):
        result = self.run_for({"src/main/resources/harness/unread/a.md": "x\n"})
        self.assertEqual("full", result["mode"])

    def test_pom_or_workflow_or_shared_resources_run_everything(self):
        for rel in ("pom.xml", ".github/workflows/ci.yml", "src/main/resources/corpus/a.txt",
                    "src/main/resources/simplelogger.properties"):
            with self.subTest(rel=rel):
                self.assertEqual("full", self.run_for({rel: "y\n"})["mode"])

    def test_code_plus_docs_still_selects(self):
        result = self.run_for({f"{MAIN}/rag/Alone.java": "// y\n", "docs/a.md": "y\n"})
        self.assertEqual("selected", result["mode"])

    def test_a_class_no_test_mentions_runs_a_harmless_placeholder(self):
        result = self.run_for({f"{MAIN}/rag/Orphan.java": "class Orphan {}\n"})
        self.assertEqual("selected", result["mode"])
        self.assertEqual("NoTestSelected", result["tests"])

    def test_a_moved_resource_counts_at_its_old_and_new_folder(self):
        with tempfile.TemporaryDirectory() as root:
            git(root, "init", "-q")
            write(root, f"{MAIN}/harness/Old.java", 'class Old { String p = "traces/"; }\n')
            write(root, f"{TEST}/harness/OldTest.java", "class OldTest { Old o; }\n")
            write(root, f"{MAIN}/harness/New.java", 'class New { String p = "harness/agents/"; }\n')
            write(root, f"{TEST}/harness/NewTest.java", "class NewTest { New n; }\n")
            write(root, "src/test/resources/traces/x.jsonl", "{}\n")
            git(root, "add", "-A"); git(root, "commit", "-q", "-m", "base")
            base = subprocess.run(["git", "rev-parse", "HEAD"], cwd=root, check=True,
                                  capture_output=True, text=True).stdout.strip()
            Path(root, "src/main/resources/harness/agents").mkdir(parents=True)
            git(root, "mv", "src/test/resources/traces/x.jsonl", "src/main/resources/harness/agents/x.jsonl")
            git(root, "commit", "-q", "-m", "move")
            out = subprocess.run([sys.executable, "-I", str(SCRIPT), base, "HEAD"], cwd=root,
                                 check=True, capture_output=True, text=True).stdout
            self.assertIn("tests=NewTest,OldTest", out)

    def test_a_main_class_named_like_a_test_is_not_a_test(self):
        result = self.run_for({f"{MAIN}/rag/Alone.java": "class Alone { FooTest f; }\n",
                               f"{MAIN}/rag/FooTest.java": "class FooTest {}\n"})
        self.assertEqual("AloneTest", result["tests"])

    def test_surefire_default_names_are_selected(self):
        result = self.run_for(
            {f"{TEST}/rag/ExtraTests.java": "class ExtraTests { Alone a; }\n",
             f"{TEST}/rag/TestExtra.java": "class TestExtra { Alone a; }\n",
             f"{MAIN}/rag/Alone.java": "class Alone { int x; }\n"})
        self.assertEqual("AloneTest,ExtraTests,TestExtra", result["tests"])

    def test_an_unreadable_diff_runs_everything(self):
        with tempfile.TemporaryDirectory() as root:
            git(root, "init", "-q")
            out = subprocess.run([sys.executable, "-I", str(SCRIPT), "nope", "HEAD"], cwd=root,
                                 check=True, capture_output=True, text=True).stdout
            self.assertIn("mode=full", out)

    def test_a_hostile_class_name_never_reaches_the_command_line(self):
        result = self.run_for({f"{MAIN}/rag/Bad$(x).java": "class E {}\n"})
        self.assertEqual("full", result["mode"])


if __name__ == "__main__":
    unittest.main()
