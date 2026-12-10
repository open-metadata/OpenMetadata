#!/usr/bin/env python3
"""Report merge-queue test failures in spec files the selection plan left out.

In shadow mode the queue runs the full suite while `select_playwright_tests.py`
records the plan it would have run. A failed test in a spec outside that plan is
an escape: enforcing the plan would have let the failure merge
(ADR:2026-12-04-playwright-specs-are-selected-by-product-area-and-the-queue-runs-the-plan).
Writes Markdown for the job summary.
"""

from __future__ import annotations

import argparse
import fnmatch
import json
from pathlib import Path
from typing import Any, Iterator

SPEC_PREFIX = "playwright/e2e/"


def relative_spec(path: str) -> str:
    """Results name files relative to testDir; plans relative to the UI root."""
    return path.split(SPEC_PREFIX)[-1]


def spec_objects(node: Any) -> Iterator[dict[str, Any]]:
    if isinstance(node, dict):
        if "tests" in node and "file" in node:
            yield node
        for value in node.values():
            yield from spec_objects(value)
    elif isinstance(node, list):
        for item in node:
            yield from spec_objects(item)


def failed_spec_files(results_dir: Path) -> set[str]:
    failed = set()
    for results in sorted(results_dir.rglob("results.json")) if results_dir.is_dir() else []:
        report = json.loads(results.read_text(encoding="utf-8"))
        for spec in spec_objects(report.get("suites", [])):
            if any(test.get("status") == "unexpected" for test in spec["tests"]):
                failed.add(relative_spec(spec["file"]))
    return failed


def escapes(plan: dict[str, Any], failed: set[str]) -> list[str]:
    if plan["mode"] == "full":
        return []
    planned = {relative_spec(selector["spec"]) for selector in plan["selectors"]}
    delegated = [relative_spec(pattern) for pattern in plan.get("delegatedSpecs", [])]
    return sorted(
        spec
        for spec in failed - planned
        if not any(fnmatch.fnmatchcase(spec, pattern) for pattern in delegated)
    )


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--plan", type=Path, required=True)
    parser.add_argument("--results", type=Path, required=True)
    parser.add_argument("--mode", default="shadow")
    args = parser.parse_args()

    plan = json.loads(args.plan.read_text(encoding="utf-8"))
    failed = failed_spec_files(args.results)
    escaped = escapes(plan, failed)
    print(f"### Playwright selection ({args.mode})\n")
    print(f"Plan: **{plan['mode']}**, {plan['reason']}  ")
    print(f"Failed spec files: {len(failed)}  ")
    print(f"escapes: {json.dumps([SPEC_PREFIX + spec for spec in escaped])}")


if __name__ == "__main__":
    main()
