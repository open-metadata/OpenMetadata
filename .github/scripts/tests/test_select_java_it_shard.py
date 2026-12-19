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
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

import pytest
import yaml

REPO_ROOT = Path(__file__).resolve().parents[3]
SCRIPT_PATH = REPO_ROOT / ".github/scripts/select_java_it_shard.py"
WORKFLOWS = REPO_ROOT / ".github/workflows"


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

    explicit_isolated_and_multi = (
        props["integrationTests.globalStateTests"]
        + props["integrationTests.multiNodeTests"]
        + props["integrationTests.retryQueueTests"]
    )
    # Also read <includes> from postgres-os-redis isolated-tests directly from XML.
    xml_isolated_includes: list[str] = []
    found_isolated_execution = False
    for profile in pom_root.findall("m:profiles/m:profile", ns):
        if profile.findtext("m:id", namespaces=ns) == "postgres-os-redis":
            for execution in profile.findall(".//m:execution", ns):
                if execution.findtext("m:id", namespaces=ns) == "isolated-tests":
                    found_isolated_execution = True
                    xml_isolated_includes = [
                        el.text.strip().removeprefix("**/")
                        for el in execution.findall(".//m:includes/m:include", ns)
                        if el.text
                    ]
    assert found_isolated_execution and xml_isolated_includes, (
        "postgres-os-redis/isolated-tests execution or its <includes> not found in pom.xml"
    )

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

        # Suites executed by dedicated profiles (ui-it, scale-it).
        if stem.endswith("UIIT") or rel.startswith(
            (
                "org/openmetadata/it/tests/search/scale/",
                "org/openmetadata/it/tests/security/scale/",
            )
        ):
            explicitly_excluded.add(fqcn)
            continue

        header = code[: class_match.start()]
        if '@Tag("scale")' in header or '@Tag("benchmark")' in header:
            explicitly_excluded.add(fqcn)
            continue

        is_explicit_lane_member = any(
            fnmatch.fnmatch(stem, pat) or fnmatch.fnmatch(f"{stem}.java", pat)
            for pat in [*explicit_isolated_and_multi, *xml_isolated_includes]
        )
        # Direct children of tests/search/*IT.java run in search-it unless explicitly in isolated/global-state.
        if (
            not is_explicit_lane_member
            and rel.startswith("org/openmetadata/it/tests/search/")
            and "/" not in rel.removeprefix("org/openmetadata/it/tests/search/")
            and stem.endswith("IT")
        ):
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
    assert list(shards.keys()) == SELECTOR.expected_shard_lanes()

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
        if shard.pool == "isolated"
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
    assert "RdfDisabledMarkLifecycleIT" not in rdf_names
    assert "RdfResourceIT" in rdf_names
    assert "LodResourceIT" in rdf_names
    assert "AgentSparqlResourceIT" in rdf_names


@pytest.mark.parametrize("workflow_name", ["ci-merge-queue.yml", "ci-nightly.yml"])
def test_ci_workflows_lanes_json_matches_expected_shards(workflow_name: str) -> None:
    workflow = yaml.safe_load((WORKFLOWS / workflow_name).read_text(encoding="utf-8"))
    expected = SELECTOR.expected_shard_lanes()
    it_jobs = [
        (name, job)
        for name, job in workflow["jobs"].items()
        if job.get("uses") == "./.github/workflows/reusable-java-integration-lanes.yml"
    ]
    assert [name for name, _ in it_jobs] == [
        "it-mysql-elasticsearch",
        "it-postgres-opensearch-redis",
    ]
    for name, job in it_jobs:
        configured = json.loads(job["with"]["lanes_json"])
        assert configured == expected, f"{workflow_name}:{name}"


def test_parallel_and_isolated_shards_are_balanced_by_weight() -> None:
    classes = SELECTOR.discover_test_classes()
    shards = SELECTOR.build_all_shards(classes)

    for pool in ("parallel", "isolated", "rdf"):
        pool_shards = [s for s in shards.values() if s.pool == pool]
        weights = [s.estimated_seconds for s in pool_shards]
        # LPT packing keeps the heaviest shard within 15% of the lightest shard.
        assert max(weights) <= min(weights) * 1.15, f"{pool}: {weights}"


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
        "@Isolated\n"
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
    assert by_name["ChildLockedIT"].pool == "isolated"
    assert by_name["ChildLockedIT"].is_isolated is True
    assert by_name["FastConcurrentIT"].pool == "parallel"
    assert by_name["FastConcurrentIT"].is_isolated is False
    assert by_name["SlowConcurrentIT"].weight_seconds == 100.0
    assert by_name["ChildLockedIT"].measured is False

    shards = SELECTOR.build_all_shards(
        classes,
        shard_counts={"parallel": 2, "isolated": 2, "rdf": 2, "multi-node": 1},
    )
    assert [c.simple_name for c in shards["parallel-1"].classes] == ["SlowConcurrentIT"]
    assert [c.simple_name for c in shards["parallel-2"].classes] == ["FastConcurrentIT"]
    assert {shards["isolated-1"].classes[0].simple_name, shards["isolated-2"].classes[0].simple_name} == {
        "GlobalOneIT",
        "ChildLockedIT",
    }
    assert {shards["rdf-1"].classes[0].simple_name, shards["rdf-2"].classes[0].simple_name} == {
        "RdfAlphaIT",
        "RdfBetaIT",
    }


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
    assert by_fqcn["org.openmetadata.it.tests.alpha.DuplicateNameIT"].pool == "isolated"
    assert by_fqcn["org.openmetadata.it.tests.beta.DuplicateNameIT"].pool == "parallel"
    assert "org.openmetadata.it.tests.search.SearchGlobalIT" in by_fqcn
    assert by_fqcn["org.openmetadata.it.tests.search.SearchGlobalIT"].pool == "isolated"
    assert "org.openmetadata.it.tests.search.SearchOnlyIT" not in by_fqcn
