#!/usr/bin/env python3
#  Copyright 2026 Collate
#  Licensed under the Apache License, Version 2.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  http://www.apache.org/licenses/LICENSE-2.0
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

"""Refresh the Java IT class timings the shard planner packs against.

Reads the failsafe TEST-*.xml reports of one nightly, one directory per CI profile, and
folds each class's elapsed time into that profile's recent samples. A class's timing is
the median of its last samples, so one slow night does not move a shard. A profile whose
reports cover less than --min-coverage of the classes it already knows (a cancelled or
timed-out shard) is left unchanged. A class missing from the last --samples accepted
runs of its profile is dropped.
(ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings)

Exits 0 when the output is written (changed or not) and 1 on invalid input.
"""

from __future__ import annotations

import argparse
import json
import re
import statistics
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

_ATTEMPT_RE = re.compile(r"-(\d+)$")


def read_reports(report_dir: Path) -> dict[str, float]:
    """Class FQCN to elapsed seconds; a rerun attempt's report replaces an earlier one."""
    best: dict[str, tuple[int, float]] = {}
    for report in sorted(report_dir.rglob("TEST-*.xml")):
        match = _ATTEMPT_RE.search(report.parent.name)
        attempt = int(match.group(1)) if match else 0
        root = ET.parse(report).getroot()
        name, seconds = root.get("name"), root.get("time")
        if not name or seconds is None:
            continue
        if name not in best or attempt >= best[name][0]:
            best[name] = (attempt, float(seconds.replace(",", "")))
    return {name: seconds for name, (_, seconds) in best.items()}


def refresh_profile(
    profile: dict[str, object], measured: dict[str, float], run_id: str, keep: int
) -> dict[str, object]:
    # A rerun of the same nightly keeps its run id; counting it again would weigh that night twice.
    if run_id in list(profile.get("runs", [])):
        return dict(profile)
    runs = [*list(profile.get("runs", [])), run_id][-keep:]
    samples: dict[str, dict[str, object]] = dict(profile.get("samples", {}))  # type: ignore[arg-type]
    for name, seconds in measured.items():
        previous = list(samples.get(name, {}).get("seconds", []))
        samples[name] = {"seconds": [*previous, round(seconds, 2)][-keep:], "seen": run_id}
    samples = {name: entry for name, entry in samples.items() if entry.get("seen") in runs}
    classes = {
        name: round(statistics.median(entry["seconds"]), 2)  # type: ignore[arg-type]
        for name, entry in sorted(samples.items())
    }
    return {"runs": runs, "classes": classes, "samples": dict(sorted(samples.items()))}


def coverage(profile: dict[str, object], measured: dict[str, float]) -> float:
    known = set(dict(profile.get("classes", {})))
    return len(known & measured.keys()) / len(known) if known else 1.0


def refresh(
    current: dict[str, object],
    reports: dict[str, dict[str, float]],
    run_id: str,
    keep: int,
    min_coverage: float,
) -> tuple[dict[str, object], list[str]]:
    profiles: dict[str, dict[str, object]] = dict(current.get("profiles", {}))  # type: ignore[arg-type]
    notes: list[str] = []
    for label, measured in sorted(reports.items()):
        existing = profiles.get(label, {})
        covered = coverage(existing, measured)
        if not measured or covered < min_coverage:
            notes.append(
                f"- {label}: skipped, reports cover {covered:.0%} of its known classes"
            )
            continue
        profiles[label] = refresh_profile(existing, measured, run_id, keep)
        notes.append(f"- {label}: {len(measured)} classes measured, coverage {covered:.0%}")
    # The shared table serves a profile with no measurements of its own: take the slowest.
    shared: dict[str, float] = {}
    for profile in profiles.values():
        for name, seconds in dict(profile.get("classes", {})).items():
            shared[name] = max(shared.get(name, 0.0), float(seconds))
    refreshed = {
        **current,
        "profiles": dict(sorted(profiles.items())),
        "classes": dict(sorted(shared.items())),
    }
    return refreshed, notes


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--reports",
        action="append",
        required=True,
        metavar="PROFILE=DIR",
        help="A CI profile label and the directory holding its TEST-*.xml reports",
    )
    parser.add_argument("--current", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--source-run-id", required=True)
    parser.add_argument("--samples", type=int, default=5)
    parser.add_argument("--min-coverage", type=float, default=0.9)
    parser.add_argument("--summary", type=Path)
    args = parser.parse_args(argv)

    reports: dict[str, dict[str, float]] = {}
    for spec in args.reports:
        label, sep, directory = spec.partition("=")
        if not sep or not Path(directory).is_dir():
            print(f"--reports expects PROFILE=DIR with an existing directory: {spec}", file=sys.stderr)
            return 1
        reports[label] = read_reports(Path(directory))

    current = json.loads(args.current.read_text(encoding="utf-8")) if args.current.exists() else {}
    refreshed, notes = refresh(current, reports, args.source_run_id, args.samples, args.min_coverage)
    args.output.write_text(json.dumps(refreshed, indent=2) + "\n", encoding="utf-8")

    summary = "\n".join([f"Java IT timings from run {args.source_run_id}:", *notes])
    print(summary)
    if args.summary:
        args.summary.write_text(summary + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
