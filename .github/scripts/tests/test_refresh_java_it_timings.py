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

"""Guards for the nightly refresh of the Java IT class timings."""

from __future__ import annotations

import importlib.util
import json
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[3]
SCRIPT_PATH = REPO_ROOT / ".github/scripts/refresh_java_it_timings.py"
PROFILE = "mysql-elasticsearch"


def load_refresher():
    spec = importlib.util.spec_from_file_location("refresh_java_it_timings", SCRIPT_PATH)
    assert spec and spec.loader
    module = importlib.util.module_from_spec(spec)
    sys.modules["refresh_java_it_timings"] = module
    spec.loader.exec_module(module)
    return module


REFRESHER = load_refresher()


def write_reports(root: Path, artifact: str, times: dict[str, float]) -> None:
    directory = root / artifact
    directory.mkdir(parents=True)
    for name, seconds in times.items():
        (directory / f"TEST-{name}.xml").write_text(
            f'<?xml version="1.0"?>\n<testsuite name="{name}" time="{seconds}" tests="1"/>\n',
            encoding="utf-8",
        )


def run(tmp_path: Path, run_id: str, times: dict[str, float], **flags: str) -> dict:
    reports = tmp_path / f"reports-{run_id}"
    write_reports(reports, f"java-it-reports-{PROFILE}-parallel-1-{run_id}-1", times)
    timings = tmp_path / "it-timings.json"
    args = [
        "--reports", f"{PROFILE}={reports}",
        "--current", str(timings),
        "--output", str(timings),
        "--source-run-id", run_id,
    ]
    for flag, value in flags.items():
        args += [f"--{flag.replace('_', '-')}", value]
    assert REFRESHER.main(args) == 0
    return json.loads(timings.read_text(encoding="utf-8"))


def test_a_class_takes_the_median_of_its_recent_samples(tmp_path: Path) -> None:
    for run_id, seconds in (("1", 100.0), ("2", 400.0), ("3", 120.0)):
        refreshed = run(tmp_path, run_id, {"a.SlowIT": seconds, "a.FastIT": 5.0})

    profile = refreshed["profiles"][PROFILE]
    assert profile["classes"] == {"a.FastIT": 5.0, "a.SlowIT": 120.0}
    assert profile["samples"]["a.SlowIT"]["seconds"] == [100.0, 400.0, 120.0]
    assert refreshed["classes"] == profile["classes"]


def test_refreshing_the_same_run_again_counts_it_once(tmp_path: Path) -> None:
    run(tmp_path, "1", {"a.SlowIT": 100.0})
    profile = run(tmp_path, "2", {"a.SlowIT": 400.0})["profiles"][PROFILE]

    again = REFRESHER.refresh_profile(profile, {"a.SlowIT": 400.0}, "2", 5)

    assert again["runs"] == ["1", "2"]
    assert again["samples"]["a.SlowIT"]["seconds"] == [100.0, 400.0]


def test_a_run_missing_too_many_known_classes_leaves_the_profile_alone(tmp_path: Path) -> None:
    run(tmp_path, "1", {f"a.C{i}IT": 10.0 for i in range(10)})
    refreshed = run(tmp_path, "2", {f"a.C{i}IT": 99.0 for i in range(8)})

    assert set(refreshed["profiles"][PROFILE]["classes"].values()) == {10.0}
    assert refreshed["profiles"][PROFILE]["runs"] == ["1"]


def test_a_class_absent_from_the_last_samples_runs_is_dropped(tmp_path: Path) -> None:
    keep = {f"a.C{i}IT": 10.0 for i in range(20)}
    run(tmp_path, "1", {**keep, "a.RemovedIT": 10.0}, samples="2")
    after_one_miss = run(tmp_path, "2", keep, samples="2")
    after_two_misses = run(tmp_path, "3", keep, samples="2")

    assert "a.RemovedIT" in after_one_miss["profiles"][PROFILE]["classes"]
    assert "a.RemovedIT" not in after_two_misses["profiles"][PROFILE]["classes"]


def test_a_rerun_attempt_replaces_the_first_attempt(tmp_path: Path) -> None:
    reports = tmp_path / "reports"
    write_reports(reports, f"java-it-reports-{PROFILE}-parallel-1-7-1", {"a.RetriedIT": 900.0})
    write_reports(reports, f"java-it-reports-{PROFILE}-parallel-1-7-2", {"a.RetriedIT": 60.0})

    assert REFRESHER.read_reports(reports) == {"a.RetriedIT": 60.0}


def test_the_shared_table_keeps_the_slowest_profile(tmp_path: Path) -> None:
    current = {
        "model": {"startup_seconds": 240.0},
        "profiles": {"postgres-opensearch-redis": {"classes": {"a.OneIT": 50.0}}},
    }
    refreshed, _ = REFRESHER.refresh(current, {PROFILE: {"a.OneIT": 30.0}}, "1", 5, 0.9)

    assert refreshed["classes"] == {"a.OneIT": 50.0}
    assert refreshed["model"] == {"startup_seconds": 240.0}
