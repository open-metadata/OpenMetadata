import importlib.util
import json
import os
import subprocess
import sys
from pathlib import Path

SCRIPT_PATH = Path(__file__).with_name("classify_test_outcome.py")
SPEC = importlib.util.spec_from_file_location("classify_test_outcome", SCRIPT_PATH)
assert SPEC is not None and SPEC.loader is not None
CLASSIFIER = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = CLASSIFIER
SPEC.loader.exec_module(CLASSIFIER)


def write_report(path: Path, body: str) -> Path:
    path.write_text(body, encoding="utf-8")
    return path


def test_assertion_failure_is_a_test_failure(tmp_path: Path) -> None:
    report = write_report(
        tmp_path / "TEST-assertion.xml",
        '<testsuite tests="1" failures="1" errors="0" skipped="0">'
        '<testcase classname="ForcedIT" name="forced assertion">'
        '<failure message="expected true"/></testcase>'
        "</testsuite>",
    )
    diagnostic = write_report(tmp_path / "environment.txt", "runner environment")

    result = CLASSIFIER.classify_outcome("failure", 1, [report], [diagnostic])

    assert result["classification"] == "test_failure"
    assert result["tests"] == {"tests": 1, "failures": 1, "errors": 0, "skipped": 0}
    assert result["failedTests"][0]["id"] == "ForcedIT#forced assertion"
    assert result["reports"][0]["sha256"]
    assert result["diagnostics"][0]["sha256"]


def test_setup_failure_has_no_test_result(tmp_path: Path) -> None:
    diagnostic = write_report(tmp_path / "setup.log", "container failed health check")

    result = CLASSIFIER.classify_outcome("skipped", None, [], [diagnostic])

    assert result["classification"] == "setup_failure"
    assert result["reportCount"] == 0
    assert len(result["diagnostics"]) == 1
    assert result["diagnostics"][0]["sha256"]


def test_hung_process_is_distinct_from_setup_failure(tmp_path: Path) -> None:
    try:
        subprocess.run(
            [sys.executable, "-c", "import time; time.sleep(10)"],
            check=False,
            timeout=0.01,
        )
    except subprocess.TimeoutExpired as error:
        diagnostic = write_report(tmp_path / "process-timeout.txt", str(error))
    else:
        raise AssertionError("The forced hung process unexpectedly completed")

    result = CLASSIFIER.classify_outcome("failure", 124, [], [diagnostic])

    assert result["classification"] == "hung_test"
    assert result["exitCode"] == 124
    assert result["diagnostics"][0]["sha256"]


def test_failsafe_fork_timeout_is_a_hung_test(tmp_path: Path) -> None:
    diagnostic = write_report(
        tmp_path / "failsafe.dumpstream", "There was a timeout in the fork"
    )

    result = CLASSIFIER.classify_outcome("failure", 1, [], [diagnostic])

    assert result["classification"] == "hung_test"
    assert result["diagnostics"][0]["sha256"]


def test_pytest_timeout_is_a_hung_test(tmp_path: Path) -> None:
    report = write_report(
        tmp_path / "TEST-timeout.xml",
        '<testsuite tests="1" failures="1" errors="0" skipped="0">'
        '<testcase classname="TestWorker" name="test_stuck">'
        '<failure message="Timeout (&gt;300.0s) from pytest-timeout."/>'
        "</testcase></testsuite>",
    )
    diagnostic = write_report(
        tmp_path / "unit-test-run.log",
        "FAILED test_worker.py::test_stuck - Failed: Timeout (>300.0s) from pytest-timeout.",
    )

    result = CLASSIFIER.classify_outcome("failure", 1, [report], [diagnostic])

    assert result["classification"] == "hung_test"
    assert result["failedTests"][0]["id"] == "TestWorker#test_stuck"


def test_pytest_timeout_at_end_of_large_log_is_a_hung_test(tmp_path: Path) -> None:
    diagnostic = write_report(
        tmp_path / "unit-test-run.log",
        "x" * (2 * 1024 * 1024) + "\nTimeout (>300.0s) from pytest-timeout.",
    )

    result = CLASSIFIER.classify_outcome("failure", 1, [], [diagnostic])

    assert result["classification"] == "hung_test"


def test_passing_report_is_passed(tmp_path: Path) -> None:
    report = write_report(
        tmp_path / "TEST-pass.xml",
        '<testsuite tests="2" failures="0" errors="0" skipped="1">'
        '<testcase name="passes"/><testcase name="skips"><skipped/></testcase>'
        "</testsuite>",
    )

    result = CLASSIFIER.classify_outcome("success", 0, [report], [])

    assert result["classification"] == "passed"
    assert result["tests"]["tests"] == 2
    assert result["tests"]["skipped"] == 1


def test_timeout_configuration_does_not_mark_successful_run_as_hung(
    tmp_path: Path,
) -> None:
    report = write_report(
        tmp_path / "TEST-pass.xml",
        '<testsuite tests="1" failures="0" errors="0" skipped="0">'
        '<testcase name="passes"/></testsuite>',
    )
    diagnostic = write_report(
        tmp_path / "maven.log",
        "Redis cache provider initialized (commandTimeoutMs=1000)",
    )

    result = CLASSIFIER.classify_outcome("success", 0, [report], [diagnostic])

    assert result["classification"] == "passed"


def test_success_without_reports_fails_closed() -> None:
    result = CLASSIFIER.classify_outcome("success", 0, [], [])

    assert result["classification"] == "missing_results"


def test_malformed_report_is_infrastructure_failure(tmp_path: Path) -> None:
    report = write_report(tmp_path / "TEST-broken.xml", "<testsuite>")

    result = CLASSIFIER.classify_outcome("failure", 1, [report], [])

    assert result["classification"] == "infrastructure_failure"
    assert len(result["reportParseErrors"]) == 1


def test_cli_writes_machine_readable_outcome_and_summary(tmp_path: Path) -> None:
    report = write_report(
        tmp_path / "TEST-pass.xml",
        '<testsuite tests="1" failures="0" errors="0" skipped="0">'
        '<testcase classname="PassingIT" name="passes"/>'
        "</testsuite>",
    )
    diagnostic = write_report(tmp_path / "environment.txt", "runner environment")
    output = tmp_path / "outcome.json"
    summary = tmp_path / "summary.md"
    environment = os.environ | {
        "TEST_PROFILE": "forced-profile",
        "TEST_LANE": "parallel",
    }

    completed = subprocess.run(
        [
            sys.executable,
            str(SCRIPT_PATH),
            "--step-outcome",
            "success",
            "--exit-code",
            "0",
            "--report-glob",
            str(report),
            "--diagnostic-glob",
            str(diagnostic),
            "--output",
            str(output),
            "--summary",
            str(summary),
        ],
        check=False,
        capture_output=True,
        env=environment,
        text=True,
    )

    result = json.loads(output.read_text(encoding="utf-8"))
    assert completed.returncode == 0
    assert result["classification"] == "passed"
    assert result["context"]["profile"] == "forced-profile"
    assert result["context"]["lane"] == "parallel"
    assert result["reports"][0]["sha256"]
    assert result["diagnostics"][0]["sha256"]
    assert "Classification: `passed`" in summary.read_text(encoding="utf-8")


def test_cli_fails_closed_when_a_successful_step_has_no_results(tmp_path: Path) -> None:
    output = tmp_path / "outcome.json"

    completed = subprocess.run(
        [
            sys.executable,
            str(SCRIPT_PATH),
            "--step-outcome",
            "success",
            "--exit-code",
            "0",
            "--output",
            str(output),
        ],
        check=False,
        capture_output=True,
        text=True,
    )

    result = json.loads(output.read_text(encoding="utf-8"))
    assert completed.returncode == 1
    assert result["classification"] == "missing_results"


def write_suite(directory: Path, class_name: str, seconds: float) -> Path:
    return write_report(
        directory / f"TEST-{class_name}.xml",
        f'<testsuite name="{class_name}" time="{seconds}" tests="1" failures="0" '
        f'errors="0" skipped="0"><testcase classname="{class_name}" name="runs"/>'
        "</testsuite>",
    )


def write_source(root: Path, class_name: str, annotations: str) -> None:
    source = root.joinpath(*class_name.split(".")).with_suffix(".java")
    source.parent.mkdir(parents=True, exist_ok=True)
    simple_name = class_name.rsplit(".", 1)[-1]
    source.write_text(
        f"package {class_name.rsplit('.', 1)[0]};\n\n"
        f"/** Mentions @Isolated in prose only. */\n{annotations}\n"
        f"class {simple_name} {{}}\n",
        encoding="utf-8",
    )


def test_finished_lane_reports_slowest_and_exclusive_classes(tmp_path: Path) -> None:
    source_root = tmp_path / "src"
    write_source(source_root, "it.tests.AloneIT", "@Isolated")
    write_source(source_root, "it.tests.SerialTaggedIT", "@Tag(TestTags.SERIAL)")
    write_source(
        source_root,
        "it.tests.GlobalLockIT",
        "class Holder {\n  @Test\n  @ResourceLock(value = Resources.GLOBAL, mode = READ_WRITE)\n"
        "  void runsAlone() {}\n}",
    )
    write_source(source_root, "it.tests.SharedIT", "")
    reports = [
        write_suite(tmp_path, "it.tests.AloneIT", 120),
        write_suite(tmp_path, "it.tests.SerialTaggedIT", 60),
        write_suite(tmp_path, "it.tests.GlobalLockIT$Nested", 30),
        write_suite(tmp_path, "it.tests.SharedIT", 700),
    ]

    durations = CLASSIFIER.lane_durations(
        reports,
        1200,
        3900,
        CLASSIFIER._exclusive_classes(source_root),
        "parallel",
    )

    assert durations["exclusiveSeconds"] == 210
    assert durations["exclusiveClassCount"] == 3
    assert durations["slowestClasses"][0] == {
        "className": "it.tests.SharedIT",
        "seconds": 700,
    }
    assert [entry["className"] for entry in durations["slowClasses"]] == [
        "it.tests.SharedIT"
    ]
    assert len(durations["warnings"]) == 2
    assert "concurrent lane parallel" in durations["warnings"][0]
    assert "it.tests.SharedIT ran 11.7 min" in durations["warnings"][1]


def test_exclusive_time_in_the_serial_lane_is_not_a_warning(tmp_path: Path) -> None:
    reports = [write_suite(tmp_path, "it.tests.AloneIT", 120)]

    durations = CLASSIFIER.lane_durations(
        reports, 600, 3900, {"it.tests.AloneIT"}, "global-state"
    )

    assert durations["exclusiveSeconds"] == 120
    assert durations["warnings"] == []


def test_killed_lane_warns_on_wall_time_with_partial_reports(tmp_path: Path) -> None:
    complete = write_suite(tmp_path, "it.tests.FinishedIT", 300)
    partial = write_report(tmp_path / "TEST-it.tests.KilledIT.xml", "<testsuite")
    environment = os.environ | {
        "TEST_PROFILE": "forced-profile",
        "TEST_LANE": "parallel",
        "TEST_WALL_SECONDS": "3900",
        "TEST_LIMIT_SECONDS": "3900",
    }
    output = tmp_path / "outcome.json"
    summary = tmp_path / "summary.md"

    completed = subprocess.run(
        [
            sys.executable,
            str(SCRIPT_PATH),
            "--step-outcome",
            "failure",
            "--exit-code",
            "124",
            "--report-glob",
            str(complete),
            "--report-glob",
            str(partial),
            "--output",
            str(output),
            "--summary",
            str(summary),
        ],
        check=False,
        capture_output=True,
        env=environment,
        text=True,
    )

    result = json.loads(output.read_text(encoding="utf-8"))
    summary_text = summary.read_text(encoding="utf-8")
    assert completed.returncode == 0
    assert result["classification"] == "hung_test"
    assert result["durations"]["wallSeconds"] == 3900
    assert result["durations"]["classSeconds"] == 300
    assert "::warning title=Integration lane duration::Lane wall time 65.0 min is 100%" in (
        completed.stdout
    )
    assert "### Lane duration" in summary_text
    assert "65.0 min of the 65.0 min limit (100%)" in summary_text
    assert "| `it.tests.FinishedIT` | 5.0 |" in summary_text


def test_summary_has_no_duration_block_without_wall_time(tmp_path: Path) -> None:
    report = write_suite(tmp_path, "it.tests.FinishedIT", 30)
    output = tmp_path / "outcome.json"
    summary = tmp_path / "summary.md"
    environment = {
        key: value for key, value in os.environ.items() if key != "TEST_WALL_SECONDS"
    }

    subprocess.run(
        [
            sys.executable,
            str(SCRIPT_PATH),
            "--step-outcome",
            "success",
            "--exit-code",
            "0",
            "--report-glob",
            str(report),
            "--output",
            str(output),
            "--summary",
            str(summary),
        ],
        check=False,
        capture_output=True,
        env=environment,
        text=True,
    )

    assert "durations" not in json.loads(output.read_text(encoding="utf-8"))
    assert "Lane duration" not in summary.read_text(encoding="utf-8")
