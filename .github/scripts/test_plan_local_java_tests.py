from __future__ import annotations

import copy
import fnmatch
import importlib.util
import json
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from types import SimpleNamespace

import pytest

SCRIPT_PATH = Path(__file__).with_name("plan_local_java_tests.py")
SPEC = importlib.util.spec_from_file_location("plan_local_java_tests", SCRIPT_PATH)
assert SPEC is not None and SPEC.loader is not None
PLANNER = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = PLANNER
SPEC.loader.exec_module(PLANNER)

REPO_ROOT = Path(__file__).resolve().parents[2]
IMPACT_MAP = json.loads((REPO_ROOT / PLANNER.IMPACT_MAP).read_text(encoding="utf-8"))
REPO = PLANNER.Repo(REPO_ROOT, IMPACT_MAP)
SERVICE = "openmetadata-service/src/main/java/org/openmetadata/service"
IT_ROOT = "openmetadata-integration-tests/src/test/java/org/openmetadata/it"
IT_TESTS = f"{IT_ROOT}/tests"
TABLE_REPOSITORY = f"{SERVICE}/jdbi3/TableRepository.java"
RESILIENCE_IT = "org/openmetadata/it/tests/TestCaseDeleteResilienceIT.java"


def plan_for(*changed: str, methods: dict[str, set[str]] | None = None):
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    return planner, planner.plan(list(changed), changed_methods=methods)


def its(plan) -> dict[str, list[str]]:
    return {
        REPO.it_classes[path]: sel.run_engines
        for path, sel in plan.integration_tests.items()
    }


def it_commands(plan) -> list[list[str]]:
    return [command.argv for command in plan.commands if command.kind == "integration"]


def lane_its() -> set[str]:
    return {
        REPO.it_classes[relative]
        for relative in PLANNER.Planner(REPO, IMPACT_MAP)._lane_its()
    }


def test_impact_map_owns_every_test_and_production_file() -> None:
    assert PLANNER.audit_impact_map(REPO, IMPACT_MAP) == []


def test_the_committed_map_owns_every_committed_test_and_production_file() -> None:
    head_map = json.loads(
        subprocess.run(
            ["git", "show", f"HEAD:{PLANNER.IMPACT_MAP}"],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=True,
        ).stdout
    )
    committed = PLANNER.Repo(REPO_ROOT, head_map, ref="HEAD")

    assert committed.it_classes and committed.it_sources
    assert PLANNER.audit_impact_map(committed, head_map) == []


def test_a_push_is_checked_at_the_commit_it_sends_not_the_working_tree(
    tmp_path: Path,
) -> None:
    def git(*args: str) -> str:
        isolated = ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false"]
        author = ["-c", "user.name=t", "-c", "user.email=t@t"]
        return subprocess.run(
            ["git", *isolated, *author, *args],
            cwd=tmp_path,
            check=True,
            capture_output=True,
            text=True,
        ).stdout.strip()

    git("init", "-q")
    (tmp_path / "map.json").write_text('{"v": 1}')
    git("add", ".")
    git("commit", "-qm", "base")
    base = git("rev-parse", "HEAD")
    (tmp_path / "svc").mkdir()
    (tmp_path / "svc/New.java").write_text("class New {}")
    git("add", ".")
    git("commit", "-qm", "adds code")
    # Neither of these is pushed: an unstaged map fix and an untracked scratch file.
    (tmp_path / "map.json").write_text('{"v": 2}')
    (tmp_path / "scratch").mkdir()
    (tmp_path / "scratch/Scratch.java").write_text("class Scratch {}")

    assert PLANNER.branch_changes(tmp_path, base, "HEAD") == (["svc/New.java"], [])
    assert PLANNER.read_blobs(tmp_path, "HEAD", ["map.json", "gone.txt"]) == {
        "map.json": '{"v": 1}'
    }
    assert PLANNER.committed_files(tmp_path, "HEAD") == ["map.json", "svc/New.java"]
    changed, _ = PLANNER.branch_changes(tmp_path, base, None)
    assert {"map.json", "scratch/Scratch.java", "svc/New.java"} <= set(changed)


def test_the_pre_pr_hook_checks_the_ref_the_command_sends(tmp_path: Path) -> None:
    def git(*args: str) -> None:
        isolated = ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false"]
        author = ["-c", "user.name=t", "-c", "user.email=t@t"]
        subprocess.run(
            ["git", *isolated, *author, *args],
            cwd=tmp_path,
            check=True,
            capture_output=True,
        )

    # A planner that fails the check it is asked for, so the hook prints which one.
    planner = tmp_path / ".github/scripts/plan_local_java_tests.py"
    planner.parent.mkdir(parents=True)
    planner.write_text('import sys  # "--head"\nprint(*sys.argv[1:])\nsys.exit(1)\n')
    git("init", "-q", "-b", "work")
    git("add", ".")
    git("commit", "-qm", "base")
    git("branch", "feature")
    git("update-ref", "refs/remotes/origin/main", "HEAD")
    git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/main")
    env = {**os.environ, "CLAUDE_PROJECT_DIR": str(tmp_path)}
    env.pop("CLAUDE_TOOL_INPUT", None)

    def checked(command: str) -> str:
        hook = subprocess.run(
            ["bash", str(SCRIPT_PATH.with_name("java_impact_map_hook.sh")), "pre-pr"],
            input=json.dumps({"tool_input": {"command": command}}),
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )
        assert hook.returncode == 2, command
        return hook.stderr.strip()

    sends = {
        "git push -o ci.skip origin feature": "feature",
        "git push --push-option ci.skip origin +feature:other": "feature",
        "git push origin feature -o ci.skip": "feature",
        # A bundled option's value is taken for the remote, and the remote's name for the
        # source; a remote's name is never checked.
        "git push -fo ci.skip origin feature": "HEAD",
        "git push": "HEAD",
        "gh pr create --head someone:feature --title t": "feature",
    }
    for command, ref in sends.items():
        expected = f"--check-branch --base origin/main --head {ref}"
        assert checked(command) == expected, command


def unowning(*paths: str) -> dict:
    """The impact map with every area source that owns one of `paths` removed."""
    impact_map = copy.deepcopy(IMPACT_MAP)
    for area in impact_map["areas"]:
        area["sources"] = [
            source
            for source in area["sources"]
            if not any(fnmatch.fnmatchcase(path, source) for path in paths)
        ]
    return impact_map


def test_the_branch_check_blames_the_branch_only_for_what_it_touched() -> None:
    touched = f"{SERVICE}/apps/bundles/insights/DataInsightsApp.java"
    untouched = f"{SERVICE}/util/AsciiTable.java"
    impact_map = unowning(touched, untouched)

    problems = PLANNER.branch_map_problems(REPO, impact_map, impact_map, [touched], [])

    assert len(problems) == 1
    assert f'add "{SERVICE}/apps/bundles/insights/**"' in problems[0]
    assert "the code it imports belongs to" in problems[0]
    assert PLANNER.branch_map_problems(REPO, impact_map, impact_map, [], []) == []


def test_the_branch_check_flags_patterns_the_branch_empties_or_adds_dead() -> None:
    impact_map = copy.deepcopy(IMPACT_MAP)
    area = impact_map["areas"][0]
    area["tests"].append("org/openmetadata/it/tests/gone/**")
    deleted = [f"{IT_TESTS}/gone/GoneIT.java"]

    emptied = PLANNER.branch_map_problems(REPO, impact_map, impact_map, [], deleted)
    already_dead = PLANNER.branch_map_problems(REPO, impact_map, impact_map, [], [])
    added = PLANNER.branch_map_problems(REPO, impact_map, IMPACT_MAP, [], [])

    assert len(emptied) == 1 and "this branch deleted what it matched" in emptied[0]
    assert already_dead == []
    assert len(added) == 1 and "this branch added it" in added[0]


def test_a_map_edit_that_breaks_a_rule_is_the_branch_problem() -> None:
    impact_map = copy.deepcopy(IMPACT_MAP)
    area = impact_map["areas"][0]
    area["tests"].append("TableResourceIT")
    changed = [PLANNER.IMPACT_MAP]
    single = "'TableResourceIT' names a single test; match tests by pattern"

    assert PLANNER.branch_map_problems(REPO, impact_map, IMPACT_MAP, changed, []) == [
        f"area '{area['name']}': {single}"
    ]
    assert PLANNER.branch_map_problems(REPO, impact_map, impact_map, changed, []) == []


def test_an_it_package_outside_its_area_context_breaks_a_map_rule() -> None:
    impact_map = copy.deepcopy(IMPACT_MAP)
    areas = {area["name"]: area for area in impact_map["areas"]}
    areas["databases"]["itPackage"] = ["catalog.databases", "governance.tags"]
    areas["lineage"]["itPackage"] = "lineagex"
    areas["search"]["itPackage"] = "search.Index"
    areas["it-harness"]["itPackage"] = "harness"

    problems = PLANNER.map_rule_problems(REPO, impact_map)

    assert [problem for problem in problems if "itPackage" in problem] == [
        "area 'databases': itPackage 'governance.tags' is not a Java package"
        " inside its context 'catalog'",
        "area 'search': itPackage 'search.Index' is not a Java package"
        " inside its context 'search'",
        "area 'lineage': itPackage 'lineagex' is not a Java package"
        " inside its context 'lineage'",
        "area 'it-harness': itPackage 'harness' needs a context",
    ]
    committed = PLANNER.map_rule_problems(REPO, IMPACT_MAP)
    assert [problem for problem in committed if "itPackage" in problem] == []


def test_a_written_file_no_area_owns_is_reported_with_where_it_belongs() -> None:
    stems = {PLANNER.convention_stem(path) for path in REPO.files} - {None}
    relative, name = next(
        (relative, name)
        for relative, name in sorted(REPO.it_classes.items())
        if relative not in REPO.never_run
        and relative not in REPO.conditional
        and not any(PLANNER.stem_matches(stem, name) for stem in stems)
    )
    it = f"{REPO.it_root}/{relative}"
    production = f"{SERVICE}/apps/bundles/insights/DataInsightsApp.java"
    impact_map = unowning(production)
    for area in impact_map["areas"]:
        area["tests"] = [
            pattern
            for pattern in area["tests"]
            if not PLANNER.Planner._it_pattern_matches(relative, name, pattern)
        ]

    problems = PLANNER.owner_problems(REPO, impact_map, [production, it])

    assert len(problems) == 2
    assert problems[0].startswith("no area owns 1 file in ")
    assert problems[1].startswith(f"{name} ({it}): no area owns it")
    assert PLANNER.owner_problems(REPO, IMPACT_MAP, [production, it]) == []


def test_audit_reports_single_tests_unowned_code_and_dead_patterns() -> None:
    broken = json.loads(json.dumps(IMPACT_MAP))
    databases = next(area for area in broken["areas"] if area["name"] == "databases")
    databases["tests"] = ["StoredProcedureResourceIT", "NoSuch*IT"]
    databases["sources"].append(f"{SERVICE}/nowhere/**")
    databases["engines"] = ["oracle-solr"]
    broken["areas"] = [area for area in broken["areas"] if area["name"] != "search"]

    problems = PLANNER.audit_impact_map(REPO, broken)

    assert (
        "area 'databases': 'StoredProcedureResourceIT' names a single test; match tests by pattern"
        in problems
    )
    assert (
        "area 'databases': test pattern 'NoSuch*IT' matches no test class" in problems
    )
    assert (
        f"area 'databases': source '{SERVICE}/nowhere/**' matches no file" in problems
    )
    assert any("'oracle-solr'" in problem for problem in problems)
    assert any(problem.startswith("AccentInsensitiveSearchIT ") for problem in problems)
    assert any(
        problem.startswith("no area owns") and f"{SERVICE}/search/ " in problem
        for problem in problems
    )


def test_lane_membership_is_read_from_the_it_pom() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    by_name = {name: relative for relative, name in REPO.it_classes.items()}

    assert planner.lane_for(by_name["SystemResourceIT"]) == "global-state"
    assert planner.lane_for(by_name["SessionMultiNodeIT"]) == "multi-node"
    assert planner.lane_for(by_name["SearchIndexRetryQueueIT"]) == "retry-queue"
    assert planner.lane_for(by_name["TestCaseBulkAddAllIT"]) == "global-state"
    assert planner.lane_for(by_name["RdfResourceIT"]) == "rdf"
    assert planner.lane_for(by_name["LodResourceIT"]) == "rdf"
    assert planner.lane_for(by_name["ReindexStatsIT"]) == "search-it"
    assert planner.lane_for(by_name["TableResourceIT"]) == "parallel"
    # A scale class under tests/search carries no search-cluster tag, so search-it leaves it out.
    assert by_name["ReindexBenchmarkIT"] not in REPO.suites["search-it"]


def test_a_suite_selects_its_classes_by_path_or_by_tag() -> None:
    # openmetadata-collate runs this script with path-based suites; here search-it selects by its
    # search-cluster tag, and every class it tags is one the old folder glob matched. A class in
    # the folder that does not need the whole cluster carries no tag and runs in a merge-queue lane.
    by_path = copy.deepcopy(IMPACT_MAP)
    suite = by_path["maven"]["suites"]["search-it"]
    del suite["sourceTags"]
    suite["tests"] = ["org/openmetadata/it/tests/search/*IT.java"]
    folder = PLANNER.Repo(REPO_ROOT, by_path).suites["search-it"]

    assert REPO.suites["search-it"]
    tagged = REPO.suites["search-it"]
    assert tagged <= {path for path in folder if "/scale/" not in path}


def test_serial_tests_run_only_in_the_isolated_fork_of_every_engine() -> None:
    # Lanes select classes by tag: every isolated fork runs only `serial` classes that are not
    # `rdf` ones (the rdf lane's fork runs those first, with RDF on; the multi-node and retry-queue
    # lanes clear that filter and name their classes), and every concurrent fork leaves them out.
    root = ET.fromstring(REPO.pom)
    ns = {"m": "http://maven.apache.org/POM/4.0.0"}
    properties = root.find("m:properties", ns)

    def resolved(text: str) -> set[str]:
        name = re.fullmatch(r"\$\{(.+)\}", text.strip())
        value = properties.findtext(f"m:{name.group(1)}", namespaces=ns) if name else text
        return {tag.strip() for tag in re.split(r"[,|]", value or "") if tag.strip()}

    assert REPO.lanes["global-state"]
    assert "TestCaseBulkAddAllIT" in REPO.lanes["global-state"]
    assert "TagRecognizerFeedbackIT" in REPO.lanes["global-state"]  # fully qualified @Tag
    assert "KpiResourceIT" not in REPO.lanes["global-state"]
    checked = []
    for profile in root.findall("m:profiles/m:profile", ns):
        executions = {
            execution.findtext("m:id", namespaces=ns): execution
            for execution in profile.findall(".//m:execution", ns)
        }
        if not {"isolated-tests", "parallel-tests"} <= executions.keys():
            continue
        checked.append(profile.findtext("m:id", namespaces=ns))
        isolated = executions["isolated-tests"].find("m:configuration", ns)
        parallel = executions["parallel-tests"].find("m:configuration", ns)
        assert isolated.find("m:includes", ns) is None, checked[-1]
        assert resolved(isolated.findtext("m:groups", namespaces=ns)) == {"serial & !rdf"}, checked[-1]
        assert {"serial", "search-cluster"} <= resolved(
            parallel.findtext("m:excludedGroups", namespaces=ns)
        )
    assert len(checked) == 8


def _lanes_running_serial_concurrently(pom: str) -> list[str]:
    # A lane profile may override the concurrent run's exclusions (the rdf lane does); the
    # default holds wherever it does not.
    root = ET.fromstring(pom)
    ns = {"m": "http://maven.apache.org/POM/4.0.0"}
    key = "m:integrationTests.parallelExcludedGroups"
    default = root.find("m:properties", ns).findtext(key, namespaces=ns)
    offenders = []
    for profile in root.findall("m:profiles/m:profile", ns):
        lane = profile.findtext("m:id", namespaces=ns)
        if not lane.startswith("integration-lane-"):
            continue
        override = profile.find("m:properties", ns).findtext(key, namespaces=ns)
        value = override if override is not None else default
        excluded = {tag.strip() for tag in value.split(",")}
        if "serial" not in excluded:
            offenders.append(lane)
    return offenders


def test_every_lane_keeps_serial_tests_out_of_its_concurrent_run() -> None:
    assert _lanes_running_serial_concurrently(REPO.pom) == []
    rdf_override = "<integrationTests.parallelExcludedGroups>serial,multi-node,search-cluster"
    assert REPO.pom.count(rdf_override) == 1
    dropped = REPO.pom.replace(rdf_override, rdf_override.replace("serial,", ""))
    assert _lanes_running_serial_concurrently(dropped) == ["integration-lane-rdf"]


def test_classes_no_lane_runs_are_read_from_the_code_and_the_pom() -> None:
    by_name = {name: relative for relative, name in REPO.it_classes.items()}

    assert by_name["BaseEntityIT"] in REPO.never_run  # abstract
    assert (
        by_name["ChangeEventParserResourceIT"] in REPO.never_run
    )  # class-level @Disabled
    assert (
        by_name["StaticDatasetSeedIT"] in REPO.never_run
    )  # the search-it profile excludes it
    assert REPO.conditional[by_name["RdfCatalogScaleIT"]] == "rdfCatalogScale"
    assert by_name["TableResourceIT"] not in REPO.never_run


@pytest.mark.parametrize("ref", [None, "HEAD"])
def test_discovery_skips_placeholders_and_keeps_inherited_test_classes(
    tmp_path: Path, ref: str | None
) -> None:
    def git(*args: str) -> None:
        subprocess.run(
            [
                "git",
                "-c",
                "core.hooksPath=/dev/null",
                "-c",
                "commit.gpgsign=false",
                "-c",
                "user.name=t",
                "-c",
                "user.email=t@t",
                *args,
            ],
            cwd=tmp_path,
            check=True,
            capture_output=True,
        )

    sources = {
        "Empty": "",
        "PackageOnly": "package example;\n",
        "TodoOnly": "package example;\n// TODO: Implement {name} extending BaseTest.\n",
        "LineComment": "package example;\n// class {name} extends BaseTest {{}}\n",
        "BlockComment": "package example;\n/* class {name} extends BaseTest {{}} */\n",
        "Inherited": "package example;\nclass {name} extends BaseTest {{}}\n",
    }
    for prefix, suffix in (
        ("it/src/test/java/example", "IT"),
        ("service/src/test/java/example", "Test"),
    ):
        directory = tmp_path / prefix
        directory.mkdir(parents=True)
        for stem, source in sources.items():
            name = stem + suffix
            (directory / f"{name}.java").write_text(
                source.format(name=name), encoding="utf-8"
            )
    (tmp_path / "it/pom.xml").write_text("<project/>", encoding="utf-8")
    git("init", "-q")
    git("add", ".")
    git("commit", "-qm", "test sources")

    repo = PLANNER.Repo(
        tmp_path,
        {
            "maven": {
                "integrationTestModule": "it",
                "integrationTestSourceRoot": "it/src/test/java",
                "unitTestModules": ["service"],
                "lanes": {},
            }
        },
        ref=ref,
    )

    assert repo.it_classes == {"example/InheritedIT.java": "InheritedIT"}
    assert repo.unit_test_classes == {
        "service": {"InheritedTest": "service/src/test/java/example/InheritedTest.java"}
    }


def test_ai_context_plan_selects_the_mcp_and_llm_service_its() -> None:
    _, plan = plan_for(f"{SERVICE}/aicontext/AIContextMarkdown.java")

    selected = its(plan)
    assert "McpServerResourceIT" in selected
    assert "LLMServiceResourceIT" in selected


def test_an_abstract_unit_test_runs_through_the_classes_that_extend_it() -> None:
    # Surefire runs SessionStoreContractTest's tests only inside RedisSessionStoreTest and writes
    # no report under its name, so selecting it by name failed a step whose tests all passed.
    session = f"{SERVICE}/security/session/UserSession.java"
    contract = "openmetadata-service/src/test/java/org/openmetadata/service/security/session/SessionStoreContractTest.java"

    _, uses_it = plan_for(session)
    _, changes_it = plan_for(contract)

    for plan in (uses_it, changes_it):
        units = plan.unit_tests["openmetadata-service"]
        assert "SessionStoreContractTest" not in units
        assert "RedisSessionStoreTest" in units
    assert "SessionServiceTest" in uses_it.unit_tests["openmetadata-service"]
    assert changes_it.unit_tests["openmetadata-service"]["RedisSessionStoreTest"] == {
        "extends SessionStoreContractTest, which changed"
    }


def test_a_change_runs_the_tests_that_name_it_and_its_callers_tests() -> None:
    # The review case: TestCaseDeleteResilienceIT guards TableRepository's delete cleanup
    # from outside the databases area, and the old map missed it.
    _, plan = plan_for(TABLE_REPOSITORY)

    reasons = plan.integration_tests[RESILIENCE_IT].reasons
    assert "uses TableRepository" in reasons
    assert "called from entity TestCase" in reasons
    assert (
        "area databases"
        in plan.integration_tests[
            "org/openmetadata/it/tests/TableResourceIT.java"
        ].reasons
    )
    assert "EntityRepositoryRestoreTest" in plan.unit_tests["openmetadata-service"]
    assert plan.unmapped_files == [] and not plan.full_suite


def test_changed_methods_narrow_the_callers_and_name_regression_tests() -> None:
    _, whole = plan_for(TABLE_REPOSITORY)
    _, cleanup = plan_for(
        TABLE_REPOSITORY, methods={TABLE_REPOSITORY: {"entitySpecificCleanup"}}
    )

    assert (
        "uses entitySpecificCleanup" in cleanup.integration_tests[RESILIENCE_IT].reasons
    )
    assert len(cleanup.integration_tests) < len(whole.integration_tests)


def test_a_method_counts_only_where_its_class_is_named_too() -> None:
    # BaseEntityIT's own createEntity helpers are not EntityRepository's createEntity.
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    anchored = PLANNER.Plan(changed_files=[])
    unanchored = PLANNER.Plan(changed_files=[])

    planner._add_referencing_its(
        anchored,
        TABLE_REPOSITORY,
        "entitySpecificCleanup",
        set(),
        True,
        "TableRepository",
    )
    planner._add_referencing_its(
        unanchored,
        TABLE_REPOSITORY,
        "entitySpecificCleanup",
        set(),
        True,
        "NoSuchClass",
    )

    assert RESILIENCE_IT in anchored.integration_tests
    assert unanchored.integration_tests == {}


def test_methods_using_finds_the_methods_whose_bodies_name_a_symbol() -> None:
    source = """
    class Helper {
      // JobDAO in a comment is not a use
      public static void waitForJobs(String name) {
        JobDAO dao = lookup("JobDAO in a string");
        if (dao != null) { dao.poll(); }
      }

      private int unrelated() { return 1; }

      void other() {
        unrelated();
      }
    }
    """

    assert PLANNER.methods_using(source, "JobDAO") == {"waitForJobs"}
    assert PLANNER.methods_using(source, "unrelated") == {"other"}


def test_a_helper_most_its_use_is_followed_only_through_its_methods() -> None:
    # TestSuiteBootstrap names K8sPipelineClient; following the bootstrap by its class
    # name selected all 201 ITs that use it.
    _, plan = plan_for(f"{SERVICE}/clients/pipeline/k8s/K8sPipelineClient.java")

    assert not plan.full_suite
    assert len(plan.integration_tests) < 60


def test_a_change_to_a_helper_most_its_use_selects_by_its_changed_methods() -> None:
    sdk_clients = f"{IT_ROOT}/util/SdkClients.java"

    _, unknown = plan_for(sdk_clients)
    _, narrow = plan_for(sdk_clients, methods={sdk_clients: {"dataStewardClient"}})

    assert unknown.full_suite == {"SdkClients is used by most ITs": {sdk_clients}}
    assert not narrow.full_suite
    assert any(
        "uses dataStewardClient" in selection.reasons
        for selection in narrow.integration_tests.values()
    )
    assert len(narrow.integration_tests) < 50


def test_every_it_command_pins_an_engine_profile_and_skips_unit_tests() -> None:
    # Without an explicit -P<engine> a lane run executes zero tests and still prints
    # BUILD SUCCESS; without the -Dtest filter `-am` runs every upstream unit suite.
    _, plan = plan_for(
        f"{IT_TESTS}/TableResourceIT.java",
        f"{IT_TESTS}/SystemResourceIT.java",
        f"{IT_TESTS}/RdfResourceIT.java",
        f"{IT_TESTS}/search/ReindexStatsIT.java",
    )

    commands = it_commands(plan)
    # parallel, global-state, multi-node (a multi-node RDF class), rdf and search-it
    assert len(commands) == 5
    for argv in commands:
        assert any(arg.startswith("-P") for arg in argv)
        assert "-am" in argv and "-Dfailsafe.failIfNoSpecifiedTests=false" in argv
        assert all(arg in argv for arg in PLANNER.SKIP_UNIT_TESTS)
    def command_running(name: str) -> list[str]:
        return next(
            argv
            for argv in commands
            for arg in argv
            if arg.startswith("-Dit.test=") and name in arg.removeprefix("-Dit.test=").split(",")
        )

    assert "-DintegrationTests.lane=global-state" in command_running("SystemResourceIT")
    assert "-DintegrationTests.lane=rdf" in command_running("RdfResourceIT")
    assert "-DintegrationTests.lane=multi-node" in command_running("RdfDisabledMarkLifecycleIT")
    assert "-DintegrationTests.lane=parallel" in command_running("TableResourceIT")
    assert "-Psearch-it" in command_running("ReindexStatsIT")


def test_engine_specific_search_change_runs_its_tests_on_that_engine() -> None:
    opensearch = next(
        path for path in REPO.files if path.startswith(f"{SERVICE}/search/opensearch/")
    )
    elasticsearch = next(
        path
        for path in REPO.files
        if path.startswith(f"{SERVICE}/search/elasticsearch/")
    )

    _, os_plan = plan_for(opensearch)
    _, es_plan = plan_for(elasticsearch)

    assert its(os_plan)["ReindexAliasSwapIT"] == ["postgres-opensearch"]
    assert its(es_plan)["ReindexAliasSwapIT"] == ["mysql-elasticsearch"]
    assert its(os_plan)["SearchResourceIT"] == ["postgres-opensearch"]


def test_it_helper_selects_the_its_that_reach_it_through_other_helpers() -> None:
    _, plan = plan_for(f"{IT_TESTS}/MergedMetricMigrationFixture.java")

    assert "uses MergedMetricMigrationFixture" in (
        plan.integration_tests[
            "org/openmetadata/it/tests/MetricMigrationIT.java"
        ].reasons
    )
    assert plan.unmapped_files == []


def test_smoke_runs_for_any_code_change_but_not_for_a_changed_test_alone() -> None:
    _, code = plan_for(f"{SERVICE}/util/AsciiTable.java")
    _, test = plan_for(f"{IT_TESTS}/TableResourceIT.java")

    assert set(IMPACT_MAP["smoke"]) <= set(its(code))
    assert set(its(test)) == {"TableResourceIT"}


def test_root_pom_runs_every_unit_suite_and_the_full_it_suite() -> None:
    _, plan = plan_for("pom.xml")

    assert set(plan.full_unit_modules) == set(IMPACT_MAP["maven"]["unitTestModules"])
    assert plan.full_suite == {"shared infrastructure": {"pom.xml"}}
    assert set(its(plan)) == lane_its()
    unit = [command for command in plan.commands if command.kind == "unit"]
    assert len(unit) == 1
    selector = next(arg for arg in unit[0].argv if arg.startswith("-Dtest="))
    assert "org/openmetadata/mcp/**/*Test.java" in selector
    assert "org/openmetadata/service/**/*Test.java" in selector


def test_the_full_suite_is_what_the_merge_queue_runs() -> None:
    _, plan = plan_for("pom.xml")
    selected = set(its(plan))

    assert "ReindexStatsIT" not in selected  # search-it runs nightly, not in the queue
    assert "ChangeEventParserResourceIT" not in selected  # @Disabled
    assert "RdfCatalogScaleIT" not in selected  # needs -DrdfCatalogScale=true
    assert "SimpleReindexTriggerUIIT" not in selected
    assert plan.not_run_locally == {}


def test_core_framework_change_runs_the_full_suite() -> None:
    _, plan = plan_for(f"{SERVICE}/jdbi3/EntityRepository.java")

    assert "area core" in plan.full_suite
    assert set(its(plan)) >= lane_its()


def test_a_file_no_area_owns_is_a_gap_that_runs_the_full_suite() -> None:
    unowned = f"{SERVICE}/brandnewpackage/Thing.java"

    _, plan = plan_for(unowned)

    assert plan.unmapped_files == [unowned]
    assert plan.full_suite == {"no area owns the file": {unowned}}


def test_author_additions_need_a_reason_and_are_recorded() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    ui_only = ["openmetadata-ui/src/main/resources/ui/src/App.tsx"]

    with pytest.raises(SystemExit):
        planner.plan(ui_only, add_its=["SystemResourceIT"])
    plan = planner.plan(
        ui_only,
        add_its=["SystemResourceIT"],
        add_units=["AsciiTableTest"],
        add_areas=["lineage"],
        reason="the change alters lineage edges",
    )

    label = "added by author: the change alters lineage edges"
    assert its(plan)["SystemResourceIT"] == ["mysql-elasticsearch"]
    assert (
        label
        in plan.integration_tests[
            "org/openmetadata/it/tests/LineageResourceIT.java"
        ].reasons
    )
    assert plan.unit_tests == {"openmetadata-service": {"AsciiTableTest": {label}}}
    assert plan.triggers[label] == {
        "SystemResourceIT",
        "AsciiTableTest",
        "area lineage",
    }


def test_changed_methods_come_from_hunk_headers_and_changed_declarations(
    tmp_path: Path,
) -> None:
    def git(*args: str) -> None:
        isolated = ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false"]
        subprocess.run(
            ["git", *isolated, *args], cwd=tmp_path, check=True, capture_output=True
        )

    source = tmp_path / "Foo.java"
    source.write_text(
        "class Foo {\n  public int alpha() {\n    return 1;\n  }\n\n"
        "  public int beta() {\n    return 2;\n  }\n}\n"
    )
    git("init", "-q")
    git("add", "Foo.java")
    git("-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "init")
    source.write_text(
        "class Foo {\n  public int alpha() {\n    return 10;\n  }\n\n"
        "  public int beta() {\n    return 2;\n  }\n\n"
        "  public int gamma() {\n    return 3;\n  }\n}\n"
    )

    methods = PLANNER.collect_changed_methods(tmp_path, "HEAD", ["Foo.java"])

    assert {"alpha", "gamma"} <= methods["Foo.java"]


def test_ci_run_stands_in_only_for_a_passed_it_workflow_run_on_head(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    workflows = IMPACT_MAP["maven"]["ciWorkflows"]
    mysql = workflows["mysql-elasticsearch"]["workflow"]
    redis = workflows["cache-tests"]["workflow"]

    def lanes(*names: str) -> list[dict[str, str]]:
        return [
            {"name": f"Integration Test Lane ({name})", "conclusion": "success"}
            for name in names
        ]

    every_lane = lanes("parallel", "global-state", "multi-node", "retry-queue", "rdf")
    # A workflow whose change detection skipped its lanes still concludes success.
    skipped = [
        {
            "name": "Integration Test Lane (${{ matrix.lane.name }})",
            "conclusion": "skipped",
        }
    ]
    runs = {
        "1": ("abc", "success", mysql, every_lane),
        "2": ("old", "success", mysql, every_lane),
        "3": ("abc", "failure", mysql, every_lane),
        "4": ("abc", "success", "Playwright", every_lane),
        "5": ("abc", "success", mysql, skipped),
        "6": (
            "abc",
            "success",
            redis,
            lanes("parallel", "global-state", "multi-node", "retry-queue"),
        ),
        "7": ("abc", "success", mysql, lanes("parallel", "global-state", "rdf")),
    }

    def gh_run_view(argv, **_):
        head, conclusion, workflow, jobs = runs[argv[3]]
        run = {"headSha": head, "status": "completed", "conclusion": conclusion}
        run |= {"url": f"https://ci/{argv[3]}", "workflowName": workflow, "jobs": jobs}
        return subprocess.CompletedProcess(argv, 0, stdout=json.dumps(run), stderr="")

    monkeypatch.setattr(PLANNER.subprocess, "run", gh_run_view)

    assert PLANNER.ci_evidence(REPO_ROOT, ["1"], "abc", workflows) == {
        "mysql-elasticsearch": {
            "url": "https://ci/1",
            "lanes": {"parallel", "global-state", "rdf"},
        }
    }
    # The Redis workflow runs no rdf lane, so its runs never cover an rdf step.
    assert PLANNER.ci_evidence(REPO_ROOT, ["6"], "abc", workflows)["cache-tests"][
        "lanes"
    ] == {"parallel", "global-state"}
    # The global-state lane key is three CI jobs; one missing leaves it to the local run.
    assert PLANNER.ci_evidence(REPO_ROOT, ["7"], "abc", workflows)[
        "mysql-elasticsearch"
    ]["lanes"] == {"parallel", "rdf"}
    for unusable in ("2", "3", "4", "5"):
        with pytest.raises(SystemExit):
            PLANNER.ci_evidence(REPO_ROOT, [unusable], "abc", workflows)


def test_steps_a_ci_run_covers_are_not_run_locally(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    _, plan = plan_for(
        f"{IT_TESTS}/RdfResourceIT.java", f"{SERVICE}/util/AsciiTable.java"
    )
    ran: list[list[str]] = []

    def run(argv, _repo_root):
        ran.append(argv)
        return 0, None

    monkeypatch.setattr(PLANNER, "run_step", run)
    ci = {
        "mysql-elasticsearch": {
            "url": "https://ci/6",
            "lanes": {"parallel", "global-state"},
        }
    }
    results = PLANNER.run_commands(tmp_path, plan, True, ci)

    by_lane = {
        result.command.lane: result
        for result in results
        if result.command.engine == "mysql-elasticsearch"
    }
    assert by_lane["parallel"].ci_url == "https://ci/6"
    assert by_lane["rdf"].ci_url == ""
    assert any("-DintegrationTests.lane=rdf" in argv for argv in ran)
    assert not any("-DintegrationTests.lane=parallel" in argv for argv in ran)
    # The covered lane's classes ran in CI, so none of them lacks a local report.
    assert by_lane["parallel"].missing_classes == []
    assert by_lane["rdf"].missing_classes
    block = PLANNER.render_block(
        plan, results, "0123456789abcdef", "origin/main", False
    )
    assert "(mysql-elasticsearch · parallel)" not in block


def test_commands_in_the_pr_abbreviate_long_class_lists() -> None:
    argv = ["mvn", "-Dit.test=" + ",".join(f"C{i}IT" for i in range(40)), "-Pmysql"]

    assert PLANNER.display_command(argv) == "mvn '-Dit.test=<40 classes>' -Pmysql"


def test_postgres_migration_runs_the_migration_tests_on_postgres_only() -> None:
    _, plan = plan_for(
        "bootstrap/sql/migrations/native/2.1.0/postgres/schemaChanges.sql"
    )

    selected = its(plan)
    assert selected["ContinuousMigrationIT"] == ["postgres-opensearch"]
    assert selected["ConversationSchemaMigrationIT"] == ["postgres-opensearch"]
    assert all("-Pmysql-elasticsearch" not in argv for argv in it_commands(plan))


def test_changed_search_it_class_runs_on_the_search_it_engine() -> None:
    _, plan = plan_for(f"{IT_TESTS}/search/ReindexStatsIT.java")

    assert its(plan) == {"ReindexStatsIT": ["postgres-opensearch"]}
    argv = it_commands(plan)[0]
    assert "-DdatabaseType=postgres" in argv and "-DsearchType=opensearch" in argv


def test_nightly_and_never_run_classes_are_reported_not_run() -> None:
    uiit = next(
        path for path in REPO.files if path.endswith("SimpleReindexTriggerUIIT.java")
    )
    scale = f"{IT_TESTS}/search/scale/ReindexBenchmarkIT.java"
    seed = f"{IT_TESTS}/search/StaticDatasetSeedIT.java"

    _, plan = plan_for(uiit, scale, seed)

    assert plan.integration_tests == {}
    assert {PLANNER.simple_name(path) for path in plan.not_run_locally} == {
        "SimpleReindexTriggerUIIT",
        "ReindexBenchmarkIT",
    }


def test_it_helper_no_test_reaches_is_a_gap_that_falls_back_to_smoke() -> None:
    helper = "openmetadata-integration-tests/src/test/java/org/openmetadata/it/auth/NoSuchHelper.java"

    _, plan = plan_for(helper)

    assert plan.unmapped_files == [helper]
    assert set(its(plan)) == set(IMPACT_MAP["smoke"])


def test_tests_that_only_run_nightly_are_named_in_the_not_needed_block() -> None:
    uiit = next(
        path for path in REPO.files if path.endswith("SimpleReindexTriggerUIIT.java")
    )
    _, plan = plan_for(uiit)

    block = PLANNER.render_no_tests_block(
        plan, "0123456789abcdef", "origin/main", False
    )

    assert plan.commands == []
    assert "NOT NEEDED** — the impacted tests don't run locally" in block
    assert "`SimpleReindexTriggerUIIT` →" in block


def test_untracked_files_the_plan_reads_mark_the_run_uncommitted(
    tmp_path: Path,
) -> None:
    def git(*args: str) -> None:
        isolated = ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false"]
        subprocess.run(
            ["git", *isolated, *args], cwd=tmp_path, check=True, capture_output=True
        )

    git("init", "-q")
    (tmp_path / "pom.xml").write_text("<project/>")
    git("add", "pom.xml")
    git("-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "init")
    ignore = ["*.md"]

    (tmp_path / "notes.md").write_text("scratch")
    assert not PLANNER.has_uncommitted_changes(tmp_path, ignore)
    (tmp_path / "NewIT.java").write_text("class NewIT {}")
    assert PLANNER.has_uncommitted_changes(tmp_path, ignore)


def test_ui_and_docs_only_change_selects_nothing() -> None:
    _, plan = plan_for(
        "openmetadata-ui/src/main/resources/ui/src/App.tsx",
        "skills/pr-checklist/SKILL.md",
        "README.md",
    )

    assert not plan.has_tests()
    assert plan.commands == []


def test_focused_search_fix_keeps_regression_and_defers_broad_coverage() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    changed = [
        f"{SERVICE}/search/SearchRepository.java",
        f"{IT_TESTS}/TestCaseSoftDeleteSearchIT.java",
    ]
    plan = planner.plan(changed, scope="focused")

    chosen = {
        REPO.it_classes[path]: sel.reasons
        for path, sel in plan.integration_tests.items()
    }
    assert chosen.pop("TestCaseSoftDeleteSearchIT") == {"changed"}
    assert set().union(*chosen.values()) <= {PLANNER.NEIGHBOUR_REASON}
    assert not plan.full_unit_modules
    assert plan.deferred_commands
    full = planner.plan(changed)
    assert full.not_run_locally
    assert plan.not_run_locally == full.not_run_locally
    summary = PLANNER.render_block(plan, [], "abc", "origin/main", False)
    assert "focused" in summary
    assert "merge readiness is not established" in summary


def neighbours(plan) -> set[str]:
    return {
        REPO.it_classes[path]
        for path, sel in plan.integration_tests.items()
        if PLANNER.NEIGHBOUR_REASON in sel.reasons
    }


def test_focused_scope_runs_the_its_named_like_an_edited_one() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    planner.it_seconds = {}
    edited = "InheritedFieldPropagationConflictIT"

    plan = planner.plan([f"{IT_TESTS}/{edited}.java"], scope="focused")

    assert "NearestInheritedDatabaseValuePropagationIT" in neighbours(plan)
    assert edited not in neighbours(plan)
    assert plan.triggers[PLANNER.NEIGHBOUR_REASON] == {edited}
    # The focused step runs the edited IT and more, so nothing of the full plan is missing.
    assert plan.deferred_commands == []


def test_neighbours_rank_by_the_rarest_shared_words() -> None:
    names = [
        "TableLineageIT",
        "AlphaTableIT",
        "BetaTableIT",
        "UnrelatedIT",
        "ZetaLineageIT",
        "ZuluTableLineageIT",
    ]
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    planner.repo = SimpleNamespace(it_classes={name: name for name in names})
    planner._lane_its = lambda: set(names)

    assert planner._ranked_by_name({"TableLineageIT"}) == [
        "ZuluTableLineageIT",
        "ZetaLineageIT",
        "AlphaTableIT",
        "BetaTableIT",
    ]


@pytest.mark.parametrize(("ci_seconds", "runs"), [(60.0, True), (61.0, False)])
def test_a_class_over_the_limit_is_never_a_neighbour(
    ci_seconds: float, runs: bool
) -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    nearest = "NearestInheritedDatabaseValuePropagationIT"
    planner.it_seconds = {f"org.openmetadata.it.tests.{nearest}": ci_seconds}

    plan = planner.plan(
        [f"{IT_TESTS}/InheritedFieldPropagationConflictIT.java"], scope="focused"
    )

    assert (nearest in neighbours(plan)) is runs


def test_neighbours_of_several_edited_its_join_only_the_steps_those_need() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    planner.it_seconds = {}
    # These two run in different lanes on different engines.
    edited = [
        f"{IT_TESTS}/InheritedFieldPropagationConflictIT.java",
        f"{IT_TESTS}/InheritedFieldPropagationRecoveryIT.java",
    ]

    plan = planner.plan(edited, scope="focused")

    def steps(commands) -> set[tuple[str, str]]:
        return {(c.engine, c.lane) for c in commands if c.kind == "integration"}

    assert neighbours(plan)
    assert len(steps(plan.commands)) == 2
    assert steps(plan.commands) == steps(planner.plan(edited).commands)


def test_focused_neighbours_never_start_another_server() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    # The closest name to this one, ...RecoveryIT, runs in another lane on another engine.
    plan = planner.plan(
        [f"{IT_TESTS}/InheritedFieldPropagationConflictIT.java"], scope="focused"
    )

    assert "InheritedFieldPropagationRecoveryIT" not in neighbours(plan)
    assert len(it_commands(plan)) == 1


def test_focused_neighbours_need_an_edited_it() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)

    plan = planner.plan([f"{SERVICE}/search/SearchRepository.java"], scope="focused")

    assert neighbours(plan) == set()


def test_full_scope_adds_no_neighbours() -> None:
    _, plan = plan_for(f"{IT_TESTS}/InheritedFieldPropagationRecoveryIT.java")

    assert neighbours(plan) == set()


@pytest.mark.parametrize("relative", sorted(REPO.it_classes)[::60])
def test_focused_neighbours_stay_in_the_cap_and_in_the_edited_its_step(
    relative: str,
) -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    path = f"{REPO.it_root}/{relative}"
    edited = PLANNER.Plan(changed_files=[path])
    planner._add_it(edited, relative, "changed", planner._engines_for(path))

    planner._add_neighbours(edited)
    planner._drop_unrunnable(edited)

    added = {
        r
        for r, sel in edited.integration_tests.items()
        if PLANNER.NEIGHBOUR_REASON in sel.reasons
    }
    assert sum(planner._it_wall_seconds(r) for r in added) <= (
        PLANNER.NEIGHBOUR_CAP_SECONDS
    )
    steps = {
        (planner.lane_for(r), tuple(sel.run_engines))
        for r, sel in edited.integration_tests.items()
    }
    assert len(steps) <= 1


def test_the_plan_says_what_the_neighbour_cap_left_out(
    capsys: pytest.CaptureFixture[str],
) -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    planner.it_seconds = {}
    plan = planner.plan([f"{IT_TESTS}/TableResourceIT.java"], scope="focused")

    PLANNER.print_plan(plan, planner)

    assert plan.neighbours_left_out > 0
    printed = capsys.readouterr().out
    assert f"{plan.neighbours_left_out} not run" in printed
    # Full scope does not select by name, so it would not run them either.
    assert "left to --scope full" not in printed


def test_the_neighbour_cap_counts_local_time_not_ci_time() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    serial = "org/openmetadata/it/tests/InheritedFieldPropagationRecoveryIT.java"
    planner.it_seconds = {
        "org.openmetadata.it.tests.TestCaseDeleteResilienceIT": 10.0,
        "org.openmetadata.it.tests.InheritedFieldPropagationRecoveryIT": 10.0,
    }

    # Three times CI's time, shared by four workers where classes run side by side.
    assert planner._it_wall_seconds(RESILIENCE_IT) == 7.5
    assert planner._it_wall_seconds(serial) == 30.0


def test_an_it_without_a_recorded_time_still_counts_against_the_cap() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    planner.it_seconds = {}

    assert planner._it_wall_seconds(RESILIENCE_IT) == 30.0


def test_focused_scope_requires_a_test_when_broad_coverage_exists() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    with pytest.raises(SystemExit, match="--add-it or --add-unit"):
        planner.plan(["pom.xml"], scope="focused")


def test_saved_evidence_detects_changed_sources_and_tampered_reports(
    tmp_path: Path,
) -> None:
    subprocess.run(["git", "init", "-q", str(tmp_path)], check=True)
    (tmp_path / "pom.xml").write_text("<project/>")
    summary = tmp_path / PLANNER.RESULTS_MARKDOWN
    summary.parent.mkdir(parents=True)
    summary.write_text("FAILED: original result")
    PLANNER.save_evidence(tmp_path, 1)
    assert PLANNER.load_evidence(tmp_path)["exitCode"] == 1
    (tmp_path / "README.md").write_text("documentation only")
    assert PLANNER.load_evidence(tmp_path)["exitCode"] == 1
    (tmp_path / "pom.xml").write_text("<project>changed</project>")
    with pytest.raises(SystemExit, match="changed"):
        PLANNER.load_evidence(tmp_path)
    (tmp_path / "pom.xml").write_text("<project/>")
    summary.write_text("PASSED")
    with pytest.raises(SystemExit, match="changed"):
        PLANNER.load_evidence(tmp_path)


@pytest.mark.parametrize("tracked", [False, True])
@pytest.mark.parametrize(
    "relative",
    [
        "module/src/main/java/Example.java",
        "module/src/test/java/ExampleTest.java",
        "module/src/main/resources/config.json",
    ],
)
def test_evidence_rejects_changed_nested_sources(
    tmp_path: Path, relative: str, tracked: bool
) -> None:
    subprocess.run(["git", "init", "-q", str(tmp_path)], check=True)
    source = tmp_path / relative
    source.parent.mkdir(parents=True)
    source.write_text("original")
    if tracked:
        subprocess.run(["git", "add", relative], cwd=tmp_path, check=True)
    summary = tmp_path / PLANNER.RESULTS_MARKDOWN
    summary.parent.mkdir(parents=True)
    summary.write_text("PASSED")
    PLANNER.save_evidence(tmp_path, 0)
    assert PLANNER.load_evidence(tmp_path)["exitCode"] == 0
    source.write_text("changed")
    with pytest.raises(SystemExit, match="changed"):
        PLANNER.load_evidence(tmp_path)


def test_publish_existing_evidence_never_runs_tests(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    subprocess.run(["git", "init", "-q", str(tmp_path)], check=True)
    impact = tmp_path / PLANNER.IMPACT_MAP
    impact.parent.mkdir(parents=True)
    impact.write_text("{}")
    summary = tmp_path / PLANNER.RESULTS_MARKDOWN
    summary.parent.mkdir(parents=True)
    summary.write_text("original failed summary")
    published = tmp_path / "published.txt"
    tools = tmp_path / "bin"
    tools.mkdir()
    gh = tools / "gh"
    gh.write_text(
        f"#!{sys.executable}\n"
        + """
import json, sys
from pathlib import Path
if sys.argv[1:3] == ['pr', 'view']:
    print(json.dumps({'number': 7, 'url': 'https://example/pull/7', 'body': ''}))
elif sys.argv[1:3] == ['pr', 'edit']:
    Path('published.txt').write_text(Path(sys.argv[sys.argv.index('--body-file') + 1]).read_text())
else:
    raise SystemExit('Unexpected external operation: ' + str(sys.argv))
"""
    )
    gh.chmod(0o755)
    monkeypatch.setenv("PATH", str(tools) + os.pathsep + os.environ["PATH"])
    PLANNER.save_evidence(tmp_path, 1)
    result = subprocess.run(
        [sys.executable, str(SCRIPT_PATH), "--publish-results"],
        cwd=tmp_path,
        capture_output=True,
        text=True,
    )
    assert result.returncode == 1, result.stderr
    assert published.read_text().strip() == "original failed summary"
    assert "Changed files vs base" not in result.stdout


def test_focused_author_selection_is_recorded_and_default_remains_full() -> None:
    planner = PLANNER.Planner(REPO, IMPACT_MAP)
    plan = planner.plan(
        [f"{SERVICE}/search/SearchRepository.java"],
        scope="focused",
        add_units=["SearchRepositoryBehaviorTest"],
        reason="staged target isolation",
    )
    assert set(plan.unit_tests["openmetadata-service"]) == {
        "SearchRepositoryBehaviorTest",
        "SearchRepositoryTest",
    }
    assert (
        "added by author: staged target isolation"
        in plan.unit_tests["openmetadata-service"]["SearchRepositoryBehaviorTest"]
    )
    assert PLANNER.parse_args([]).scope == "full"
    with pytest.raises(SystemExit):
        PLANNER.parse_args(["--publish-results", "--run"])


@pytest.mark.parametrize("option", ["MAVEN_OPTS", "MAVEN_ARGS", "_JAVA_OPTIONS"])
def test_evidence_rejects_changed_java_options(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path, option: str
) -> None:
    subprocess.run(["git", "init", "-q", str(tmp_path)], check=True)
    summary = tmp_path / PLANNER.RESULTS_MARKDOWN
    summary.parent.mkdir(parents=True)
    summary.write_text("result")
    PLANNER.save_evidence(tmp_path, 0)
    monkeypatch.setenv(option, "-DdatabaseType=mysql")
    with pytest.raises(SystemExit, match="changed"):
        PLANNER.load_evidence(tmp_path)


def test_heavily_shared_class_escalates_to_the_full_unit_suite() -> None:
    _, plan = plan_for(
        "openmetadata-spec/src/main/resources/json/schema/entity/data/glossaryTerm.json"
    )

    assert "openmetadata-service" in plan.full_unit_modules
    assert "openmetadata-service" not in plan.unit_tests
    assert "GlossaryTermResourceIT" in its(plan)


def test_tests_that_need_one_backend_run_only_there() -> None:
    _, plan = plan_for(
        "openmetadata-service/src/main/java/org/openmetadata/service/search/vector/VectorIndexService.java",
        "openmetadata-service/src/main/java/org/openmetadata/service/cache/CacheConfig.java",
    )

    selected = its(plan)
    assert selected["PatchTableEmbeddingIT"] == ["postgres-opensearch"]
    assert selected["UncachedReadIT"] == ["cache-tests"]
    assert "cache-tests" in selected["EntityCacheInvalidationIT"]


def test_reports_count_failures_and_selected_classes_that_never_ran(
    tmp_path: Path,
) -> None:
    reports = tmp_path / "failsafe-reports"
    reports.mkdir()
    (reports / "TEST-org.openmetadata.it.tests.TableResourceIT.xml").write_text(
        '<testsuite name="org.openmetadata.it.tests.TableResourceIT" tests="3" failures="1" errors="0" skipped="1">'
        '<testcase classname="org.openmetadata.it.tests.TableResourceIT" name="ok"/>'
        '<testcase classname="org.openmetadata.it.tests.TableResourceIT" name="broken"><failure/></testcase>'
        "</testsuite>"
    )
    command = PLANNER.Command(
        "integration",
        "mysql-elasticsearch · parallel",
        [],
        ["failsafe-reports"],
        ["TableResourceIT", "UserResourceIT"],
    )
    result = PLANNER.StepResult(command, exit_code=0, minutes=1.0)

    PLANNER.collect_reports(tmp_path, command.report_dirs, result)

    assert (result.tests, result.failures, result.skipped) == (3, 1, 1)
    assert result.failed_tests == ["TableResourceIT#broken"]
    assert result.missing_classes == ["UserResourceIT"]
    assert not result.passed


def test_results_block_lists_every_class_each_step_ran(tmp_path: Path) -> None:
    reports = tmp_path / "failsafe-reports"
    reports.mkdir()
    for name, tests, failures, skipped in (
        ("TableResourceIT", 40, 1, 2),
        ("UserResourceIT", 12, 0, 0),
    ):
        (reports / f"TEST-org.openmetadata.it.tests.{name}.xml").write_text(
            f'<testsuite name="org.openmetadata.it.tests.{name}" tests="{tests}" '
            f'failures="{failures}" errors="0" skipped="{skipped}"/>'
        )
    command = PLANNER.Command(
        "integration",
        "mysql-elasticsearch · parallel",
        [],
        ["failsafe-reports"],
        ["TableResourceIT", "UserResourceIT"],
    )
    result = PLANNER.StepResult(command, exit_code=1, minutes=3.0)
    PLANNER.collect_reports(tmp_path, command.report_dirs, result)

    text = "\n".join(PLANNER.render_tests_run([result]))

    assert (
        "- integration · mysql-elasticsearch · parallel: "
        "`TableResourceIT` (37 passed, 1 failed, 2 skipped), `UserResourceIT` (12 passed)"
    ) in text


def test_a_long_class_list_is_collapsed() -> None:
    command = PLANNER.Command("integration", "mysql-elasticsearch · parallel", [], [])
    result = PLANNER.StepResult(
        command,
        exit_code=0,
        minutes=9.0,
        tests=400,
        class_counts={f"C{i}IT": [10, 0, 0] for i in range(40)},
    )

    text = "\n".join(PLANNER.render_tests_run([result]))

    assert "40 classes, 400 tests executed (listed below)" in text
    assert (
        "<details><summary>integration · mysql-elasticsearch · parallel: 40 classes</summary>"
        in text
    )
    assert "`C39IT` (10 passed)" in text


def test_a_module_run_in_full_is_counted_and_classes_selected_by_name_are_listed() -> (
    None
):
    service = "openmetadata-service/target/surefire-reports"
    mcp = "openmetadata-mcp/target/surefire-reports"
    command = PLANNER.Command(
        "unit",
        "openmetadata-service (full suite), openmetadata-mcp (1 class)",
        [],
        [service, mcp],
        ["McpToolsTest"],
        [service],
    )
    full_suite = {f"C{i}Test": [10, 1, 0] for i in range(1000)}
    result = PLANNER.StepResult(
        command,
        exit_code=0,
        minutes=30.0,
        class_counts={**full_suite, "McpToolsTest": [3, 0, 0]},
        class_dirs={**{name: service for name in full_suite}, "McpToolsTest": mcp},
    )

    text = "\n".join(PLANNER.render_tests_run([result]))

    assert (
        "full openmetadata-service suite, 1000 classes, 9000 tests executed; "
        "`McpToolsTest` (3 passed)"
    ) in text
    assert "C999Test" not in text


def test_class_lists_past_the_budget_are_cut_to_counts() -> None:
    def step(engine: str) -> object:
        return PLANNER.StepResult(
            PLANNER.Command("integration", f"{engine} · parallel", [], []),
            exit_code=0,
            minutes=60.0,
            class_counts={
                f"SomeLongEntityNameResource{i}IT": [20, 0, 0] for i in range(400)
            },
        )

    text = "\n".join(
        PLANNER.render_tests_run(
            [step("mysql-elasticsearch"), step("postgres-opensearch")]
        )
    )

    assert len(text) < PLANNER.CLASS_LIST_BUDGET + 2_000
    assert "400 classes, 8000 tests executed (too many to list)" in text
    assert "SomeLongEntityNameResource399IT" in text


def test_the_pr_description_gets_a_summary_and_a_comment_gets_the_details() -> None:
    names = [f"C{i}IT" for i in range(15)]
    command = PLANNER.Command(
        "integration", "mysql-elasticsearch · parallel", ["mvn", "verify"], [], names
    )
    result = PLANNER.StepResult(
        command,
        exit_code=1,
        minutes=2.0,
        tests=30,
        failures=15,
        classes_run=set(names),
        failed_tests=[f"{name}#test" for name in names],
        class_counts={name: [2, 0, 1] for name in names},
    )
    plan = PLANNER.Plan(
        [],
        commands=[command],
        triggers={"area tables": {TABLE_REPOSITORY}},
        not_run_locally={"it/SimpleReindexTriggerUIIT.java": "nightly"},
    )
    url = "https://github.com/o/r/pull/7#issuecomment-2"

    summary = PLANNER.render_block(
        plan, [result], "0123456789abcdef", "origin/main", False, url
    )
    details = PLANNER.render_details(
        plan, [result], "0123456789abcdef", "origin/main", False
    )

    assert f"[Details]({url})" in summary
    assert "`C9IT#test` and 5 more in the details" in summary
    assert "C10IT#test" not in summary
    assert "- Impacted, not run locally: 1 class (listed in the details)" in summary
    for section in ("Tests run locally", "Why these tests", "Commands", "<details>"):
        assert section not in summary
    assert details.startswith(PLANNER.DETAILS_MARKER)
    assert "`C14IT#test`" in details
    for section in (
        "Tests run locally",
        "Why these tests",
        "Impacted, not run locally (1)",
        "Commands",
    ):
        assert section in details


def test_the_details_comment_is_posted_once_then_edited_in_place(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    marker = PLANNER.DETAILS_MARKER
    comments = [{"id": 1, "login": "teammate", "body": f"{marker}\ntheirs"}]

    def gh(argv, **kwargs):
        args = argv[1:]
        if args == ["api", "user", "--jq", ".login"]:
            out = "me\n"
        elif args[:2] == ["api", "--paginate"]:
            assert args[2] == "repos/o/r/issues/7/comments"
            jq = args[args.index("--jq") + 1]
            assert '.user.login == "me"' in jq and marker in jq
            out = "".join(
                f"{c['id']}\n"
                for c in comments
                if c["login"] == "me" and marker in c["body"]
            )
        else:
            method, endpoint = args[2], args[3]
            body = json.loads(kwargs["input"])["body"]
            if method == "POST":
                assert endpoint == "repos/o/r/issues/7/comments"
                comments.append({"id": len(comments) + 1, "login": "me", "body": body})
                comment_id = len(comments)
            else:
                comment_id = int(endpoint.rsplit("/", 1)[1])
                assert endpoint == f"repos/o/r/issues/comments/{comment_id}"
                next(c for c in comments if c["id"] == comment_id)["body"] = body
            out = f"https://github.com/o/r/pull/7#issuecomment-{comment_id}\n"
        return subprocess.CompletedProcess(argv, 0, stdout=out, stderr="")

    monkeypatch.setattr(PLANNER.subprocess, "run", gh)
    pr = {"number": 7, "url": "https://github.com/o/r/pull/7", "body": ""}

    first = PLANNER.upsert_details_comment(REPO_ROOT, pr, f"{marker}\nrun 1\n")
    second = PLANNER.upsert_details_comment(REPO_ROOT, pr, f"{marker}\nrun 2\n")

    assert first == second == "https://github.com/o/r/pull/7#issuecomment-2"
    assert [c["body"] for c in comments] == [
        f"{marker}\ntheirs",
        f"{marker}\nrun 2\n",
    ]
    # GitHub rejects a comment over its limit; the summary then goes without a link.
    too_long = "x" * (PLANNER.GITHUB_BODY_LIMIT + 1)
    assert PLANNER.upsert_details_comment(REPO_ROOT, pr, too_long) == ""
    assert len(comments) == 2


def test_update_pr_posts_the_details_and_links_them_from_the_summary(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    changed = tmp_path / "changed.txt"
    changed.write_text(f"{IT_TESTS}/TableResourceIT.java\n")
    head = PLANNER.git(REPO_ROOT, "rev-parse", "HEAD")
    workflow = IMPACT_MAP["maven"]["ciWorkflows"]["mysql-elasticsearch"]
    run = {
        "headSha": head,
        "status": "completed",
        "conclusion": "success",
        "url": "https://ci/1",
        "workflowName": workflow["workflow"],
        "jobs": [
            {"name": job, "conclusion": "success"}
            for jobs in workflow["laneJobs"].values()
            for job in jobs
        ],
    }
    pr = {"number": 7, "url": "https://github.com/o/r/pull/7"}
    pr["body"] = "#### Backend integration tests\n"
    posted: list[str] = []
    edited: list[str] = []
    real_run = subprocess.run

    def gh(argv, **kwargs):
        if argv[0] != "gh":
            return real_run(argv, **kwargs)
        args = argv[1:]
        out = ""
        if args[:2] == ["run", "view"]:
            out = json.dumps(run)
        elif args[:2] == ["pr", "view"]:
            out = json.dumps(pr)
        elif args == ["api", "user", "--jq", ".login"]:
            out = "me\n"
        elif args[:2] == ["api", "--method"]:
            posted.append(json.loads(kwargs["input"])["body"])
            out = "https://github.com/o/r/pull/7#issuecomment-1\n"
        elif args[:2] == ["pr", "edit"]:
            edited.append(Path(args[args.index("--body-file") + 1]).read_text())
        return subprocess.CompletedProcess(argv, 0, stdout=out, stderr="")

    monkeypatch.setattr(PLANNER.subprocess, "run", gh)
    monkeypatch.setattr(PLANNER, "RESULTS_MARKDOWN", str(tmp_path / "summary.md"))
    monkeypatch.setattr(PLANNER, "DETAILS_MARKDOWN", str(tmp_path / "details.md"))

    exit_code = PLANNER.main(
        ["--changed-files", str(changed), "--run", "--update-pr", "--ci-run", "1"]
    )

    summary = (tmp_path / "summary.md").read_text()
    details = (tmp_path / "details.md").read_text()
    assert exit_code == 0
    assert posted == [details]
    assert "every lane class, in [this CI run](https://ci/1)" in details
    assert "[Details](https://github.com/o/r/pull/7#issuecomment-1)" in summary
    assert "passed in [CI](https://ci/1)" in summary
    assert "Tests run locally" not in summary
    assert "Selected but produced no report" not in summary
    [body] = edited
    assert body.startswith("#### Backend integration tests")
    assert summary.strip() in body
    for _ in range(2):
        assert PLANNER.main(["--publish-results"]) == 0
        assert edited[-1].count("- [Details](") == 1


def test_a_step_that_ran_no_tests_is_not_a_pass() -> None:
    command = PLANNER.Command("integration", "lane", [], [], [])

    assert not PLANNER.StepResult(command, exit_code=0, minutes=0.1).passed


def test_a_step_whose_tests_all_skipped_is_not_a_pass(tmp_path: Path) -> None:
    reports = tmp_path / "failsafe-reports"
    reports.mkdir()
    (reports / "TEST-org.openmetadata.it.tests.PatchTableEmbeddingIT.xml").write_text(
        '<testsuite name="org.openmetadata.it.tests.PatchTableEmbeddingIT" tests="1" failures="0" errors="0" skipped="1"/>'
    )
    command = PLANNER.Command(
        "integration", "lane", [], ["failsafe-reports"], ["PatchTableEmbeddingIT"]
    )
    result = PLANNER.StepResult(command, exit_code=0, minutes=1.0)

    PLANNER.collect_reports(tmp_path, command.report_dirs, result)

    assert result.all_skipped_classes == ["PatchTableEmbeddingIT"]
    assert not result.passed


def test_step_totals_add_up_the_summary_each_execution_prints(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    per_class = (
        "[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 66.4 s "
        "-- in org.openmetadata.it.tests.TableResourceIT"
    )
    lane = "[WARNING] Tests run: 1898, Failures: 0, Errors: 0, Skipped: 159"
    flaky = "[ERROR] Tests run: 9, Failures: 1, Errors: 1, Skipped: 0, Flakes: 2"
    script = (
        f"print({per_class!r}); print({lane!r}); print({flaky!r}); raise SystemExit(3)"
    )

    exit_code, totals = PLANNER.run_step([sys.executable, "-c", script], tmp_path)

    assert (exit_code, totals) == (3, [1907, 1, 1, 159])
    assert "-- in org.openmetadata.it.tests.TableResourceIT" in capsys.readouterr().out
    assert PLANNER.run_step(
        [sys.executable, "-c", "print('BUILD FAILURE')"], tmp_path
    ) == (0, None)


def test_a_nested_class_several_its_inherit_does_not_shrink_the_step_totals(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    command = PLANNER.Command(
        "integration",
        "mysql-elasticsearch · parallel",
        ["mvn", "verify"],
        ["failsafe-reports"],
        ["TableResourceIT", "UserResourceIT"],
    )

    def run(_argv, repo_root):
        # Both ITs inherit BaseEntityIT's nested class; its report keeps the second run only.
        reports = repo_root / "failsafe-reports"
        reports.mkdir()
        for name, tests in (
            ("TableResourceIT", 10),
            ("UserResourceIT", 5),
            ("BaseEntityIT$HistoryTest", 4),
        ):
            (reports / f"TEST-org.openmetadata.it.tests.{name}.xml").write_text(
                f'<testsuite name="org.openmetadata.it.tests.{name}" tests="{tests}" '
                'failures="0" errors="0" skipped="0"/>'
            )
        return 0, [23, 0, 0, 0]

    monkeypatch.setattr(PLANNER, "run_step", run)

    [result] = PLANNER.run_commands(
        tmp_path, PLANNER.Plan([], commands=[command]), False
    )

    assert (result.tests, result.class_total) == (23, 2)
    assert result.passed
    assert (
        PLANNER.count_classes(result, sorted(result.class_counts))
        == "2 classes, 23 tests executed"
    )
    note = "\n".join(PLANNER.render_tests_run([result]))
    assert "keep only the last run of a nested class" in note
    assert "The summary's step totals are Maven's own counts._" in note


def test_generated_code_older_than_a_change_to_its_inputs_is_stale(
    tmp_path: Path,
) -> None:
    schema = tmp_path / "spec/schema/table.json"
    output = tmp_path / "spec/target/generated"
    schema.parent.mkdir(parents=True)
    output.mkdir(parents=True)
    schema.write_text("{}")
    for name, generated_at in (("TableType.java", 100), ("Table.java", 300)):
        (output / name).write_text("")
        os.utime(output / name, (generated_at, generated_at))
    sources = [
        {
            "module": "spec",
            "inputs": ["spec/schema", "spec/pom.xml"],
            "output": "spec/target/generated",
        }
    ]

    # TableType.java is as old as the last clean generation; the schema changed after it.
    os.utime(schema, (200, 200))
    assert PLANNER.stale_generated_modules(tmp_path, sources) == {
        "spec": "spec/schema/table.json"
    }

    os.utime(schema, (50, 50))
    assert PLANNER.stale_generated_modules(tmp_path, sources) == {}

    for generated in output.iterdir():
        generated.unlink()
    os.utime(schema, (200, 200))
    assert PLANNER.stale_generated_modules(tmp_path, sources) == {}
    assert PLANNER.clean_command(["spec"]) == [
        "mvn",
        "-B",
        "-q",
        "clean",
        "-pl",
        "spec",
    ]


def test_results_block_is_replaced_in_place_or_inserted_under_the_heading() -> None:
    block = f"{PLANNER.BLOCK_START}\nnew\n{PLANNER.BLOCK_END}\n"
    template = f"#### Backend integration tests\n<!--\nhelp\n-->\n{PLANNER.BLOCK_START}\nold\n{PLANNER.BLOCK_END}\n"

    assert "new" in PLANNER.upsert_block(
        template, block
    ) and "old" not in PLANNER.upsert_block(template, block)
    inserted = PLANNER.upsert_block(
        "#### Backend integration tests\n<!--\nhelp\n-->\n\n#### Next", block
    )
    assert inserted.index("-->") < inserted.index("new") < inserted.index("#### Next")


def test_impact_map_globs_use_fnmatch_semantics() -> None:
    # fnmatch's `*` crosses `/`, unlike the pom's Ant globs: `search/*IT.java` also matches the
    # scale classes, which is why notRunLocally rules are applied before lanes are assigned.
    assert PLANNER.matches(
        f"{SERVICE}/search/opensearch/OsClient.java", [f"{SERVICE}/search/**"]
    )
    assert fnmatch.fnmatchcase(
        "org/openmetadata/it/tests/search/scale/ReindexBenchmarkIT.java",
        "org/openmetadata/it/tests/search/*IT.java",
    )
    assert PLANNER.stem_matches("Table", "TableResourceIT")
    assert not PLANNER.stem_matches("Table", "TablesIT")
    assert (
        PLANNER.convention_stem(
            "openmetadata-spec/src/main/resources/json/schema/api/data/createTable.json"
        )
        == "Table"
    )
    assert (
        PLANNER.convention_stem(
            "openmetadata-spec/src/main/resources/elasticsearch/en/ai_application_index_mapping.json"
        )
        == "AiApplication"
    )


COVERED_SOURCE = "openmetadata-service/src/main/java/org/x/Foo.java"
JACOCO_XML = """<?xml version="1.0"?><report name="r"><package name="org/x">
<sourcefile name="Foo.java">
<line nr="10" mi="0" ci="3" mb="0" cb="0"/>
<line nr="11" mi="2" ci="0" mb="0" cb="0"/>
<line nr="12" mi="0" ci="4" mb="1" cb="1"/>
<line nr="20" mi="5" ci="0" mb="2" cb="0"/>
</sourcefile></package></report>"""


def test_added_lines_reads_the_new_side_of_each_hunk() -> None:
    diff = (
        f"diff --git a/{COVERED_SOURCE} b/{COVERED_SOURCE}\n"
        f"--- a/{COVERED_SOURCE}\n+++ b/{COVERED_SOURCE}\n"
        "@@ -9,0 +10,3 @@ class Foo {\n+a\n+b\n+c\n"
        "@@ -30 +33 @@\n-x\n+y\n"
        "@@ -40,2 +42,0 @@\n-gone\n-gone\n"
        "--- a/Old.java\n+++ /dev/null\n@@ -1,3 +0,0 @@\n"
        "--- a/Trimmed.java\n+++ b/Trimmed.java\n@@ -5,2 +4,0 @@\n-gone\n-gone\n"
    )
    assert PLANNER.added_lines(diff) == {COVERED_SOURCE: {10, 11, 12, 33}}


def test_coverage_gaps_keep_changed_lines_no_test_ran_and_missed_branches() -> None:
    reports = PLANNER.report_lines(JACOCO_XML)
    changed = {
        COVERED_SOURCE: {10, 11, 12, 13, 20},
        "common/src/main/java/org/y/Bar.java": {1},
    }
    coverage = PLANNER.coverage_gaps(changed, reports)
    assert coverage.lines == {COVERED_SOURCE: [11, 20]}
    assert coverage.branches == {COVERED_SOURCE: [(12, 1, 2), (20, 2, 2)]}
    assert coverage.unreported == ["common/src/main/java/org/y/Bar.java"]
    assert (coverage.line_count, coverage.branch_count) == (2, 3)


def test_with_coverage_attaches_the_agent_before_the_phase() -> None:
    argv = ["mvn", "-B", "verify", "-pl", ":openmetadata-integration-tests"]
    assert PLANNER.with_coverage(argv, Path("/r/jacoco.exec")) == [
        "mvn", "-B", "org.jacoco:jacoco-maven-plugin:prepare-agent",
        "-Djacoco.destFile=/r/jacoco.exec", "verify", "-pl", ":openmetadata-integration-tests",
    ]


def test_the_summary_counts_coverage_gaps_and_the_details_list_them() -> None:
    plan = PLANNER.Plan(changed_files=[COVERED_SOURCE], scope="focused")
    coverage = PLANNER.Coverage(
        lines={COVERED_SOURCE: [3, 4, 5, 9]}, branches={COVERED_SOURCE: [(12, 1, 2)]}
    )
    summary = PLANNER.render_block(plan, [], "abc", "origin/main", False, coverage=coverage)
    details = PLANNER.render_details(plan, [], "abc", "origin/main", False, coverage)
    assert (
        "- Coverage (JaCoCo, unit tests and ITs): 4 changed lines and 1 branch no test ran, "
        "listed in the details; answer each in the test plan (E9) (focused run: tests outside "
        "its scope may cover more)." in summary
    )
    assert f"- `{COVERED_SOURCE}`: lines 3-5, 9; branches 12 (1 of 2 missed)" in details


def test_full_coverage_says_so() -> None:
    plan = PLANNER.Plan(changed_files=[COVERED_SOURCE])
    summary = PLANNER.render_block(
        plan, [], "abc", "origin/main", False, coverage=PLANNER.Coverage()
    )
    assert "every changed line and branch ran in a test." in summary


def test_no_gaps_with_a_missing_report_claims_only_the_reported_files() -> None:
    plan = PLANNER.Plan(changed_files=[COVERED_SOURCE])
    coverage = PLANNER.Coverage(unreported=["common/src/main/java/org/y/Bar.java"])
    summary = PLANNER.render_block(plan, [], "abc", "origin/main", False, coverage=coverage)
    assert (
        "every changed line and branch in the files with a report ran in a test "
        "(1 file with no report)." in summary
    )
