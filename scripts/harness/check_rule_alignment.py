#!/usr/bin/env python3
"""Keep each testing rule stated once (ADR:2026-12-18-its-follow-the-golden-rules).

The two rule files state the rules: `.claude/rules/java-tests.md` (every test and unit tests) and
`.claude/rules/java-it.md` (ITs). `openmetadata-integration-tests/IT_PLAYBOOK.md` defines the
triage patterns P0 to P17. Four warnings:
  - a rule id is defined twice;
  - an agent doc cites a rule id (R, U, E, I, P) that no rule file or the playbook defines;
  - an agent doc other than a rule file states a rule instead of citing its id;
  - a skill, rule file, REVIEW.md or the playbook contains a retired phrase.

A rule is defined by a list item that starts with its id (`- E13. ...`), a triage pattern by a
table row that starts with it (`| P4 |`). A range (`E1 to E13`) cites both ends. Decision records
are not read: they keep rule histories, including retired ids.
"""

from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

RULE_FILES = (".claude/rules/java-tests.md", ".claude/rules/java-it.md")
PLAYBOOK = "openmetadata-integration-tests/IT_PLAYBOOK.md"
CITING = ("AGENTS.md", "REVIEW.md", ".github/pull_request_template.md", PLAYBOOK)
RETIRED = ("90% line coverage", "prefer integration tests", "integration if possible")
ITEM = re.compile(r"^- ([RUEI]\d{1,2}[a-z]?)\. ")
PATTERN_ROW = re.compile(r"^\| (P\d{1,2}) \|")
CITATION = re.compile(r"(?<![\w/.-])([RUEIP]\d{1,2}[a-z]?)(?![\w-])")


def tracked(root: Path) -> list[str]:
    out = subprocess.run(["git", "ls-files"], cwd=root, capture_output=True, text=True, check=True)
    return out.stdout.splitlines()


def definitions(rel: str, text: str, pattern: re.Pattern[str]) -> list[tuple[str, str, int]]:
    return [(m.group(1), rel, number) for number, line in enumerate(text.splitlines(), start=1)
            if (m := pattern.match(line))]


def check(root: Path) -> list[tuple[str, int, str]]:
    files = tracked(root)
    missing = [rel for rel in RULE_FILES + (PLAYBOOK,) if rel not in files]
    if missing:
        return [(rel, 1, "missing; rule ids resolve to the rule files and the playbook")
                for rel in missing]
    texts = {rel: (root / rel).read_text(encoding="utf-8") for rel in files
             if rel in CITING or rel.startswith(".claude/rules/") or rel.endswith("/SKILL.md")}
    defined = [d for rel in RULE_FILES for d in definitions(rel, texts[rel], ITEM)]
    defined += definitions(PLAYBOOK, texts[PLAYBOOK], PATTERN_ROW)
    problems, first = [], {}
    for rule, rel, number in defined:
        if rule in first:
            problems.append((rel, number, f"defines {rule} again; it is defined at {first[rule]}"))
        first.setdefault(rule, f"{rel}:{number}")
    for rel, text in texts.items():
        for number, line in enumerate(text.splitlines(), start=1):
            for rule in sorted({m.group(1) for m in CITATION.finditer(line)} - set(first)):
                problems.append((rel, number, f"cites rule {rule}, which no rule file defines"))
            if rel not in RULE_FILES and (m := ITEM.match(line)):
                problems.append((rel, number, f"states rule {m.group(1)}; cite its id instead"))
            if rel not in ("AGENTS.md", ".github/pull_request_template.md"):
                problems += [(rel, number, f'retired phrase "{phrase}"')
                             for phrase in RETIRED if phrase in line.lower()]
    return problems


def main() -> int:
    problems = check(Path.cwd())
    for rel, number, message in problems:
        print(f"{rel}:{number}: {message}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
