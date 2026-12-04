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
"""Guards for the Java unit-test / checkstyle speed-ups and PR cache hygiene.

A cache saved by a pull_request run is scoped to that PR's merge ref. Only that
PR's own re-runs can read it, yet it counts against the repo's 10 GB LRU budget
and evicts the main-scoped Maven, uv and Playwright caches every run restores.
So no job a pull_request can reach may save a cache, directly or through a
local composite action or reusable workflow. Writers stay on push / schedule
(ADR:2026-11-11-pull-request-jobs-restore-caches-but-never-save-them).
"""

from __future__ import annotations

import importlib.util
import json
import os
import re
import shlex
import subprocess
from pathlib import Path

import pytest
import yaml

ROOT = Path(__file__).resolve().parents[3]
WORKFLOWS = ROOT / ".github" / "workflows"

_SPEC = importlib.util.spec_from_file_location(
    "pr_workflow_security", ROOT / ".github/scripts/check_pr_workflow_security.py"
)
_security = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(_security)
excludes_pull_request = _security.excludes_pull_request

# Exact PR-reachable cache writers outside this change's ownership. Each entry
# must still be a real violation (see the staleness test), so the list can only
# shrink, and any other writer in the same workflow still fails the guard.
KNOWN_UNOWNED_WRITERS: set[str] = set()

# Third-party composites that save a cache internally, where the guard cannot
# read their steps. Verified in each action.yml at the pinned version.
THIRD_PARTY_WRITERS = {
    # v1.6.3 action.yml: `save-cache` step runs actions/cache/save on a miss.
    "awalsh128/cache-apt-pkgs-action": "cache-apt-pkgs saves on a cache miss",
}


def load(path: Path) -> dict:
    # BaseLoader keeps every scalar a string and `on:` a plain key, matching
    # check_pr_workflow_security.py.
    return yaml.load(path.read_text(), Loader=yaml.BaseLoader) or {}


def is_false_on_pull_request(value: str | None) -> bool:
    if value is None:
        return False
    return value.strip().casefold() == "false" or excludes_pull_request(value)


def cache_writer(step: dict) -> str | None:
    """Name the way this step can save a cache, or None if it cannot."""
    uses = step.get("uses", "")
    action, _, _ = uses.partition("@")
    inputs = step.get("with", {}) or {}
    if action == "actions/cache":
        return "actions/cache saves in its post step"
    if action == "actions/cache/save":
        return "actions/cache/save"
    if action in THIRD_PARTY_WRITERS:
        return THIRD_PARTY_WRITERS[action]
    if action == "astral-sh/setup-uv":
        if is_false_on_pull_request(inputs.get("enable-cache")):
            return None
        if is_false_on_pull_request(inputs.get("save-cache")):
            return None
        return "setup-uv saves its cache unless save-cache/enable-cache is false"
    if (
        action
        in {
            "actions/setup-java",
            "actions/setup-node",
            "actions/setup-python",
            "actions/setup-go",
        }
        and inputs.get("cache", "").strip()
    ):
        return f"{action} `cache:` saves in its post step"
    cache_to = inputs.get("cache-to", "")
    if (
        action == "docker/build-push-action"
        and "type=gha" in cache_to
        and not excludes_pull_request(cache_to)
    ):
        return "docker/build-push-action cache-to type=gha"
    return None


def off_by_input(condition: str, inputs: dict) -> bool:
    """True when an AND-only condition has an `inputs.X == 'true'` term known false."""
    if "||" in condition:
        return False  # another branch could still make the step run
    for term in condition.replace("${{", "").replace("}}", "").split("&&"):
        name, _, value = term.strip().partition(" == ")
        known = inputs.get(name.removeprefix("inputs."), "${{")
        if (
            name.startswith("inputs.")
            and value.lower() == "'true'"
            and "${{" not in known
        ):
            return known.lower() != "true"  # GitHub compares strings case-insensitively
    return False


def resolve_input(value: str, inputs: dict) -> str:
    """Resolve a bare `${{ inputs.X }}` pass-through from the calling composite."""
    match = re.fullmatch(r"\$\{\{\s*inputs\.([\w-]+)\s*\}\}", value.strip())
    return inputs.get(match.group(1), value) if match else value


def step_writers(
    steps: list, root: Path, trail: str, seen: tuple = (), inputs: dict | None = None
) -> list[str]:
    found = []
    for index, step in enumerate(steps or []):
        condition = str(step.get("if", ""))
        if excludes_pull_request(condition) or off_by_input(condition, inputs or {}):
            continue
        label = f"{trail} > {step.get('name') or step.get('uses') or f'step {index}'}"
        reason = cache_writer(step)
        if reason:
            found.append(f"{label}: {reason}")
        uses = step.get("uses", "")
        if uses.startswith("./") and uses not in seen:
            action_dir = root / uses[2:]
            action_file = next(
                (
                    p
                    for p in (action_dir / "action.yml", action_dir / "action.yaml")
                    if p.is_file()
                ),
                None,
            )
            assert action_file, f"{label}: local action {uses} not found"
            action = load(action_file)
            runs = action.get("runs", {})
            if runs.get("using") == "composite":
                given = {
                    k: resolve_input(str(v), inputs or {})
                    for k, v in (step.get("with") or {}).items()
                }
                child = {
                    name: given.get(name, str((spec or {}).get("default", "")))
                    for name, spec in (action.get("inputs") or {}).items()
                }
                found += step_writers(
                    runs.get("steps"), root, label, (*seen, uses), child
                )
    return found


def workflow_writers(path: Path, root: Path, seen: tuple = ()) -> list[str]:
    relative = str(path.relative_to(root))
    found = []
    for job_id, job in (load(path).get("jobs") or {}).items():
        if excludes_pull_request(job.get("if", "")):
            continue
        trail = f"{relative}: jobs.{job_id}"
        uses = job.get("uses", "")
        if uses.startswith("./") and uses not in seen:
            found += workflow_writers(root / uses[2:], root, (*seen, uses))
        found += step_writers(job.get("steps"), root, trail)
    return found


def pull_request_workflows(root: Path) -> list[Path]:
    paths = []
    for path in sorted((root / ".github/workflows").glob("*.y*ml")):
        events = load(path).get("on", {})
        if events == "pull_request" or (
            isinstance(events, (dict, list)) and "pull_request" in events
        ):
            paths.append(path)
    return paths


def pull_request_cache_writers(root: Path = ROOT) -> dict[str, list[str]]:
    by_workflow = {}
    for path in pull_request_workflows(root):
        writers = workflow_writers(path, root)
        if writers:
            by_workflow[str(path.relative_to(root))] = writers
    return by_workflow


# ---------------------------------------------------------------------------
# The guard's own behaviour, on synthetic repos.
# ---------------------------------------------------------------------------


def write(root: Path, relative: str, document: dict) -> None:
    path = root / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(yaml.safe_dump(document, sort_keys=False))


def pr_workflow(root: Path, steps: list, *, uses: str | None = None):
    job = {"runs-on": "ubuntu-latest"}
    if uses:
        job = {"uses": uses}
    else:
        job["steps"] = steps
    write(
        root,
        ".github/workflows/pr.yml",
        {"on": {"pull_request": {}}, "jobs": {"build": job}},
    )


@pytest.mark.parametrize(
    "step",
    [
        {"uses": "actions/cache@v6", "with": {"path": "x", "key": "k"}},
        {"uses": "actions/cache/save@v6", "with": {"path": "x", "key": "k"}},
        {"uses": "astral-sh/setup-uv@v7"},
        {
            "uses": "astral-sh/setup-uv@v7",
            "with": {"enable-cache": "${{ github.event_name != 'merge_group' }}"},
        },
        {"uses": "actions/setup-node@v5", "with": {"cache": "yarn"}},
        {"uses": "actions/cache/save@v6", "if": "github.event_name != 'merge_group'"},
    ],
)
def test_guard_flags_every_kind_of_pr_reachable_writer(
    tmp_path: Path, step: dict
) -> None:
    pr_workflow(tmp_path, [step])
    assert pull_request_cache_writers(tmp_path)


@pytest.mark.parametrize(
    "step",
    [
        {"uses": "actions/cache/restore@v6", "with": {"path": "x", "key": "k"}},
        {"uses": "actions/cache/save@v6", "if": "github.event_name == 'push'"},
        {
            "uses": "actions/cache@v6",
            "if": "${{ github.event_name != 'pull_request' }}",
        },
        {
            "uses": "astral-sh/setup-uv@v7",
            "with": {"save-cache": "${{ github.event_name != 'pull_request' }}"},
        },
        {"uses": "astral-sh/setup-uv@v7", "with": {"enable-cache": "false"}},
        {"uses": "actions/setup-java@v5", "with": {"java-version": "21"}},
    ],
)
def test_guard_accepts_restore_only_and_event_gated_saves(
    tmp_path: Path, step: dict
) -> None:
    pr_workflow(tmp_path, [step])
    assert pull_request_cache_writers(tmp_path) == {}


def test_guard_resolves_local_composite_actions(tmp_path: Path) -> None:
    write(
        tmp_path,
        ".github/actions/inner/action.yml",
        {"runs": {"using": "composite", "steps": [{"uses": "actions/cache@v5"}]}},
    )
    write(
        tmp_path,
        ".github/actions/outer/action.yml",
        {
            "runs": {
                "using": "composite",
                "steps": [{"uses": "./.github/actions/inner"}],
            }
        },
    )
    pr_workflow(tmp_path, [{"uses": "./.github/actions/outer"}])
    [writer] = pull_request_cache_writers(tmp_path)[".github/workflows/pr.yml"]
    assert "./.github/actions/inner" in writer


@pytest.mark.parametrize(
    "caller_with,writes",
    [({}, False), ({"save-cache": "true"}, True), ({"save-cache": "${{ x }}"}, True)],
)
def test_guard_honours_composite_inputs_that_gate_a_save(
    tmp_path: Path, caller_with: dict, writes: bool
) -> None:
    # The default-branch warmer opts in; PR callers leave the input at "false".
    write(
        tmp_path,
        ".github/actions/models/action.yml",
        {
            "inputs": {"save-cache": {"default": "false"}},
            "runs": {
                "using": "composite",
                "steps": [
                    {
                        "if": "inputs.save-cache == 'true' && steps.r.outputs.cache-hit != 'true'",
                        "uses": "actions/cache/save@v6",
                    }
                ],
            },
        },
    )
    # An outer composite passes its own input through, as the real action does.
    write(
        tmp_path,
        ".github/actions/outer/action.yml",
        {
            "inputs": {"save-cache": {"default": "false"}},
            "runs": {
                "using": "composite",
                "steps": [
                    {
                        "uses": "./.github/actions/models",
                        "with": {"save-cache": "${{ inputs.save-cache }}"},
                    }
                ],
            },
        },
    )
    step = {"uses": "./.github/actions/outer"}
    if caller_with:
        step["with"] = caller_with
    pr_workflow(tmp_path, [step])
    assert bool(pull_request_cache_writers(tmp_path)) == writes


@pytest.mark.parametrize(
    "condition,given",
    [
        (
            "inputs.save-cache == 'true' && x || github.event_name == 'pull_request'",
            "false",
        ),
        ("inputs.save-cache == 'true'", "TRUE"),
        ("inputs.save-cache == 'TRUE'", "true"),
    ],
)
def test_input_gate_cannot_hide_a_save_that_still_runs(
    condition: str, given: str
) -> None:
    # `||` can make the condition true anyway; GitHub compares strings ignoring case.
    assert not off_by_input(condition, {"save-cache": given})


def test_guard_follows_reusable_workflows_and_honours_job_gates(tmp_path: Path) -> None:
    write(
        tmp_path,
        ".github/workflows/reusable.yml",
        {
            "on": {"workflow_call": {}},
            "jobs": {
                "gated": {
                    "if": "github.event_name == 'push'",
                    "steps": [{"uses": "actions/cache@v6"}],
                },
                "open": {"steps": [{"uses": "actions/cache/save@v6"}]},
            },
        },
    )
    pr_workflow(tmp_path, [], uses="./.github/workflows/reusable.yml")
    [writer] = pull_request_cache_writers(tmp_path)[".github/workflows/pr.yml"]
    assert "reusable.yml: jobs.open" in writer


def test_guard_flags_third_party_composite_writers(tmp_path: Path) -> None:
    # v1.6.3 restores with actions/cache/restore and, on a miss, saves with
    # actions/cache/save inside its own composite, which we cannot resolve.
    pr_workflow(tmp_path, [{"uses": "awalsh128/cache-apt-pkgs-action@v1.6.3"}])
    assert pull_request_cache_writers(tmp_path)


def test_allowlist_covers_only_the_exact_existing_writer(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(
        __import__(__name__),
        "KNOWN_UNOWNED_WRITERS",
        {
            ".github/workflows/maven-sonar-build.yml: jobs.maven-sonarcloud-ci"
            " > Save Maven dependencies: actions/cache/save"
        },
    )
    write(
        tmp_path,
        ".github/workflows/maven-sonar-build.yml",
        {
            "on": {"pull_request": {}},
            "jobs": {
                "maven-sonarcloud-ci": {
                    "runs-on": "ubuntu-latest",
                    "steps": [
                        {
                            "name": "Save Maven dependencies",
                            "uses": "actions/cache/save@v6",
                        },
                        {"name": "Another save", "uses": "actions/cache/save@v6"},
                    ],
                }
            },
        },
    )
    [extra] = unexpected_writers(pull_request_cache_writers(tmp_path))
    assert "Another save" in extra


def test_allowlist_does_not_hide_a_second_writer_with_the_same_name(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(
        __import__(__name__),
        "KNOWN_UNOWNED_WRITERS",
        {
            ".github/workflows/maven-sonar-build.yml: jobs.maven-sonarcloud-ci"
            " > Save Maven dependencies: actions/cache/save"
        },
    )
    save = {"name": "Save Maven dependencies", "uses": "actions/cache/save@v6"}
    write(
        tmp_path,
        ".github/workflows/maven-sonar-build.yml",
        {
            "on": {"pull_request": {}},
            "jobs": {
                "maven-sonarcloud-ci": {
                    "runs-on": "ubuntu-latest",
                    "steps": [save, {**save, "with": {"key": "other"}}],
                }
            },
        },
    )
    [extra] = unexpected_writers(pull_request_cache_writers(tmp_path))
    assert "Save Maven dependencies" in extra


# ---------------------------------------------------------------------------
# O-5: the real repository.
# ---------------------------------------------------------------------------


def all_writers(by_workflow: dict[str, list[str]]) -> set[str]:
    return {writer for found in by_workflow.values() for writer in found}


def unexpected_writers(by_workflow: dict[str, list[str]]) -> list[str]:
    # Per workflow, each allowlisted writer excuses one occurrence only, so a
    # second step with the same label is still reported.
    unexpected = []
    for found in by_workflow.values():
        excused = set()
        for writer in found:
            if writer in KNOWN_UNOWNED_WRITERS and writer not in excused:
                excused.add(writer)
            else:
                unexpected.append(writer)
    return sorted(unexpected)


def test_no_job_reachable_from_pull_request_saves_a_cache() -> None:
    unexpected = unexpected_writers(pull_request_cache_writers())
    assert unexpected == [], "\n".join(unexpected)


def test_known_unowned_writers_are_still_real_violations() -> None:
    stale = KNOWN_UNOWNED_WRITERS - all_writers(pull_request_cache_writers())
    assert not stale, f"fixed, delete from KNOWN_UNOWNED_WRITERS: {sorted(stale)}"


def steps_of(workflow: str, job: str) -> list[dict]:
    return load(WORKFLOWS / workflow)["jobs"][job]["steps"]


EXPANDED_ACTIONS = ("./.github/actions/java-", "./.github/actions/build-backend-image")


def java_steps(workflow: str, job: str) -> list[dict]:
    # Each Java stage is a composite; expand them in place to see their commands.
    return [
        stage
        for step in steps_of(workflow, job)
        for stage in (
            load(ROOT / step["uses"][2:] / "action.yml")["runs"]["steps"]
            if step.get("uses", "").startswith(EXPANDED_ACTIONS)
            else [step]
        )
    ]


def index_of(steps: list[dict], predicate) -> int:
    return next(i for i, step in enumerate(steps) if predicate(step))


MAVEN_JOBS = [
    ("ci-pr.yml", "backend-checks-status"),
    ("ci-merge-queue.yml", "backend-checks"),
    ("ci-merge-queue.yml", "k8s_operator-unit-tests"),
    ("reusable-build-backend.yml", "build"),
]


# The Java composites leave Maven and the JDK to their caller, so every job that
# runs one restores Maven before its first build.
@pytest.mark.parametrize(("workflow", "job"), MAVEN_JOBS)
def test_java_jobs_restore_maven_before_build(workflow: str, job: str) -> None:
    steps = java_steps(workflow, job)
    hydrate = index_of(
        steps, lambda s: s.get("uses") == "./.github/actions/hydrate-maven-cache"
    )
    first_mvn = index_of(steps, lambda s: "mvn " in s.get("run", ""))
    assert hydrate < first_mvn
    assert not excludes_pull_request(steps[hydrate].get("if", ""))
    assert not any(
        step.get("uses", "").startswith(("actions/cache@", "actions/cache/save@"))
        for step in steps
    )


def test_pr_smoke_builds_its_own_image_only_when_selected() -> None:
    # No other PR check uses the server image, so the backend job builds it
    # itself instead of waiting for a separate build job and an artifact.
    jobs = load(WORKFLOWS / "ci-pr.yml")["jobs"]
    assert "backend" not in jobs
    steps = steps_of("ci-pr.yml", "backend-checks-status")
    image = index_of(steps, lambda s: s.get("id") == "backend-image")
    smoke = index_of(steps, lambda s: s.get("id") == "docker-smoke")
    assert image < smoke
    assert steps[image]["uses"] == "./.github/actions/build-backend-image"
    assert "needs.plan.outputs.docker-smoke == 'true'" in steps[image]["if"]
    assert "steps.backend-image.outcome == 'success'" in steps[smoke]["if"]
    # The smoke test reads the image this job built, not a downloaded one.
    assert not any("load-backend-image" in s.get("uses", "") for s in java_steps("ci-pr.yml", "backend-checks-status"))


def test_shared_backend_build_saves_the_image_the_loader_reads() -> None:
    builder = load(WORKFLOWS / "reusable-build-backend.yml")["jobs"]["build"]
    [build] = [s for s in builder["steps"] if s.get("uses") == "./.github/actions/build-backend-image"]
    [upload] = [s for s in builder["steps"] if "upload-artifact" in s.get("uses", "")]
    assert build["with"]["archive"] == upload["with"]["path"]


def test_merge_queue_smoke_uses_the_workflow_backend_image() -> None:
    workflow = "ci-merge-queue.yml"
    jobs = load(WORKFLOWS / workflow)["jobs"]
    assert "backend" in jobs["docker-image-smoke-test"]["needs"]
    assert jobs["backend"]["uses"] == "./.github/workflows/reusable-build-backend.yml"
    assert "needs.plan.outputs.docker-smoke == 'true'" in jobs["backend"]["if"]

    loader = ROOT / ".github/actions/load-backend-image/action.yml"
    [download] = [
        step
        for step in load(loader)["runs"]["steps"]
        if "download-artifact" in step.get("uses", "")
    ]
    builder = load(WORKFLOWS / "reusable-build-backend.yml")["jobs"]["build"]
    [upload] = [
        step for step in builder["steps"] if "upload-artifact" in step.get("uses", "")
    ]
    assert download["with"]["name"] == upload["with"]["name"]
    assert any(
        step.get("uses") == "./.github/actions/load-backend-image"
        for step in java_steps(workflow, "docker-image-smoke-test")
    )


def test_unified_backend_workflow_builds_it_runtime_once_and_gates_on_unit_tests() -> None:
    jobs = load(WORKFLOWS / "ci-merge-queue.yml")["jobs"]

    # Integration-test build runs once and shares its artifact across all 3 profiles.
    build_steps = java_steps("ci-merge-queue.yml", "integration-test-build")
    assert any(
        s.get("uses") == "./.github/actions/hydrate-maven-cache" for s in build_steps
    )
    assert not any(
        s.get("uses", "").startswith("actions/cache@")
        and (s.get("with") or {}).get("path") == "~/.m2"
        for s in build_steps
    )

    # Lanes run offline from the bundle the build job verified, so they restore no Maven cache
    # (ADR:2026-12-03-integration-test-lanes-run-offline-from-a-verified-bundle).
    reusable_steps = load(WORKFLOWS / "reusable-java-integration-lanes.yml")["jobs"][
        "integration-test-lanes"
    ]["steps"]
    assert not any(
        s.get("uses") == "./.github/actions/hydrate-maven-cache"
        or s.get("uses", "").startswith(("actions/cache@", "actions/cache/restore@"))
        for s in reusable_steps
    )
    [lane_run] = [s for s in reusable_steps if s.get("id") == "integration-tests"]
    assert "mvn --offline" in lane_run["run"]
    settings_index = next(
        i
        for i, s in enumerate(reusable_steps)
        if s.get("uses") == "./.github/actions/maven-ci-settings"
    )
    assert settings_index < reusable_steps.index(lane_run)
    [restore] = [
        s for s in reusable_steps if s.get("name") == "Restore Integration Test Runtime"
    ]
    assert 'rm -rf "$HOME/.m2/repository"' in restore["run"]
    assert "maven-repository.tar.zst" in restore["run"]

    build_script = "\n".join(s.get("run", "") for s in build_steps)
    assert "maven-repository.tar.zst" in build_script
    assert "--offline" in build_script, "the build job must prove the bundle runs offline"

    rollup_needs = jobs["backend-checks-status"]["needs"]
    assert "integration-test-build" in rollup_needs
    for profile_job in (
        "it-mysql-elasticsearch",
        "it-postgres-opensearch",
        "it-postgres-elasticsearch-redis",
    ):
        assert profile_job in rollup_needs
        job = jobs[profile_job]
        assert job["uses"] == "./.github/workflows/reusable-java-integration-lanes.yml"
        assert "backend-checks" in job["needs"]
        assert "integration-test-build" in job["needs"]
        # `!cancelled()` overrides GitHub's implicit `success()`, so IT-only paths
        # (where unit tests are legitimately skipped) still run Stage 2.
        assert "!cancelled()" in job["if"]
        assert "needs.plan.result == 'success'" in job["if"]
        assert (
            "(needs.backend-checks.result == 'success' || needs.backend-checks.result == 'skipped')"
            in job["if"]
        )
        assert job["with"]["artifact_name"] == "java-it-build-${{ github.run_id }}"


@pytest.mark.parametrize("workflow", ["ci-merge-queue.yml", "ci-nightly.yml"])
def test_it_build_checks_offline_every_profile_the_workflow_runs(workflow: str) -> None:
    """A database profile the build job did not resolve and check offline could miss artifacts."""
    jobs = load(WORKFLOWS / workflow)["jobs"]
    [build] = [
        step
        for step in jobs["integration-test-build"]["steps"]
        if step.get("uses") == "./.github/actions/java-integration-build"
    ]
    checked = json.loads(build["with"]["profiles"])
    run = {
        job["with"]["maven_profile"]
        for job in jobs.values()
        if job.get("uses") == "./.github/workflows/reusable-java-integration-lanes.yml"
    }
    assert len(checked) == len(set(checked))
    assert set(checked) == run


ACTIONS = ROOT / ".github" / "actions"
CI_SETTINGS_ACTION = "./.github/actions/maven-ci-settings"
# Deploys with the server credentials setup-java writes to ~/.m2/settings.xml, which `-s` replaces.
CI_SETTINGS_EXEMPT = {"publish-maven-package.yml"}
# `mvn --version` downloads nothing.
_MVN = re.compile(
    r"(^|[\s;|&(])(mvn(?!\s+(--version|-v)\b)|\./docker/run_local_docker\S*\.sh)\s",
    re.MULTILINE,
)


def _runs_maven(step: dict) -> bool:
    script = "\n".join(
        line
        for line in step.get("run", "").splitlines()
        if not line.lstrip().startswith("#")
    )
    return bool(_MVN.search(script))


def _local_action(step: dict) -> Path | None:
    uses = step.get("uses", "")
    return (
        ACTIONS / uses.removeprefix("./.github/actions/")
        if uses.startswith("./.github/actions/")
        else None
    )


def _action_steps(action: Path) -> list[dict]:
    return load(action / "action.yml")["runs"].get("steps", [])


def _maven_settings_order(steps: list[dict]) -> tuple[int | None, int | None]:
    """Index of the first step that sets the CI Maven settings and of the first that runs Maven."""
    settings = maven = None
    for index, step in enumerate(steps):
        action = _local_action(step)
        sets, runs = step.get("uses") == CI_SETTINGS_ACTION, _runs_maven(step)
        if action is not None and action.name != "maven-ci-settings":
            inner_settings, inner_maven = _maven_settings_order(_action_steps(action))
            sets = inner_settings is not None
            runs = inner_maven is not None and inner_settings is None
        if sets and settings is None:
            settings = index
        if runs and maven is None:
            maven = index
    return settings, maven


def _maven_jobs() -> list[tuple[str, list[dict]]]:
    jobs = [
        (f"{path.name}:{name}", job["steps"])
        for path in sorted(WORKFLOWS.glob("*.yml"))
        if path.name not in CI_SETTINGS_EXEMPT
        for name, job in (load(path).get("jobs") or {}).items()
        if "steps" in job
    ]
    jobs += [
        (f"actions/{path.parent.name}", _action_steps(path.parent))
        for path in sorted(ACTIONS.glob("*/action.yml"))
    ]
    return jobs


def test_every_ci_maven_call_uses_the_ci_settings() -> None:
    """Mirror, retries and checksums for every Maven download, and caches any job can reuse
    (ADR:2026-12-03-integration-test-lanes-run-offline-from-a-verified-bundle)."""
    unprotected = []
    for name, steps in _maven_jobs():
        settings, maven = _maven_settings_order(steps)
        if (
            maven is not None
            and (settings is None or settings > maven)
            and not name.startswith("actions/")
        ):
            unprotected.append(name)
    assert unprotected == []


def test_composite_actions_that_set_the_ci_settings_do_so_before_maven() -> None:
    for name, steps in _maven_jobs():
        settings, maven = _maven_settings_order(steps)
        if name.startswith("actions/") and settings is not None:
            assert maven is None or settings < maven, name


# ---------------------------------------------------------------------------
# O-2: service unit tests run without JaCoCo / apt.
# ---------------------------------------------------------------------------


def mvn_command(steps: list[dict]) -> list[str]:
    [script] = [
        s["run"]
        for s in steps
        if "mvn " in s.get("run", "") and "openmetadata-service" in s["run"]
    ]
    return shlex.split(script.replace("\\\n", " "))


def test_service_unit_tests_use_pom_forks_without_jacoco() -> None:
    steps = java_steps("ci-pr.yml", "backend-checks-status")
    command = mvn_command(steps)
    assert not any(
        arg.startswith(("-DforkCount", "-DunitTests.forkCount")) for arg in command
    )
    assert not any(
        arg.startswith("-P") and "static-code-analysis" in arg for arg in command
    )
    # Same suite as before: the whole service module, tests not skipped.
    assert {"package", "-pl", "openmetadata-service", "-am"} <= set(command)
    assert not any(
        arg.startswith(("-DskipTests", "-Dmaven.test.skip")) for arg in command
    )


def test_service_unit_tests_skip_the_unused_apt_and_antlr_installs() -> None:
    steps = java_steps("ci-pr.yml", "backend-checks-status")
    scripts = " ".join(s.get("run", "") for s in steps)
    assert "apt-get" not in scripts
    assert "install_antlr_cli" not in scripts


# ---------------------------------------------------------------------------
# O-4: one combined Java check with native stage failures and a structured summary.
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("workflow", "job"),
    [("ci-pr.yml", "backend-checks-status"), ("ci-merge-queue.yml", "backend-checks")],
)
def test_java_checkstyle_is_unified_fail_fast_in_backend_job(workflow: str, job: str) -> None:
    # The queue's gate waits for the job; on PRs the gate is the job itself.
    if job != "backend-checks-status":
        assert job in load(WORKFLOWS / workflow)["jobs"]["backend-checks-status"]["needs"]

    steps = steps_of(workflow, job)
    checkstyle = index_of(steps, lambda s: s.get("id") == "checkstyle")
    unit_tests = index_of(steps, lambda s: s.get("id") == "unit-tests")
    report_action = "./.github/actions/java-backend-report"
    summarize = index_of(steps, lambda s: s.get("uses") == report_action)
    assert checkstyle < unit_tests < summarize
    # Each stage is its own composite step, so each fails natively.
    assert steps[checkstyle]["uses"] == "./.github/actions/java-checkstyle"
    assert steps[unit_tests]["uses"] == "./.github/actions/java-service-unit-tests"
    stages = {
        index: load(ROOT / steps[index]["uses"][2:] / "action.yml")["runs"]["steps"]
        for index in (checkstyle, unit_tests)
    }
    assert any("spotless:apply" in s.get("run", "") for s in stages[checkstyle])
    assert "steps.checkstyle.outcome == 'success'" in steps[unit_tests]["if"]
    for index in (checkstyle, unit_tests):
        assert steps[index].get("continue-on-error", "false") == "false"
        for stage in stages[index]:
            assert not stage.get("continue-on-error", False)
    assert "always()" in steps[summarize]["if"]
    assert steps[summarize]["with"] == {
        "checkstyle-outcome": "${{ steps.checkstyle.outcome }}",
        "unit-tests-outcome": "${{ steps.unit-tests.outcome }}",
    }
    report_steps = load(ROOT / report_action[2:] / "action.yml")["runs"]["steps"]
    reports = next(
        s for s in report_steps if s.get("uses", "").startswith("actions/upload-artifact@")
    )
    assert "inputs.unit-tests-outcome == 'failure'" in reports["if"]


def test_ghcr_cache_pulls_authenticate_with_github_token() -> None:
    # Newly published GHCR packages default to private until an admin makes them
    # public, so every GHCR cache pull must authenticate with GITHUB_TOKEN
    # (ADR:2026-11-24-ci-caches-live-in-ghcr-with-actions-cache-fallback).
    hydrate = load(ROOT / ".github/actions/hydrate-maven-cache/action.yml")
    ghcr_step = next(
        s for s in hydrate["runs"]["steps"] if s.get("id") == "ghcr"
    )
    assert "github.token" in ghcr_step["env"]["GHCR_TOKEN"]
    assert "docker login ghcr.io" in ghcr_step["run"]

    pw_steps = load(WORKFLOWS / "reusable-playwright-e2e.yml")["jobs"][
        "prepare-ingestion-image"
    ]["steps"]
    pw_ghcr = next(s for s in pw_steps if s.get("id") == "ghcr-ingestion")
    assert "GITHUB_TOKEN" in pw_ghcr["env"]["GHCR_TOKEN"]
    assert "docker login ghcr.io" in pw_ghcr["run"]

    # Playwright ingestion image publishes to GHCR (never Actions cache) and stays off PR/MQ.
    push_steps = [s for s in pw_steps if "docker push" in s.get("run", "")]
    assert len(push_steps) == 1
    assert "github.event_name != 'merge_group'" in push_steps[0]["if"]
    assert "github.event_name != 'pull_request'" in push_steps[0]["if"]
    assert "prune_ghcr_package.py" in push_steps[0]["run"]
    assert not any(
        s.get("uses", "").startswith("actions/cache/save@") for s in pw_steps
    )

    # The integration-test lanes run offline from the build job's bundle and pull no GHCR cache,
    # so they get no packages permission (least privilege).
    lanes = load(WORKFLOWS / "reusable-java-integration-lanes.yml")
    assert "packages" not in (lanes.get("permissions") or {})
    for wf in ("ci-merge-queue.yml", "ci-nightly.yml"):
        for job in load(WORKFLOWS / wf)["jobs"].values():
            if job.get("uses") == "./.github/workflows/reusable-java-integration-lanes.yml":
                assert "packages" not in (job.get("permissions") or {}), wf

    for wf in (
        "ci-pr.yml",
        "reusable-build-backend.yml",
        "ci-merge-queue.yml",
        "ci-nightly.yml",
        "py-cli-e2e-tests-v2.yml",
    ):
        perms = load(WORKFLOWS / wf).get("permissions") or {}
        assert perms.get("packages") == "read", f"{wf} needs packages: read"

    for wf in (
        "playwright-postgresql-e2e.yml",
        "postgresql-nightly-e2e.yml",
        "mysql-nightly-e2e.yml",
    ):
        perms = load(WORKFLOWS / wf)["jobs"]["playwright"].get("permissions") or {}
        assert perms.get("packages") == "read", f"{wf}:playwright needs packages: read"


# ---------------------------------------------------------------------------
# cache-ui-dist: restore-only on PRs, still signals a hit either way.
# ---------------------------------------------------------------------------


def test_cache_ui_dist_is_restore_only_on_prs_and_signals_hits_from_both_paths() -> (
    None
):
    steps = load(ROOT / ".github/actions/cache-ui-dist/action.yml")["runs"]["steps"]
    on_pr = [
        s for s in steps if s.get("id") and not excludes_pull_request(s.get("if", ""))
    ]
    pr_restores = [s for s in on_pr if s.get("uses", "").startswith("actions/cache")]
    assert [s["uses"].partition("@")[0] for s in pr_restores] == [
        "actions/cache/restore"
    ]
    combined = [
        s for s in steps if s.get("uses", "").partition("@")[0] == "actions/cache"
    ]
    assert len(combined) == 1, "non-PR events must keep the restore+save writer"
    signal = next(s for s in steps if "SKIP_UI_BUILD" in s.get("run", ""))
    assert " ".join(signal["if"].split()) == (
        "steps.cache.outputs.cache-hit == 'true' || "
        "steps.cache-readonly.outputs.cache-hit == 'true'"
    )


def test_pr_backend_steps_after_checkstyle_still_run_when_it_fails() -> None:
    # The operator tests and the smoke test were separate jobs, independent of
    # checkstyle; as steps they keep running after an earlier step fails.
    steps = steps_of("ci-pr.yml", "backend-checks-status")
    order = [s.get("id") for s in steps if s.get("id")]
    assert order == [
        "checkstyle",
        "unit-tests",
        "k8s-operator",
        "backend-image",
        "docker-smoke",
        "tla-check",
    ]
    for step in steps:
        if step.get("id") in {"k8s-operator", "backend-image", "docker-smoke", "tla-check"}:
            assert step["if"].startswith("${{ !cancelled() && "), step["id"]
    # Maven and the JDK are set up once, before the first Java step, whenever
    # any Java step is selected.
    setup = [s for s in steps[: index_of(steps, lambda s: s.get("id") == "checkstyle")] if "if" in s]
    assert [s.get("uses", "").partition("@")[0] for s in setup] == [
        "./.github/actions/hydrate-maven-cache",
        "actions/setup-java",
    ]
    for step in setup:
        assert step["if"] == (
            "${{ needs.plan.result == 'success' && needs.plan.outputs.java == 'true' }}"
        )


def test_merge_queue_runs_tla_check_at_end_of_backend_checks() -> None:
    steps = steps_of("ci-merge-queue.yml", "backend-checks")
    tla_steps = [step for step in steps if step.get("id") == "tla-check"]
    assert len(tla_steps) == 1
    assert tla_steps[0]["uses"] == "./.github/actions/tla-check"
    assert tla_steps[0]["if"].startswith("${{ !cancelled() && ")
    assert steps[-1].get("id") == "tla-check"
