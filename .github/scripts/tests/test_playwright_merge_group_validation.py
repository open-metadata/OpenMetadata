"""Behavioral checks for the merge-queue gate and retry reporting."""

import json
import os
import subprocess
from pathlib import Path

import pytest
import yaml

WORKFLOWS = Path(__file__).parents[2] / "workflows"


def workflow(name):
    return yaml.safe_load((WORKFLOWS / name).read_text())


def summary_step(name):
    steps = workflow("playwright-postgresql-e2e.yml")["jobs"]["playwright-summary"][
        "steps"
    ]
    return next(step for step in steps if step["name"] == name)


def shard_steps():
    return workflow("reusable-playwright-e2e.yml")["jobs"]["playwright-ci"]["steps"]


@pytest.mark.parametrize(
    "overrides,passes",
    [
        ({}, True),
        ({"SHARD_RESULT": "failure"}, False),
        ({"SHARD_RESULT": "cancelled"}, False),
        ({"SHARD_RESULT": "skipped"}, False),
        ({"SHARD_RESULT": ""}, False),
        ({"GATE_RESULT": "failure"}, False),
        ({"SHOULD_RUN": "false"}, False),
        ({"PLAN_RESULT": "failure"}, False),
        ({"EXPECTED_MATRIX": '{"include": []}'}, False),
        ({"EXPECTED_MATRIX": '{"include": [{"shardId": ""}]}'}, False),
        (
            {"EXPECTED_MATRIX": '{"include": [{"shardId": "a"}, {"shardId": "a"}]}'},
            False,
        ),
        ({"EXPECTED_MATRIX": "{broken"}, False),
    ],
)
def test_queue_gate_requires_every_upstream_job(tmp_path, overrides, passes):
    gate = summary_step("Gate verified merge-group shards")
    assert gate["if"] == "${{ github.event_name == 'merge_group' }}"
    env = {
        **os.environ,
        "GATE_RESULT": "success",
        "SHOULD_RUN": "true",
        "PLAN_RESULT": "success",
        "SHARD_RESULT": "success",
        "EXPECTED_MATRIX": json.dumps({"include": [{"shardId": "chromium-01"}]}),
        **overrides,
    }
    result = subprocess.run(
        ["bash", "-e", "-c", gate["run"]],
        cwd=tmp_path,
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )
    assert (result.returncode == 0) is passes, result.stderr
    assert list(tmp_path.iterdir()) == []



def test_retry_report_filters_and_combines_all_retry_passes(tmp_path):
    coverage = next(step for step in shard_steps() if step.get("id") == "verify-shard-coverage")
    report_part = coverage["run"][coverage["run"].index('results="$GITHUB_WORKSPACE'):]
    output = tmp_path / "openmetadata-ui/src/main/resources/ui/playwright/output"
    output.mkdir(parents=True)

    def spec(title, status, attempts):
        return {
            "title": title,
            "file": "Features/Sample.spec.ts",
            "line": 1,
            "tests": [{"status": status, "results": [{"status": s} for s in attempts]}],
        }

    titles = ["retry pass"] + [f"flaky {index:02d}" for index in range(11)] + ["50% done"]
    specs = [
        spec("first attempt", "expected", ["passed"]),
        *(spec(title, "flaky", ["failed", "passed"]) for title in titles),
        spec("real failure", "unexpected", ["failed", "failed"]),
    ]
    (output / "results.json").write_text(json.dumps({"suites": [{"specs": specs}]}))
    summary = tmp_path / "summary.md"
    summary.touch()
    result = subprocess.run(
        ["bash", "-e", "-c", report_part],
        env={
            **os.environ,
            "GITHUB_WORKSPACE": str(tmp_path),
            "GITHUB_STEP_SUMMARY": str(summary),
            "SHARD_ID": "chromium-01",
        },
        capture_output=True,
        text=True,
        check=False,
    )
    assert result.returncode == 0, result.stderr
    text = summary.read_text()
    assert all(title in text for title in titles)
    assert "first attempt" not in text
    assert "real failure" not in text
    [warning] = [line for line in result.stdout.splitlines() if line.startswith("::warning")]
    message = warning.split("::", 2)[2].replace("%0A", "\n").replace("%25", "%")
    assert sorted(line.split(" › ")[1] for line in message.splitlines()) == sorted(titles)


def detect_changes_step(name):
    steps = workflow("reusable-playwright-e2e.yml")["jobs"]["detect-changes"]["steps"]
    return next(step for step in steps if step["name"] == name)


def test_the_selection_mode_comes_from_the_repository_variable_and_defaults_to_shadow():
    caller = workflow("playwright-postgresql-e2e.yml")["jobs"]["playwright"]["with"]
    assert caller["selection_mode"] == "${{ vars.PLAYWRIGHT_SELECTION || 'shadow' }}"
    # yaml.safe_load reads the `on:` key as True.
    reusable_inputs = workflow("reusable-playwright-e2e.yml")[True]["workflow_call"][
        "inputs"
    ]
    assert reusable_inputs["selection_mode"]["default"] == "shadow"
    select = detect_changes_step("Select Playwright coverage")
    assert select["env"]["SELECTION_MODE"] == "${{ inputs.selection_mode }}"
    assert '--selection-mode "$SELECTION_MODE"' in select["run"]


def test_merge_group_plans_from_the_candidate_diff_with_a_generated_map():
    changed = detect_changes_step("Get all changed files")
    assert "merge_group" in changed["if"]
    assert changed["with"]["base_sha"] == "${{ github.event.merge_group.base_sha }}"
    select = detect_changes_step("Select Playwright coverage")["run"]
    assert "generate_playwright_impact_map.py" in select
    assert '--generated-impact-map "$out/impact-map.generated.json"' in select
    assert '--plan-output "$out/plan.json"' in select
    upload = detect_changes_step("Upload Playwright selection")
    assert upload["with"]["name"] == "playwright-selection"
    for name in ("selection.json", "plan.json", "impact-map.generated.json"):
        assert name in upload["with"]["path"]


def test_the_queue_summary_records_escapes_from_the_plan():
    step = summary_step("Record selection escapes")
    assert "merge_group" in step["if"]
    assert step["continue-on-error"] is True
    assert step["env"]["SELECTION_MODE"] == "${{ vars.PLAYWRIGHT_SELECTION || 'shadow' }}"
    assert "playwright_selection_escapes.py" in step["run"]
    assert "playwright-selection/plan.json" in step["run"]


RECORDING_EVENTS = "contains(fromJSON('[\"merge_group\", \"push\"]'), github.event_name)"


def test_main_pushes_run_the_suite_and_record_selection_escapes(tmp_path):
    caller = workflow("playwright-postgresql-e2e.yml")
    # yaml.safe_load reads the `on:` key as True.
    assert caller[True]["push"] == {"branches": ["main"]}
    for name in (
        "Download failed merge-queue shard results",
        "Download the Playwright selection",
        "Record selection escapes",
    ):
        assert RECORDING_EVENTS in summary_step(name)["if"], name
    # Push has no earlier step that fails, so failure() alone would never let it
    # download the shard results the escape check reads.
    download = summary_step("Download failed merge-queue shard results")["if"]
    assert "github.event_name == 'push'" in download and "always()" in download

    selection = tmp_path / "playwright-selection"
    selection.mkdir()
    (selection / "plan.json").write_text(
        json.dumps(
            {
                "mode": "targeted",
                "reason": "targeted",
                "selectors": [{"spec": "playwright/e2e/Pages/Glossary.spec.ts"}],
                "delegatedSpecs": [],
            }
        )
    )
    results = tmp_path / "queue-results/shard-1"
    results.mkdir(parents=True)
    (results / "results.json").write_text(
        json.dumps(
            {
                "suites": [
                    {"file": "Pages/Glossary.spec.ts", "tests": [{"status": "expected"}]},
                    {"file": "Pages/Lineage.spec.ts", "tests": [{"status": "unexpected"}]},
                ]
            }
        )
    )
    summary = tmp_path / "summary.md"
    step = summary_step("Record selection escapes")
    subprocess.run(
        ["bash", "-e", "-c", step["run"]],
        cwd=WORKFLOWS.parents[1],
        env={
            **os.environ,
            "RUNNER_TEMP": str(tmp_path),
            "GITHUB_STEP_SUMMARY": str(summary),
            "SELECTION_MODE": "shadow",
        },
        check=True,
    )
    assert 'escapes: ["playwright/e2e/Pages/Lineage.spec.ts"]' in summary.read_text()


def test_push_plans_its_range_but_always_runs_the_full_suite():
    select = detect_changes_step("Select Playwright coverage")
    assert select["env"]["PUSH_BEFORE"] == "${{ github.event.before }}"
    assert select["env"]["FULL_SUITE"] == (
        "${{ github.event_name == 'push' || inputs.full_suite }}"
    )
    assert '--push-before "$PUSH_BEFORE"' in select["run"]
    assert '--full-suite "$FULL_SUITE"' in select["run"]


def test_the_pr_plan_job_runs_no_specs_and_holds_no_write_token_or_secrets():
    caller = workflow("playwright-postgresql-e2e.yml")
    job = caller["jobs"]["playwright-plan"]
    assert job["if"] == "${{ github.event_name == 'pull_request' }}"
    assert job["permissions"] == {"contents": "read"}
    assert "uses" not in job and "secrets" not in job and "environment" not in job
    text = json.dumps(job)
    assert "secrets." not in text
    assert "playwright test" not in text
    assert "select_playwright_tests.py" in text
    assert "GITHUB_STEP_SUMMARY" in text
    # The test jobs still skip pull requests.
    assert caller["jobs"]["playwright"]["if"] == "${{ github.event_name != 'pull_request' }}"


def test_cache_warmer_and_full_push_run_do_not_share_a_concurrency_group():
    group = workflow("reusable-playwright-e2e.yml")["concurrency"]["group"]
    assert "inputs.warm_caches_only && 'warm' || 'ci'" in group
