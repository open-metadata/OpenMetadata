from __future__ import annotations

import importlib.util
import json
import os
import subprocess
import sys
from pathlib import Path

import pytest


SCRIPTS = Path(__file__).parents[1]


def load_script(name: str):
    spec = importlib.util.spec_from_file_location(name, SCRIPTS / f"{name}.py")
    assert spec and spec.loader
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


def test_duration_aware_sharding_uses_longest_processing_time_first():
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit("chromium", "a.spec.ts", "a", weight_ms=80),
        planner.Unit("chromium", "b.spec.ts", "b", weight_ms=70),
        planner.Unit("chromium", "c.spec.ts", "c", weight_ms=30),
        planner.Unit("chromium", "d.spec.ts", "d", weight_ms=20),
    ]

    shards = planner.assign_lpt(units, 2)

    assert [sum(unit.weight_ms for unit in shard) for shard in shards] == [100, 100]


def test_full_common_shard_count_is_capped_at_the_common_max():
    planner = load_script("build_playwright_shards")
    cap = planner.COMMON_MAX_SHARDS
    # Enough content to push the calculated shard count comfortably above
    # the cap — the exact figure is unimportant; we just need
    # `calculated > cap` so the min(cap, …) clamp is what returns.
    units = [
        planner.Unit(
            "chromium",
            f"{index}.spec.ts",
            str(index),
            weight_ms=1_000_000,
        )
        for index in range(cap * 4)
    ]

    assert planner.shard_count(units, "chromium", "full") == cap


def test_predicted_execution_applies_runner_efficiency():
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit("chromium", f"{index}.spec.ts", str(index), weight_ms=1_040_000)
        for index in range(3)
    ]

    assert sum(unit.weight_ms for unit in units) / 3 < planner.TARGET_MS
    assert planner.predicted_execution_ms(units, 3) > planner.TARGET_MS


def test_common_assignment_stays_within_the_execution_ceiling():
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit("chromium", f"{index}.spec.ts", str(index), weight_ms=940_000)
        for index in range(13)
    ]

    shards = planner.assign_lane_within_budget(units, "chromium", "targeted")

    assert len(shards) == 5
    assert all(
        planner.predicted_execution_ms(shard, 3) <= planner.TARGET_MS
        for shard in shards
    )


@pytest.mark.parametrize("mode", ["full", "targeted"])
def test_visual_assignment_splits_without_losing_cases_or_raising_the_budget(mode):
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit(
            "visual-regression",
            f"VisualRegression/area-{index}.spec.ts",
            f"area {index}",
            weight_ms=600_000,
            test_ids={f"visual-case-{index}"},
        )
        for index in range(8)
    ]

    shards = planner.assign_lane_within_budget(units, "visual", mode)

    assert len(shards) == 2
    assert all(
        planner.predicted_execution_ms(shard, 3, "visual") <= planner.TARGET_MS
        for shard in shards
    )
    assigned = [
        test_id for shard in shards for unit in shard for test_id in unit.test_ids
    ]
    assert sorted(assigned) == [f"visual-case-{index}" for index in range(8)]


def test_visual_planning_reserves_measured_browser_overhead():
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit(
            "visual-regression",
            f"VisualRegression/area-{index}.spec.ts",
            f"area {index}",
            weight_ms=600_000,
        )
        for index in range(9)
    ]

    shards = planner.assign_lane_within_budget(units, "visual", "targeted")

    # Two shards put fifty worker-minutes on one runner. The observed Linux
    # visual throughput cannot finish that work within the twenty-minute cap.
    assert len(shards) == 3


def test_visual_assignment_preserves_the_bounded_side_lane_ceiling():
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit(
            "visual-regression", f"{index}.spec.ts", str(index), weight_ms=600_000
        )
        for index in range(43)
    ]

    with pytest.raises(SystemExit, match=r"Lane visual needs more than 8 shards"):
        planner.assign_lane_within_budget(units, "visual", "full")


def test_full_mode_chromium_converges_above_the_old_24_shard_ceiling():
    # Regression guard for BOTH historical outages on this lane:
    # 1. Under budget=19m × cap=24, content past ~1163 worker-minutes
    #    exhausted the cap and aborted planning outright (the #30784
    #    outage — its stop-gap was raising the budget to 21m).
    # 2. Under budget=21m, packed shards ran into the 25-minute wrapper on
    #    tail-ratio runs (run 32209040146 — SIGTERM with 162/164 passed).
    # The durable configuration is budget=19m × cap=28: the allocator must
    # converge within the ceiling AND genuinely need more than 24 shards —
    # so quietly reverting COMMON_MAX_SHARDS to 24 fails here rather than
    # only in the merge queue. The content shape mirrors reality post
    # audit-splitting: many fine-grained units (1300 × 1 min ≈ today's
    # ~1200 worker-minutes of chromium content), not a few near-atomic
    # blocks whose granularity would distort LPT balance.
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit(
            "chromium", f"fine-{index}.spec.ts", str(index), weight_ms=60_000
        )
        for index in range(1300)
    ]

    shards = planner.assign_lane_within_budget(units, "chromium", "full")

    workers = planner.LANE_WORKERS.get("chromium", 3)
    heaviest_ms = max(
        planner.predicted_execution_ms(shard, workers) for shard in shards
    )
    assert len(shards) <= planner.COMMON_MAX_SHARDS
    assert heaviest_ms <= planner.COMMON_SHARD_BUDGET_MS
    assert len(shards) > 24


def test_full_mode_chromium_reports_a_lane_the_ceiling_cannot_hold():
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit(
            "chromium", f"huge-{index}.spec.ts", str(index), weight_ms=19 * 60 * 1000
        )
        for index in range(120)
    ]

    with pytest.raises(SystemExit, match=r"needs more than 28 shards"):
        planner.assign_lane_within_budget(units, "chromium", "full")


def test_shard_pattern_includes_project_and_file():
    planner = load_script("build_playwright_shards")
    unit = planner.Unit(
        "Basic",
        "Pages/Login.spec.ts",
        "Login page",
        grep_titles={("Basic", "Pages/Login.spec.ts", "Login page")},
    )

    assert unit.pattern == (
        r"(?:^Basic(?:\s+@\S+)*\s+Pages/Login\.spec\.ts"
        r"(?:\s+@\S+)*\s+Login\ page(?:\s+@\S+)*$)"
    )


def test_history_uses_p75_and_leaf_identity_fallback(tmp_path):
    planner = load_script("build_playwright_shards")
    history_files = []
    for index, duration in enumerate((100, 200, 300)):
        history = tmp_path / f"history-{index}.json"
        history.write_text(
            json.dumps(
                {
                    "mode": "full",
                    "tests": [
                        {
                            "id": "old-project-id",
                            "file": "Features/Ingestion.spec.ts",
                            "leafTitle": "runs ingestion",
                            "durationMs": duration,
                        }
                    ],
                }
            )
        )
        history_files.append(history)

    weights, identity_weights = planner.load_history(history_files)

    assert weights["old-project-id"] == 250
    assert identity_weights[("Features/Ingestion.spec.ts", "runs ingestion")] == 250


def test_history_ignores_a_run_measured_on_a_degraded_runner(tmp_path, capsys):
    # One run 1.5x slower across the board would set the p75 of every test
    # and push chromium past its shard cap (run 36754924437).
    planner = load_script("build_playwright_shards")
    test_count = planner.MIN_SHARED_TESTS_FOR_SLOWDOWN
    history_files = []
    for index, duration in enumerate((1000, 1040, 980, 1500)):
        history = tmp_path / f"history-{index}.json"
        history.write_text(
            json.dumps(
                {
                    "mode": "full",
                    "tests": [
                        {"id": f"test-{test}", "durationMs": duration}
                        for test in range(test_count)
                    ],
                }
            )
        )
        history_files.append(history)

    weights, _ = planner.load_history(history_files)

    assert weights["test-0"] == 1020
    assert "history-3.json" in capsys.readouterr().err


def test_checked_in_baseline_augments_downloaded_history(tmp_path):
    planner = load_script("build_playwright_shards")
    downloaded = tmp_path / "downloaded.json"
    baseline = tmp_path / "timing-baseline.json"
    downloaded.write_text(
        json.dumps(
            {
                "mode": "full",
                "tests": [
                    {
                        "id": "existing-test",
                        "file": "Features/Existing.spec.ts",
                        "title": "existing test",
                        "durationMs": 100,
                    }
                ],
            }
        )
    )
    baseline.write_text(
        json.dumps(
            {
                "mode": "full",
                "tests": [
                    {
                        "id": "existing-test",
                        "file": "Features/Existing.spec.ts",
                        "title": "existing test",
                        "durationMs": 900,
                    },
                    {
                        "id": "new-test",
                        "file": "Features/New.spec.ts",
                        "title": "new test",
                        "durationMs": 200,
                    }
                ],
            }
        )
    )

    weights, identity_weights = planner.load_history_with_baseline(
        [downloaded], baseline
    )

    assert weights == {"existing-test": 100, "new-test": 200}
    assert identity_weights[("Features/Existing.spec.ts", "existing test")] == 100
    assert identity_weights[("Features/New.spec.ts", "new test")] == 200
    assert planner.load_history_with_baseline([downloaded, baseline], baseline) == (
        weights,
        identity_weights,
    )


def test_versioned_baseline_fills_gaps_without_overriding_downloaded_history(
    tmp_path,
):
    planner = load_script("build_playwright_shards")
    history = tmp_path / "history.json"
    baseline = tmp_path / "timing-baseline.json"
    history.write_text(
        json.dumps(
            {
                "mode": "full",
                "tests": [
                    {
                        "id": "existing-test",
                        "file": "Features/Existing.spec.ts",
                        "leafTitle": "uses current history",
                        "durationMs": 200,
                    }
                ],
            }
        )
    )
    baseline.write_text(
        json.dumps(
            {
                "mode": "full",
                "tests": [
                    {
                        "id": "existing-test",
                        "file": "Features/Existing.spec.ts",
                        "leafTitle": "uses current history",
                        "durationMs": 900,
                    },
                    {
                        "id": "new-test",
                        "file": "Features/New.spec.ts",
                        "leafTitle": "uses baseline fallback",
                        "durationMs": 700,
                    },
                ],
            }
        )
    )

    weights, identity_weights = planner.load_history_with_baseline(
        [history], baseline
    )

    assert weights == {"existing-test": 200, "new-test": 700}
    assert identity_weights == {
        ("Features/Existing.spec.ts", "uses current history"): 200,
        ("Features/New.spec.ts", "uses baseline fallback"): 700,
    }


def test_emit_unweighted_warnings_annotates_files_over_threshold(capsys):
    planner = load_script("build_playwright_shards")
    # A file with more tests than UNWEIGHTED_WARN_MIN_TESTS should be annotated.
    file = "Pages/NewSuite.spec.ts"
    units = [
        planner.Unit(
            "chromium",
            file,
            f"unit-{index}",
            test_ids={f"missing-{index}"},
            test_names={f"missing-{index}": f"case {index}"},
        )
        for index in range(planner.UNWEIGHTED_WARN_MIN_TESTS)
    ]

    planner.emit_unweighted_warnings(units, {}, {})

    captured = capsys.readouterr()
    assert f"::warning file={file}::" in captured.err
    assert f"{planner.UNWEIGHTED_WARN_MIN_TESTS} test(s) in {file}" in captured.err


def test_emit_unweighted_warnings_annotates_when_reserved_minutes_over_threshold(capsys):
    planner = load_script("build_playwright_shards")
    # Fewer tests than UNWEIGHTED_WARN_MIN_TESTS but their reserved fallback
    # time exceeds UNWEIGHTED_WARN_MIN_MS should still annotate.
    import math
    trigger_count = max(
        1,
        math.ceil(planner.UNWEIGHTED_WARN_MIN_MS / planner.FALLBACK_TEST_MS),
    )
    assert trigger_count < planner.UNWEIGHTED_WARN_MIN_TESTS
    file = "Pages/SmallHeavy.spec.ts"
    units = [
        planner.Unit(
            "chromium",
            file,
            f"unit-{index}",
            test_ids={f"missing-{index}"},
            test_names={f"missing-{index}": f"case {index}"},
        )
        for index in range(trigger_count)
    ]

    planner.emit_unweighted_warnings(units, {}, {})

    assert f"::warning file={file}::" in capsys.readouterr().err


def test_emit_unweighted_warnings_stays_quiet_below_threshold(capsys):
    planner = load_script("build_playwright_shards")
    # 1 test with fallback = 30_000 ms < UNWEIGHTED_WARN_MIN_MS should not warn.
    assert planner.FALLBACK_TEST_MS < planner.UNWEIGHTED_WARN_MIN_MS
    file = "Pages/Trivial.spec.ts"
    units = [
        planner.Unit(
            "chromium",
            file,
            "sole-unit",
            test_ids={"missing"},
            test_names={"missing": "case"},
        )
    ]

    planner.emit_unweighted_warnings(units, {}, {})

    assert capsys.readouterr().err == ""


def test_emit_unweighted_warnings_ignores_tests_with_history(capsys):
    planner = load_script("build_playwright_shards")
    file = "Pages/Existing.spec.ts"
    units = [
        planner.Unit(
            "chromium",
            file,
            f"unit-{index}",
            test_ids={f"present-{index}"},
            test_names={f"present-{index}": f"case {index}"},
        )
        for index in range(planner.UNWEIGHTED_WARN_MIN_TESTS + 5)
    ]
    weights = {f"present-{index}": 5_000 for index in range(len(units))}

    planner.emit_unweighted_warnings(units, weights, {})

    assert capsys.readouterr().err == ""


def test_stale_baseline_files_flag_all_fallback_files_over_threshold():
    # The exact chromium-12 pattern (#30812): every planned test in a file
    # has no timing evidence (test_weights miss + identity_weights miss)
    # AND the file has >= STALE_BASELINE_MIN_TESTS planned tests.
    planner = load_script("build_playwright_shards")
    stale_file = "Pages/Reactivated.spec.ts"
    units = [
        planner.Unit(
            "chromium",
            stale_file,
            f"unit-{index}",
            test_ids={f"reactivated-{index}"},
            test_names={f"reactivated-{index}": f"case {index}"},
        )
        for index in range(planner.STALE_BASELINE_MIN_TESTS)
    ]

    result = planner.stale_baseline_files_in_plan(units, {}, {})

    assert result == [(stale_file, planner.STALE_BASELINE_MIN_TESTS)]


def test_stale_baseline_files_ignore_files_below_threshold():
    # A file with fewer than STALE_BASELINE_MIN_TESTS on the fallback path
    # is a legitimate "wrote a couple of tests" case, not a re-enable.
    planner = load_script("build_playwright_shards")
    file = "Pages/JustTwoNewTests.spec.ts"
    units = [
        planner.Unit(
            "chromium",
            file,
            f"unit-{index}",
            test_ids={f"new-{index}"},
            test_names={f"new-{index}": f"case {index}"},
        )
        for index in range(planner.STALE_BASELINE_MIN_TESTS - 1)
    ]

    assert planner.stale_baseline_files_in_plan(units, {}, {}) == []


def test_stale_baseline_files_ignore_files_with_any_history():
    # If even one test in the file has real history, it's not the stale
    # pattern — it's just "someone added some new tests to a covered file",
    # which the softer emit_unweighted_warnings covers.
    planner = load_script("build_playwright_shards")
    file = "Pages/Existing.spec.ts"
    units = [
        planner.Unit(
            "chromium",
            file,
            f"unit-{index}",
            test_ids={f"test-{index}"},
            test_names={f"test-{index}": f"case {index}"},
        )
        for index in range(planner.STALE_BASELINE_MIN_TESTS + 3)
    ]
    weights = {"test-0": 5_000}  # a single existing test carries the file

    assert planner.stale_baseline_files_in_plan(units, weights, {}) == []


def test_stale_baseline_files_ignore_files_covered_by_identity_match():
    # Identity fallback (file + leaf title) is treated as real history —
    # the planner uses those weights, so the file is not "stale".
    planner = load_script("build_playwright_shards")
    file = "Pages/RenamedIds.spec.ts"
    units = [
        planner.Unit(
            "chromium",
            file,
            f"unit-{index}",
            test_ids={f"drifted-id-{index}"},
            test_names={f"drifted-id-{index}": f"case {index}"},
        )
        for index in range(planner.STALE_BASELINE_MIN_TESTS + 2)
    ]
    identity_weights = {
        (file, f"case {index}"): 4_000
        for index in range(len(units))
    }

    assert planner.stale_baseline_files_in_plan(units, {}, identity_weights) == []


def test_misrouted_lane_hint_violations_flags_bulk_import_on_chromium():
    # Reproduces PR #30834's bug — BulkImport.spec.ts landed on chromium
    # because the `@import-export` tag was dropped when un-`fixme`ing the
    # describe. The hint check names the file and the expected tag.
    planner = load_script("build_playwright_shards")
    unit = planner.Unit(
        "chromium",  # actual project — wrong
        "Features/BulkImport.spec.ts",
        "Bulk Import Export",
    )

    violations = planner.misrouted_lane_hint_violations([unit])

    assert violations == [
        (
            "Features/BulkImport.spec.ts",
            "chromium",
            "ImportExport",
            "@import-export",
        )
    ]


def test_misrouted_lane_hint_violations_stays_quiet_when_route_matches():
    planner = load_script("build_playwright_shards")
    unit = planner.Unit(
        "ImportExport",
        "Features/BulkImport.spec.ts",
        "Bulk Import Export",
    )

    assert planner.misrouted_lane_hint_violations([unit]) == []


def test_misrouted_lane_hint_violations_matches_import_export_filename_family():
    planner = load_script("build_playwright_shards")
    matching_files = [
        "Features/BulkImport.spec.ts",
        "Features/BulkImportWithDotInName.spec.ts",
        "Features/MetricBulkImportExportEdit.spec.ts",
        "Features/DataQuality/TestCaseImportExportE2eFlow.spec.ts",
        "Pages/GlossaryImportExport.spec.ts",
    ]
    units = [
        planner.Unit("chromium", file, "describe title")
        for file in matching_files
    ]

    violations = planner.misrouted_lane_hint_violations(units)

    assert {v[0] for v in violations} == set(matching_files)


def test_misrouted_lane_hint_violations_ignores_unmatched_filenames():
    # Files without Import/Export or matching patterns must not trip the
    # hint even when they land on chromium — chromium is the correct
    # destination for the vast majority of specs.
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit("chromium", "Pages/Users.spec.ts", "user tests"),
        planner.Unit("chromium", "Features/AdvancedSearch.spec.ts", "Advanced Search"),
        planner.Unit("chromium", "Pages/Entity.spec.ts", "entity tests"),
    ]

    assert planner.misrouted_lane_hint_violations(units) == []


def test_misrouted_lane_hint_violations_dedupes_across_units():
    # After AUDITED_PARALLEL_SUITES splits a file into per-spec units,
    # each unit shares the same file — the violation should collapse to
    # a single entry, not fire once per test.
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit(
            "chromium",
            "Features/BulkImport.spec.ts",
            f"Bulk Import Export › case {index}",
        )
        for index in range(4)
    ]

    violations = planner.misrouted_lane_hint_violations(units)

    assert len(violations) == 1
    assert violations[0][0] == "Features/BulkImport.spec.ts"


def test_main_fails_when_a_targeted_plan_has_a_stale_baseline_file(tmp_path):
    # End-to-end: the planner exits non-zero at PR (targeted) plan time
    # when a file's every planned test is on the fallback path. This is
    # the gate that catches the pattern on PRs instead of on the merge
    # queue (#30812 trigger scenario). Full-mode planning is exempt so
    # nightly/merge_group runs can still generate the timing-history
    # artifact that unblocks the "wait for the next full run" fix.
    import subprocess
    planner_path = SCRIPTS / "build_playwright_shards.py"
    test_list = tmp_path / "test-list.json"
    selection = tmp_path / "selection.json"
    history = tmp_path / "history.json"
    output_dir = tmp_path / "plans"

    # A spec file with 5 tests (== STALE_BASELINE_MIN_TESTS default), all
    # newly discovered — no baseline entries.
    file = "Pages/Reactivated.spec.ts"
    test_list.write_text(
        json.dumps(
            {
                "suites": [
                    {
                        "file": file,
                        "suites": [
                            {
                                "title": "Reactivated tests",
                                "specs": [
                                    {
                                        "id": f"synthetic-{index}",
                                        "title": f"case {index}",
                                        "tests": [{"projectName": "chromium"}],
                                    }
                                    for index in range(5)
                                ],
                            }
                        ],
                    }
                ]
            }
        )
    )
    # Targeted selection matching the stale file — mirrors what the PR
    # selection artifact carries when the PR touches this spec.
    selection.write_text(
        json.dumps(
            {
                "mode": "targeted",
                "selectors": [
                    {"spec": f"playwright/e2e/{file}", "projects": ["auto"]}
                ],
            }
        )
    )
    # History file exists but does not cover any of the discovered specs —
    # every test in the file falls through to FALLBACK_TEST_MS.
    history.write_text(json.dumps({"mode": "full", "tests": []}))

    result = subprocess.run(
        [
            sys.executable,
            str(planner_path),
            "--test-list", str(test_list),
            "--selection", str(selection),
            "--history", str(history),
            "--output-dir", str(output_dir),
        ],
        capture_output=True,
        text=True,
    )

    assert result.returncode != 0, result.stdout + result.stderr
    combined = result.stdout + result.stderr
    assert "Stale timing-baseline.json entries detected" in combined
    assert file in combined
    assert "5 planned test(s)" in combined
    # The `::error file=...::` annotation must carry the full repo-relative
    # spec path so GitHub Actions attaches it inline in the PR checks UI.
    assert (
        f"::error file=openmetadata-ui/src/main/resources/ui/playwright/e2e/{file}::"
        in combined
    )
    # The gate must fire BEFORE the plan is written — matrix.json must not
    # exist, so a downstream `jq` step will visibly fail on the plan step.
    assert not (output_dir / "matrix.json").exists()


def test_main_skips_stale_baseline_gate_in_full_mode(tmp_path):
    # Full-mode (nightly / merge_group) planning must not trip the
    # stale-baseline gate — otherwise the very run that captures the
    # missing timing evidence would fail before it could execute.
    import subprocess
    planner_path = SCRIPTS / "build_playwright_shards.py"
    test_list = tmp_path / "test-list.json"
    selection = tmp_path / "selection.json"
    history = tmp_path / "history.json"
    output_dir = tmp_path / "plans"

    file = "Pages/Reactivated.spec.ts"
    test_list.write_text(
        json.dumps(
            {
                "suites": [
                    {
                        "file": file,
                        "suites": [
                            {
                                "title": "Reactivated tests",
                                "specs": [
                                    {
                                        "id": f"synthetic-{index}",
                                        "title": f"case {index}",
                                        "tests": [{"projectName": "chromium"}],
                                    }
                                    for index in range(5)
                                ],
                            }
                        ],
                    }
                ]
            }
        )
    )
    selection.write_text(json.dumps({"mode": "full"}))
    history.write_text(json.dumps({"mode": "full", "tests": []}))

    result = subprocess.run(
        [
            sys.executable,
            str(planner_path),
            "--test-list", str(test_list),
            "--selection", str(selection),
            "--history", str(history),
            "--output-dir", str(output_dir),
        ],
        capture_output=True,
        text=True,
    )

    combined = result.stdout + result.stderr
    # The stale-baseline gate must NOT fire in full mode — a plan should
    # still be written so the run can execute and refresh the baseline.
    assert "Stale timing-baseline.json entries detected" not in combined
    assert (output_dir / "matrix.json").exists()


def test_main_fails_on_misrouted_lane_hint(tmp_path):
    # End-to-end: the planner exits non-zero at plan time when a hint-file
    # is on the wrong project. This is the guardrail that would have caught
    # PR #30834 at PR review instead of on the merge queue.
    import subprocess
    planner_path = SCRIPTS / "build_playwright_shards.py"
    test_list = tmp_path / "test-list.json"
    selection = tmp_path / "selection.json"
    history = tmp_path / "history.json"
    output_dir = tmp_path / "plans"

    test_list.write_text(
        json.dumps(
            {
                "suites": [
                    {
                        "file": "Features/BulkImport.spec.ts",
                        "suites": [
                            {
                                "title": "Bulk Import Export",
                                "specs": [
                                    {
                                        "id": f"bulk-{index}",
                                        "title": f"case {index}",
                                        "tests": [{"projectName": "chromium"}],
                                    }
                                    for index in range(3)
                                ],
                            }
                        ],
                    }
                ]
            }
        )
    )
    selection.write_text(json.dumps({"mode": "full"}))
    history.write_text(json.dumps({"mode": "full", "tests": []}))

    result = subprocess.run(
        [
            sys.executable,
            str(planner_path),
            "--test-list", str(test_list),
            "--selection", str(selection),
            "--history", str(history),
            "--output-dir", str(output_dir),
        ],
        capture_output=True,
        text=True,
    )

    assert result.returncode != 0, result.stdout + result.stderr
    combined = result.stdout + result.stderr
    assert "routed to the wrong project" in combined
    assert "Features/BulkImport.spec.ts" in combined
    assert "@import-export" in combined
    assert not (output_dir / "matrix.json").exists()


def test_history_includes_retry_time_and_skipped_only_ids_fall_to_fallback(tmp_path):
    # Was previously "only_preserves_explicit_skips" — the planner used to pin
    # weight_ms=0 for tests whose only recorded outcome was 'skipped'. That was
    # correct for tests that STAY skipped but silently wrong for a suite that
    # was skipped at baseline capture and later re-enabled (Pages/Domains.spec.ts,
    # PR #30451): the planner reserved zero budget for the newly-live tests and
    # the shard blew past the 25-minute wall timeout (chromium-12 in run
    # 30716060441). New rule: an all-zero history is treated as no data, so
    # the unit falls through to the identity/FALLBACK_TEST_MS path.
    # The trade-off — a legitimately-skipped test now consumes 30 s of planning
    # budget per re-run — is negligible compared to under-budgeting a
    # re-enabled suite by tens of minutes.
    planner = load_script("build_playwright_shards")
    history = tmp_path / "history.json"
    history.write_text(
        json.dumps(
            {
                "mode": "full",
                "tests": [
                    {
                        "id": "flaky-test",
                        "file": "Features/Entity.spec.ts",
                        "leafTitle": "runs once",
                        "durationMs": 150,
                        "retryDurationMs": 50,
                    },
                    {
                        "id": "known-skip",
                        "file": "Features/Entity.spec.ts",
                        "leafTitle": "zero observation",
                        "durationMs": 0,
                        "outcome": "skipped",
                    },
                    {
                        "id": "expected-zero",
                        "file": "Features/Entity.spec.ts",
                        "leafTitle": "expected zero",
                        "durationMs": 0,
                        "outcome": "expected",
                    },
                ],
            }
        )
    )

    weights, identity_weights = planner.load_history([history])
    units = [
        planner.Unit(
            "chromium",
            "Features/Entity.spec.ts",
            "known skip",
            test_ids={"known-skip"},
            test_names={"known-skip": "zero observation"},
        ),
        planner.Unit(
            "chromium",
            "Features/Entity.spec.ts",
            "expected zero",
            test_ids={"expected-zero"},
            test_names={"expected-zero": "expected zero"},
        ),
        planner.Unit(
            "chromium",
            "Features/Entity.spec.ts",
            "same identity as skip",
            test_ids={"new-same-identity"},
            test_names={"new-same-identity": "zero observation"},
        ),
        planner.Unit(
            "chromium",
            "Features/New.spec.ts",
            "new test",
            test_ids={"new-test"},
            test_names={"new-test": "new test"},
        ),
    ]

    planner.apply_history_weights(units, weights, identity_weights)

    assert weights["flaky-test"] == 150
    assert "known-skip" not in weights
    assert "expected-zero" not in weights
    assert ("Features/Entity.spec.ts", "zero observation") not in identity_weights
    assert units[0].weight_ms == planner.FALLBACK_TEST_MS
    assert units[1].weight_ms == planner.FALLBACK_TEST_MS
    assert units[2].weight_ms == planner.FALLBACK_TEST_MS
    assert units[3].weight_ms == planner.FALLBACK_TEST_MS


def test_versioned_baseline_omits_all_zero_ids_from_weights():
    # Was previously "only_uses_zero_weight_for_skipped_ids". See the sibling
    # test above for the rationale for the behavior change. The behavior we
    # care about is that every zero-duration entry in the checked-in baseline
    # is filtered out of `weights` — regardless of whether its recorded
    # outcome was `skipped` (normal) or `expected` (rare 0-ms observation).
    planner = load_script("build_playwright_shards")
    baseline = SCRIPTS.parents[0] / "playwright/timing-baseline.json"
    payload = json.loads(baseline.read_text())
    zero_tests = [test for test in payload["tests"] if test["durationMs"] == 0]

    # Ensure there's something to check — if a future baseline refresh
    # produces a run with zero skipped/0-ms entries, the `all(...)` below
    # would pass vacuously without exercising the filter. Fail loudly
    # instead so whoever refreshed the baseline knows to either construct
    # a synthetic fixture or convert this to a synthetic test.
    assert zero_tests, (
        "checked-in baseline has no zero-duration entries; this test can "
        "no longer exercise the load_history filter path against real data"
    )

    weights, _ = planner.load_history([baseline])

    assert all(test["id"] not in weights for test in zero_tests)


def test_timing_import_keeps_project_executions_separate(tmp_path, monkeypatch):
    importer = load_script("import_playwright_json_timings")
    report = tmp_path / "results.json"
    output = tmp_path / "timings.json"
    report.write_text(
        json.dumps(
            {
                "suites": [
                    {
                        "file": "Pages/Entity.spec.ts",
                        "specs": [
                            {
                                "id": "shared-spec-id",
                                "title": "renders entity details",
                                "tests": [
                                    {
                                        "projectName": "chromium",
                                        "status": "expected",
                                        "results": [{"duration": 100}],
                                    },
                                    {
                                        "projectName": "Basic",
                                        "status": "flaky",
                                        "results": [
                                            {"duration": 200},
                                            {"duration": 50},
                                        ],
                                    },
                                ],
                            }
                        ],
                    }
                ]
            }
        )
    )
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "import_playwright_json_timings.py",
            "--input-glob",
            str(report),
            "--output",
            str(output),
        ],
    )

    importer.main()

    timings = json.loads(output.read_text())["tests"]
    assert [timing["project"] for timing in timings] == ["Basic", "chromium"]
    project_metrics = [
        (timing["durationMs"], timing["attempts"], timing["retries"])
        for timing in timings
    ]
    assert project_metrics == [
        (250, 2, 1),
        (100, 1, 0),
    ]


def test_ingestion_plans_request_airflow(tmp_path):
    planner = load_script("build_playwright_shards")
    unit = planner.Unit(
        "Ingestion",
        "Features/Ingestion.spec.ts",
        "Ingestion",
        grep_titles={("Ingestion", "Features/Ingestion.spec.ts", "runs ingestion")},
        test_ids={"test-id"},
        weight_ms=1_000,
    )

    matrix_entry = planner.write_plan(tmp_path, "ingestion", 0, [unit])
    plan = json.loads((tmp_path / matrix_entry["plan"]).read_text())

    assert matrix_entry["requiresAirflow"] is True
    assert plan["requiresAirflow"] is True


def test_planner_rejects_a_shard_above_the_execution_budget(tmp_path):
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit(
            "Ingestion",
            f"Features/Ingestion-{index}.spec.ts",
            f"Ingestion {index}",
            grep_titles={
                (
                    "Ingestion",
                    f"Features/Ingestion-{index}.spec.ts",
                    f"runs ingestion {index}",
                )
            },
            test_ids={f"test-{index}"},
            weight_ms=700_000,
        )
        for index in range(2)
    ]

    with pytest.raises(SystemExit, match="above the 20-minute plan budget"):
        planner.write_plan(tmp_path, "ingestion", 0, units)


def test_audited_parallel_suite_is_split_into_individual_tests():
    planner = load_script("build_playwright_shards")
    report = {
        "suites": [
            {
                "file": "Pages/ExplorePageRightPanel.spec.ts",
                "suites": [
                    {
                        "title": "Right Panel Test Suite",
                        "specs": [
                            {
                                "id": "first",
                                "title": "first test",
                                "tests": [{"projectName": "chromium"}],
                            },
                            {
                                "id": "second",
                                "title": "second test",
                                "tests": [{"projectName": "chromium"}],
                            },
                        ],
                    }
                ],
            }
        ]
    }

    units = planner.discover_units(report)

    assert [unit.test_ids for unit in units] == [{"first"}, {"second"}]


def test_hook_heavy_subsuites_in_audited_suite_stay_atomic():
    planner = load_script("build_playwright_shards")
    report = {
        "suites": [
            {
                "file": "Pages/ExplorePageRightPanel.spec.ts",
                "suites": [
                    {
                        "title": "Right Panel Test Suite",
                        "suites": [
                            {
                                "title": "Explore page right panel tests",
                                "suites": [
                                    {
                                        "title": (
                                            "Overview panel - Deleted entity "
                                            "verification"
                                        ),
                                        "specs": [
                                            {
                                                "id": "deleted-user",
                                                "title": "deleted user",
                                                "tests": [{"projectName": "chromium"}],
                                            },
                                            {
                                                "id": "deleted-tag",
                                                "title": "deleted tag",
                                                "tests": [{"projectName": "chromium"}],
                                            },
                                        ],
                                    },
                                    {
                                        "title": "Standalone behavior",
                                        "specs": [
                                            {
                                                "id": "standalone-one",
                                                "title": "standalone test one",
                                                "tests": [{"projectName": "chromium"}],
                                            },
                                            {
                                                "id": "standalone-two",
                                                "title": "standalone test two",
                                                "tests": [{"projectName": "chromium"}],
                                            },
                                        ],
                                    },
                                ],
                            }
                        ],
                    }
                ],
            }
        ]
    }

    units = planner.discover_units(report)
    planner.apply_history_weights(
        units,
        {
            "deleted-user": 100,
            "deleted-tag": 200,
            "standalone-one": 300,
            "standalone-two": 400,
        },
        {},
    )

    assert [unit.test_ids for unit in units] == [
        {"deleted-tag", "deleted-user"},
        {"standalone-one"},
        {"standalone-two"},
    ]
    assert units[0].title.endswith("Overview panel - Deleted entity verification")
    assert units[0].weight_ms == 120_300
    assert [test_id for unit in units for test_id in sorted(unit.test_ids)] == [
        "deleted-tag",
        "deleted-user",
        "standalone-one",
        "standalone-two",
    ]


def test_common_shards_enforce_the_nineteen_minute_budget(tmp_path):
    planner = load_script("build_playwright_shards")
    within_budget = planner.Unit(
        "chromium",
        "within.spec.ts",
        "within",
        grep_titles={("chromium", "within.spec.ts", "within")},
        test_ids={"within"},
        weight_ms=19 * 60 * 1000,
    )
    above_budget = planner.Unit(
        "chromium",
        "above.spec.ts",
        "above",
        grep_titles={("chromium", "above.spec.ts", "above")},
        test_ids={"above"},
        weight_ms=19 * 60 * 1000 + 1,
    )

    planner.write_plan(tmp_path, "chromium", 0, [within_budget])
    with pytest.raises(SystemExit, match="above the 19-minute plan budget"):
        planner.write_plan(tmp_path, "chromium", 1, [above_budget])


def test_data_asset_rule_dependencies_are_added_to_targeted_plans():
    planner = load_script("build_playwright_shards")
    enabled = planner.Unit("DataAssetRulesEnabled", "enabled.spec.ts", "enabled")
    disabled = planner.Unit("DataAssetRulesDisabled", "disabled.spec.ts", "disabled")

    expanded = planner.include_project_dependencies([disabled], [enabled, disabled])

    assert {unit.project for unit in expanded} == {
        "DataAssetRulesEnabled",
        "DataAssetRulesDisabled",
    }


def test_search_rbac_does_not_depend_on_data_asset_rule_assertions():
    planner = load_script("build_playwright_shards")
    enabled = planner.Unit("DataAssetRulesEnabled", "enabled.spec.ts", "enabled")
    disabled = planner.Unit("DataAssetRulesDisabled", "disabled.spec.ts", "disabled")
    search = planner.Unit("SearchRBAC", "search.spec.ts", "search")

    expanded = planner.include_project_dependencies(
        [search], [enabled, disabled, search]
    )

    assert expanded == [search]


def test_targeted_side_lane_grows_past_its_starting_cap_to_meet_the_budget():
    # A targeted PR that touches helpers nearly every spec imports (e.g.
    # playwright/utils/common.ts) selects a whole side lane. The targeted cap
    # of 2 is where such a lane starts, not a ceiling: growing to the
    # full-mode bound beats failing the plan, which is what blocked #33902
    # ("Lane import-export needs more than 2 shards ... predicted at 21.2m").
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit(
            "ImportExport", f"ie-{index}.spec.ts", str(index), weight_ms=60_000
        )
        for index in range(150)
    ]

    shards = planner.assign_lane_within_budget(units, "import-export", "targeted")

    workers = planner.LANE_WORKERS["import-export"]
    assert 2 < len(shards) <= planner.lane_bounds("import-export", "full")[1]
    assert all(
        planner.predicted_execution_ms(shard, workers) <= planner.TARGET_MS
        for shard in shards
    )


def test_targeted_side_lane_still_starts_at_its_targeted_cap():
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit(
            "ImportExport", f"ie-{index}.spec.ts", str(index), weight_ms=60_000
        )
        for index in range(20)
    ]

    shards = planner.assign_lane_within_budget(units, "import-export", "targeted")

    assert len(shards) <= planner.lane_bounds("import-export", "targeted")[1]


def test_targeted_side_lane_reports_a_lane_the_full_ceiling_cannot_hold():
    planner = load_script("build_playwright_shards")
    units = [
        planner.Unit(
            "ImportExport",
            f"huge-{index}.spec.ts",
            str(index),
            weight_ms=19 * 60 * 1000,
        )
        for index in range(40)
    ]

    with pytest.raises(SystemExit, match=r"needs more than 8 shards"):
        planner.assign_lane_within_budget(units, "import-export", "targeted")


def test_source_glob_matching_is_explicit():
    selector = load_script("select_playwright_tests")

    assert selector.matches(
        "openmetadata-ui/src/main/resources/ui/src/components/Lineage/Lineage.tsx",
        ["openmetadata-ui/src/main/resources/ui/src/components/Lineage/**"],
    )
    assert not selector.matches(
        "ingestion/src/metadata/ingestion/api/topology_runner.py",
        ["openmetadata-ui/**"],
    )


def test_each_unmapped_file_is_detected_in_a_mixed_change():
    selector = load_script("select_playwright_tests")
    impact_map = {
        "sharedInfrastructure": ["playwright/**"],
        "mappings": [{"sources": ["src/lineage/**"]}],
    }
    changed_files = ["src/lineage/view.ts", "docs/unmapped.md"]

    unmapped = [
        path for path in changed_files if not selector.is_mapped_file(path, impact_map)
    ]

    assert unmapped == ["docs/unmapped.md"]


def test_selector_exports_direct_changed_specs_for_workflow_routing(tmp_path):
    selector = load_script("select_playwright_tests")
    github_output = tmp_path / "github-output.txt"

    selector.write_github_output(
        github_output,
        {
            "mode": "targeted",
            "selectors": [],
            "directChangedSpecs": ["playwright/e2e/Pages/Entity.spec.ts"],
            "entityMatrix": "representative",
        },
    )

    assert (
        'direct_changed_specs=["playwright/e2e/Pages/Entity.spec.ts"]'
        in github_output.read_text()
    )
    assert github_output.read_text().endswith("entity_matrix=representative\n")


@pytest.mark.parametrize(
    ("event_name", "full_suite", "expected"),
    [
        ("pull_request", "false", "representative"),
        ("pull_request_target", "false", "representative"),
        ("merge_group", "false", "representative"),
        ("schedule", "false", "full"),
        ("workflow_dispatch", "true", "full"),
        ("workflow_dispatch", "false", "full"),
    ],
)
def test_only_gating_events_run_the_representative_entity_matrix(
    tmp_path, monkeypatch, event_name, full_suite, expected
):
    selector = load_script("select_playwright_tests")
    changed = tmp_path / "changed.txt"
    changed.write_text(
        "openmetadata-ui/src/main/resources/ui/playwright/e2e/Pages/Entity.spec.ts\n"
    )
    output = tmp_path / "selection.json"
    github_output = tmp_path / "github-output.txt"
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            event_name,
            "--changed-files",
            str(changed),
            "--impact-map",
            str(Path(".github/playwright/impact-map.json")),
            "--full-suite",
            full_suite,
            "--output",
            str(output),
            "--github-output",
            str(github_output),
        ],
    )

    selector.main()

    assert json.loads(output.read_text())["entityMatrix"] == expected
    assert f"entity_matrix={expected}\n" in github_output.read_text()


def test_targeted_selection_combines_changed_specs_impacts_and_unmapped_canaries(
    tmp_path, monkeypatch
):
    selector = load_script("select_playwright_tests")
    changed = tmp_path / "changed.txt"
    output = tmp_path / "selection.json"
    changed.write_text(
        "\n".join(
            [
                "openmetadata-ui/src/main/resources/ui/playwright/e2e/Pages/Entity.spec.ts",
                "openmetadata-ui/src/main/resources/ui/src/components/Lineage/Lineage.tsx",
                "images/unmapped.png",
            ]
        )
    )
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            "pull_request_target",
            "--changed-files",
            str(changed),
            "--impact-map",
            str(Path(".github/playwright/impact-map.json")),
            "--output",
            str(output),
        ],
    )

    selector.main()

    selection = json.loads(output.read_text())
    selected_specs = {entry["spec"] for entry in selection["selectors"]}
    assert "playwright/e2e/Pages/Entity.spec.ts" in selected_specs
    assert any(
        spec.startswith("playwright/e2e/Pages/Lineage/") for spec in selected_specs
    )
    assert "playwright/e2e/Pages/HealthCheck.spec.ts" in selected_specs
    assert selection["unmappedFiles"] == ["images/unmapped.png"]
    assert selection["directChangedSpecs"] == ["playwright/e2e/Pages/Entity.spec.ts"]


def test_explore_changes_select_schema_search_for_chromium(tmp_path, monkeypatch):
    selector = load_script("select_playwright_tests")
    changed = tmp_path / "changed.txt"
    output = tmp_path / "selection.json"
    changed.write_text(
        "openmetadata-ui/src/main/resources/ui/src/components/Explore/Explore.tsx\n"
    )
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            "pull_request_target",
            "--changed-files",
            str(changed),
            "--impact-map",
            str(Path(".github/playwright/impact-map.json")),
            "--output",
            str(output),
        ],
    )

    selector.main()

    selection = json.loads(output.read_text())
    schema_search = next(
        entry
        for entry in selection["selectors"]
        if entry["spec"] == "playwright/e2e/Features/SchemaSearch.spec.ts"
    )
    assert "chromium" in schema_search["projects"]


def test_targeted_selection_does_not_schedule_deleted_specs(tmp_path, monkeypatch):
    selector = load_script("select_playwright_tests")
    # A one-spec tree would trip the full-selection ratio.
    monkeypatch.setattr(selector, "FULL_SELECTION_RATIO", 1.0)
    existing_spec = tmp_path / selector.UI_ROOT / "playwright/e2e/Smoke.spec.ts"
    existing_spec.parent.mkdir(parents=True)
    existing_spec.write_text("test('smoke', () => undefined);\n")
    impact_map = tmp_path / "impact-map.json"
    impact_map.write_text(
        json.dumps(
            {
                "smoke": [{"specs": ["playwright/e2e/Smoke.spec.ts"]}],
                "canary": [],
                "delegatedSpecs": [],
                "sharedInfrastructure": [],
                "mappings": [],
            }
        )
    )
    deleted_spec = "playwright/e2e/Deleted.spec.ts"
    changed = tmp_path / "changed.txt"
    changed.write_text(f"{selector.UI_ROOT}{deleted_spec}\n")
    output = tmp_path / "selection.json"
    monkeypatch.chdir(tmp_path)
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            "pull_request_target",
            "--changed-files",
            str(changed),
            "--impact-map",
            str(impact_map),
            "--output",
            str(output),
        ],
    )

    selector.main()

    selection = json.loads(output.read_text())
    assert {entry["spec"] for entry in selection["selectors"]} == {
        "playwright/e2e/Smoke.spec.ts"
    }
    assert selection["deletedChangedSpecs"] == [deleted_spec]
    assert selection["directChangedSpecs"] == []


def test_coverage_verifier_detects_missing_and_duplicate_tests(tmp_path):
    verifier = load_script("verify_playwright_coverage")
    plan = {"shardId": "chromium-01", "testIds": ["one", "two"]}
    timing = {"tests": [{"id": "one"}, {"id": "one"}]}
    (tmp_path / "plan.json").write_text(json.dumps(plan))
    (tmp_path / "timing.json").write_text(json.dumps(timing))

    planned, executed = verifier.Counter(), verifier.Counter()
    planned.update(plan["testIds"])
    executed.update(test["id"] for test in timing["tests"])

    assert sorted(planned.keys() - executed.keys()) == ["two"]
    assert [test_id for test_id, count in executed.items() if count > 1] == ["one"]


def test_coverage_verifier_accounts_for_native_zero_attempt_skips():
    verifier = load_script("verify_playwright_coverage")
    report = {
        "suites": [
            {
                "suites": [
                    {
                        "specs": [
                            {
                                "id": "zero-attempt-skipped",
                                "file": "Flow/SearchRBAC.spec.ts",
                                "title": "User with permission",
                                "tests": [
                                    {
                                        "projectName": "SearchRBAC",
                                        "status": "skipped",
                                        "results": [],
                                    }
                                ],
                            },
                            {
                                "id": "executed",
                                "file": "Flow/SearchRBAC.spec.ts",
                                "title": "User without permission",
                                "tests": [
                                    {
                                        "projectName": "SearchRBAC",
                                        "status": "expected",
                                        "results": [{"status": "passed"}],
                                    }
                                ],
                            },
                        ]
                    }
                ]
            }
        ]
    }

    skipped = verifier.zero_attempt_skipped_tests(
        report, verifier.Counter({"executed": 1})
    )

    assert skipped == {
        "zero-attempt-skipped": {
            "id": "zero-attempt-skipped",
            "project": "SearchRBAC",
            "file": "Flow/SearchRBAC.spec.ts",
            "title": "User with permission",
            "category": "zero-attempt-skipped",
            "reason": "unknown",
        }
    }


@pytest.mark.parametrize(
    "annotations",
    [
        [{"type": "skip", "description": "intentional static skip"}],
        [],
    ],
    ids=["intentional-static", "serial-or-max-failures"],
)
def test_zero_attempt_skip_does_not_infer_dependency_provenance(annotations):
    verifier = load_script("verify_playwright_coverage")
    report = {
        "suites": [
            {
                "specs": [
                    {
                        "id": "zero-attempt",
                        "file": "Flow/Example.spec.ts",
                        "title": "skipped without an attempt",
                        "tests": [
                            {
                                "projectName": "chromium",
                                "status": "skipped",
                                "results": [],
                                "annotations": annotations,
                            }
                        ],
                    }
                ]
            }
        ]
    }

    skipped = verifier.zero_attempt_skipped_tests(report, verifier.Counter())

    assert skipped["zero-attempt"]["category"] == "zero-attempt-skipped"
    assert skipped["zero-attempt"]["reason"] == "unknown"
    assert "dependency" not in json.dumps(skipped).lower()


@pytest.mark.parametrize(
    ("status", "results"),
    [
        ("skipped", [{"status": "skipped"}]),
        ("expected", []),
    ],
)
def test_zero_attempt_skip_requires_both_native_skip_and_no_results(status, results):
    verifier = load_script("verify_playwright_coverage")
    report = {
        "suites": [
            {
                "specs": [
                    {
                        "id": "not-zero-attempt-skipped",
                        "tests": [
                            {
                                "projectName": "chromium",
                                "status": status,
                                "results": results,
                            }
                        ],
                    }
                ]
            }
        ]
    }

    assert verifier.zero_attempt_skipped_tests(report, verifier.Counter()) == {}


def test_coverage_verifier_reconciles_zero_attempt_skips_in_output(
    tmp_path, monkeypatch
):
    verifier = load_script("verify_playwright_coverage")
    plan = {
        "shardId": "search-rbac-01",
        "testIds": ["executed", "zero-attempt-skipped"],
    }
    timing = {"tests": [{"id": "executed"}]}
    result = {
        "suites": [
            {
                "specs": [
                    {
                        "id": "zero-attempt-skipped",
                        "file": "Flow/SearchRBAC.spec.ts",
                        "title": "User with permission",
                        "tests": [
                            {
                                "projectName": "SearchRBAC",
                                "status": "skipped",
                                "results": [],
                            }
                        ],
                    }
                ]
            }
        ]
    }
    (tmp_path / "plan.json").write_text(json.dumps(plan))
    (tmp_path / "timing.json").write_text(json.dumps(timing))
    (tmp_path / "result.json").write_text(json.dumps(result))
    output = tmp_path / "coverage.json"
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "verify_playwright_coverage.py",
            "--plan-glob",
            str(tmp_path / "plan.json"),
            "--timing-glob",
            str(tmp_path / "timing.json"),
            "--result-glob",
            str(tmp_path / "result.json"),
            "--output",
            str(output),
        ],
    )

    verifier.main()

    coverage = json.loads(output.read_text())
    assert coverage["plannedTests"] == 2
    assert coverage["executedTests"] == 1
    assert coverage["accountedTests"] == 2
    assert coverage["missingTestIds"] == []
    assert coverage["zeroAttemptSkippedTestIds"] == ["zero-attempt-skipped"]
    assert coverage["zeroAttemptSkippedTests"][0]["reason"] == "unknown"


def test_is_lifecycle_test_matches_setup_projects():
    # Every project in playwright.config.ts that appears as a `dependencies:`
    # value on another project — those tests run once per shard-invocation
    # instead of once per plan.
    verifier = load_script("verify_playwright_coverage")

    for project in [
        "setup",
        "entity-data-setup",
        "entity-data-teardown",
        "data-insight-application",
    ]:
        assert verifier.is_lifecycle_test({"id": "x", "project": project}), project

    for project in ["chromium", "Basic", "ImportExport", "SearchRBAC"]:
        assert not verifier.is_lifecycle_test({"id": "x", "project": project}), project


def test_coverage_verifier_ignores_lifecycle_executions(tmp_path, monkeypatch):
    # Reproduces merge_group run 31083026904's failure: two @data-insight spec
    # files were assigned to different chromium shards, so Playwright ran the
    # `data-insight-application` setup project on both. The setup test is not
    # planned (it isn't in FULL_PROJECTS), but its per-invocation duplication
    # in the timings used to trip `unexpected + duplicate execution`.
    verifier = load_script("verify_playwright_coverage")
    plan_a = {
        "shardId": "chromium-04",
        "testIds": ["real-test-a"],
    }
    plan_b = {
        "shardId": "chromium-17",
        "testIds": ["real-test-b"],
    }
    # Both shards' timing artifacts include the data-insight setup test
    # (same test ID) — that's the pattern the checker used to false-positive.
    timing_a = {
        "tests": [
            {"id": "real-test-a", "project": "chromium"},
            {"id": "data-insight-setup", "project": "data-insight-application"},
        ],
    }
    timing_b = {
        "tests": [
            {"id": "real-test-b", "project": "chromium"},
            {"id": "data-insight-setup", "project": "data-insight-application"},
        ],
    }
    (tmp_path / "plan-a.json").write_text(json.dumps(plan_a))
    (tmp_path / "plan-b.json").write_text(json.dumps(plan_b))
    (tmp_path / "timing-a.json").write_text(json.dumps(timing_a))
    (tmp_path / "timing-b.json").write_text(json.dumps(timing_b))
    output = tmp_path / "coverage.json"
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "verify_playwright_coverage.py",
            "--plan-glob",
            str(tmp_path / "plan-*.json"),
            "--timing-glob",
            str(tmp_path / "timing-*.json"),
            "--output",
            str(output),
        ],
    )

    verifier.main()

    coverage = json.loads(output.read_text())
    # The data-insight setup test is filtered from `executed` — no unexpected,
    # no duplicate, no missing.
    assert coverage["duplicateExecutionTestIds"] == []
    assert coverage["unexpectedTestIds"] == []
    assert coverage["missingTestIds"] == []
    assert coverage["plannedTests"] == 2
    assert coverage["executedTests"] == 2


def test_coverage_verifier_still_flags_real_test_duplicates_and_unexpected(
    tmp_path, monkeypatch
):
    # Guard against the fix being too permissive — a real test executed on a
    # shard that didn't plan it, or executed twice on one shard, must still
    # fire the mismatch.
    verifier = load_script("verify_playwright_coverage")
    plan = {"shardId": "chromium-01", "testIds": ["planned-only"]}
    timing = {
        "tests": [
            {"id": "planned-only", "project": "chromium"},
            {"id": "planned-only", "project": "chromium"},  # duplicate execution
            {"id": "stowaway", "project": "chromium"},       # unexpected
        ]
    }
    (tmp_path / "plan.json").write_text(json.dumps(plan))
    (tmp_path / "timing.json").write_text(json.dumps(timing))
    output = tmp_path / "coverage.json"
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "verify_playwright_coverage.py",
            "--plan-glob",
            str(tmp_path / "plan.json"),
            "--timing-glob",
            str(tmp_path / "timing.json"),
            "--output",
            str(output),
        ],
    )

    with pytest.raises(SystemExit, match="Playwright coverage mismatch"):
        verifier.main()

    coverage = json.loads(output.read_text())
    assert coverage["duplicateExecutionTestIds"] == ["planned-only"]
    assert coverage["unexpectedTestIds"] == ["stowaway"]


def test_request_metrics_count_app_boots_bytes_and_hot_api_endpoints():
    requests = load_script("summarize_playwright_requests")
    accumulator = requests.RequestAccumulator()
    accumulator.add(
        '127.0.0.1 "GET /assets/app-entry-Ab_12.js HTTP/1.1" 200 120 "-" "ua" 4\n'
    )
    accumulator.add(
        '127.0.0.1 "GET /api/v1/search/query?q=x HTTP/1.1" 200 80 "-" "ua" 7\n'
    )

    payload = accumulator.payload("chromium-01")

    assert payload["version"] == 2
    assert payload["totalRequests"] == 2
    assert payload["staticBytes"] == 120
    assert payload["apiBytes"] == 80
    assert payload["appEntryRequests"] == 1
    assert payload["topApiEndpoints"] == [
        {"endpoint": "GET /api/v1/search/query", "requests": 1}
    ]
    assert payload["apiEndpointCounts"] == {"GET /api/v1/search/query": 1}
    assert payload["staticResourceTypes"] == {"javascript": 1}
    assert payload["staticEndpointCounts"] == {"GET /assets/app-entry-Ab_12.js": 1}
    assert payload["topStaticEndpoints"] == [
        {"endpoint": "GET /assets/app-entry-Ab_12.js", "requests": 1}
    ]


def test_request_metrics_exclude_diagnostic_beacons_and_manual_chunk_boots():
    requests = load_script("summarize_playwright_requests")
    accumulator = requests.RequestAccumulator()
    accumulator.add_all(
        [
            '127.0.0.1 "GET /favicon.ico?playwright-app-boot=1&playwright-ui-scenario=1 HTTP/1.1" 200 10 "-" "ua" 1\n',
            '127.0.0.1 "GET /favicon.ico?playwright-app-boot=1 HTTP/1.1" 200 10 "-" "ua" 1\n',
            '127.0.0.1 "GET /assets/app-entry-Ab_12.js HTTP/1.1" 200 120 "-" "ua" 4\n',
            '127.0.0.1 "GET /assets/app-e2e-runtime-Xy_34.js HTTP/1.1" 200 80 "-" "ua" 2\n',
            '127.0.0.1 "GET /assets/app-e2e-schema-database-Xy_34.js HTTP/1.1" 200 40 "-" "ua" 1\n',
        ]
    )

    payload = accumulator.payload("chromium-01")

    assert payload["totalRequests"] == 3
    assert payload["staticRequests"] == 3
    assert payload["staticBytes"] == 240
    assert payload["staticServerMs"] == 7
    assert payload["statuses"] == {"static:200": 3}
    assert payload["appBoots"] == 2
    assert payload["uiScenarios"] == 1
    assert payload["appEntryRequests"] == 1
    assert "GET /favicon.ico" not in payload["staticEndpointCounts"]


def test_performance_metrics_aggregate_ranked_endpoint_counts():
    evaluator = load_script("evaluate_playwright_performance")
    payloads = [
        {"staticEndpointCounts": {"GET /assets/app-a.js": 2}},
        {
            "staticEndpointCounts": {
                "GET /assets/app-a.js": 3,
                "GET /assets/shared.js": 4,
            }
        },
    ]

    assert evaluator.aggregate_ranked_counts(
        payloads, "staticEndpointCounts", "topStaticEndpoints", 2
    ) == [
        {"endpoint": "GET /assets/app-a.js", "requests": 5},
        {"endpoint": "GET /assets/shared.js", "requests": 4},
    ]


def test_performance_metrics_support_legacy_ranked_endpoint_counts():
    evaluator = load_script("evaluate_playwright_performance")
    payloads = [
        {"topStaticEndpoints": [{"endpoint": "GET /assets/app-a.js", "requests": 2}]}
    ]

    assert evaluator.aggregate_ranked_counts(
        payloads, "staticEndpointCounts", "topStaticEndpoints", 2
    ) == [{"endpoint": "GET /assets/app-a.js", "requests": 2}]


def test_performance_stability_metrics_include_lifecycle_retries(tmp_path, monkeypatch):
    evaluator = load_script("evaluate_playwright_performance")
    timing = {
        "tests": [
            {
                "id": "product",
                "outcome": "expected",
                "attempts": 1,
                "durationMs": 100,
                "retryDurationMs": 0,
            }
        ],
        "lifecycleTests": [
            {
                "id": "setup",
                "outcome": "flaky",
                "attempts": 2,
                "durationMs": 100,
                "retryDurationMs": 50,
            }
        ],
    }
    requests = {
        "totalRequests": 100,
        "appBoots": 3,
        "uiScenarios": 3,
        "appEntryRequests": 2,
    }
    phases = {"lane": "chromium", "executionSeconds": 1}
    timing_file = tmp_path / "timing.json"
    request_file = tmp_path / "requests.json"
    phase_file = tmp_path / "phases.json"
    output = tmp_path / "performance.json"
    timing_file.write_text(json.dumps(timing))
    request_file.write_text(json.dumps(requests))
    phase_file.write_text(json.dumps(phases))
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "evaluate_playwright_performance.py",
            "--timing-glob",
            str(timing_file),
            "--request-glob",
            str(request_file),
            "--phase-glob",
            str(phase_file),
            "--mode",
            "targeted",
            "--output",
            str(output),
        ],
    )

    evaluator.main()

    performance = json.loads(output.read_text())
    metrics = performance["metrics"]
    assert metrics["tests"] == 1
    assert metrics["attempts"] == 1
    assert metrics["lifecycleTests"] == 1
    assert metrics["lifecycleAttempts"] == 2
    assert metrics["stabilityAttempts"] == 3
    assert metrics["requestsPerAttempt"] == 33.33
    assert metrics["appBootsPerAttempt"] == 1
    assert metrics["appBootsPerUIScenario"] == 1
    assert metrics["appEntryRequests"] == 2
    assert performance["targets"]["atMostOneAppBootPerUIScenario"] is True
    assert performance["targets"]["appBootMeasurementIntegrity"] is True
    assert "atMostOneAppBootPerAttempt" not in performance["targets"]
    # Flaky-rate/retry-share breaches are budget signals, not blockers — a
    # green run stays green (run 32500973433).
    assert performance["blockingTargetsMet"] is True
    assert performance["budgetTargetsMet"] is False
    assert performance["convergenceTargetsMet"] is True
    assert "appBootMeasurementIntegrity" in performance["budgetTargets"]
    assert "atMostOneAppBootPerUIScenario" in performance["convergenceTargets"]
    assert metrics["lifecycleFlakyTests"] == 1
    assert metrics["productFlakyRatePercent"] == 0
    assert metrics["lifecycleFlakyRatePercent"] == 100
    assert metrics["flakyRatePercent"] == 50
    assert metrics["lifecycleRetryWorkerPercent"] == 50
    assert metrics["retryWorkerPercent"] == 25


def test_boot_measurement_integrity_requires_beacons_for_entry_requests():
    evaluator = load_script("evaluate_playwright_performance")

    assert evaluator.has_valid_boot_measurement(2, 1, 1) is True
    assert evaluator.has_valid_boot_measurement(0, 0, 1) is False
    assert evaluator.has_valid_boot_measurement(1, 1, 2) is False
    assert evaluator.has_valid_boot_measurement(1, 2, 1) is False


def test_boot_target_uses_exact_counts_instead_of_rounded_ratio():
    evaluator = load_script("evaluate_playwright_performance")

    assert evaluator.has_at_most_one_app_boot_per_ui_scenario(1_000, 1_000)
    assert not evaluator.has_at_most_one_app_boot_per_ui_scenario(1_001, 1_000)


def test_performance_enforcement_reports_convergence_without_failing(
    tmp_path, monkeypatch
):
    evaluator = load_script("evaluate_playwright_performance")
    timing_file = tmp_path / "timing.json"
    request_file = tmp_path / "requests.json"
    output = tmp_path / "performance.json"
    timing_file.write_text(
        json.dumps(
            {
                "tests": [
                    {
                        "id": "product",
                        "outcome": "expected",
                        "attempts": 1,
                        "durationMs": 100,
                        "retryDurationMs": 0,
                    }
                ]
            }
        )
    )
    request_file.write_text(
        json.dumps(
            {
                "totalRequests": 300,
                "appBoots": 2,
                "uiScenarios": 1,
                "appEntryRequests": 1,
            }
        )
    )
    (tmp_path / "phase-1.json").write_text(
        json.dumps({"lane": "chromium", "executionSeconds": 1})
    )
    (tmp_path / "phase-2.json").write_text(
        json.dumps({"lane": "chromium", "executionSeconds": 2})
    )
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "evaluate_playwright_performance.py",
            "--timing-glob",
            str(timing_file),
            "--request-glob",
            str(request_file),
            "--phase-glob",
            str(tmp_path / "phase-*.json"),
            "--mode",
            "full",
            "--output",
            str(output),
            "--enforce",
        ],
    )

    evaluator.main()

    performance = json.loads(output.read_text())
    assert performance["targetsMet"] is False
    assert performance["blockingTargetsMet"] is True
    assert performance["convergenceTargetsMet"] is False
    assert performance["convergenceTargets"] == {
        "commonShardSkewAtMostFifteenPercent": False,
        "requestsPerAttemptBelowTwoHundred": False,
        "atMostOneAppBootPerUIScenario": False,
    }


def test_environment_overrun_is_budget_breach_not_enforcement_failure(
    tmp_path, monkeypatch, capsys
):
    # Formerly this fixture (481 s > the 480 s env ceiling) raised SystemExit
    # under --enforce and failed the merge-group check. Environment time is a
    # BUDGET target now: main() completes, the breach lands in the payload
    # and stdout for the workflow's budget-signal step.
    evaluator = load_script("evaluate_playwright_performance")
    timing_file = tmp_path / "timing.json"
    request_file = tmp_path / "requests.json"
    phase_file = tmp_path / "phase.json"
    output = tmp_path / "performance.json"
    timing_file.write_text(
        json.dumps(
            {
                "tests": [
                    {
                        "id": "product",
                        "outcome": "expected",
                        "attempts": 1,
                        "durationMs": 100,
                        "retryDurationMs": 0,
                    }
                ]
            }
        )
    )
    request_file.write_text(
        json.dumps(
            {
                "totalRequests": 10,
                "appBoots": 1,
                "uiScenarios": 1,
                "appEntryRequests": 1,
            }
        )
    )
    # 481 > 480-s ceiling (transitional env target — see
    # BLOCKING_TARGET_DETAILS in evaluate_playwright_performance.py).
    phase_file.write_text(
        json.dumps(
            {
                "lane": "chromium",
                "environmentSeconds": 481,
                "executionSeconds": 1,
            }
        )
    )
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "evaluate_playwright_performance.py",
            "--timing-glob",
            str(timing_file),
            "--request-glob",
            str(request_file),
            "--phase-glob",
            str(phase_file),
            "--mode",
            "full",
            "--output",
            str(output),
            "--enforce",
        ],
    )

    evaluator.main()

    captured = capsys.readouterr()
    assert "BUDGET BREACH" in captured.out
    assert "environmentAtMostFiveMinutes" in captured.out
    performance = json.loads(output.read_text())
    assert performance["blockingTargetsMet"] is True
    assert performance["budgetTargets"]["environmentAtMostFiveMinutes"] is False
    assert (
        "environmentAtMostFiveMinutes"
        in performance["failedBudgetTargetDetails"]
    )


def test_outcome_classifier_reads_include_matrix():
    classifier = load_script("classify_playwright_outcome")

    shards, error = classifier._expected_shards(
        [],
        '{"include":[{"shardId":"chromium-01"},{"shardId":"search-01"}]}',
    )

    assert error == ""
    assert shards == ["chromium-01", "search-01"]


def test_outcome_classifier_separates_lifecycle_retries_from_product_totals(tmp_path):
    classifier = load_script("classify_playwright_outcome")
    report = {
        "suites": [
            {
                "file": "Flow/SearchRBAC.spec.ts",
                "specs": [
                    {
                        "title": "product assertion",
                        "tests": [
                            {
                                "projectName": "SearchRBAC",
                                "status": "expected",
                                "results": [{"status": "passed"}],
                            }
                        ],
                    }
                ],
            },
            {
                "file": "search-rbac.setup.ts",
                "specs": [
                    {
                        "title": "enable search RBAC",
                        "tests": [
                            {
                                "projectName": "search-rbac-setup",
                                "status": "flaky",
                                "results": [
                                    {"status": "failed"},
                                    {"status": "passed"},
                                ],
                            }
                        ],
                    }
                ],
            },
        ]
    }
    report_dir = tmp_path / "playwright-results-json-search-rbac-01"
    report_dir.mkdir()
    report_file = report_dir / "results.json"
    report_file.write_text(json.dumps(report))

    outcome = classifier.classify_playwright_outcome(
        [report_file], [], matrix_outcome="success"
    )

    assert outcome["classification"] == "passed_with_retries"
    assert outcome["counts"]["tests"] == 1
    assert outcome["counts"]["retryPassed"] == 0
    assert outcome["counts"]["lifecycleTests"] == 1
    assert outcome["counts"]["lifecycleRetryPassed"] == 1
    assert outcome["retryPasses"][0]["lifecycle"] is True


def test_scheduler_impact_mapping_covers_shared_consumers():
    impact_map = json.loads(
        (SCRIPTS.parents[0] / "playwright/impact-map.json").read_text()
    )
    scheduler_source = (
        "openmetadata-ui/src/main/resources/ui/src/components/Settings/Services/"
        "AddIngestion/Steps/ScheduleInterval*"
    )
    mapping = next(
        entry
        for entry in impact_map["mappings"]
        if scheduler_source in entry["sources"]
    )

    assert mapping["projects"] == [
        "chromium",
        "Basic",
        "Ingestion",
        "Data Insight",
    ]
    assert {
        "playwright/e2e/Features/CronValidations.spec.ts",
        "playwright/e2e/Pages/DataContracts.spec.ts",
        "playwright/e2e/Pages/DataInsightReportApplication.spec.ts",
        "playwright/e2e/Pages/DataInsightSettings.spec.ts",
        "playwright/e2e/Pages/SearchIndexApplication.spec.ts",
    }.issubset(mapping["specs"])


def test_permission_impact_mapping_includes_ingestion_project():
    impact_map = json.loads(
        (SCRIPTS.parents[0] / "playwright/impact-map.json").read_text()
    )
    mapping = next(
        entry
        for entry in impact_map["mappings"]
        if "openmetadata-service/src/main/java/org/openmetadata/service/security/**"
        in entry["sources"]
    )
    service_creation_permissions = (
        SCRIPTS.parents[1]
        / "openmetadata-ui/src/main/resources/ui/playwright/e2e/Flow/ServiceCreationPermissions.spec.ts"
    ).read_text()

    assert "playwright/e2e/**/*Permission*.spec.ts" in mapping["specs"]
    assert "Ingestion" in mapping["projects"]
    assert "PLAYWRIGHT_INGESTION_TAG_OBJ" in service_creation_permissions


@pytest.mark.parametrize(
    ("source_pattern", "spec_path"),
    [
        (
            "openmetadata-service/src/main/java/org/openmetadata/service/search/**",
            "playwright/e2e/Features/SearchExport.spec.ts",
        ),
        (
            "openmetadata-service/src/main/java/org/openmetadata/service/resources/glossary/**",
            "playwright/e2e/Pages/GlossaryImportExport.spec.ts",
        ),
    ],
)
def test_import_export_impacts_use_the_dedicated_project(source_pattern, spec_path):
    impact_map = json.loads(
        (SCRIPTS.parents[0] / "playwright/impact-map.json").read_text()
    )
    mapping = next(
        entry for entry in impact_map["mappings"] if source_pattern in entry["sources"]
    )
    source = (
        SCRIPTS.parents[1] / "openmetadata-ui/src/main/resources/ui" / spec_path
    ).read_text()

    assert "ImportExport" in mapping["projects"]
    assert "@import-export" in source


def test_dedicated_rdf_specs_are_not_selected_by_the_main_workflow():
    impact_map = json.loads(
        (SCRIPTS.parents[0] / "playwright/impact-map.json").read_text()
    )

    assert (
        "playwright/e2e/Features/KnowledgeGraph.spec.ts" in impact_map["delegatedSpecs"]
    )
    # The Ontology RDF specs moved to Collate; a leftover glob would route a
    # matching OpenMetadata spec away from every lane.
    assert not any(
        "Ontology" in pattern and "Rdf" in pattern
        for pattern in impact_map["delegatedSpecs"]
    )


def test_impact_mapping_excludes_delegated_specs(tmp_path, monkeypatch):
    selector = load_script("select_playwright_tests")
    monkeypatch.setattr(selector, "FULL_SELECTION_RATIO", 1.0)
    source_path = (
        tmp_path / selector.UI_ROOT / "src/components/OntologyExplorer/view.ts"
    )
    source_path.parent.mkdir(parents=True)
    source_path.write_text("export const view = {};\n")
    spec_dir = tmp_path / selector.UI_ROOT / "playwright/e2e/Features"
    spec_dir.mkdir(parents=True)
    (spec_dir / "OntologyStudio.spec.ts").write_text(
        "test('ontology', () => undefined);\n"
    )
    (spec_dir / "OntologyStudioRdf.spec.ts").write_text(
        "test('rdf', () => undefined);\n"
    )
    impact_map = tmp_path / "impact-map.json"
    impact_map.write_text(
        json.dumps(
            {
                "smoke": [],
                "canary": [],
                "delegatedSpecs": [
                    "playwright/e2e/Features/OntologyStudioRdf.spec.ts"
                ],
                "sharedInfrastructure": [],
                "mappings": [
                    {
                        "sources": [
                            f"{selector.UI_ROOT}src/components/OntologyExplorer/**"
                        ],
                        "projects": ["chromium"],
                        "specs": ["playwright/e2e/Features/OntologyStudio*.spec.ts"],
                    }
                ],
            }
        )
    )
    changed = tmp_path / "changed.txt"
    changed.write_text(f"{source_path.relative_to(tmp_path)}\n")
    output = tmp_path / "selection.json"
    monkeypatch.chdir(tmp_path)
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            "pull_request_target",
            "--changed-files",
            str(changed),
            "--impact-map",
            str(impact_map),
            "--output",
            str(output),
        ],
    )

    selector.main()

    selection = json.loads(output.read_text())
    assert selection["selectors"] == [
        {
            "projects": ["chromium"],
            "spec": "playwright/e2e/Features/OntologyStudio.spec.ts",
        }
    ]


@pytest.mark.parametrize(
    "spec",
    [
        "playwright/e2e/Pages/DataInsight.spec.ts",
        "playwright/e2e/Pages/DataInsightSettings.spec.ts",
    ],
)
def test_changed_data_insight_specs_are_selected_for_pr(spec, tmp_path, monkeypatch):
    selector = load_script("select_playwright_tests")
    changed = tmp_path / "changed.txt"
    output = tmp_path / "selection.json"
    changed.write_text(f"{selector.UI_ROOT}{spec}\n")
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            "pull_request_target",
            "--changed-files",
            str(changed),
            "--impact-map",
            str(Path(".github/playwright/impact-map.json")),
            "--output",
            str(output),
        ],
    )

    selector.main()

    selection = json.loads(output.read_text())
    selected_specs = {entry["spec"] for entry in selection["selectors"]}
    assert spec in selected_specs
    assert spec not in selection["delegatedChangedSpecs"]


def test_visual_regression_specs_are_not_selected_by_the_main_workflow():
    impact_map = json.loads(
        (SCRIPTS.parents[0] / "playwright/impact-map.json").read_text()
    )

    assert "playwright/e2e/VisualRegression/**" in impact_map["delegatedSpecs"]


def test_changed_visual_regression_spec_is_delegated_not_selected(tmp_path, monkeypatch):
    selector = load_script("select_playwright_tests")
    spec_dir = tmp_path / selector.UI_ROOT / "playwright/e2e/VisualRegression"
    spec_dir.mkdir(parents=True)
    spec_path = spec_dir / "entityDetails.spec.ts"
    spec_path.write_text("test('visual', () => undefined);\n")
    impact_map = tmp_path / "impact-map.json"
    impact_map.write_text(
        json.dumps(
            {
                "smoke": [],
                "canary": [],
                "delegatedSpecs": ["playwright/e2e/VisualRegression/**"],
                "sharedInfrastructure": [],
                "mappings": [
                    {
                        "sources": ["src/**"],
                        "projects": ["chromium"],
                        "specs": [
                            "playwright/e2e/VisualRegression/entityDetails.spec.ts"
                        ],
                    }
                ],
            }
        )
    )
    changed = tmp_path / "changed.txt"
    changed.write_text(
        f"{selector.UI_ROOT}playwright/e2e/VisualRegression/entityDetails.spec.ts\n"
        "src/VisualRegressionPage.tsx\n"
    )
    output = tmp_path / "selection.json"
    monkeypatch.chdir(tmp_path)
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            "pull_request_target",
            "--changed-files",
            str(changed),
            "--impact-map",
            str(impact_map),
            "--output",
            str(output),
        ],
    )

    selector.main()

    selection = json.loads(output.read_text())
    assert selection["selectors"] == []
    assert selection["directChangedSpecs"] == []
    assert (
        "playwright/e2e/VisualRegression/entityDetails.spec.ts"
        in selection["delegatedChangedSpecs"]
    )
    assert selection["unmappedFiles"] == []


def test_impact_mapping_cannot_reselect_a_delegated_spec(tmp_path, monkeypatch):
    selector = load_script("select_playwright_tests")
    spec_dir = tmp_path / selector.UI_ROOT / "playwright/e2e/Features"
    spec_dir.mkdir(parents=True)
    spec_path = spec_dir / "Delegated.spec.ts"
    spec_path.write_text("test('delegated', () => undefined);\n")
    impact_map = tmp_path / "impact-map.json"
    impact_map.write_text(
        json.dumps(
            {
                "smoke": [],
                "canary": [],
                "delegatedSpecs": ["playwright/e2e/Features/Delegated.spec.ts"],
                "sharedInfrastructure": [],
                "mappings": [
                    {
                        "sources": ["src/rdf/**"],
                        "projects": ["chromium"],
                        "specs": ["playwright/e2e/Features/Delegated.spec.ts"],
                    }
                ],
            }
        )
    )
    changed = tmp_path / "changed.txt"
    changed.write_text("src/rdf/Processor.java\n")
    output = tmp_path / "selection.json"
    monkeypatch.chdir(tmp_path)
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            "pull_request_target",
            "--changed-files",
            str(changed),
            "--impact-map",
            str(impact_map),
            "--output",
            str(output),
        ],
    )

    selector.main()

    selection = json.loads(output.read_text())
    assert selection["selectors"] == []


def test_security_impact_mapping_includes_ingestion_permission_specs():
    selector = load_script("select_playwright_tests")
    impact_map = json.loads(
        (SCRIPTS.parents[0] / "playwright/impact-map.json").read_text()
    )
    mapping = next(
        entry
        for entry in impact_map["mappings"]
        if "openmetadata-service/src/main/java/org/openmetadata/service/security/**"
        in entry["sources"]
    )

    assert "Ingestion" in mapping["projects"]
    assert selector.matches(
        "playwright/e2e/Flow/ServiceCreationPermissions.spec.ts", mapping["specs"]
    )


def test_playwright_summary_commonjs_helper_executes(summary_with_passing_shard):
    rendered, payload = _run_playwright_summary_harness(
        summary_with_passing_shard,
        event_name="workflow_dispatch",
        extra_env={},
        expected_shards=["chromium-01"],
    )
    assert rendered["failure"] is None
    assert "all 1 tests passed" in rendered["summaryBody"]
    assert (
        "https://github.com/open-metadata/OpenMetadata/actions/runs/12345"
        in rendered["summaryBody"]
    )
    assert payload["totals"]["passed"] == 1
    assert payload["shards"][0]["id"] == "chromium-01"


@pytest.fixture
def summary_with_passing_shard(tmp_path):
    results_dir = tmp_path / "results/playwright-results-json-chromium-01"
    results_dir.mkdir(parents=True)
    (results_dir / "results.json").write_text(
        json.dumps(
            {
                "suites": [
                    {
                        "file": "playwright/e2e/example.spec.ts",
                        "specs": [
                            {
                                "title": "passes",
                                "tests": [
                                    {
                                        "status": "expected",
                                        "results": [{}],
                                    }
                                ],
                            }
                        ],
                    }
                ]
            }
        )
    )
    (results_dir / "ci-status.json").write_text(
        json.dumps({"steps": {"tests": "success"}})
    )
    return tmp_path


def _run_playwright_summary_harness(tmp_path, *, event_name, extra_env, expected_shards):
    """Execute the summary helper against the supplied result artifacts."""
    helper = SCRIPTS / "render_playwright_summary.cjs"
    payload_path = tmp_path / "playwright-pr-comment/summary.json"
    harness = f"""
const {{ renderPlaywrightSummary }} = require({json.dumps(str(helper))});
let summaryBody = '';
let failure = null;
const summary = {{
  addRaw(body) {{
    summaryBody = body;
    return summary;
  }},
  async write() {{}},
}};
const core = {{
  summary,
  warning() {{}},
  setFailed(message) {{
    failure = message;
  }},
}};

(async () => {{
  await renderPlaywrightSummary({{
    github: {{}},
    context: {{
      eventName: {json.dumps(event_name)},
      payload: {{}},
      repo: {{ owner: 'open-metadata', repo: 'OpenMetadata' }},
    }},
    core,
  }});
  process.stdout.write(JSON.stringify({{ summaryBody, failure }}));
}})().catch(error => {{
  console.error(error.stack || error.message);
  process.exitCode = 1;
}});
"""
    env = os.environ.copy()
    env.update(
        {
            "CHECK_CHANGES_RESULT": "success",
            "CACHE_KEYS_RESULT": "success",
            "BUILD_RESULT": "success",
            "DETECT_CHANGES_RESULT": "success",
            "PLAN_RESULT": "success",
            "FIXTURE_RESTORE_RESULT": "success",
            "FIXTURE_RESULT": "success",
            "PLAYWRIGHT_RESULT": "success",
            "EXPECTED_MATRIX": json.dumps(
                {"include": [{"shardId": shard} for shard in expected_shards]}
            ),
            "RUNNER_TEMP": str(tmp_path),
            "COMMENT_PAYLOAD_PATH": str(payload_path),
            "GITHUB_RUN_ID": "12345",
        }
    )
    env.update(extra_env)

    completed = subprocess.run(
        ["node", "-e", harness],
        cwd=tmp_path,
        env=env,
        check=False,
        capture_output=True,
        text=True,
    )
    assert completed.returncode == 0, completed.stderr
    return json.loads(completed.stdout), json.loads(payload_path.read_text())


def test_playwright_summary_pr_fails_when_expected_shard_is_missing(summary_with_passing_shard):
    rendered, payload = _run_playwright_summary_harness(
        summary_with_passing_shard,
        event_name="pull_request",
        extra_env={},
        expected_shards=["chromium-01", "chromium-99"],
    )
    assert rendered["failure"] is not None, (
        "PR runs must gate on missing-shard infrastructure issues so authors "
        "regenerate / re-upload before the PR enters the queue."
    )
    assert "CI/reporting failure(s)" in rendered["failure"]
    assert payload["infrastructureIssueCount"] >= 1


def test_playwright_summary_merge_group_passes_when_only_infra_issues(summary_with_passing_shard):
    # Merge-queue tentative merges must NOT fail on infra-only issues. The
    # repo's merge-queue grouping strategy is ALLGREEN — a failing non-required
    # check still dissolves the whole batch — so an artifact-upload race on
    # one shard (run 34244326002) is enough to eject a green batch. The strict
    # checks already ran on the PR before it entered the queue.
    rendered, payload = _run_playwright_summary_harness(
        summary_with_passing_shard,
        event_name="merge_group",
        extra_env={},
        expected_shards=["chromium-01", "chromium-99"],
    )
    assert rendered["failure"] is None, (
        f"merge_group check should ignore infra-only issues, got: {rendered['failure']}"
    )
    # The issues are still rendered in the summary body / payload — the check
    # just doesn't fail on them.
    assert payload["infrastructureIssueCount"] >= 1
    assert "did not upload" in rendered["summaryBody"]


@pytest.mark.parametrize(
    "event_name",
    ["pull_request", "merge_group", "schedule", "workflow_dispatch"],
)
def test_playwright_summary_fails_on_real_test_failure_for_supported_events(tmp_path, event_name):
    results_dir = tmp_path / "results/playwright-results-json-chromium-01"
    results_dir.mkdir(parents=True)
    (results_dir / "results.json").write_text(
        json.dumps(
            {
                "suites": [
                    {
                        "file": "playwright/e2e/example.spec.ts",
                        "specs": [
                            {
                                "title": "fails",
                                "tests": [
                                    {"status": "unexpected", "results": [{}]},
                                ],
                            }
                        ],
                    }
                ]
            }
        )
    )
    (results_dir / "ci-status.json").write_text(
        json.dumps({"steps": {"tests": "failure"}})
    )
    rendered, _ = _run_playwright_summary_harness(
        tmp_path,
        event_name=event_name,
        extra_env={},
        expected_shards=["chromium-01"],
    )

    assert rendered["failure"] is not None
    assert "1 Playwright test failure(s)" in rendered["failure"]
    assert "author action needed" in rendered["failure"]


def test_playwright_summary_merge_group_passes_when_summary_download_flakes(tmp_path):
    # Reproduces run 34312746335: all shard jobs succeeded (PLAYWRIGHT_RESULT=
    # success) but the summary job's Download-all-results-JSON step flaked and
    # returned nothing, so the render script sees zero per-shard results. On
    # merge_group we trust the matrix's own result — passing shards mean
    # passing tests, even when we can't fetch the per-shard artifacts.
    rendered, _ = _run_playwright_summary_harness(
        tmp_path,
        event_name="merge_group",
        extra_env={"PLAYWRIGHT_RESULT": "success"},
        expected_shards=["chromium-01", "chromium-02"],
    )
    assert rendered["failure"] is None, (
        "merge_group must trust PLAYWRIGHT_RESULT=success when the summary "
        f"can't see per-shard artifacts, got: {rendered['failure']}"
    )


def test_playwright_summary_merge_group_fails_when_matrix_not_success(tmp_path):
    # Refuse synthetic green when the matrix itself didn't succeed. Covers
    # failure/skipped/cancelled — any state that isn't an authoritative
    # "tests passed" signal from GitHub's own matrix aggregation.
    for state in ("failure", "cancelled", "skipped", ""):
        rendered, _ = _run_playwright_summary_harness(
            tmp_path,
            event_name="merge_group",
            extra_env={"PLAYWRIGHT_RESULT": state},
            expected_shards=["chromium-01"],
        )
        assert rendered["failure"] is not None, (
            f"merge_group must fail when PLAYWRIGHT_RESULT={state!r}, "
            f"got: {rendered['failure']}"
        )
        assert "shard matrix not green" in rendered["failure"], (
            f"expected 'shard matrix not green' verdict for state {state!r}, "
            f"got: {rendered['failure']}"
        )


def test_playwright_summary_prefers_retry_artifact_over_primary(tmp_path):
    # The shard-side upload has a `-retry` fallback (added after run
    # 34244326002 to sidestep the FinalizeArtifact 403 / CreateArtifact 409
    # ghost-reservation cycle). When both `playwright-results-json-<shardId>`
    # and `playwright-results-json-<shardId>-retry` land in the summary's
    # download directory, the render script must:
    #   * collapse them to a single canonical <shardId> (no
    #     "Unexpected shard <shardId>-retry uploaded results" issue),
    #   * prefer the retry copy (the primary is the reason we retried).

    def write_shard(name, statuses):
        d = tmp_path / "results" / f"playwright-results-json-{name}"
        d.mkdir(parents=True)
        (d / "results.json").write_text(
            json.dumps(
                {
                    "suites": [
                        {
                            "file": "playwright/e2e/example.spec.ts",
                            "specs": [
                                {
                                    "title": f"case-{i}",
                                    "tests": [{"status": status, "results": [{}]}],
                                }
                                for i, status in enumerate(statuses)
                            ],
                        }
                    ]
                }
            )
        )
        (d / "ci-status.json").write_text(
            json.dumps({"steps": {"tests": "success"}})
        )

    # Primary reports 3 tests, one flaky; retry reports the full 5 passing
    # (canonical "primary was incomplete, retry salvaged it" shape).
    write_shard("chromium-01", ["expected", "flaky", "expected"])
    write_shard("chromium-01-retry", ["expected"] * 5)

    rendered, payload = _run_playwright_summary_harness(
        tmp_path,
        event_name="pull_request",
        extra_env={},
        expected_shards=["chromium-01"],
    )

    # Retry wins: totals reflect the 5-passing retry, not the 3-with-flaky primary.
    assert payload["totals"]["passed"] == 5, payload["totals"]
    assert payload["totals"]["flaky"] == 0, payload["totals"]

    # Shard was reported once under the canonical id, not twice.
    shard_ids = [s["id"] for s in payload["shards"] if s["present"]]
    assert shard_ids == ["chromium-01"], shard_ids

    # No "Unexpected shard chromium-01-retry" noise.
    assert "chromium-01-retry" not in rendered["summaryBody"]
    assert rendered["failure"] is None, rendered["failure"]


def test_playwright_summary_prefers_current_attempt_over_stale_retry(tmp_path):
    # Workflow re-run scenario: attempt 1's `-retry` upload carried a
    # `downloadDistribution: failure` status (real symptom from run
    # 35650435023, when the artifact service 403'd during download).
    # Attempt 2 re-ran the shard, the primary upload succeeded, but the
    # attempt-1 `-retry` artifact remains visible to the summary job's
    # `actions/download-artifact` step. Without attempt-awareness the
    # renderer's "retry beats primary" tiebreaker would keep counting the
    # stale failure — 8 phantom CI/reporting issues (4 shards × 2 messages)
    # permanently reddened an otherwise-green required check.

    def write_shard(dirname, statuses, ci_status_steps):
        d = tmp_path / "results" / f"playwright-results-json-{dirname}"
        d.mkdir(parents=True)
        (d / "results.json").write_text(
            json.dumps(
                {
                    "suites": [
                        {
                            "file": "playwright/e2e/example.spec.ts",
                            "specs": [
                                {
                                    "title": f"case-{i}",
                                    "tests": [{"status": status, "results": [{}]}],
                                }
                                for i, status in enumerate(statuses)
                            ],
                        }
                    ]
                }
            )
        )
        (d / "ci-status.json").write_text(
            json.dumps({"steps": ci_status_steps})
        )

    # Attempt 1 -retry: `downloadDistribution` 403'd, tests never ran.
    write_shard(
        "chromium-01-a1-retry",
        ["skipped"],
        {"downloadDistribution": "failure", "tests": "skipped"},
    )
    # Attempt 2 primary: green run, five tests passing.
    write_shard(
        "chromium-01-a2",
        ["expected"] * 5,
        {"downloadDistribution": "success", "tests": "success"},
    )

    rendered, payload = _run_playwright_summary_harness(
        tmp_path,
        event_name="pull_request",
        extra_env={},
        expected_shards=["chromium-01"],
    )

    # Attempt 2's green primary wins: totals reflect the 5 passing tests,
    # not the attempt-1 stub with a skipped test.
    assert payload["totals"]["passed"] == 5, payload["totals"]
    assert payload["totals"]["skipped"] == 0, payload["totals"]

    # Canonical shard id — no `-a1`, `-a2`, or `-retry` leakage.
    shard_ids = [s["id"] for s in payload["shards"] if s["present"]]
    assert shard_ids == ["chromium-01"], shard_ids

    # No stale-status CI/reporting failures leaked through.
    assert payload["infrastructureIssueCount"] == 0, payload["infrastructureIssues"]
    assert rendered["failure"] is None, rendered["failure"]
    assert "downloadDistribution" not in rendered["summaryBody"]


def test_spec_file_exists_distinguishes_real_and_missing_specs(tmp_path, monkeypatch):
    planner = load_script("build_playwright_shards")
    spec = "playwright/e2e/Features/Fake.spec.ts"
    spec_dir = tmp_path / planner.SPEC_ROOT_CANDIDATES[1] / "playwright/e2e/Features"
    spec_dir.mkdir(parents=True)
    (spec_dir / "Fake.spec.ts").write_text("// fake", encoding="utf-8")
    monkeypatch.chdir(tmp_path)

    assert planner.spec_file_exists(spec) is True
    # A glob that resolves to the created file also counts as present.
    assert planner.spec_file_exists("playwright/e2e/Features/*.spec.ts") is True
    # A path with no file behind it does not.
    assert planner.spec_file_exists("playwright/e2e/Features/Missing.spec.ts") is False


def test_main_skips_tag_filtered_spec_but_fails_on_a_nonexistent_one(tmp_path):
    # A selected spec whose file exists but has zero runnable tests in this lane
    # (e.g. an @ontology-rdf spec, tag-filtered out of the postgres projects) is
    # warned and skipped. A selected spec whose file does not exist anywhere is a
    # stale/typo'd path and must still fail the plan.
    planner_path = SCRIPTS / "build_playwright_shards.py"
    selection = tmp_path / "selection.json"
    output_dir = tmp_path / "plans"

    # The test-list resolves against the current lane only; neither selected spec
    # is runnable here, so both are unmatched. The existing one is created on disk
    # under the UI root the planner probes.
    existing_spec = "playwright/e2e/Features/GatedElsewhere.spec.ts"
    existing_path = (
        tmp_path
        / "openmetadata-ui/src/main/resources/ui"
        / existing_spec
    )
    existing_path.parent.mkdir(parents=True)
    existing_path.write_text("// runs only in another lane", encoding="utf-8")

    test_list = tmp_path / "test-list.json"
    test_list.write_text(json.dumps({"suites": []}))
    selection.write_text(
        json.dumps(
            {
                "mode": "targeted",
                "selectors": [
                    {"spec": existing_spec, "projects": ["auto"]},
                    {
                        "spec": "playwright/e2e/Features/DoesNotExist.spec.ts",
                        "projects": ["auto"],
                    },
                ],
            }
        )
    )

    result = subprocess.run(
        [
            sys.executable,
            str(planner_path),
            "--test-list", str(test_list),
            "--selection", str(selection),
            "--output-dir", str(output_dir),
        ],
        capture_output=True,
        text=True,
        cwd=tmp_path,
    )

    combined = result.stdout + result.stderr
    assert result.returncode != 0, combined
    # The missing spec is named as the reason for failure...
    assert "do not exist" in combined
    assert "DoesNotExist.spec.ts" in combined
    # ...while the tag-filtered-but-present spec is warned and skipped, not failed.
    assert (
        f"::warning file={existing_spec}::" in combined
    )




def test_generated_impact_map_extends_hand_authored_routing(tmp_path, monkeypatch):
    """
    Generated mappings are appended to the hand-authored ones. A source path
    that is only covered by the generated map still routes to its specs, and
    a source path covered by both routes to the union of specs.
    """
    selector = load_script("select_playwright_tests")

    hand = tmp_path / "impact-map.json"
    hand.write_text(
        json.dumps(
            {
                "smoke": [],
                "canary": [],
                "sharedInfrastructure": [],
                "delegatedSpecs": [],
                "mappings": [
                    {
                        "sources": ["src/pages/Hand/handRoute.tsx"],
                        "specs": ["playwright/e2e/Features/HandCovered.spec.ts"],
                    },
                ],
            }
        )
    )
    generated = tmp_path / "impact-map.generated.json"
    generated.write_text(
        json.dumps(
            {
                "mappings": [
                    {
                        "sources": ["src/pages/Gen/genOnly.tsx"],
                        "specs": ["playwright/e2e/Features/GenOnly.spec.ts"],
                    },
                    {
                        # Also collides with the hand-authored source.
                        "sources": ["src/pages/Hand/handRoute.tsx"],
                        "specs": ["playwright/e2e/Features/AlsoTouched.spec.ts"],
                    },
                ],
            }
        )
    )
    changed = tmp_path / "changed.txt"
    output = tmp_path / "selection.json"

    def run_with(changed_files: list[str]):
        changed.write_text("\n".join(changed_files))
        monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
        monkeypatch.setattr(
            sys,
            "argv",
            [
                "select_playwright_tests.py",
                "--event-name",
                "pull_request_target",
                "--changed-files",
                str(changed),
                "--impact-map",
                str(hand),
                "--generated-impact-map",
                str(generated),
                "--output",
                str(output),
            ],
        )
        selector.main()
        return {
            entry["spec"] for entry in json.loads(output.read_text())["selectors"]
        }

    # Generated-only source routes the generated spec.
    specs = run_with(["src/pages/Gen/genOnly.tsx"])
    assert "playwright/e2e/Features/GenOnly.spec.ts" in specs

    # Collision — both hand and generated fire, so the union is selected.
    specs = run_with(["src/pages/Hand/handRoute.tsx"])
    assert "playwright/e2e/Features/HandCovered.spec.ts" in specs
    assert "playwright/e2e/Features/AlsoTouched.spec.ts" in specs


def test_generator_import_graph_and_testid_signals_produce_a_stable_output(tmp_path):
    """
    End-to-end smoke test on a miniature UI tree: a spec that both imports a
    generated type AND uses a component's testId must resolve both signals
    into the same output entry set. The generator's output is JSON so a
    trivial round-trip check with sort_keys makes drift diffs stable.
    """
    generator = load_script("generate_playwright_impact_map")

    # Build a mini repo: a src component with a testId, and a spec that uses
    # both the testId and a generated import.
    (tmp_path / "openmetadata-ui/src/main/resources/ui/src/pages/Widget").mkdir(
        parents=True
    )
    (tmp_path / "openmetadata-ui/src/main/resources/ui/src/generated/entity").mkdir(
        parents=True
    )
    (tmp_path / "openmetadata-ui/src/main/resources/ui/playwright/e2e/Features").mkdir(
        parents=True
    )
    (
        tmp_path / "openmetadata-ui/src/main/resources/ui/src/pages/Widget/Widget.tsx"
    ).write_text('export const W = () => <div data-testid="widget-open" />;\n')
    (
        tmp_path
        / "openmetadata-ui/src/main/resources/ui/src/generated/entity/table.ts"
    ).write_text("export type Table = { id: string };\n")
    (
        tmp_path
        / "openmetadata-ui/src/main/resources/ui/playwright/e2e/Features/Widget.spec.ts"
    ).write_text(
        "import { Table } from '../../../src/generated/entity/table';\n"
        "test('opens', async ({ page }) => {\n"
        "  await page.getByTestId('widget-open').click();\n"
        "});\n"
    )

    result = generator.build_map(tmp_path)

    sources = {
        source
        for entry in result["mappings"]
        for source in entry["sources"]
    }
    # Import-graph signal picked up the generated schema.
    assert (
        "openmetadata-ui/src/main/resources/ui/src/generated/entity/table.ts"
        in sources
    )
    # testId cross-reference picked up the component.
    assert (
        "openmetadata-ui/src/main/resources/ui/src/pages/Widget/Widget.tsx"
        in sources
    )


def test_generator_records_playwright_helpers_a_spec_imports(tmp_path):
    """
    A change to a shared Playwright helper must route to the specs that import
    it. Reproduces the #32909 shape: `playwright/utils/domain.ts` is imported
    by a spec both directly and via a support class (as the real
    SampleDataDomainDataProduct.spec.ts does). Recording is DIRECT ONLY —
    depth 1 from the spec — because the helper graph is hub-shaped and
    transitive reach collapses to the whole suite (see crawl() docstring).
    Specs are never recorded as sources of other specs.
    """
    generator = load_script("generate_playwright_impact_map")
    ui = tmp_path / "openmetadata-ui/src/main/resources/ui"
    (ui / "playwright/utils").mkdir(parents=True)
    (ui / "playwright/support/domain").mkdir(parents=True)
    (ui / "playwright/e2e/Features").mkdir(parents=True)
    (ui / "src/pages").mkdir(parents=True)

    (ui / "playwright/utils/domain.ts").write_text(
        "export const selectDomain = async (page, name) => {};\n"
    )
    (ui / "playwright/support/domain/Domain.ts").write_text(
        "import { selectDomain } from '../../utils/domain';\n"
        "export class Domain { select = selectDomain; }\n"
    )
    # Mirrors the real SDD spec: imports the support class AND the util.
    (ui / "playwright/e2e/Features/Sdd.spec.ts").write_text(
        "import { Domain } from '../../support/domain/Domain';\n"
        "import { selectDomain } from '../../utils/domain';\n"
        "test('domain exists', async ({ page }) => {});\n"
    )
    # Imports only the support class — reaches the util transitively.
    (ui / "playwright/e2e/Features/TransitiveOnly.spec.ts").write_text(
        "import { Domain } from '../../support/domain/Domain';\n"
        "import { x } from './Sdd.spec';\n"
        "test('transitive', async ({ page }) => {});\n"
    )

    result = generator.build_map(tmp_path)
    # Entries are source→specs; accumulate per spec.
    by_spec: dict[str, set[str]] = {}
    for entry in result["mappings"]:
        for spec in entry["specs"]:
            by_spec.setdefault(spec, set()).update(entry["sources"])

    P = "openmetadata-ui/src/main/resources/ui/"
    helper = P + "playwright/utils/domain.ts"
    support = P + "playwright/support/domain/Domain.ts"
    sdd_spec = P + "playwright/e2e/Features/Sdd.spec.ts"
    sdd = by_spec["playwright/e2e/Features/Sdd.spec.ts"]
    transitive = by_spec["playwright/e2e/Features/TransitiveOnly.spec.ts"]

    # Direct imports are recorded — both the util and the support class.
    assert helper in sdd
    assert support in sdd
    # Depth-1 only: the transitive-only spec gets the support class it
    # imports, but NOT the util behind it.
    assert support in transitive
    assert helper not in transitive
    # A spec importing another spec never records that spec as a source.
    assert sdd_spec not in transitive


def test_generator_ignores_unit_tests_and_mocks_that_colocate_with_components(
    tmp_path,
):
    """
    Product-source filter: Jest tests, Jest mocks, and manual mock fixtures
    live next to their components (`Foo.tsx`, `Foo.test.tsx`, `Foo.mock.tsx`).
    Only the production file may appear in the source→spec map — editing a
    Jest test should never schedule a Playwright rerun.

    Regression guard for the shipped v1 map, which routed 70 `.test.tsx`
    files as sources and would have scheduled Playwright on every Jest edit.
    """
    generator = load_script("generate_playwright_impact_map")

    ui = tmp_path / "openmetadata-ui/src/main/resources/ui"
    (ui / "src/components/Widget").mkdir(parents=True)
    (ui / "src/mocks").mkdir(parents=True)
    (ui / "playwright/e2e/Features").mkdir(parents=True)

    # Product source, unit test, and Jest mock all define the SAME data-testid.
    # Only the product source should surface as an owner.
    (ui / "src/components/Widget/Widget.tsx").write_text(
        'export const W = () => <div data-testid="widget-open" />;\n'
    )
    (ui / "src/components/Widget/Widget.test.tsx").write_text(
        'test("renders", () => render(<div data-testid="widget-open" />));\n'
    )
    (ui / "src/mocks/Widget.mock.tsx").write_text(
        'export const mock = () => <div data-testid="widget-open" />;\n'
    )
    (ui / "playwright/e2e/Features/Widget.spec.ts").write_text(
        "test('opens', async ({ page }) => {\n"
        "  await page.getByTestId('widget-open').click();\n"
        "});\n"
    )

    result = generator.build_map(tmp_path)
    sources = {s for entry in result["mappings"] for s in entry["sources"]}

    assert (
        "openmetadata-ui/src/main/resources/ui/src/components/Widget/Widget.tsx"
        in sources
    )
    for excluded in (
        "openmetadata-ui/src/main/resources/ui/src/components/Widget/Widget.test.tsx",
        "openmetadata-ui/src/main/resources/ui/src/mocks/Widget.mock.tsx",
    ):
        assert excluded not in sources, (
            f"{excluded} should be excluded — editing a Jest test or a mock "
            "must not schedule Playwright"
        )


def test_generator_drops_testids_owned_by_too_many_files(tmp_path):
    """
    A testId used across many files (a wrapper's `loader`, a page's
    `close-btn`, etc.) is not evidence that the spec depends on any one
    owner. Include such a testId in the source→spec map and we would
    generate a ~500-way fan-out entry every time a shared component is
    edited. The generator drops testIds owned by more than
    TESTID_MAX_OWNERS files (currently 3) exactly to prevent that.
    """
    generator = load_script("generate_playwright_impact_map")

    ui = tmp_path / "openmetadata-ui/src/main/resources/ui"
    (ui / "src").mkdir(parents=True)
    (ui / "playwright/e2e/Features").mkdir(parents=True)
    # 4 owners for `loader`, over the threshold.
    for name in ("A", "B", "C", "D"):
        (ui / "src" / f"{name}.tsx").write_text(
            f'export const X = () => <div data-testid="loader" />;\n'
        )
    (ui / "playwright/e2e/Features/UsesLoader.spec.ts").write_text(
        "test('waits', async ({ page }) => {\n"
        "  await page.getByTestId('loader').isVisible();\n"
        "});\n"
    )

    result = generator.build_map(tmp_path)
    sources = {s for entry in result["mappings"] for s in entry["sources"]}

    # None of the 4 loader owners were emitted — the testId was too broadly used.
    assert all("openmetadata-ui" not in s or "loader" not in s for s in sources)
    assert not any("A.tsx" in s or "B.tsx" in s for s in sources)


def test_generator_skips_specs_delegated_by_the_hand_authored_map(tmp_path):
    """
    Specs routed outside spec-impact selection (Auth → SSO-login-nightly,
    KnowledgeGraph + Ontology*Rdf → the path-gated `rdf` lane, …) must
    not appear in the generated map. `select_playwright_tests` already
    strips them via `remove_delegated_specs`, but keeping them out at
    generation time is what makes the committed file a truthful
    representation of the postgres PR gate's actual routing.

    Regression guard for the pre-fix state where the generator hardcoded a
    tuple of prefixes (`Auth/`, `nightly/`, `Http2/`, `VisualRegression/`)
    but missed the two Feature-file globs from `impact-map.json.delegatedSpecs`
    (`KnowledgeGraph.spec.ts`, `Ontology*Rdf.spec.ts`), so 13 delegated
    specs leaked into the generated file with source→spec entries that would
    have been stripped at plan time — noise for a reviewer and a false
    signal that a source edit under one of those routes to the postgres
    PR gate.
    """
    generator = load_script("generate_playwright_impact_map")

    # Miniature repo with:
    #   - impact-map.json listing one glob and one exact-file delegated pattern
    #   - one delegated spec matching each
    #   - one normal spec whose import touches the SAME source as the
    #     delegated ones (so the source's spec set has a delegated + a
    #     non-delegated entry; only the non-delegated must survive)
    ui = tmp_path / "openmetadata-ui/src/main/resources/ui"
    (ui / "src/components/Widget").mkdir(parents=True)
    (ui / "playwright/e2e/Features").mkdir(parents=True)
    (ui / "playwright/e2e/Auth").mkdir(parents=True)
    (tmp_path / ".github/playwright").mkdir(parents=True)
    (tmp_path / ".github/playwright/impact-map.json").write_text(
        json.dumps(
            {
                "delegatedSpecs": [
                    "playwright/e2e/Auth/**",
                    "playwright/e2e/Features/KnowledgeGraph.spec.ts",
                    "playwright/e2e/Features/Ontology*Rdf.spec.ts",
                ],
            }
        )
    )
    (
        ui / "src/components/Widget/Widget.tsx"
    ).write_text('export const W = () => <div data-testid="widget-open" />;\n')

    # Delegated specs — must NOT appear in the generated map.
    for delegated in (
        "playwright/e2e/Auth/SSOLogin.spec.ts",
        "playwright/e2e/Features/KnowledgeGraph.spec.ts",
        "playwright/e2e/Features/OntologyImportRdf.spec.ts",
    ):
        (ui / delegated).write_text(
            "test('opens', async ({ page }) => {\n"
            "  await page.getByTestId('widget-open').click();\n"
            "});\n"
        )

    # Non-delegated spec — SHOULD appear.
    (ui / "playwright/e2e/Features/UsesWidget.spec.ts").write_text(
        "test('opens', async ({ page }) => {\n"
        "  await page.getByTestId('widget-open').click();\n"
        "});\n"
    )

    result = generator.build_map(tmp_path)
    all_specs = {spec for entry in result["mappings"] for spec in entry["specs"]}

    # Non-delegated spec routed correctly.
    assert "playwright/e2e/Features/UsesWidget.spec.ts" in all_specs

    # No delegated spec appears anywhere in the generated map.
    for delegated in (
        "playwright/e2e/Auth/SSOLogin.spec.ts",
        "playwright/e2e/Features/KnowledgeGraph.spec.ts",
        "playwright/e2e/Features/OntologyImportRdf.spec.ts",
    ):
        assert delegated not in all_specs, (
            f"{delegated} matches impact-map.json.delegatedSpecs and must not "
            "appear in the generated map — it runs under a dedicated workflow "
            "that the postgres PR gate does not schedule."
        )


def test_unmapped_code_change_escalates_a_pr_to_the_full_plan(tmp_path, monkeypatch):
    """
    A code path the impact-map does not know about is the exact failure mode
    that has been ejecting PRs at merge-queue time — the planner picks a
    narrow set of specs, none of them exercise the changed code, PR CI passes,
    and the merge queue is the first place the coverage gap surfaces. Route
    that scenario to the full suite so unmapped code is caught in PR CI.

    A Java source is used as the canonical unmapped example because the
    impact-map only routes on UI paths, so a Java edit is *always* unmapped
    and this test stays truthful even as new UI mappings are added.
    """
    selector = load_script("select_playwright_tests")
    changed = tmp_path / "changed.txt"
    output = tmp_path / "selection.json"
    changed.write_text(
        "openmetadata-service/src/main/java/org/openmetadata/service/Foo.java\n"
    )
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            "pull_request_target",
            "--changed-files",
            str(changed),
            "--impact-map",
            str(Path(".github/playwright/impact-map.json")),
            "--output",
            str(output),
        ],
    )

    selector.main()

    selection = json.loads(output.read_text())
    assert selection["mode"] == "full"
    # An empty selectors list is how the downstream shard planner recognises a
    # full plan; adding anything here would double-schedule specs.
    assert selection["selectors"] == []
    assert selection["unmappedCodeFiles"] == [
        "openmetadata-service/src/main/java/org/openmetadata/service/Foo.java"
    ]


def test_unmapped_docs_change_stays_on_the_targeted_plan(tmp_path, monkeypatch):
    """
    Docs, changelogs, screenshots — none of these can break a spec, so a
    docs edit must not drag in the whole suite. Docs are in the map's
    `ignored` list, so they skip every rung and the plan is smoke.
    """
    selector = load_script("select_playwright_tests")
    changed = tmp_path / "changed.txt"
    output = tmp_path / "selection.json"
    changed.write_text("docs/rfc/2026-09-unmapped.md\n")
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            "pull_request_target",
            "--changed-files",
            str(changed),
            "--impact-map",
            str(Path(".github/playwright/impact-map.json")),
            "--output",
            str(output),
        ],
    )

    selector.main()

    selection = json.loads(output.read_text())
    assert selection["mode"] == "targeted"
    assert selection["selectors"], "a docs-only change still runs smoke"
    assert selection["ignoredFiles"] == ["docs/rfc/2026-09-unmapped.md"]
    assert selection["unmappedFiles"] == []


def test_unmapped_code_escalation_records_all_unmapped_code_files_together(
    tmp_path, monkeypatch
):
    """
    A PR that mixes docs edits, a mapped UI file, and an unmapped code file
    still escalates — because the unmapped code file remains a coverage risk.
    The escalation record only names the *code* files, so a reviewer can see
    exactly which paths triggered the widening rather than a mixed list that
    includes harmless docs.
    """
    selector = load_script("select_playwright_tests")
    changed = tmp_path / "changed.txt"
    output = tmp_path / "selection.json"
    changed.write_text(
        "\n".join(
            [
                # Mapped — hits the Lineage source→spec mapping.
                "openmetadata-ui/src/main/resources/ui/src/components/Lineage/Lineage.tsx",
                # Unmapped, but docs — must not escalate on its own.
                "README.md",
                # Unmapped code (Java, never in the UI map) — triggers escalation.
                "openmetadata-service/src/main/java/org/openmetadata/service/Foo.java",
            ]
        )
    )
    monkeypatch.delenv("GITHUB_OUTPUT", raising=False)
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "select_playwright_tests.py",
            "--event-name",
            "pull_request_target",
            "--changed-files",
            str(changed),
            "--impact-map",
            str(Path(".github/playwright/impact-map.json")),
            "--output",
            str(output),
        ],
    )

    selector.main()

    selection = json.loads(output.read_text())
    assert selection["mode"] == "full"
    assert selection["unmappedCodeFiles"] == [
        "openmetadata-service/src/main/java/org/openmetadata/service/Foo.java"
    ]


def test_is_code_path_covers_every_root_the_e2e_filter_matches():
    """
    Kept in lock-step with the `e2e` paths in reusable-playwright-e2e.yml.
    If a root gets added to that filter but not to UNMAPPED_CODE_ROOTS, a
    change under it would reach the planner (check-changes passed) but not
    trigger an escalation, silently reintroducing the coverage gap this
    change closes.
    """
    selector = load_script("select_playwright_tests")

    for path in (
        "openmetadata-service/src/main/java/org/openmetadata/service/Foo.java",
        "openmetadata-ui/src/main/resources/ui/src/pages/MetricsPage/MetricsPage.tsx",
        "openmetadata-ui-core-components/src/main/resources/ui/src/index.ts",
        "openmetadata-spec/src/main/resources/json/schema/entity/data/table.json",
        "ingestion/src/metadata/foo.py",
        "bootstrap/sql/migrations/native/1.10.0/mysql/schemaChanges.sql",
        "docker/development/docker-compose-postgres.yml",
        "conf/openmetadata.yaml",
    ):
        assert selector.is_code_path(path), path

    for path in (
        "README.md",
        "CHANGELOG.md",
        "docs/rfc/2026-09-unmapped.md",
        ".github/CODEOWNERS",  # tooling metadata, not the workflow itself
    ):
        assert not selector.is_code_path(path), path


def _plan_with_gated_lanes(tmp_path, mode, enabled_lanes, selectors=()):
    import subprocess

    def suite(file, project, count):
        return {
            "file": file,
            "suites": [
                {
                    "title": file,
                    "specs": [
                        {
                            "id": f"{file}-{index}",
                            "title": f"case {index}",
                            "tests": [{"projectName": project}],
                        }
                        for index in range(count)
                    ],
                }
            ],
        }

    tmp_path.mkdir(parents=True, exist_ok=True)
    test_list = tmp_path / "test-list.json"
    selection = tmp_path / "selection.json"
    history = tmp_path / "history.json"
    output_dir = tmp_path / "plans"
    test_list.write_text(
        json.dumps(
            {
                "suites": [
                    suite("Pages/Glossary.spec.ts", "chromium", 2),
                    suite("VisualRegression/Glossary.spec.ts", "visual-regression", 2),
                    suite("Features/KnowledgeGraph.spec.ts", "Knowledge Graph", 2),
                ]
            }
        )
    )
    selection.write_text(json.dumps({"mode": mode, "selectors": list(selectors)}))
    history.write_text(json.dumps({"mode": "full", "tests": []}))
    lane_args = [arg for lane in enabled_lanes for arg in ("--enable-lane", lane)]
    result = subprocess.run(
        [
            sys.executable,
            str(SCRIPTS / "build_playwright_shards.py"),
            "--test-list", str(test_list),
            "--selection", str(selection),
            "--history", str(history),
            "--output-dir", str(output_dir),
            *lane_args,
        ],
        capture_output=True,
        text=True,
    )
    assert result.returncode == 0, result.stdout + result.stderr
    matrix = json.loads((output_dir / "matrix.json").read_text())["include"]
    plans = {
        entry["lane"]: json.loads((output_dir / entry["plan"]).read_text())
        for entry in matrix
    }
    return matrix, plans


def test_visual_and_rdf_lanes_run_only_when_their_path_filters_enable_them(tmp_path):
    # A full plan (merge queue, nightly) still leaves them out: they are
    # switched on by their own path filters, not by spec impact.
    matrix, _ = _plan_with_gated_lanes(tmp_path / "off", "full", [])
    assert {entry["lane"] for entry in matrix} == {"chromium"}

    matrix, plans = _plan_with_gated_lanes(tmp_path / "on", "full", ["visual", "rdf"])
    assert {entry["shardId"] for entry in matrix} >= {"visual-01", "rdf-01"}
    assert plans["visual"]["projects"] == ["visual-regression"]
    assert plans["rdf"]["projects"] == ["Knowledge Graph"]
    assert not plans["rdf"]["requiresAirflow"]


def test_enabled_gated_lane_runs_in_full_on_a_targeted_plan_without_timing_history(
    tmp_path,
):
    # Targeted planning fails on specs with no timing history, but a gated lane
    # is a single shard, so it is planned whole and exempt from that gate.
    matrix, plans = _plan_with_gated_lanes(
        tmp_path,
        "targeted",
        ["rdf"],
        selectors=[{"spec": "playwright/e2e/Pages/Glossary.spec.ts", "projects": ["auto"]}],
    )
    assert "rdf-01" in {entry["shardId"] for entry in matrix}
    assert "visual" not in plans
    assert plans["rdf"]["testCount"] == 2


# --- Product-area selection (ADR:2026-12-04-playwright-specs-are-selected-by-product-area-and-the-queue-runs-the-plan)

REPO_ROOT = SCRIPTS.parents[1]
IMPACT_MAP_PATH = REPO_ROOT / ".github/playwright/impact-map.json"
JAVA_ROOT = "openmetadata-service/src/main/java/org/openmetadata/service/"


def _select_real(tmp_path, *changed, event="pull_request", mode="enforce"):
    changed_path = tmp_path / "changed.txt"
    changed_path.write_text("\n".join(changed) + "\n")
    output, plan = tmp_path / "selection.json", tmp_path / "plan.json"
    subprocess.run(
        [
            sys.executable,
            str(SCRIPTS / "select_playwright_tests.py"),
            "--event-name",
            event,
            "--changed-files",
            str(changed_path),
            "--impact-map",
            str(IMPACT_MAP_PATH),
            "--selection-mode",
            mode,
            "--output",
            str(output),
            "--plan-output",
            str(plan),
        ],
        cwd=REPO_ROOT,
        check=True,
        capture_output=True,
        env={key: value for key, value in os.environ.items() if key != "GITHUB_OUTPUT"},
    )
    return json.loads(output.read_text()), json.loads(plan.read_text())


def _specs(selection):
    return {entry["spec"] for entry in selection["selectors"]}


@pytest.mark.parametrize(
    "changed,area,spec",
    [
        (
            f"{JAVA_ROOT}jdbi3/GlossaryRepository.java",
            "glossary-classification",
            "playwright/e2e/Pages/Glossary.spec.ts",
        ),
        (
            "ingestion/src/metadata/profiler/api/models.py",
            "data-quality-observability",
            "playwright/e2e/Features/DataQuality/RunTestCase.spec.ts",
        ),
        (
            "openmetadata-ui/src/main/resources/ui/src/components/Lineage/Lineage.component.tsx",
            "lineage",
            "playwright/e2e/Pages/Lineage/LineageInteraction.spec.ts",
        ),
    ],
)
def test_a_file_an_area_owns_selects_that_areas_specs(tmp_path, changed, area, spec):
    assert (REPO_ROOT / changed).is_file(), changed
    selection, _ = _select_real(tmp_path, changed)
    assert selection["mode"] == "targeted", selection["reason"]
    assert changed in selection["areas"][area]
    assert spec in _specs(selection)


def test_every_area_smoke_runs_for_any_non_test_change(tmp_path):
    impact_map = json.loads(IMPACT_MAP_PATH.read_text())
    selection, _ = _select_real(tmp_path, "docs/unmapped.md")
    assert selection["mode"] == "targeted"
    smoke = {area["smoke"] for area in impact_map["areas"]}
    assert smoke <= _specs(selection)
    assert set(selection["smoke"]) == smoke


def test_a_spec_only_diff_runs_the_spec_without_smoke(tmp_path):
    spec = "openmetadata-ui/src/main/resources/ui/playwright/e2e/Pages/Glossary.spec.ts"
    selection, _ = _select_real(tmp_path, spec)
    assert _specs(selection) == {"playwright/e2e/Pages/Glossary.spec.ts"}


def test_merge_group_runs_the_plan_when_enforced_and_the_full_suite_in_shadow(tmp_path):
    changed = f"{JAVA_ROOT}jdbi3/GlossaryRepository.java"
    enforced, enforced_plan = _select_real(tmp_path, changed, event="merge_group")
    assert enforced["mode"] == "targeted"
    assert enforced == enforced_plan
    assert enforced["entityMatrix"] == "representative"

    shadow, shadow_plan = _select_real(tmp_path, changed, event="merge_group", mode="shadow")
    assert shadow["mode"] == "full" and shadow["selectors"] == []
    assert "shadow" in shadow["reason"]
    assert shadow_plan["selectors"] == enforced["selectors"]
    assert shadow_plan["delegatedSpecs"], "recorded for the escape check"


def test_schedule_stays_full_in_either_mode(tmp_path):
    for mode in ("shadow", "enforce"):
        selection, plan = _select_real(tmp_path, "docs/x.md", event="schedule", mode=mode)
        assert selection["mode"] == plan["mode"] == "full"


def _git(cwd, *args):
    return subprocess.run(
        ["git", *args], cwd=cwd, check=True, capture_output=True, text=True
    ).stdout.strip()


@pytest.mark.parametrize("before", ["first", "0" * 40, "f" * 40, ""])
@pytest.mark.parametrize("mode", ["shadow", "enforce"])
def test_push_runs_the_full_suite_and_records_the_plan_for_the_pushed_range(
    tmp_path, before, mode
):
    repo = tmp_path / "repo"
    (repo / "ingestion").mkdir(parents=True)
    _git(repo, "init", "-q")
    _git(repo, "config", "user.email", "ci@example.com")
    _git(repo, "config", "user.name", "ci")
    (repo / "README").write_text("x\n")
    _git(repo, "add", ".")
    _git(repo, "commit", "-qm", "first")
    first = _git(repo, "rev-parse", "HEAD")
    (repo / "ingestion/source.py").write_text("x = 1\n")
    _git(repo, "add", ".")
    _git(repo, "commit", "-qm", "second")
    impact_map = json.loads(IMPACT_MAP_PATH.read_text())
    (repo / "impact-map.json").write_text(json.dumps(impact_map))

    subprocess.run(
        [
            sys.executable,
            str(SCRIPTS / "select_playwright_tests.py"),
            "--event-name",
            "push",
            "--push-before",
            first if before == "first" else before,
            "--full-suite",
            "true",
            "--selection-mode",
            mode,
            "--impact-map",
            "impact-map.json",
            "--output",
            "selection.json",
            "--plan-output",
            "plan.json",
        ],
        cwd=repo,
        check=True,
        capture_output=True,
        env={key: value for key, value in os.environ.items() if key != "GITHUB_OUTPUT"},
    )

    selection = json.loads((repo / "selection.json").read_text())
    plan = json.loads((repo / "plan.json").read_text())
    assert selection["mode"] == "full" and selection["selectors"] == []
    assert plan["changedFiles"] == ["ingestion/source.py"]
    assert plan["mode"] == "targeted", plan["reason"]
    assert plan["areas"] == {"services-ingestion-agents": ["ingestion/source.py"]}
    assert plan["entityMatrix"] == "full"


def test_test_mock_and_docs_files_never_escalate(tmp_path):
    ignored = [
        f"{JAVA_ROOT.replace('src/main', 'src/test')}NewThingTest.java",
        "openmetadata-ui/src/main/resources/ui/src/utils/NewThing.test.tsx",
        "openmetadata-ui/src/main/resources/ui/src/test/browser/new/NewPage.browser.test.tsx",
        "openmetadata-ui/src/main/resources/ui/src/test/browser/new/fixture.ts",
        "openmetadata-ui/src/main/resources/ui/src/components/New/__mocks__/New.ts",
        "openmetadata-service/README.md",
        "openmetadata-docs/content/new.md",
    ]
    selection, _ = _select_real(tmp_path, *ignored)
    assert selection["mode"] == "targeted", selection["reason"]
    assert selection["ignoredFiles"] == ignored
    assert selection["unmappedFiles"] == selection["unboundedCoreFiles"] == []
    assert selection["areas"] == {}


def test_an_ignored_file_beside_a_changed_spec_runs_only_the_spec(tmp_path):
    spec = "openmetadata-ui/src/main/resources/ui/playwright/e2e/Pages/Glossary.spec.ts"
    selection, _ = _select_real(
        tmp_path, spec, "openmetadata-ui/src/main/resources/ui/src/utils/Glossary.test.ts"
    )
    assert _specs(selection) == {"playwright/e2e/Pages/Glossary.spec.ts"}


def test_integration_tests_keep_their_mapping_instead_of_being_ignored(tmp_path):
    changed = "openmetadata-integration-tests/src/test/java/org/openmetadata/it/FooIT.java"
    selection, _ = _select_real(tmp_path, changed)
    assert selection["ignoredFiles"] == []
    assert selection["unmappedFiles"] == []


def test_a_generated_service_type_selects_the_services_area_not_core(tmp_path):
    changed = (
        "openmetadata-ui/src/main/resources/ui/src/generated/entity/services/"
        "databaseService.ts"
    )
    assert (REPO_ROOT / changed).is_file()
    selection, _ = _select_real(tmp_path, changed)
    assert selection["mode"] == "targeted", selection["reason"]
    assert selection["areas"] == {"services-ingestion-agents": [changed]}
    assert selection["unboundedCoreFiles"] == []


def test_every_generated_type_area_names_a_real_area_and_directory():
    impact_map = json.loads(IMPACT_MAP_PATH.read_text())
    names = {area["name"] for area in impact_map["areas"]}
    for prefix, area in impact_map["generatedTypeAreas"].items():
        assert area in names, area
        assert (REPO_ROOT / prefix).is_dir(), prefix


def test_a_generated_type_no_prefix_matches_stays_core(tmp_path):
    changed = "openmetadata-ui/src/main/resources/ui/src/generated/type/entityReference.ts"
    assert (REPO_ROOT / changed).is_file()
    selection, _ = _select_real(tmp_path, changed)
    assert selection["mode"] == "full"
    assert selection["unboundedCoreFiles"] == [changed]


def test_an_ingestion_only_diff_plans_smoke_and_the_services_area(tmp_path):
    impact_map = json.loads(IMPACT_MAP_PATH.read_text())
    changed = [
        "ingestion/src/metadata/utils/life_cycle_utils.py",
        "ingestion/src/metadata/ingestion/source/database/snowflake/metadata.py",
        "ingestion/tests/unit/test_life_cycle.py",
        "ingestion/setup.py",
    ]
    selection, _ = _select_real(tmp_path, *changed)
    assert selection["mode"] == "targeted", selection["reason"]
    assert set(selection["areas"]["services-ingestion-agents"]) >= set(changed[:2])
    assert set(selection["smoke"]) == {area["smoke"] for area in impact_map["areas"]}
    assert selection["unboundedCoreFiles"] == selection["unmappedCodeFiles"] == []
    # The hand mapping for ingestion/** still adds its specs.
    assert "playwright/e2e/Pages/HealthCheck.spec.ts" in _specs(selection)


def test_ingestion_beside_server_code_is_not_ingestion_only(tmp_path):
    selection, _ = _select_real(
        tmp_path,
        "ingestion/src/metadata/utils/life_cycle_utils.py",
        f"{JAVA_ROOT}Entity.java",
    )
    assert selection["mode"] == "full"
    assert "ingestion/src/metadata/utils/life_cycle_utils.py" in selection["unboundedCoreFiles"]


def test_shared_infrastructure_runs_the_full_suite_and_keeps_the_targeted_set(tmp_path):
    selection, _ = _select_real(
        tmp_path, "openmetadata-ui/src/main/resources/ui/playwright.config.ts"
    )
    assert selection["mode"] == "full" and selection["selectors"] == []
    assert selection["reason"].startswith("rung 6")
    assert selection["targetedSelectors"], "the local planner runs this set"


def _mini_ui(tmp_path, page_count):
    """A common component reached from `page_count` pages, each its own area."""
    selector = load_script("select_playwright_tests")
    src = tmp_path / selector.SRC_PREFIX
    (src / "components/common").mkdir(parents=True)
    (src / "components/common/Widget.tsx").write_text("export const Widget = 1;\n")
    (src / "components/Shared").mkdir(parents=True)
    (src / "components/Shared/Shared.tsx").write_text(
        "import { Widget } from '../common/Widget';\nexport const Shared = Widget;\n"
    )
    areas = []
    for index in range(page_count):
        page = src / f"pages/Page{index}"
        page.mkdir(parents=True)
        # One page reaches the widget through a lazy import.
        statement = (
            "const S = lazy(() => import('../../components/Shared/Shared'));\n"
            if index == 0
            else "import { Shared } from '../../components/Shared/Shared';\n"
        )
        (page / "Page.tsx").write_text(statement)
        spec = tmp_path / selector.UI_ROOT / f"playwright/e2e/Area{index}.spec.ts"
        spec.parent.mkdir(parents=True, exist_ok=True)
        spec.write_text("test('x', () => undefined);\n")
        areas.append(
            {
                "name": f"area-{index}",
                "smoke": f"playwright/e2e/Area{index}.spec.ts",
                "sources": [f"{selector.SRC_PREFIX}pages/Page{index}/**"],
                "specs": [f"playwright/e2e/Area{index}.spec.ts"],
            }
        )
    for index in range(20):
        filler = tmp_path / selector.UI_ROOT / f"playwright/e2e/Filler{index}.spec.ts"
        filler.write_text("test('x', () => undefined);\n")
    impact_map = {
        "canary": [],
        "delegatedSpecs": [],
        "areas": areas,
        "sharedInfrastructure": [],
        "core": [f"{selector.SRC_PREFIX}components/common/**"],
        "mappings": [],
    }
    return selector, impact_map, f"{selector.SRC_PREFIX}components/common/Widget.tsx"


def test_the_import_walk_bounds_a_core_component_to_the_areas_that_use_it(tmp_path):
    selector, impact_map, widget = _mini_ui(tmp_path, page_count=2)
    plan = selector.plan_changes([widget], impact_map, tmp_path)
    assert plan["mode"] == "targeted", plan["reason"]
    assert plan["areas"] == {"area-0": [widget], "area-1": [widget]}
    assert plan["unboundedCoreFiles"] == []


def test_a_core_component_used_by_too_many_areas_runs_the_full_suite(tmp_path):
    selector, impact_map, widget = _mini_ui(tmp_path, page_count=6)
    plan = selector.plan_changes([widget], impact_map, tmp_path)
    assert plan["mode"] == "full"
    assert plan["unboundedCoreFiles"] == [widget]


def test_a_selection_above_the_ratio_runs_the_full_suite(tmp_path):
    selector, impact_map, widget = _mini_ui(tmp_path, page_count=2)
    impact_map["mappings"] = [
        {"sources": [widget], "specs": ["playwright/e2e/Filler*.spec.ts"]}
    ]
    plan = selector.plan_changes([widget], impact_map, tmp_path)
    assert plan["mode"] == "full"
    assert "of runnable specs" in plan["reason"]


def _area_spec_owners():
    selector = load_script("select_playwright_tests")
    impact_map = json.loads(IMPACT_MAP_PATH.read_text())
    owners: dict[str, list[str]] = {}
    for area in impact_map["areas"]:
        selected: dict[str, set[str]] = {}
        selector.add_selection(selected, area, REPO_ROOT)
        for spec in selected:
            owners.setdefault(spec, []).append(area["name"])
    return selector, impact_map, owners


def test_every_area_glob_matches_a_file():
    tracked = subprocess.run(
        ["git", "ls-files"], cwd=REPO_ROOT, capture_output=True, text=True, check=True
    ).stdout.split()
    selector = load_script("select_playwright_tests")
    impact_map = json.loads(IMPACT_MAP_PATH.read_text())
    dead = [
        (area["name"], pattern)
        for area in impact_map["areas"]
        for pattern in area["sources"]
        if not any(selector.matches(path, [pattern]) for path in tracked)
    ]
    dead += [
        (area["name"], pattern)
        for area in impact_map["areas"]
        for pattern in area["specs"]
        if not list(REPO_ROOT.glob(selector.UI_ROOT + pattern))
    ]
    dead += [
        ("core", pattern)
        for pattern in impact_map["core"]
        if not any(selector.matches(path, [pattern]) for path in tracked)
    ]
    assert dead == []


def test_every_runnable_spec_belongs_to_exactly_one_area():
    selector, impact_map, owners = _area_spec_owners()
    runnable = selector.runnable_specs(REPO_ROOT, impact_map["delegatedSpecs"])
    allowed = set(impact_map.get("allowMultiArea", []))
    assert [spec for spec in runnable if spec not in owners] == []
    assert {
        spec: areas
        for spec, areas in owners.items()
        if len(areas) > 1 and spec not in allowed
    } == {}
    assert [spec for spec in owners if spec not in runnable] == [], "delegated"


def test_each_area_smoke_is_one_of_its_own_runnable_specs():
    selector, impact_map, owners = _area_spec_owners()
    for area in impact_map["areas"]:
        assert owners.get(area["smoke"]) == [area["name"]], area["name"]


def test_escapes_are_failed_spec_files_outside_a_targeted_plan(tmp_path):
    escapes = load_script("playwright_selection_escapes")
    results = tmp_path / "results/shard-1"
    results.mkdir(parents=True)

    def spec(file, status):
        return {"title": "t", "file": file, "tests": [{"status": status}]}

    (results / "results.json").write_text(
        json.dumps(
            {
                "suites": [
                    {
                        "suites": [
                            {"specs": [spec("Pages/Planned.spec.ts", "unexpected")]},
                            {"specs": [spec("Pages/Escaped.spec.ts", "unexpected")]},
                            {"specs": [spec("Pages/Flaky.spec.ts", "flaky")]},
                        ]
                    }
                ]
            }
        )
    )
    failed = escapes.failed_spec_files(tmp_path / "results")
    assert failed == {"Pages/Planned.spec.ts", "Pages/Escaped.spec.ts"}
    targeted = {
        "mode": "targeted",
        "selectors": [{"spec": "playwright/e2e/Pages/Planned.spec.ts"}],
    }
    assert escapes.escapes(targeted, failed) == ["Pages/Escaped.spec.ts"]
    # A delegated lane runs whatever the plan says, so its failure is not an escape.
    delegated = {**targeted, "delegatedSpecs": ["playwright/e2e/Pages/Escaped*"]}
    assert escapes.escapes(delegated, failed) == []
    assert escapes.escapes({"mode": "full", "selectors": []}, failed) == []
    assert escapes.failed_spec_files(tmp_path / "missing") == set()


def test_selection_report_reads_escapes_only_from_failed_runs(tmp_path, monkeypatch):
    report = load_script("report_playwright_selection")
    plan = {
        "mode": "targeted",
        "selectors": [{"spec": "playwright/e2e/Pages/Planned.spec.ts"}],
        "delegatedSpecs": [],
    }
    failed = {"title": "t", "file": "Pages/Escaped.spec.ts", "tests": [{"status": "unexpected"}]}
    downloads = []

    def fake_download(repo, run, target, *pattern):
        downloads.append(pattern)
        if pattern[0] == "-n":
            target.mkdir(parents=True)
            (target / "plan.json").write_text(json.dumps(plan))
        else:
            assert pattern == ("-p", "playwright-results-json-*-a2*")
            (target / "shard").mkdir(parents=True)
            (target / "shard/results.json").write_text(
                json.dumps({"suites": [{"specs": [failed]}]})
            )
        return True

    monkeypatch.setattr(report, "download", fake_download)
    passed = report.read_run("r", {"databaseId": 1, "attempt": 2, "conclusion": "success"}, tmp_path)
    assert passed == {"tier": "targeted", "selected": 1, "failed": [], "escapes": []}
    assert len(downloads) == 1, "a passing run downloads no results"

    escaped = report.read_run("r", {"databaseId": 2, "attempt": 2, "conclusion": "failure"}, tmp_path)
    assert escaped["escapes"] == ["Pages/Escaped.spec.ts"]

    monkeypatch.setattr(report, "download", lambda *args: False)
    missing = report.read_run("r", {"databaseId": 3, "attempt": 1, "conclusion": "failure"}, tmp_path)
    assert missing["tier"] == "no plan"

    def plan_only(repo, run, target, *pattern):
        if pattern[0] != "-n":
            return False
        target.mkdir(parents=True)
        (target / "plan.json").write_text(json.dumps(plan))
        return True

    monkeypatch.setattr(report, "download", plan_only)
    expired = report.read_run("r", {"databaseId": 4, "attempt": 1, "conclusion": "failure"}, tmp_path)
    assert expired["failed"] is None and expired["escapes"] is None, "unknown, not clean"


def test_selection_report_refuses_a_run_list_cut_off_before_the_date(monkeypatch):
    report = load_script("report_playwright_selection")
    runs = [{"createdAt": "2026-12-15T00:00:00Z", "headBranch": "main"}] * 2
    monkeypatch.setattr(report, "gh", lambda *args: json.dumps(runs))
    with pytest.raises(SystemExit, match="raise --limit"):
        report.list_runs("r", "push", "2026-12-09", limit=2)
    assert len(report.list_runs("r", "push", "2026-12-09", limit=3)) == 2
