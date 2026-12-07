"""Classify a CI test process from its exit state, JUnit reports, and diagnostics."""

import argparse
import glob
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path
from xml.etree import ElementTree

HANG_EXIT_CODES = {124}
DIAGNOSTIC_SCAN_BYTES = 2 * 1024 * 1024
HANG_PATTERN = re.compile(
    r"\bTimeout\s+\(>\d+(?:\.\d+)?s\)\s+from\s+pytest-timeout\b|"
    r"(?:\bfork(?:ed)?(?:\s+(?:process|vm))?\b|\btest process\b|\bcommand\b|\bprocess\b)"
    r".{0,80}\b(?:timed out|timeout)\b|"
    r"\b(?:timed out|timeout)\b.{0,80}"
    r"(?:\bfork(?:ed)?(?:\s+(?:process|vm))?\b|\btest process\b|\bcommand\b|\bprocess\b)",
    re.IGNORECASE | re.DOTALL,
)
LANE_TARGET_SECONDS = 50 * 60
LANE_WARNING_RATIO = 0.8
SLOW_CLASS_SECONDS = 10 * 60
SLOWEST_CLASS_COUNT = 10
CONCURRENT_LANES = {"parallel", "rdf"}
EXCLUSIVE_PATTERN = re.compile(
    r"^@(?:Isolated\b|(?:org\.junit\.jupiter\.api\.)?Tag\((?:\"serial\"|TestTags\.SERIAL)\))"
    r"|@ResourceLock\s*\([^)]*Resources\.GLOBAL",
    re.MULTILINE,
)


def _local_name(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def _junit_counts(
    report_files: list[Path],
) -> tuple[dict[str, int], list[dict[str, str]], list[str]]:
    totals = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0}
    failed_tests = []
    parse_errors = []
    for report_file in report_files:
        try:
            root = ElementTree.parse(report_file).getroot()
        except (ElementTree.ParseError, OSError) as error:
            parse_errors.append(f"{report_file}: {error}")
            continue

        test_cases = [
            element for element in root.iter() if _local_name(element.tag) == "testcase"
        ]
        if test_cases:
            totals["tests"] += len(test_cases)
            for test_case in test_cases:
                children_by_name = {
                    _local_name(child.tag): child for child in test_case
                }
                child_names = set(children_by_name)
                totals["failures"] += int("failure" in child_names)
                totals["errors"] += int("error" in child_names)
                totals["skipped"] += int("skipped" in child_names)
                for failure_type in ("failure", "error"):
                    failure = children_by_name.get(failure_type)
                    if failure is None:
                        continue
                    class_name = test_case.attrib.get("classname", "")
                    test_name = test_case.attrib.get("name", "")
                    failed_tests.append(
                        {
                            "id": f"{class_name}#{test_name}",
                            "className": class_name,
                            "name": test_name,
                            "type": failure_type,
                            "message": failure.attrib.get("message", "")[:1000],
                            "report": str(report_file),
                        }
                    )
            continue

        if _local_name(root.tag) in {"testsuite", "testsuites"}:
            for key in totals:
                try:
                    totals[key] += int(root.attrib.get(key, "0"))
                except ValueError:
                    parse_errors.append(
                        f"{report_file}: invalid {key} count {root.attrib.get(key)!r}"
                    )
    return totals, failed_tests, parse_errors


def _suite_durations(report_files: list[Path]) -> dict[str, float]:
    durations: dict[str, float] = {}
    for report_file in report_files:
        try:
            root = ElementTree.parse(report_file).getroot()
        except (ElementTree.ParseError, OSError):
            continue
        suites = [
            element
            for element in root.iter()
            if _local_name(element.tag) == "testsuite" and element.get("name")
        ]
        for suite in suites:
            try:
                seconds = float(suite.get("time", "0").replace(",", ""))
            except ValueError:
                continue
            name = suite.get("name", "")
            durations[name] = durations.get(name, 0.0) + seconds
    return durations


def _exclusive_classes(source_root: Path) -> set[str]:
    exclusive = set()
    for source_file in source_root.rglob("*.java"):
        try:
            content = source_file.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        if EXCLUSIVE_PATTERN.search(content):
            relative = source_file.relative_to(source_root).with_suffix("")
            exclusive.add(".".join(relative.parts))
    return exclusive


def _top_level_class(class_name: str) -> str:
    return class_name.split("$", 1)[0]


def _duration_warnings(durations: dict[str, object], lane: str) -> list[str]:
    warnings = []
    wall = durations["wallSeconds"]
    limit = durations["limitSeconds"]
    if limit and wall >= LANE_WARNING_RATIO * limit:
        warnings.append(
            f"Lane wall time {_minutes(wall)} min is {round(100 * wall / limit)}% "
            f"of the {_minutes(limit)} min limit."
        )
    if lane in CONCURRENT_LANES and durations["exclusiveSeconds"] > 0:
        warnings.append(
            f"{durations['exclusiveClassCount']} exclusive classes run "
            f"{_minutes(durations['exclusiveSeconds'])} min one at a time "
            f"in the concurrent lane {lane}."
        )
    for slow_class in durations["slowClasses"]:
        warnings.append(
            f"{slow_class['className']} ran {_minutes(slow_class['seconds'])} min, "
            f"over {_minutes(SLOW_CLASS_SECONDS)} min."
        )
    return warnings


def lane_durations(
    report_files: list[Path],
    wall_seconds: int,
    limit_seconds: int,
    exclusive_classes: set[str],
    lane: str,
) -> dict[str, object]:
    class_seconds = _suite_durations(report_files)
    exclusive = {
        name: seconds
        for name, seconds in class_seconds.items()
        if _top_level_class(name) in exclusive_classes
    }
    ranked = sorted(class_seconds.items(), key=lambda item: (-item[1], item[0]))
    durations: dict[str, object] = {
        "wallSeconds": wall_seconds,
        "limitSeconds": limit_seconds,
        "targetSeconds": LANE_TARGET_SECONDS,
        "classSeconds": round(sum(class_seconds.values()), 1),
        "exclusiveSeconds": round(sum(exclusive.values()), 1),
        "exclusiveClassCount": len({_top_level_class(name) for name in exclusive}),
        "slowestClasses": [
            {"className": name, "seconds": round(seconds, 1)}
            for name, seconds in ranked[:SLOWEST_CLASS_COUNT]
        ],
        "slowClasses": [
            {"className": name, "seconds": round(seconds, 1)}
            for name, seconds in ranked
            if seconds > SLOW_CLASS_SECONDS
        ],
    }
    durations["warnings"] = _duration_warnings(durations, lane)
    return durations


def _minutes(seconds: float) -> str:
    return f"{seconds / 60:.1f}"


def _duration_summary(durations: dict[str, object]) -> str:
    wall = durations["wallSeconds"]
    limit = durations["limitSeconds"]
    share = f" ({round(100 * wall / limit)}%)" if limit else ""
    lines = [
        "",
        "### Lane duration",
        "",
        f"- Wall time: {_minutes(wall)} min of the {_minutes(limit)} min limit{share}; "
        f"target {_minutes(durations['targetSeconds'])} min",
        f"- Exclusive classes: {durations['exclusiveClassCount']}, "
        f"{_minutes(durations['exclusiveSeconds'])} min",
        f"- Class time, summed: {_minutes(durations['classSeconds'])} min",
        "",
        "| Slowest classes | Minutes |",
        "|---|---|",
    ]
    lines.extend(
        f"| `{entry['className']}` | {_minutes(entry['seconds'])} |"
        for entry in durations["slowestClasses"]
    )
    lines.append("")
    return "\n".join(lines) + "\n"


def _contains_process_timeout(diagnostic_files: list[Path]) -> bool:
    for diagnostic_file in diagnostic_files:
        try:
            with diagnostic_file.open("rb") as file_handle:
                file_handle.seek(0, os.SEEK_END)
                size = file_handle.tell()
                file_handle.seek(0)
                if size <= DIAGNOSTIC_SCAN_BYTES:
                    raw_content = file_handle.read()
                else:
                    segment_size = DIAGNOSTIC_SCAN_BYTES // 2
                    head = file_handle.read(segment_size)
                    file_handle.seek(-segment_size, os.SEEK_END)
                    raw_content = head + file_handle.read(segment_size)
                content = raw_content.decode("utf-8", errors="replace")
        except OSError:
            continue
        if HANG_PATTERN.search(content):
            return True
    return False


def _file_manifest(files: list[Path]) -> list[dict[str, object]]:
    manifest = []
    for file_path in files:
        try:
            digest = hashlib.sha256(file_path.read_bytes()).hexdigest()
            manifest.append(
                {
                    "path": str(file_path),
                    "bytes": file_path.stat().st_size,
                    "sha256": digest,
                }
            )
        except OSError as error:
            manifest.append({"path": str(file_path), "error": str(error)})
    return manifest


def classify_outcome(
    step_outcome: str,
    exit_code: int | None,
    report_files: list[Path],
    diagnostic_files: list[Path],
) -> dict[str, object]:
    tests, failed_tests, parse_errors = _junit_counts(report_files)
    reasons = []

    if step_outcome == "cancelled":
        classification = "cancelled"
        reasons.append("The test step was cancelled.")
    elif exit_code in HANG_EXIT_CODES or (
        step_outcome != "success" and _contains_process_timeout(diagnostic_files)
    ):
        classification = "hung_test"
        reasons.append("The test process exceeded its bounded execution time.")
    elif tests["failures"] + tests["errors"] > 0:
        classification = "test_failure"
        reasons.append("JUnit reported a test failure or error.")
    elif parse_errors:
        classification = "infrastructure_failure"
        reasons.append("One or more JUnit reports could not be parsed.")
    elif step_outcome == "success" and tests["tests"] == 0:
        classification = "missing_results"
        reasons.append("The test step succeeded without reporting any tests.")
    elif step_outcome in {"failure", "skipped", "unknown", ""} and tests["tests"] == 0:
        classification = "setup_failure"
        reasons.append("The test process did not produce a test result.")
    elif step_outcome != "success" or exit_code not in {None, 0}:
        classification = "infrastructure_failure"
        reasons.append("Tests did not fail, but the surrounding test process failed.")
    else:
        classification = "passed"
        reasons.append("The test process and every reported test passed.")

    return {
        "schemaVersion": 1,
        "classification": classification,
        "stepOutcome": step_outcome,
        "exitCode": exit_code,
        "tests": tests,
        "failedTests": failed_tests,
        "reportCount": len(report_files),
        "reports": _file_manifest(report_files),
        "reportParseErrors": parse_errors,
        "diagnostics": _file_manifest(diagnostic_files),
        "reasons": reasons,
    }


def _expand_globs(patterns: list[str]) -> list[Path]:
    return sorted(
        {
            Path(match)
            for pattern in patterns
            for match in glob.glob(pattern, recursive=True)
            if Path(match).is_file()
        },
        key=str,
    )


def _parse_exit_code(value: str) -> int | None:
    return int(value) if value.strip() else None


def _parse_seconds(value: str) -> int | None:
    return int(value) if value.strip() else None


def _source_sha() -> str:
    try:
        return subprocess.run(
            ["git", "rev-parse", "HEAD"],
            check=True,
            capture_output=True,
            text=True,
        ).stdout.strip()
    except (OSError, subprocess.CalledProcessError):
        return os.environ.get("GITHUB_SHA", "")


def _summary(result: dict[str, object]) -> str:
    tests = result["tests"]
    context = result.get("context", {})
    return "\n".join(
        [
            "### Test outcome classification",
            "",
            f"- Classification: `{result['classification']}`",
            f"- Source SHA: `{context.get('sourceSha', '')}`",
            f"- Profile/lane: `{context.get('profile', '')}` / `{context.get('lane', '')}`",
            f"- Step outcome: `{result['stepOutcome']}`",
            f"- Exit code: `{result['exitCode']}`",
            f"- JUnit: {tests['tests']} tests, {tests['failures']} failures, "
            f"{tests['errors']} errors, {tests['skipped']} skipped",
            f"- Reports: {result['reportCount']}",
            f"- Diagnostics: {len(result['diagnostics'])}",
            f"- Reason: {result['reasons'][0]}",
            "",
        ]
    )


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--step-outcome", required=True)
    parser.add_argument("--exit-code", default="")
    parser.add_argument("--report-glob", action="append", default=[])
    parser.add_argument("--diagnostic-glob", action="append", default=[])
    parser.add_argument("--output", required=True)
    parser.add_argument("--summary")
    parser.add_argument(
        "--exclusive-source-root",
        help="Test source tree scanned for exclusive classes in the duration summary.",
    )
    args = parser.parse_args()

    report_files = _expand_globs(args.report_glob)
    diagnostic_files = _expand_globs(args.diagnostic_glob)
    result = classify_outcome(
        args.step_outcome,
        _parse_exit_code(args.exit_code),
        report_files,
        diagnostic_files,
    )
    result["context"] = {
        "sourceSha": _source_sha(),
        "profile": os.environ.get("TEST_PROFILE", ""),
        "lane": os.environ.get("TEST_LANE", ""),
        "runId": os.environ.get("GITHUB_RUN_ID", ""),
        "runAttempt": os.environ.get("GITHUB_RUN_ATTEMPT", ""),
    }
    wall_seconds = _parse_seconds(os.environ.get("TEST_WALL_SECONDS", ""))
    if wall_seconds is not None:
        source_root = args.exclusive_source_root
        result["durations"] = lane_durations(
            report_files,
            wall_seconds,
            _parse_seconds(os.environ.get("TEST_LIMIT_SECONDS", "")) or 0,
            _exclusive_classes(Path(source_root)) if source_root else set(),
            result["context"]["lane"],
        )

    output_path = Path(args.output)
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(
        json.dumps(result, indent=2, sort_keys=True) + "\n", encoding="utf-8"
    )

    summary = _summary(result)
    durations = result.get("durations")
    if durations:
        summary += _duration_summary(durations)
        for warning in durations["warnings"]:
            print(f"::warning title=Integration lane duration::{warning}")
    summary_path = args.summary or os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        with Path(summary_path).open("a", encoding="utf-8") as summary_file:
            summary_file.write(summary)
    print(summary, end="")

    return int(args.step_outcome == "success" and result["classification"] != "passed")


if __name__ == "__main__":
    raise SystemExit(main())
