#!/usr/bin/env python3
"""Writes the per-class durations that weight the integration-test shards of one lane.

TestClassShardFilter spreads a lane's classes over its shards by these durations
(ADR:2026-12-09-integration-lanes-shard-by-test-class). Feed it the failsafe reports of
every shard of one CI run of the lane, for example the `java-it-reports-<profile>-<lane>-*`
artifacts, and commit the output:

    gh run download <run-id> -p 'java-it-reports-postgres-opensearch-parallel-*' -D /tmp/par
    python3 scripts/it_lane_durations.py /tmp/par \
        > openmetadata-integration-tests/src/test/resources/it-lane-durations/parallel.properties

A class missing from the file is still sharded, by its name, so the file only needs refreshing
when a shard drifts well above its siblings.
"""

from __future__ import annotations

import argparse
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

HEADER = (
    "# Seconds each test class took in CI: weights for TestClassShardFilter.\n"
    "# Regenerate with scripts/it_lane_durations.py; do not edit by hand.\n"
)


def class_durations(report_dirs: list[Path]) -> dict[str, float]:
    durations: dict[str, float] = {}
    for report in sorted(p for d in report_dirs for p in d.rglob("TEST-*.xml")):
        suite = ET.parse(report).getroot()
        name = suite.get("name", "").split("$", 1)[0]
        if name:
            durations[name] = durations.get(name, 0.0) + float(suite.get("time") or 0)
    return durations


def render(durations: dict[str, float]) -> str:
    lines = [f"{name}={round(seconds)}" for name, seconds in sorted(durations.items())]
    return HEADER + "\n".join(lines) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("reports", nargs="+", type=Path, help="directories of TEST-*.xml reports")
    args = parser.parse_args()
    durations = class_durations(args.reports)
    if not durations:
        print("no TEST-*.xml reports found", file=sys.stderr)
        return 1
    sys.stdout.write(render(durations))
    return 0


if __name__ == "__main__":
    sys.exit(main())
