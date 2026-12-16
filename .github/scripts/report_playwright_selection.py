#!/usr/bin/env python3
"""Report what shadow selection recorded across real Playwright runs.

For every completed `merge_group` run, and every `push` run on main, since a
date, reads the run's `playwright-selection` plan and, for a failed run, its
shard results, and prints one row per run: plan tier, selected specs, failed
spec files, and escapes (failed spec files outside a targeted plan). The
evidence for switching `PLAYWRIGHT_SELECTION` to `enforce`
(ADR:2026-12-04-playwright-specs-are-selected-by-product-area-and-the-queue-runs-the-plan).

    python3 .github/scripts/report_playwright_selection.py --since 2026-12-09

Needs `gh` with read access to Actions. Cancelled runs are counted, not read.
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import subprocess
import sys
import tempfile
from collections import Counter
from pathlib import Path
from typing import Any

SCRIPT_DIR = Path(__file__).resolve().parent
WORKFLOW = "playwright-postgresql-e2e.yml"

_SPEC = importlib.util.spec_from_file_location(
    "playwright_selection_escapes", SCRIPT_DIR / "playwright_selection_escapes.py"
)
assert _SPEC is not None and _SPEC.loader is not None
ESCAPES = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(ESCAPES)


def gh(*args: str) -> str:
    return subprocess.run(
        ["gh", *args], check=True, capture_output=True, text=True
    ).stdout


def list_runs(repo: str, event: str, since: str, limit: int) -> list[dict[str, Any]]:
    runs = json.loads(
        gh(
            "run", "list", "-R", repo, "-w", WORKFLOW, "-e", event, "-L", str(limit),
            "--json", "databaseId,attempt,conclusion,createdAt,headBranch,headSha",
        )
    )
    if len(runs) == limit and runs[-1]["createdAt"] >= since:
        sys.exit(f"{limit} {event} runs do not reach back to {since}; raise --limit.")
    return [
        run
        for run in runs
        if run["createdAt"] >= since and (event != "push" or run["headBranch"] == "main")
    ]


def download(repo: str, run: dict[str, Any], target: Path, *pattern: str) -> bool:
    result = subprocess.run(
        ["gh", "run", "download", str(run["databaseId"]), "-R", repo, "-D", str(target), *pattern],
        capture_output=True,
        text=True,
    )
    return result.returncode == 0


def plan_row(plan: dict[str, Any]) -> dict[str, Any]:
    return {
        "tier": plan["mode"],
        "selected": "all" if plan["mode"] == "full" else len(plan["selectors"]),
    }


def read_run(repo: str, run: dict[str, Any], workdir: Path) -> dict[str, Any]:
    run_dir = workdir / str(run["databaseId"])
    if not download(repo, run, run_dir / "selection", "-n", "playwright-selection"):
        return {"tier": "no plan", "selected": "-", "failed": [], "escapes": []}
    plan = json.loads((run_dir / "selection/plan.json").read_text(encoding="utf-8"))
    failed: set[str] = set()
    if run["conclusion"] == "failure":
        # The latest attempt only: a re-run re-uploads just the shards it re-ran.
        pattern = f"playwright-results-json-*-a{run['attempt']}*"
        results = run_dir / "results"
        # Results expire long before plans (1 day on push, 3 in the queue), and a
        # run that failed in setup uploads none. Either way the escapes are
        # unknown, not clean.
        if not download(repo, run, results, "-p", pattern) or not any(
            results.rglob("results.json")
        ):
            return {**plan_row(plan), "failed": None, "escapes": None}
        failed = ESCAPES.failed_spec_files(results)
    return {
        **plan_row(plan),
        "failed": sorted(failed),
        "escapes": ESCAPES.escapes(plan, failed),
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--since", required=True, help="ISO date, e.g. 2026-12-09")
    parser.add_argument("--repo", default="open-metadata/OpenMetadata")
    parser.add_argument("--limit", type=int, default=300, help="runs listed per event")
    args = parser.parse_args()

    rows = []
    cancelled: Counter[str] = Counter()
    with tempfile.TemporaryDirectory() as tmp:
        for event in ("merge_group", "push"):
            for run in list_runs(args.repo, event, args.since, args.limit):
                if run["conclusion"] not in ("success", "failure"):
                    cancelled[event] += 1
                    continue
                rows.append((event, run, read_run(args.repo, run, Path(tmp))))

    print("| run | event | sha | result | plan | selected | failed specs | escapes |")
    print("| --- | --- | --- | --- | --- | --- | --- | --- |")
    for event, run, row in rows:
        print(
            f"| {run['databaseId']} | {event} | {run['headSha'][:10]} | {run['conclusion']} "
            f"| {row['tier']} | {row['selected']} "
            f"| {'no results' if row['failed'] is None else len(row['failed'])} "
            f"| {'?' if row['escapes'] is None else ', '.join(row['escapes']) or '-'} |"
        )
    tiers = Counter(row["tier"] for _, _, row in rows)
    failed_runs = [row for _, run, row in rows if run["conclusion"] == "failure"]
    escaped_runs = [row for row in failed_runs if row["escapes"]]
    unread_runs = [row for row in failed_runs if row["failed"] is None]
    print(
        f"\n{len(rows)} completed runs since {args.since} "
        f"({', '.join(f'{count} {tier}' for tier, count in tiers.most_common())}); "
        f"cancelled or unfinished: {dict(cancelled) or 0}"
    )
    print(
        f"{len(failed_runs)} failed runs, "
        f"{sum(1 for row in failed_runs if row['tier'] == 'targeted')} with a targeted plan, "
        f"{len(escaped_runs)} with escapes, "
        f"{len(unread_runs)} unread (no results: expired, or failed before any test ran)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
