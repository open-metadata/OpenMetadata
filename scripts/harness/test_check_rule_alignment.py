"""Each case breaks one alignment rule in a scratch repository and expects the check to name it.

Run with ``python -m pytest scripts/harness/test_check_rule_alignment.py``.
"""

from __future__ import annotations

import importlib.util
import subprocess
import sys
from pathlib import Path

import pytest

SCRIPT = Path(__file__).with_name("check_rule_alignment.py")
SPEC = importlib.util.spec_from_file_location("check_rule_alignment", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
GUARD = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = GUARD
SPEC.loader.exec_module(GUARD)

TESTS, IT = GUARD.RULE_FILES


def write(root: Path, rel: str, text: str) -> None:
    path = root / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")
    subprocess.run(["git", "add", rel], cwd=root, check=True)


def messages(root: Path) -> list[str]:
    return [f"{file}:{line}: {message}" for file, line, message in GUARD.check(root)]


@pytest.fixture
def repo(tmp_path: Path) -> Path:
    subprocess.run(["git", "init", "-q"], cwd=tmp_path, check=True)
    write(tmp_path, TESTS, "- E1. **One behaviour per test.** Each test method proves\n"
                           "  exactly one behaviour.\n")
    write(tmp_path, IT, "- R4. **Scope every assertion.** Assert only on your entities.\n")
    write(tmp_path, GUARD.PLAYBOOK, "| ID | What it is today |\n| --- | --- |\n"
                                    "| P4 | Writes through repositories |\n")
    return tmp_path


def test_this_tree_is_clean() -> None:
    assert messages(SCRIPT.parents[2]) == []


def test_defined_ids_and_ranges_are_clean(repo: Path) -> None:
    write(repo, "REVIEW.md", "- 🔴 Breaks R4, E1 to E1 or pattern P4.\n")
    assert messages(repo) == []


def test_an_undefined_id_warns(repo: Path) -> None:
    write(repo, "skills/plan/SKILL.md", "Follow E1 to E14.\n")
    assert messages(repo) == ["skills/plan/SKILL.md:1: cites rule E14, which no rule file defines"]


def test_an_id_defined_in_both_rule_files_warns(repo: Path) -> None:
    write(repo, IT, "- R4. **Scope every assertion.** Assert only on your entities.\n"
                    "- E1. **One behaviour per test.** Each test proves one behaviour.\n")
    assert messages(repo) == [f"{IT}:2: defines E1 again; it is defined at {TESTS}:1"]


def test_a_rule_stated_outside_the_rule_files_warns(repo: Path) -> None:
    write(repo, GUARD.PLAYBOOK, "- R4. **Scope every assertion.** Filter to your ids.\n"
                                "| P4 | Writes through repositories |\n")
    assert messages(repo) == [f"{GUARD.PLAYBOOK}:1: states rule R4; cite its id instead"]


def test_a_retired_phrase_warns(repo: Path) -> None:
    write(repo, "REVIEW.md", "Enforce 90% line coverage on changed classes.\n")
    assert messages(repo) == ['REVIEW.md:1: retired phrase "90% line coverage"']


def test_a_missing_rule_file_warns(tmp_path: Path) -> None:
    subprocess.run(["git", "init", "-q"], cwd=tmp_path, check=True)
    write(tmp_path, TESTS, "- E1. **One behaviour per test.** Each test proves one behaviour.\n")
    write(tmp_path, GUARD.PLAYBOOK, "| P4 | Writes through repositories |\n")
    assert messages(tmp_path) == [
        f"{IT}:1: missing; rule ids resolve to the rule files and the playbook"
    ]
