#!/usr/bin/env python3
"""Replay Playwright selection over recent merges to main.

For each of the last N first-parent commits on a ref, plans that commit's own
diff the way the merge queue would (`merge_group`, enforce) and prints one row
per commit plus a summary: how many would have run targeted versus full, and
the reasons for full. The weekly audit of the area map
(ADR:2026-12-04-playwright-specs-are-selected-by-product-area-and-the-queue-runs-the-plan).

    python3 .github/scripts/replay_playwright_selection.py -n 60 --ref origin/main

The impact map, generated map, import graph and spec tree are today's, not each
commit's, so a file since deleted or renamed can read as unmapped.
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import re
import subprocess
import sys
import tempfile
from collections import Counter
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
_SPEC = importlib.util.spec_from_file_location(
    "select_playwright_tests", SCRIPT_DIR / "select_playwright_tests.py"
)
assert _SPEC is not None and _SPEC.loader is not None
SELECTOR = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(SELECTOR)


def git(*args: str) -> str:
    return subprocess.run(
        ["git", *args], check=True, capture_output=True, text=True
    ).stdout.strip()


def reason_kind(reason: str) -> str:
    """Drop the per-commit counts so equal reasons group together."""
    return re.sub(r"selection is \d+%", "selection is > 60%", reason.split(" (")[0])


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("-n", type=int, default=60)
    parser.add_argument("--ref", default="origin/main")
    parser.add_argument("--impact-map", type=Path, default=Path(".github/playwright/impact-map.json"))
    args = parser.parse_args()

    impact_map = json.loads(args.impact_map.read_text(encoding="utf-8"))
    with tempfile.TemporaryDirectory() as tmp:
        generated = Path(tmp, "impact-map.generated.json")
        subprocess.run(
            [sys.executable, str(SCRIPT_DIR / "generate_playwright_impact_map.py"), "--output", str(generated)],
            check=True,
            stdout=subprocess.DEVNULL,
        )
        impact_map["mappings"] += json.loads(generated.read_text())["mappings"]

    rows = []
    for line in git("log", "--first-parent", f"-n{args.n}", "--format=%h %s", args.ref).splitlines():
        sha, subject = line.split(" ", 1)
        changed = git("diff", "--name-only", "--no-renames", f"{sha}^1", sha).splitlines()
        plan = SELECTOR.plan_changes(changed, impact_map, Path.cwd())
        rows.append((sha, subject, plan))

    print("| sha | tier | areas | selected | full? | subject |")
    print("| --- | --- | --- | --- | --- | --- |")
    for sha, subject, plan in rows:
        full = plan["mode"] == "full"
        selected = len(plan.get("targetedSelectors" if full else "selectors", []))
        print(
            f"| {sha} | {plan['mode']} | {', '.join(plan.get('areas', {})) or '-'} "
            f"| {'all' if full else selected} | {'yes' if full else 'no'} | {subject[:60]} |"
        )
    tiers = Counter(plan["mode"] for _, _, plan in rows)
    reasons = Counter(
        reason_kind(reason)
        for _, _, plan in rows
        if plan["mode"] == "full"
        for reason in plan["reason"].removeprefix("rung 6 (full): ").split("; ")
    )
    print(f"\n{len(rows)} commits: {tiers['targeted']} targeted, {tiers['full']} full")
    for reason, count in reasons.most_common():
        print(f"- {count} x {reason}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
