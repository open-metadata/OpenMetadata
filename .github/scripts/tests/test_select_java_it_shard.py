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

"""Guards for measured-time Java integration test sharding."""

from __future__ import annotations

import fnmatch
import importlib.util
import json
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from dataclasses import replace
from pathlib import Path

import pytest
import yaml

REPO_ROOT = Path(__file__).resolve().parents[3]
SCRIPT_PATH = REPO_ROOT / ".github/scripts/select_java_it_shard.py"
WORKFLOWS = REPO_ROOT / ".github/workflows"
TIMINGS_ARTIFACT_SCRIPT = ".github/scripts/java_it_timings_artifact.sh"


def load_selector():
    spec = importlib.util.spec_from_file_location("select_java_it_shard", SCRIPT_PATH)
    assert spec and spec.loader
    module = importlib.util.module_from_spec(spec)
    sys.modules["select_java_it_shard"] = module
    spec.loader.exec_module(module)
    return module


SELECTOR = load_selector()


def _independent_expected_fqcns() -> tuple[set[str], set[str]]:
    """Independently inventory every *IT.java and *Test.java file against pom.xml rules.

    Does not reuse select_java_it_shard's scanner so a regression in discovery cannot
    hide missing test classes behind a self-referential expected set.
    """
    src_root = REPO_ROOT / "openmetadata-integration-tests/src/test/java"
    pom_path = REPO_ROOT / "openmetadata-integration-tests/pom.xml"
    ns = {"m": "http://maven.apache.org/POM/4.0.0"}
    pom_root = ET.parse(pom_path).getroot()

    props: dict[str, list[str]] = {}
    for prop_name in (
        "integrationTests.globalStateTests",
        "integrationTests.multiNodeTests",
        "integrationTests.retryQueueTests",
        "integrationTests.rdfTests",
    ):
        raw = pom_root.findtext(f"m:properties/m:{prop_name}", namespaces=ns) or ""
        props[prop_name] = [p.strip() for p in raw.split(",") if p.strip()]

    # Lane tags are TestLane constants; read their values without the selector's parser.
    tags_text = (src_root / "org/openmetadata/it/util/TestLane.java").read_text(encoding="utf-8")
    tag_values = dict(re.findall(r'String\s+([A-Z_]+)\s*=\s*"([^"]+)"', tags_text))

    expected_runnable: set[str] = set()
    explicitly_excluded: set[str] = set()

    for java_file in sorted(
        [*src_root.rglob("*IT.java"), *src_root.rglob("*Test.java")]
    ):
        rel = java_file.relative_to(src_root).as_posix()
        stem = java_file.stem
        fqcn = rel.removesuffix(".java").replace("/", ".")
        text = java_file.read_text(encoding="utf-8", errors="ignore")

        # Strip comments independently so Javadoc/comments cannot skew declaration or tag matching.
        code = re.sub(
            r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*[\s\S]*?\*/|//[^\n]*',
            lambda m: " " if m.group(0).startswith(("//", "/*")) else m.group(0),
            text,
        )

        # Concrete top-level class check (abstract classes / interfaces / helpers do not execute).
        class_match = re.search(rf"\bclass\s+{re.escape(stem)}\b", code)
        if re.search(rf"\babstract\s+class\s+{re.escape(stem)}\b", code) or not class_match:
            explicitly_excluded.add(fqcn)
            continue

        # The ui-it profile runs these.
        if stem.endswith("UIIT"):
            explicitly_excluded.add(fqcn)
            continue

        header = code[: class_match.start()]
        class_tags = set(re.findall(r'@Tag\(\s*"([^"]+)"\s*\)', header)) | {
            tag_values[name] for name in re.findall(
                r"@(?:org\.junit\.jupiter\.api\.)?Tag\(\s*TestLane\.([A-Z_]+)\s*\)", header
            )
        }
        if class_tags & {"scale", "benchmark", "load"}:
            explicitly_excluded.add(fqcn)
            continue
        # The nightly search-it suite owns search-cluster classes unless they are also serial.
        if "search-cluster" in class_tags and "serial" not in class_tags:
            explicitly_excluded.add(fqcn)
            continue

        expected_runnable.add(fqcn)

    return expected_runnable, explicitly_excluded


def test_repo_partition_covers_every_runnable_class_without_overlap() -> None:
    classes = SELECTOR.discover_test_classes()
    shards = SELECTOR.build_all_shards(classes)
    expected_fqcns, excluded_fqcns = _independent_expected_fqcns()
    sharded_fqcns = {c.fqcn for shard in shards.values() for c in shard.classes}

    assert sharded_fqcns == expected_fqcns, (
        f"missing={sorted(expected_fqcns - sharded_fqcns)}, "
        f"unexpected={sorted(sharded_fqcns - expected_fqcns)}"
    )
    assert sharded_fqcns.isdisjoint(excluded_fqcns)

    # Concurrent shards must never include @Isolated or global-state classes.
    for lane_name, shard in shards.items():
        assert len(shard.classes) > 0, lane_name
        assert len(shard.it_test_arg.encode("utf-8")) < SELECTOR.MAX_IT_TEST_ARG_BYTES
        if shard.pool == "parallel":
            isolated = [c.simple_name for c in shard.classes if c.is_isolated]
            assert isolated == [], f"{lane_name} received isolated classes: {isolated}"
        if shard.pool == "multi-node":
            assert any(c.simple_name == "SessionMultiNodeIT" for c in shard.classes)
            assert any(c.simple_name == "RdfDisabledMarkLifecycleIT" for c in shard.classes)

    # Dedicated-profile suites must stay excluded from the sharded CI lanes.
    all_names = {c.simple_name for c in classes}
    assert not any(name.endswith("UIIT") for name in all_names)
    assert "Scale100kEntitiesIT" not in all_names
    assert "SearchIndexRetryQueueIT" in all_names
    assert "WorkflowDefinitionResourceIT" in all_names
    assert "DataAssetChartScopeIT" in all_names
    assert "TableResourceIT" in all_names
    assert "RdfResourceIT" in all_names

    # Every concrete file matching any explicit pom.xml lane list must be assigned to a shard.
    pom_props = SELECTOR.parse_pom_lane_patterns(SELECTOR.DEFAULT_POM_PATH)
    explicit_patterns = (
        pom_props["integrationTests.globalStateTests"]
        + pom_props["integrationTests.multiNodeTests"]
        + pom_props["integrationTests.retryQueueTests"]
        + pom_props["integrationTests.rdfTests"]
    )
    meta, _ = SELECTOR._parse_class_metadata(SELECTOR.DEFAULT_IT_SOURCE_ROOT)
    for fqcn, entry in meta.items():
        stem = str(entry["simple_name"])
        rel_path = str(entry["rel_path"])
        if entry["has_concrete_class"] and SELECTOR.matches_any_pattern(
            stem, rel_path, explicit_patterns
        ):
            assert stem in all_names, f"Explicit pom lane class dropped: {fqcn}"

    isolated_names = {
        c.simple_name
        for shard in shards.values()
        if shard.pool == "serial"
        for c in shard.classes
    }
    assert "DataAssetChartScopeIT" in isolated_names

    # Rdfs never leak RdfDisabledMarkLifecycleIT (which belongs to multi-node).
    rdf_names = {
        c.simple_name
        for shard in shards.values()
        if shard.pool == "rdf"
        for c in shard.classes
    }
    rdf_serial_names = {
        c.simple_name
        for shard in shards.values()
        if shard.pool == "rdf"
        for c in shard.classes
        if c.is_isolated
    }
    assert "RdfDisabledMarkLifecycleIT" not in rdf_names
    assert "LodResourceIT" in rdf_names - rdf_serial_names
    # The rdf classes that must run alone run one by one in their rdf shard, with RDF on.
    assert {"RdfResourceIT", "AgentSparqlResourceIT"} <= rdf_serial_names
    # A scale measurement runs on demand, never in a merge-queue lane.
    assert "RdfLibraryPackActivationIT" not in rdf_names


def _timing_profiles() -> list[str]:
    raw = json.loads(SELECTOR.DEFAULT_TIMINGS_PATH.read_text(encoding="utf-8"))
    return sorted(raw["profiles"])


def _ci_shard_counts(model) -> dict[str, dict[str, int]]:
    """The split CI runs: both profiles share one run cap, as main computes it."""
    return SELECTOR.run_shard_counts(
        {p: SELECTOR.discover_test_classes(profile=p) for p in _timing_profiles()}, model
    )


def test_checked_in_timings_cover_both_ci_profiles() -> None:
    assert _timing_profiles() == ["mysql-elasticsearch", "postgres-opensearch-redis"]
    for profile in _timing_profiles():
        classes = SELECTOR.discover_test_classes(profile=profile)
        unmeasured = [c.simple_name for c in classes if not c.measured]
        assert len(unmeasured) <= len(classes) * 0.05, unmeasured


@pytest.mark.parametrize("workflow_name", ["ci-merge-queue.yml", "ci-nightly.yml"])
def test_ci_workflows_leave_the_shard_lanes_to_the_plan(workflow_name: str) -> None:
    workflow = yaml.safe_load((WORKFLOWS / workflow_name).read_text(encoding="utf-8"))
    it_jobs = [
        (name, job)
        for name, job in workflow["jobs"].items()
        if job.get("uses") == "./.github/workflows/reusable-java-integration-lanes.yml"
    ]
    assert [name for name, _ in it_jobs] == [
        "it-mysql-elasticsearch",
        "it-postgres-opensearch-redis",
    ]
    profiles = set(_timing_profiles())
    for name, job in it_jobs:
        assert "lanes_json" not in job["with"], f"{workflow_name}:{name}"
        assert job["with"]["profile_label"] in profiles, f"{workflow_name}:{name}"


@pytest.mark.parametrize("workflow_name", ["ci-merge-queue.yml", "ci-nightly.yml"])
def test_every_profile_of_a_run_plans_from_one_pinned_timings_artifact(workflow_name: str) -> None:
    workflow = yaml.safe_load((WORKFLOWS / workflow_name).read_text(encoding="utf-8"))
    build = workflow["jobs"]["integration-test-build"]
    [pin] = [s for s in build["steps"] if s.get("id") == "timings"]
    assert f"{TIMINGS_ARTIFACT_SCRIPT} latest" in pin["run"]
    assert build["permissions"]["actions"] == "read"
    assert build["outputs"]["timings-artifact"] == "${{ steps.timings.outputs.artifact }}"
    for name in ("it-mysql-elasticsearch", "it-postgres-opensearch-redis"):
        job = workflow["jobs"][name]
        assert "integration-test-build" in job["needs"], f"{workflow_name}:{name}"
        assert job["permissions"]["actions"] == "read", f"{workflow_name}:{name}"
        assert job["with"]["timings_artifact"] == (
            "${{ needs.integration-test-build.outputs.timings-artifact }}"
        ), f"{workflow_name}:{name}"


def test_the_nightly_uploads_the_timings_without_writing_to_the_repository() -> None:
    nightly = yaml.safe_load((WORKFLOWS / "ci-nightly.yml").read_text(encoding="utf-8"))
    refresh = nightly["jobs"]["refresh-it-timings"]
    assert refresh["permissions"] == {"contents": "read", "actions": "read"}
    [upload] = [
        s for s in refresh["steps"] if s.get("uses", "").startswith("actions/upload-artifact@")
    ]
    assert upload["with"]["name"] == "java-it-timings"
    [refresh_step] = [s for s in refresh["steps"] if "refresh_java_it_timings.py" in s.get("run", "")]
    # The refresh starts from the newest upload; a failed lookup must fail it, not reseed.
    assert f"{TIMINGS_ARTIFACT_SCRIPT} latest)" in refresh_step["run"]
    assert f"{TIMINGS_ARTIFACT_SCRIPT} latest) ||" not in refresh_step["run"]


def _artifact(artifact_id: int, branch: str, head_repo: int, expired: bool = False) -> dict:
    return {
        "id": artifact_id,
        "expired": expired,
        "workflow_run": {"head_branch": branch, "head_repository_id": head_repo, "repository_id": 1},
    }


@pytest.mark.parametrize(
    ("artifacts", "expected"),
    [
        # Newest first, as the API lists them: a pull request's and a fork main's uploads are skipped.
        ([_artifact(4, "my-pr", 1), _artifact(3, "main", 2), _artifact(2, "main", 1)], "2"),
        ([_artifact(2, "main", 1, expired=True), _artifact(1, "main", 1)], "1"),
        ([_artifact(1, "my-pr", 1)], ""),
        ([], ""),
    ],
)
def test_only_main_s_own_timings_artifact_is_pinned(
    tmp_path: Path, artifacts: list[dict], expected: str
) -> None:
    listing = tmp_path / "artifacts.json"
    listing.write_text(json.dumps({"artifacts": artifacts}), encoding="utf-8")
    fake_gh = tmp_path / "gh"
    # Answers `gh api URL --jq FILTER` from the listing, as gh would with jq.
    fake_gh.write_text(
        '#!/usr/bin/env bash\nwhile [[ "$1" != --jq ]]; do shift; done\njq -r "$2" "$LISTING"\n',
        encoding="utf-8",
    )
    fake_gh.chmod(0o755)
    result = subprocess.run(
        ["bash", str(REPO_ROOT / TIMINGS_ARTIFACT_SCRIPT), "latest"],
        env={"PATH": f"{tmp_path}:/usr/bin:/bin:/usr/local/bin:/opt/homebrew/bin",
             "LISTING": str(listing), "GITHUB_REPOSITORY": "o/r"},
        capture_output=True,
        text=True,
        check=True,
    )
    assert result.stdout.strip() == expected


def test_a_plan_job_fails_rather_than_plan_from_other_timings_than_the_run_pinned() -> None:
    lanes = yaml.safe_load(
        (WORKFLOWS / "reusable-java-integration-lanes.yml").read_text(encoding="utf-8")
    )
    steps = lanes["jobs"]["plan-shards"]["steps"]
    [fetch] = [s for s in steps if "timings_artifact" in str(s.get("env", {}))]
    # A fallback in one profile only would split the run's runners from different data.
    assert not fetch.get("continue-on-error")
    assert f'{TIMINGS_ARTIFACT_SCRIPT} fetch "$TIMINGS_ARTIFACT"' in fetch["run"]
    assert "|| " not in fetch["run"]
    assert lanes["permissions"]["actions"] == "read"


def test_every_shard_runs_the_one_plan_its_profile_made() -> None:
    lanes = yaml.safe_load(
        (WORKFLOWS / "reusable-java-integration-lanes.yml").read_text(encoding="utf-8")
    )
    plan_job = lanes["jobs"]["plan-shards"]
    shard_job = lanes["jobs"]["integration-test-lanes"]
    [plan_step] = [s for s in plan_job["steps"] if s.get("id") == "plan"]
    assert "--plan" in plan_step["run"]
    assert '--profile "$IT_PROFILE_LABEL"' in plan_step["run"]
    assert plan_step["env"]["IT_PROFILE_LABEL"] == "${{ inputs.profile_label }}"
    assert shard_job["needs"] == "plan-shards"
    assert shard_job["strategy"]["matrix"]["lane"] == "${{ fromJSON(needs.plan-shards.outputs.lanes) }}"

    [run_step] = [s for s in shard_job["steps"] if s.get("id") == "integration-tests"]
    # A shard re-planning would pick up timings refreshed since the plan and drop or repeat classes.
    assert "select_java_it_shard.py" not in run_step["run"]
    assert run_step["env"]["IT_SHARD"] == (
        "${{ toJSON(fromJSON(needs.plan-shards.outputs.plan)[matrix.lane]) }}"
    )
    assert "-DintegrationTests.classOrderFile=" in run_step["run"]


def test_parallel_and_serial_shards_are_balanced_by_weight() -> None:
    model = SELECTOR.load_model(SELECTOR.DEFAULT_TIMINGS_PATH)
    counts = _ci_shard_counts(model)
    for profile in _timing_profiles():
        classes = SELECTOR.discover_test_classes(profile=profile)
        shards = SELECTOR.build_all_shards(classes, model, counts[profile])
        # The rdf pool is a few long classes, where whole classes cannot balance closely.
        for pool in ("parallel", "serial"):
            weights = [s.estimated_seconds for s in shards.values() if s.pool == pool]
            # LPT packing keeps the heaviest shard within 15% of the lightest shard.
            assert max(weights) <= min(weights) * 1.15, f"{profile} {pool}: {weights}"


def test_legacy_unsharded_lanes_remain_resolvable() -> None:
    classes = SELECTOR.discover_test_classes()
    for lane in ("parallel", "global-state", "isolated", "retry-queue", "rdf"):
        resolved = SELECTOR.resolve_lane(lane, classes)
        assert resolved["maven_lane"] == lane
        assert resolved["sharded"] is False
        assert resolved["it_test"] == ""


def test_unknown_lane_fails_closed() -> None:
    classes = SELECTOR.discover_test_classes()
    with pytest.raises(ValueError, match="Unknown integration test lane"):
        SELECTOR.resolve_lane("parallel-99", classes)


def test_synthetic_inheritance_comments_and_lpt_balance(tmp_path: Path) -> None:
    src = tmp_path / "src/org/openmetadata/it/tests"
    src.mkdir(parents=True)

    # Abstract parent with @Isolated must propagate isolation to subclass.
    (src / "BaseLockedIT.java").write_text(
        "package org.openmetadata.it.tests;\n"
        "@Isolated\n"
        "abstract class BaseLockedIT {}\n",
        encoding="utf-8",
    )
    (src / "ChildLockedIT.java").write_text(
        "package org.openmetadata.it.tests;\n"
        "class ChildLockedIT extends BaseLockedIT { @Test void t1() {} }\n",
        encoding="utf-8",
    )
    # Comment mentioning @Isolated and Resources.GLOBAL must NOT falsely isolate.
    (src / "FastConcurrentIT.java").write_text(
        "package org.openmetadata.it.tests;\n"
        "/* Does not need @Isolated or Resources.GLOBAL */\n"
        "class FastConcurrentIT { @Test void a() {} }\n",
        encoding="utf-8",
    )
    (src / "SlowConcurrentIT.java").write_text(
        "package org.openmetadata.it.tests;\n"
        "class SlowConcurrentIT { @Test void a() {} }\n",
        encoding="utf-8",
    )
    (src / "GlobalOneIT.java").write_text(
        "package org.openmetadata.it.tests;\n"
        "class GlobalOneIT { @Test void a() {} }\n",
        encoding="utf-8",
    )
    (src / "RdfAlphaIT.java").write_text(
        "package org.openmetadata.it.tests;\n"
        '@Tag("serial")\n'
        "class RdfAlphaIT { @Test void a() {} }\n",
        encoding="utf-8",
    )
    (src / "RdfBetaIT.java").write_text(
        "package org.openmetadata.it.tests;\n"
        "class RdfBetaIT { @Test void a() {} }\n",
        encoding="utf-8",
    )
    (src / "MultiNodeSampleIT.java").write_text(
        "package org.openmetadata.it.tests;\n"
        '@Tag("multi-node")\n'
        "class MultiNodeSampleIT { @Test void a() {} }\n",
        encoding="utf-8",
    )
    (src / "BenchIgnoredIT.java").write_text(
        "package org.openmetadata.it.tests;\n"
        '@Tag("benchmark")\n'
        "class BenchIgnoredIT { @Test void a() {} }\n",
        encoding="utf-8",
    )
    (src / "ScaleIgnoredIT.java").write_text(
        "package org.openmetadata.it.tests;\n"
        '@Tag("scale")\n'
        "class ScaleIgnoredIT { @Test void a() {} }\n",
        encoding="utf-8",
    )

    pom = tmp_path / "pom.xml"
    pom.write_text(
        "<project><properties>\n"
        "<integrationTests.globalStateTests>GlobalOneIT</integrationTests.globalStateTests>\n"
        "<integrationTests.multiNodeTests>MultiNodeSampleIT</integrationTests.multiNodeTests>\n"
        "<integrationTests.retryQueueTests>NoRetryIT</integrationTests.retryQueueTests>\n"
        "<integrationTests.rdfTests>Rdf*IT</integrationTests.rdfTests>\n"
        "</properties></project>\n",
        encoding="utf-8",
    )
    timings = tmp_path / "timings.json"
    timings.write_text(
        json.dumps(
            {
                "classes": {
                    "SlowConcurrentIT": 100.0,
                    "FastConcurrentIT": 10.0,
                    "GlobalOneIT": 40.0,
                }
            }
        ),
        encoding="utf-8",
    )

    classes = SELECTOR.discover_test_classes(tmp_path / "src", pom, timings)
    by_name = {c.simple_name: c for c in classes}

    assert set(by_name) == {
        "ChildLockedIT",
        "FastConcurrentIT",
        "SlowConcurrentIT",
        "GlobalOneIT",
        "RdfAlphaIT",
        "RdfBetaIT",
        "MultiNodeSampleIT",
    }
    assert by_name["ChildLockedIT"].pool == "serial"
    assert by_name["ChildLockedIT"].is_isolated is True
    assert by_name["FastConcurrentIT"].pool == "parallel"
    assert by_name["FastConcurrentIT"].is_isolated is False
    assert by_name["SlowConcurrentIT"].weight_seconds == 100.0
    assert by_name["ChildLockedIT"].measured is False

    shards = SELECTOR.build_all_shards(
        classes,
        shard_counts={"parallel": 2, "serial": 2, "rdf": 1, "multi-node": 1},
    )
    assert [c.simple_name for c in shards["parallel-1"].classes] == ["SlowConcurrentIT"]
    assert [c.simple_name for c in shards["parallel-2"].classes] == ["FastConcurrentIT"]
    assert {shards["serial-1"].classes[0].simple_name, shards["serial-2"].classes[0].simple_name} == {
        "GlobalOneIT",
        "ChildLockedIT",
    }
    # An rdf class that must run alone runs one by one in its rdf shard, never the serial lane.
    assert [c.simple_name for c in shards["rdf-1"].classes] == ["RdfAlphaIT", "RdfBetaIT"]
    assert by_name["RdfAlphaIT"].is_isolated is True
    assert by_name["RdfBetaIT"].is_isolated is False
    assert shards["rdf-1"].maven_lane == "rdf"


def test_same_stem_in_different_packages_string_comments_and_path_patterns(
    tmp_path: Path,
) -> None:
    pkg_a = tmp_path / "src/org/openmetadata/it/tests/alpha"
    pkg_b = tmp_path / "src/org/openmetadata/it/tests/beta"
    search_dir = tmp_path / "src/org/openmetadata/it/tests/search"
    pkg_a.mkdir(parents=True)
    pkg_b.mkdir(parents=True)
    search_dir.mkdir(parents=True)

    # Same simple name in two packages must both survive discovery without overwriting.
    (pkg_a / "DuplicateNameIT.java").write_text(
        "package org.openmetadata.it.tests.alpha;\n"
        '@Isolated("see https://example.com/issue /* not a comment */")\n'
        "class DuplicateNameIT { @Test void a() {} }\n",
        encoding="utf-8",
    )
    (pkg_b / "DuplicateNameIT.java").write_text(
        "package org.openmetadata.it.tests.beta;\n"
        "class DuplicateNameIT { @Test void b() {} }\n",
        encoding="utf-8",
    )
    # A class under tests/search/ explicitly listed in globalStateTests must NOT be dropped.
    (search_dir / "SearchGlobalIT.java").write_text(
        "package org.openmetadata.it.tests.search;\n"
        "class SearchGlobalIT { @Test void s() {} }\n",
        encoding="utf-8",
    )
    (search_dir / "SearchOnlyIT.java").write_text(
        "package org.openmetadata.it.tests.search;\n"
        '@Tag("search-cluster")\n'
        "class SearchOnlyIT { @Test void s() {} }\n",
        encoding="utf-8",
    )
    (pkg_a / "RdfOneIT.java").write_text(
        "package org.openmetadata.it.tests.alpha;\n"
        "class RdfOneIT { @Test void r() {} }\n",
        encoding="utf-8",
    )
    (pkg_a / "MultiOneIT.java").write_text(
        "package org.openmetadata.it.tests.alpha;\n"
        "class MultiOneIT { @Test void m() {} }\n",
        encoding="utf-8",
    )

    pom = tmp_path / "pom.xml"
    pom.write_text(
        "<project><properties>\n"
        "<integrationTests.globalStateTests>**/search/SearchGlobalIT</integrationTests.globalStateTests>\n"
        "<integrationTests.multiNodeTests>MultiOneIT</integrationTests.multiNodeTests>\n"
        "<integrationTests.retryQueueTests>NoRetryIT</integrationTests.retryQueueTests>\n"
        "<integrationTests.rdfTests>Rdf*IT</integrationTests.rdfTests>\n"
        "</properties></project>\n",
        encoding="utf-8",
    )

    classes = SELECTOR.discover_test_classes(tmp_path / "src", pom, tmp_path / "missing.json")
    by_fqcn = {c.fqcn: c for c in classes}
    assert "org.openmetadata.it.tests.alpha.DuplicateNameIT" in by_fqcn
    assert "org.openmetadata.it.tests.beta.DuplicateNameIT" in by_fqcn
    assert by_fqcn["org.openmetadata.it.tests.alpha.DuplicateNameIT"].pool == "serial"
    assert by_fqcn["org.openmetadata.it.tests.beta.DuplicateNameIT"].pool == "parallel"
    assert "org.openmetadata.it.tests.search.SearchGlobalIT" in by_fqcn
    assert by_fqcn["org.openmetadata.it.tests.search.SearchGlobalIT"].pool == "serial"
    assert "org.openmetadata.it.tests.search.SearchOnlyIT" not in by_fqcn


def test_test_tags_constants_pick_the_pool(tmp_path: Path) -> None:
    src = tmp_path / "src"
    util = src / "org/openmetadata/it/util"
    tests = src / "org/openmetadata/it/tests"
    util.mkdir(parents=True)
    tests.mkdir(parents=True)
    (util / "TestLane.java").write_text(
        "package org.openmetadata.it.util;\n"
        "public final class TestLane {\n"
        '  public static final String SERIAL = "serial";\n'
        '  public static final String RDF = "rdf";\n'
        '  public static final String SEARCH_CLUSTER = "search-cluster";\n'
        '  public static final String SCALE = "scale";\n'
        "}\n",
        encoding="utf-8",
    )
    bodies = {
        "SerialIT": "@Tag(TestLane.SERIAL)\n",
        "RdfIT": "@Tag(TestLane.RDF)\n",
        "QualifiedSerialIT": "@org.junit.jupiter.api.Tag(TestLane.SERIAL)\n",
        "SearchClusterIT": "@Tag(TestLane.SEARCH_CLUSTER)\n",
        "SerialSearchClusterIT": "@Tag(TestLane.SEARCH_CLUSTER)\n@Tag(TestLane.SERIAL)\n",
        "ScaleIT": "@Tag(TestLane.SCALE)\n",
        "PlainIT": "",
    }
    for name, tags in bodies.items():
        (tests / f"{name}.java").write_text(
            f"package org.openmetadata.it.tests;\n{tags}class {name} {{ @Test void t() {{}} }}\n",
            encoding="utf-8",
        )
    pom = tmp_path / "pom.xml"
    pom.write_text(
        "<project><properties>\n"
        "<integrationTests.multiNodeTests>NoMultiIT</integrationTests.multiNodeTests>\n"
        "<integrationTests.retryQueueTests>NoRetryIT</integrationTests.retryQueueTests>\n"
        "</properties></project>\n",
        encoding="utf-8",
    )

    classes = SELECTOR.discover_test_classes(src, pom, tmp_path / "missing.json")
    pools = {c.simple_name: c.pool for c in classes}

    assert pools == {
        "SerialIT": "serial",
        "QualifiedSerialIT": "serial",
        "RdfIT": "rdf",
        "SerialSearchClusterIT": "serial",
        "PlainIT": "parallel",
    }


def _cls(name: str, seconds: float, pool: str = "parallel", isolated: bool = False):
    return SELECTOR.TestClassInfo(
        simple_name=name,
        fqcn=f"org.openmetadata.it.tests.{name}",
        rel_path=f"org/openmetadata/it/tests/{name}.java",
        pool=pool,
        is_isolated=isolated,
        weight_seconds=seconds,
        measured=True,
        test_method_count=1,
    )


MODEL = SELECTOR.PlanModel(startup_seconds=100.0, parallel_overlap=4.0, max_run_shards=26)


def _pool_count(shards, pool: str) -> int:
    return sum(1 for shard in shards.values() if shard.pool == pool)


def test_a_shard_is_added_only_while_it_ends_the_run_30_s_sooner() -> None:
    # 20 classes of 100s on 4 shards: 5 each, 500s / 4 overlap + 100s startup = 225s. A fifth
    # shard would take 200s, only 25s sooner, so it is not added.
    small = [_cls(f"Small{i}IT", 100.0) for i in range(20)]
    grown = [*small, *[_cls(f"Grown{i}IT", 100.0) for i in range(20)]]

    small_shards = SELECTOR.build_all_shards(small, MODEL)
    assert _pool_count(small_shards, "parallel") == 4
    assert {s.estimated_seconds for s in small_shards.values()} == {225.0}
    # Twice the classes: 5 shards of 8 at 300s; a sixth would save 25s.
    grown_shards = SELECTOR.build_all_shards(grown, MODEL)
    assert _pool_count(grown_shards, "parallel") == 5


def test_serial_pools_sum_their_classes() -> None:
    serial = [_cls(f"Serial{i}IT", 200.0, pool="serial", isolated=True) for i in range(6)]
    shards = SELECTOR.build_all_shards(serial, replace(MODEL, max_run_shards=3))
    # A serial shard runs its classes one after another: 2 x 200s plus 100s startup.
    assert _pool_count(shards, "serial") == 3
    assert {s.estimated_seconds for s in shards.values()} == {500.0}


def test_long_concurrent_classes_land_on_different_shards() -> None:
    classes = [
        _cls("LongAIT", 450.0),
        _cls("LongBIT", 440.0),
        *[_cls(f"Short{i}IT", 20.0) for i in range(30)],
    ]
    shards = SELECTOR.build_all_shards(classes, MODEL, shard_counts={"parallel": 2})
    homes = {
        shard.lane_name
        for shard in shards.values()
        for cls in shard.classes
        if cls.simple_name.startswith("Long")
    }
    assert homes == {"parallel-1", "parallel-2"}


def test_a_pool_stops_at_its_shard_cap(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setitem(SELECTOR.MAX_SHARDS, "serial", 2)
    # 1900s on 1 shard, 1000s on 2, 700s on 3: only the pool cap stops it at 2.
    serial = [_cls(f"Serial{i}IT", 300.0, pool="serial", isolated=True) for i in range(6)]

    assert _pool_count(SELECTOR.build_all_shards(serial, MODEL), "serial") == 2


def test_an_rdf_shard_runs_its_serial_classes_before_its_parallel_ones() -> None:
    classes = [
        _cls("RdfAloneAIT", 60.0, pool="rdf", isolated=True),
        _cls("RdfAloneBIT", 40.0, pool="rdf", isolated=True),
        *[_cls(f"RdfShared{i}IT", 80.0, pool="rdf") for i in range(5)],
    ]
    shards = SELECTOR.build_all_shards(classes, MODEL, shard_counts={"rdf": 1})
    # 100s startup, then 60s + 40s one by one, then 400s / 4 overlap: one runner, not two.
    assert list(shards) == ["rdf-1"]
    assert shards["rdf-1"].estimated_seconds == 300.0


def test_a_shard_that_alone_gains_nothing_is_added_when_the_next_one_does() -> None:
    # 4 serial classes of 300s: 700s on 2 shards, still 700s on 3, 400s on 4.
    serial = [_cls(f"Serial{i}IT", 300.0, pool="serial", isolated=True) for i in range(4)]

    assert _pool_count(SELECTOR.build_all_shards(serial, MODEL), "serial") == 4


def test_a_list_too_long_for_one_command_line_gets_its_own_shard() -> None:
    # 30 names of 3000 bytes overflow the 64 KiB -Dit.test argument; the time alone fits 1 shard.
    long_names = [_cls(f"{'L' * 3000}{i}IT", 1.0) for i in range(30)]

    assert _pool_count(SELECTOR.build_all_shards(long_names, MODEL), "parallel") == 2


def test_measured_classes_over_the_limit_are_reported_slowest_first() -> None:
    unmeasured = SELECTOR.TestClassInfo(**{**_cls("NewIT", 900.0).__dict__, "measured": False})
    classes = [_cls("FastIT", 300.0), _cls("SlowIT", 301.0), _cls("SlowestIT", 600.0), unmeasured]

    assert SELECTOR.slow_classes(classes) == [
        "org.openmetadata.it.tests.SlowestIT",
        "org.openmetadata.it.tests.SlowIT",
    ]


def test_a_run_over_its_runner_cap_gives_its_runners_to_the_slowest_group() -> None:
    heavy = [_cls(f"Heavy{i}IT", 100.0) for i in range(60)]  # 3 shards
    light = [_cls(f"Light{i}IT", 100.0) for i in range(24)]  # 2 shards; 1 would take 700s

    both = {"heavy": heavy, "light": light}

    # heavy ends the run until it holds 3 shards; light gets a second only when one is left.
    capped = SELECTOR.run_shard_counts(both, replace(MODEL, max_run_shards=4))
    assert capped == {"heavy": {"parallel": 3}, "light": {"parallel": 1}}
    roomy = SELECTOR.run_shard_counts(both, replace(MODEL, max_run_shards=5))
    assert roomy == {"heavy": {"parallel": 3}, "light": {"parallel": 2}}
    with pytest.raises(ValueError, match="below the 2 shards"):
        SELECTOR.run_shard_counts(both, replace(MODEL, max_run_shards=1))


def _repo_plan_runners(capsys: pytest.CaptureFixture[str]) -> int:
    total = 0
    for profile in ("mysql-elasticsearch", "postgres-opensearch-redis"):
        assert SELECTOR.main(["--plan", "--format", "json", "--profile", profile]) == 0
        total += len(json.loads(capsys.readouterr().out)["lanes"])
    return total


@pytest.mark.parametrize("cap", [20, 16, 12])
def test_the_repo_plan_takes_the_runners_its_cap_file_allows(
    cap: int, tmp_path: Path, monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    cap_file = tmp_path / "it-run-cap.json"
    cap_file.write_text(json.dumps({"max_run_shards": cap}), encoding="utf-8")
    monkeypatch.setattr(SELECTOR, "DEFAULT_RUN_CAP_PATH", cap_file)

    assert _repo_plan_runners(capsys) == cap


def test_the_checked_in_run_cap_is_the_only_cap_and_code_owners_guard_it() -> None:
    assert SELECTOR.PlanModel().max_run_shards == SELECTOR.load_run_cap()
    timings = json.loads(SELECTOR.DEFAULT_TIMINGS_PATH.read_text(encoding="utf-8"))
    assert "max_run_shards" not in timings["model"]
    owners = (SELECTOR.REPO_ROOT / ".github/CODEOWNERS").read_text(encoding="utf-8")
    assert "/.github/java-tests/it-run-cap.json @harshach @tutte @open-metadata/mergers" in owners


def test_the_checked_in_model_and_seeds_win_over_the_refreshed_timings(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    seeded = "org.openmetadata.it.tests.PipelineResourceIT"
    measured = "org.openmetadata.it.tests.TableResourceIT"
    refreshed, checked_in = tmp_path / "refreshed.json", tmp_path / "checked-in.json"
    refreshed.write_text(
        json.dumps({"model": {"startup_seconds": 500}, "classes": {measured: 111.0}}), encoding="utf-8"
    )
    checked_in.write_text(
        json.dumps(
            {"model": {"startup_seconds": 70}, "classes": {seeded: 777.0, measured: 999.0}}
        ),
        encoding="utf-8",
    )

    weights = {
        c.fqcn: c.weight_seconds
        for c in SELECTOR.discover_test_classes(timings_path=refreshed, seed_timings_path=checked_in)
    }
    assert weights[seeded] == 777.0  # a seed fills a class the refreshed copy has not measured
    assert weights[measured] == 111.0  # a measured class keeps its refreshed value
    args = ["--plan", "--format", "json", "--timings", str(refreshed), "--seed-timings", str(checked_in)]
    assert SELECTOR.main(args) == 0
    assert json.loads(capsys.readouterr().out)["model"]["startup_seconds"] == 70.0


def test_lane_names_never_collide_with_legacy_unsharded_lanes() -> None:
    classes = [_cls("OnlyIT", 10.0), _cls("MultiIT", 10.0, pool="multi-node")]
    shards = SELECTOR.build_all_shards(classes, MODEL)

    assert list(shards) == ["parallel-1", "multi-node-1"]
    assert SELECTOR.resolve_lane("parallel", classes, MODEL)["sharded"] is False


def test_a_profiles_own_timings_win_over_the_shared_table(tmp_path: Path) -> None:
    timings = tmp_path / "timings.json"
    timings.write_text(
        json.dumps(
            {
                "model": {"startup_seconds": 60, "parallel_overlap": 3},
                "classes": {"SharedIT": 10.0, "org.openmetadata.it.tests.OwnIT": 20.0},
                "profiles": {"mysql-elasticsearch": {"classes": {"org.openmetadata.it.tests.OwnIT": 90.0}}},
            }
        ),
        encoding="utf-8",
    )

    mysql = SELECTOR.load_timings(timings, "mysql-elasticsearch")
    assert mysql == {"SharedIT": 10.0, "org.openmetadata.it.tests.OwnIT": 90.0}
    assert SELECTOR.load_timings(timings, "postgres-opensearch-redis")["org.openmetadata.it.tests.OwnIT"] == 20.0
    assert SELECTOR.load_model(timings) == SELECTOR.PlanModel(60.0, 3.0)
    assert SELECTOR.load_model(tmp_path / "missing.json") == SELECTOR.PlanModel()


def test_plan_writes_every_shard_for_the_matrix_longest_class_first(tmp_path: Path) -> None:
    output = tmp_path / "github_output"
    assert SELECTOR.main(["--plan", "--profile", "mysql-elasticsearch", "--github-output", str(output)]) == 0

    values = dict(line.split("=", 1) for line in output.read_text(encoding="utf-8").splitlines())
    lanes = json.loads(values["lanes"])
    plan = json.loads(values["plan"])
    assert list(plan) == lanes
    weights = {
        c.fqcn: c.weight_seconds
        for c in SELECTOR.discover_test_classes(profile="mysql-elasticsearch")
    }
    for lane in lanes:
        names = plan[lane]["it_test"].split(",")
        assert len(names) == plan[lane]["class_count"]
        seconds = [weights[name] for name in names]
        assert seconds == sorted(seconds, reverse=True), lane


def test_scale_tests_run_in_the_scale_lane_only_and_are_chosen_by_tag() -> None:
    ns = {"m": "http://maven.apache.org/POM/4.0.0"}
    pom_path = REPO_ROOT / "openmetadata-integration-tests/pom.xml"
    pom = ET.parse(pom_path).getroot()
    selecting = [
        profile.findtext("m:id", namespaces=ns)
        for profile in pom.findall("m:profiles/m:profile", ns)
        if "scale" in [groups.text for groups in profile.iterfind(".//m:groups", ns)]
    ]
    assert selecting == ["scale-it"]
    assert "/scale/" not in pom_path.read_text(encoding="utf-8")  # a folder never decides the lane
    for key in ("isolatedGroups", "parallelExcludedGroups"):
        filters = [e.text for e in pom.iterfind(f".//m:integrationTests.{key}", ns) if e.text]
        assert len(filters) == 2, key  # the default and the rdf lane's
        assert all("scale" in value for value in filters), filters

    java = REPO_ROOT / "openmetadata-integration-tests/src/test/java"
    named_scale = [
        path for path in java.rglob("*IT.java") if path.stem.endswith("ScaleIT") or path.parent.name == "scale"
    ]
    assert named_scale
    untagged = [
        path.stem
        for path in named_scale
        if not re.search(r'^@Tag\((TestLane\.SCALE|"scale")\)', path.read_text(encoding="utf-8"), re.M)
    ]
    assert untagged == [], "tag these @Tag(TestLane.SCALE), or they run in the merge queue"
