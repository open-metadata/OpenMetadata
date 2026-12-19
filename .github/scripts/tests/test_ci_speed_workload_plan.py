"""Exercise workload routing."""

import json
import os
import re
import subprocess
import sys
from fnmatch import fnmatch
from glob import iglob
from pathlib import Path

import pytest
import yaml

ROOT = Path(__file__).resolve().parents[3]
WORKFLOWS = ROOT / ".github/workflows"


def run_plan(tmp_path, entrypoint, event, payload, matches):
    event_path = tmp_path / "event.json"
    event_path.write_text(json.dumps(payload))
    outputs = tmp_path / "outputs"
    result = subprocess.run(
        [sys.executable, str(ROOT / "scripts/ci_plan.py"), entrypoint],
        env={
            **os.environ,
            "GITHUB_EVENT_NAME": event,
            "GITHUB_EVENT_PATH": str(event_path),
            "GITHUB_OUTPUT": str(outputs),
            "MATCHED_FILTERS": matches,
        },
        capture_output=True,
        text=True,
        check=False,
        timeout=30,
    )
    return result, outputs


def selected_workloads(tmp_path, entrypoint, event, payload, matches):
    result, outputs = run_plan(
        tmp_path, entrypoint, event, payload, json.dumps(matches)
    )
    assert result.returncode == 0, result.stderr
    return {
        name
        for name, value in (
            line.split("=", 1) for line in outputs.read_text().splitlines()
        )
        if json.loads(value)
    }


@pytest.mark.parametrize(
    ("entrypoint", "event", "payload", "matches", "expected"),
    [
        (
            "pr",
            "pull_request",
            {"action": "synchronize", "pull_request": {"draft": False}},
            ["java-checkstyle", "java-unit", "java-integration", "python-backend"],
            {"checkstyle", "java-unit", "java"},
        ),
        (
            "merge-queue",
            "merge_group",
            {},
            [
                "java-checkstyle",
                "java-unit",
                "java-integration",
                "python-backend",
                "ui-unit",
            ],
            {
                "checkstyle",
                "java",
                "java-unit",
                # "java-it",
                # "java-it-redis",
                "python",
                "static",
                "ui",
                "ui-unit",
            },
        ),
        (
            "merge-queue",
            "merge_group",
            {},
            ["dar"],
            {"dar"},
        ),
        (
            "pr",
            "pull_request",
            {"action": "opened", "pull_request": {"draft": True}},
            [
                "java-unit",
                "python",
                "airflow-apis",
                "ui",
                "ui-unit",
                "json-yaml",
                "ci-rules",
                "quickstart-compose",
            ],
            {"json-yaml", "ci-rules", "quickstart-compose"},
        ),
        (
            "pr",
            "pull_request",
            {"action": "ready_for_review", "pull_request": {"draft": False}},
            ["airflow-apis", "ui-unit", "json-yaml", "ci-rules", "quickstart-compose"],
            {"airflow-apis", "static", "ui", "ui-unit"},
        ),
        (
            "merge-queue",
            "merge_group",
            {},
            [],
            set(),
        ),
        (
            "pr",
            "workflow_dispatch",
            {},
            [],
            {"python", "airflow-apis", "static"},
        ),
        (
            "pr",
            "workflow_dispatch",
            {"inputs": {"workload": "quickstart-compose"}},
            [],
            {"quickstart-compose"},
        ),
        (
            "merge-queue",
            "workflow_dispatch",
            {"inputs": {"workload": "all"}},
            [],
            {
                "checkstyle",
                "java",
                "java-unit",
                "java-operator",
                "docker-smoke",
                "java-it",
                "java-it-redis",
                "python",
                "airflow-apis",
                "static",
                "ui",
                "ui-unit",
                "json-yaml",
                "ci-rules",
            },
        ),
        (
            "merge-queue",
            "workflow_dispatch",
            {"inputs": {"workload": "python"}},
            [],
            {"python", "airflow-apis", "static"},
        ),
        (
            "merge-queue",
            "workflow_dispatch",
            {"inputs": {"workload": "data-access-request"}},
            [],
            set(),
        ),
        (
            "merge-queue",
            "workflow_dispatch",
            {"inputs": {"workload": "java"}},
            [],
            {
                "checkstyle",
                "java",
                "java-unit",
                "java-operator",
                "docker-smoke",
                "java-it",
                "java-it-redis",
            },
        ),
    ],
)
def test_workloads_selected_for_event(
    tmp_path, entrypoint, event, payload, matches, expected
):
    assert selected_workloads(tmp_path, entrypoint, event, payload, matches) == expected


@pytest.mark.parametrize("entrypoint", ["pr", "merge-queue"])
def test_manual_ui_workload_selects_only_ui(tmp_path, entrypoint):
    selected = selected_workloads(
        tmp_path, entrypoint, "workflow_dispatch", {"inputs": {"workload": "ui"}}, []
    )
    assert selected == {"ui", "ui-unit"}


def test_planner_uses_event_checkout_and_exports_every_workload(tmp_path):
    workflow = yaml.load(
        (WORKFLOWS / "reusable-ci-plan.yml").read_text(), Loader=yaml.BaseLoader
    )
    select = workflow["jobs"]["select"]
    checkout = next(
        step
        for step in select["steps"]
        if step.get("uses", "").startswith("actions/checkout@")
    )

    assert "ref" not in checkout["with"]
    assert select["outputs"]["ref"] == "${{ github.sha }}"
    outputs = workflow["on"]["workflow_call"]["outputs"]
    assert outputs["ref"]["value"] == "${{ jobs.select.outputs.ref }}"
    # An output the script writes but the workflow does not export reads as ''
    # in every caller, so the job it selects would never run.
    _, written = run_plan(tmp_path, "pr", "workflow_dispatch", {}, "")
    names = [line.split("=", 1)[0] for line in written.read_text().splitlines()]
    assert {"java", "ui", "ui-unit"} <= set(names)
    for name in names:
        assert outputs[name]["value"] == "${{ jobs.select.outputs." + name + " }}"
        assert select["outputs"][name] == "${{ steps.workloads.outputs." + name + " }}"


@pytest.mark.parametrize(
    ("workflow", "job"),
    [("ci-pr.yml", "py-tests-status"), ("ci-merge-queue.yml", "airflow-apis")],
)
def test_airflow_lock_check_uses_the_workflow_event_revision(workflow, job):
    config = yaml.safe_load((WORKFLOWS / workflow).read_text())
    [checkout] = [
        step
        for step in config["jobs"][job]["steps"]
        if step.get("uses", "").startswith("actions/checkout@")
    ]
    assert checkout["with"]["ref"] == "${{ needs.plan.outputs.ref }}"
    assert any(
        step.get("uses") == "./.github/actions/python-airflow-apis"
        for step in config["jobs"][job]["steps"]
    )


def test_airflow_action_checks_the_lock_before_test_setup():
    action = yaml.safe_load(
        (ROOT / ".github/actions/python-airflow-apis/action.yml").read_text()
    )
    python, lock, *suite, report = action["runs"]["steps"]
    assert python["uses"] == "./.github/actions/setup-python"
    assert all(step.get("uses") != python["uses"] for step in suite)
    assert "python .github/scripts/check_airflow_api_lock.py" in lock["run"]
    assert "if" not in lock
    [setup] = [
        step
        for step in suite
        if step.get("uses") == "./.github/actions/setup-openmetadata-test-environment"
    ]
    assert "if" not in setup
    assert f"steps.{lock['id']}.outcome == 'success'" in report["if"]


@pytest.fixture(scope="module")
def path_filters():
    planner = yaml.safe_load((WORKFLOWS / "reusable-ci-plan.yml").read_text())
    [filter_step] = [
        step
        for step in planner["jobs"]["select"]["steps"]
        if step.get("uses", "").startswith("dorny/paths-filter@")
    ]
    return yaml.safe_load((ROOT / filter_step["with"]["filters"]).read_text())


@pytest.mark.parametrize(
    ("path", "pr_jobs", "queue_jobs"),
    [
        ("README.md", set(), set()),
        (
            "ingestion/setup.py",
            {"python", "static", "airflow-apis"},
            {"python", "static", "airflow-apis"},
        ),
        (
            "openmetadata-airflow-apis/uv.lock",
            {"static", "airflow-apis"},
            {"static", "airflow-apis"},
        ),
        (
            "ingestion/uv.lock",
            {"python", "static"},
            {"python", "static"},
        ),
        (
            "openmetadata-ui/pom.xml",
            {"checkstyle", "java"},
            {"checkstyle", "java"},
        ),
        # The poms of the modules the image build compiles select it: no other PR
        # check resolves them with -Dmaven.test.skip=true.
        (
            "openmetadata-mcp/pom.xml",
            {"checkstyle", "java", "java-unit", "docker-smoke"},
            {
                "checkstyle",
                "java",
                "java-unit",
                "docker-smoke",
                # "java-it",
                # "java-it-redis",
                "python",
                "static",
            },
        ),
        (
            "openmetadata-shaded-deps/opensearch-dep/pom.xml",
            {"checkstyle", "java", "java-unit", "docker-smoke"},
            {
                "checkstyle",
                "java",
                "java-unit",
                "docker-smoke",
                # "java-it",
                # "java-it-redis",
                "python",
                "static",
            },
        ),
        (
            "openmetadata-ui/src/main/resources/ui/package.json",
            {"json-yaml", "ui", "ui-unit"},
            {"json-yaml", "ui", "ui-unit"},
        ),
        (
            "openmetadata-ui/src/main/resources/ui/playwright/e2e/Glossary.spec.ts",
            {"ui"},
            {"ui"},
        ),
        (
            ".github/scripts/validate_ci_rules.sh",
            {"ci-rules"},
            {"ci-rules"},
        ),
        (
            "scripts/validate_json_yaml.py",
            {"json-yaml", "ci-rules"},
            {"json-yaml", "ci-rules"},
        ),
        (".yarn/plugins/engines-node.cjs", {"ci-rules"}, {"ci-rules"}),
        (".yarnrc.yml", {"json-yaml", "ci-rules"}, {"json-yaml", "ci-rules"}),
        ("scripts/tests/test_yarn_engines_plugin.py", {"ci-rules"}, {"ci-rules"}),
        (
            "docker/development/Dockerfile.dockerignore",
            {"docker-smoke", "java"},
            {"docker-smoke", "java", "python", "static"},
        ),
        (
            "docker/rdf-store/kubernetes/fuseki-deployment.yaml",
            {"json-yaml"},
            {"json-yaml"},
        ),
        (
            "openmetadata-integration-tests/src/test/java/org/openmetadata/it/bootstrap/FusekiTestImage.java",
            {"checkstyle", "java"},
            # {"checkstyle", "java", "java-it", "java-it-redis"},
            {"checkstyle", "java"},
        ),
        (
            "openmetadata-spec/src/main/resources/json/schema/governance/workflows/workflowDefinition.json",
            {"checkstyle", "java-unit", "java", "python", "static", "json-yaml", "ui"},
            {
                "checkstyle",
                "java",
                "java-unit",
                # "java-it",
                # "java-it-redis",
                "python",
                "static",
                "json-yaml",
                "dar",
                "ui",
            },
        ),
        (
            ".github/scripts/configure_docker_storage.sh",
            {"ci-rules"},
            # {"java-it", "java-it-redis", "python", "static", "ci-rules"},
            {"python", "static", "ci-rules"},
        ),
        (
            "docker/docker-compose-quickstart/docker-compose.yml",
            {"json-yaml", "quickstart-compose"},
            {"json-yaml"},
        ),
        (
            "specs/tla/rbac/PolicyPushdownBounds.tla",
            {"checkstyle", "java", "java-unit"},
            {"checkstyle", "java", "java-unit"},
        ),
        (
            ".github/workflows/ci-pr.yml",
            {
                "checkstyle",
                "java",
                "java-unit",
                "docker-smoke",
                "python",
                "static",
                "json-yaml",
                "ci-rules",
                "ui",
                "ui-unit",
            },
            {
                "checkstyle",
                "java",
                "java-unit",
                "docker-smoke",
                # "java-it",
                # "java-it-redis",
                "python",
                "static",
                "json-yaml",
                "ci-rules",
                "ui",
                "ui-unit",
            },
        ),
    ],
)
def test_changed_paths_select_expected_workloads(
    tmp_path, path_filters, path, pr_jobs, queue_jobs
):
    tree = tmp_path / "changed"
    changed_file = tree / path
    changed_file.parent.mkdir(parents=True)
    changed_file.touch()
    # These fixture paths exercise ordinary globs shared by Python and paths-filter.
    matches = [
        name
        for name, patterns in path_filters.items()
        if any(
            path in iglob(pattern, root_dir=tree, recursive=True, include_hidden=True)
            for pattern in patterns
        )
    ]
    pr = tmp_path / "pr"
    queue = tmp_path / "queue"
    pr.mkdir()
    queue.mkdir()
    payload = {"action": "synchronize", "pull_request": {"draft": False}}
    assert selected_workloads(pr, "pr", "pull_request", payload, matches) == pr_jobs
    assert (
        selected_workloads(queue, "merge-queue", "merge_group", {}, matches)
        == queue_jobs
    )


def test_image_build_runs_for_every_pom_of_its_reactor(path_filters):
    # python-backend lists the poms of the backend-only distribution reactor. The
    # PR image build alone resolves them with -Dmaven.test.skip=true, so a reactor
    # pom it does not run for can break that build with every PR check green.
    reactor_poms = [
        pattern
        for pattern in path_filters["python-backend"]
        if pattern.endswith("pom.xml")
    ]
    assert "openmetadata-mcp/pom.xml" in reactor_poms
    missing = [
        pom
        for pom in reactor_poms
        if not any(fnmatch(pom, pattern) for pattern in path_filters["docker-smoke"])
    ]
    assert not missing, missing


def test_ci_rule_checks_run_only_files_whose_changes_select_them(path_filters):
    # A file the CI rule checks run, but that no ci-rules path selects, can break
    # without the checks ever running on the PR that broke it.
    script = (ROOT / ".github/scripts/validate_ci_rules.sh").read_text()
    files = re.findall(r"[\w./-]+\.py", script)
    assert "scripts/tests/test_yarn_engines_plugin.py" in files
    for path in files:
        assert list(ROOT.glob(path)), f"{path} does not exist"
        assert any(fnmatch(path, pattern) for pattern in path_filters["ci-rules"]), path


def test_missing_path_detection_result_fails_planning(tmp_path):
    result, outputs = run_plan(tmp_path, "merge-queue", "merge_group", {}, "")

    assert result.returncode != 0
    assert not outputs.exists()


# Both entrypoints share this job; test_ci_speed_status_gates.py keeps them identical.
def test_validation_actions_run_only_for_their_selected_workload():
    jobs = yaml.safe_load((WORKFLOWS / "ci-pr.yml").read_text())["jobs"]
    assert "validate-json-yaml" not in jobs
    assert "validate-docker-compose" not in jobs
    job = jobs["validate-config"]
    workloads = {
        "validate-json-yaml": "json-yaml",
        "validate-ci-rules": "ci-rules",
        "validate-omd-docker-compose": "quickstart-compose",
    }
    assert job["if"] == (
        "${{ "
        + " || ".join(f"needs.plan.outputs.{w} == 'true'" for w in workloads.values())
        + " }}"
    )
    actions = {step.get("uses", "").rpartition("/")[2]: step for step in job["steps"]}
    assert actions["setup-python"]["with"]["python-version"] == "${{ needs.plan.outputs.python-lowest }}"
    planner_steps = yaml.safe_load((WORKFLOWS / "reusable-ci-plan.yml").read_text())["jobs"]["select"]["steps"]
    versions_step = next(step for step in planner_steps if step.get("id") == "versions")
    assert versions_step["if"] == (
        "${{ steps.workloads.outputs.static == 'true' || steps.workloads.outputs.json-yaml == 'true' "
        "|| steps.workloads.outputs.ci-rules == 'true' }}"
    )
    for action, workload in workloads.items():
        condition = f"needs.plan.outputs.{workload} == 'true'"
        if action == "validate-json-yaml":
            assert actions[action]["if"] == "${{ " + condition + " }}"
        else:
            # Each check fails on its own and does not hide the ones after it.
            assert actions[action]["if"] == "${{ !cancelled() && " + condition + " }}"
    # The compose check deletes runner tools and images, so it runs last.
    assert job["steps"][-1]["uses"].endswith("/validate-omd-docker-compose")
    # Not a component's check and not required, so no status gate waits for it.
    for workflow in ("ci-pr.yml", "ci-merge-queue.yml"):
        for gate in ("py-tests-status", "ui-tests-status", "backend-checks-status"):
            needs = yaml.safe_load((WORKFLOWS / workflow).read_text())["jobs"][gate]["needs"]
            assert "validate-config" not in needs


def test_one_nightly_schedule_runs_java_without_waiting_for_python():
    workflow = yaml.load((WORKFLOWS / "ci-nightly.yml").read_text(), Loader=yaml.BaseLoader)
    assert workflow["on"]["schedule"] == [{"cron": "0 1 * * *"}]

    jobs = workflow["jobs"]
    build = jobs["integration-test-build"]
    assert "needs" not in build
    assert "github.event_name == 'schedule'" in build["if"]
    assert "inputs.workload == 'java'" in build["if"]
    assert jobs["it-mysql-elasticsearch"]["needs"] == "integration-test-build"
    assert jobs["it-mysql-elasticsearch"]["with"]["store_database_version"] == "oldest"

    # Pushes to main no longer run integration tests, so the nightly runs the
    # PostgreSQL profiles exactly as the merge queue does.
    queue = yaml.load((WORKFLOWS / "ci-merge-queue.yml").read_text(), Loader=yaml.BaseLoader)["jobs"]
    for name in ("it-postgres-opensearch", "it-postgres-elasticsearch-redis"):
        assert jobs[name]["needs"] == "integration-test-build"
        assert jobs[name]["uses"] == queue[name]["uses"]
        assert jobs[name]["with"] == queue[name]["with"]
        assert jobs[name]["permissions"] == queue[name]["permissions"]
