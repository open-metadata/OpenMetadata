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

"""Regression tests for .github/scripts/check_java_test_guardrails.py."""

from __future__ import annotations

import sys
import time
from pathlib import Path

import pytest

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import check_java_test_guardrails as guardrails


def _write(root: Path, rel: str, content: str) -> Path:
    path = root / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8")
    return path


def test_strip_comments_and_strings_ignores_commented_violations(
    tmp_path: Path,
) -> None:
    _write(
        tmp_path,
        "org/openmetadata/service/CleanTest.java",
        """
        package org.openmetadata.service;
        // Thread.sleep(1000); @Isolated Metrics.globalRegistry.clear();
        /*
         * Mockito.mockStatic(Entity.class);
         * static int counter = 0;
         */
        class CleanTest {
          private static final String DOC = "Thread.sleep(10) @Isolated";
          void ok() {}
        }
        """,
    )
    findings, _ = guardrails.scan_service_tests(tmp_path, excluded=set())
    assert all(not entries for entries in findings.values()), findings


def test_service_scan_catches_sleep_metrics_mock_static_locks_and_mutable_static(
    tmp_path: Path,
) -> None:
    _write(
        tmp_path,
        "org/openmetadata/service/BadServiceTest.java",
        """
        package org.openmetadata.service;
        import io.micrometer.core.instrument.Metrics;
        import org.junit.jupiter.api.TestMethodOrder;
        import org.junit.jupiter.api.parallel.Isolated;
        import org.mockito.Mockito;
        @Isolated
        @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
        class BadServiceTest {
          private static int sharedCounter = 0;
          void bad() throws Exception {
            Thread.sleep(50);
            Metrics.globalRegistry.clear();
            Mockito.mockStatic(Object.class);
          }
        }
        """,
    )
    findings, paths = guardrails.scan_service_tests(tmp_path, excluded=set())
    fqcn = "org.openmetadata.service.BadServiceTest"
    assert fqcn in findings["no_thread_sleep"]
    assert fqcn in findings["no_global_metrics_registry"]
    assert fqcn in findings["no_mock_static"]
    assert fqcn in findings["no_isolated_lock"]
    assert fqcn in findings["no_test_ordering"]
    assert fqcn in findings["no_mutable_static_fields"]

    errors = guardrails.compare_against_baseline(
        findings, {}, paths, "openmetadata-service", repo_root=tmp_path
    )
    assert len(errors) == 6
    baseline = {rule: {fqcn} for rule in findings}
    assert (
        guardrails.compare_against_baseline(
            findings, baseline, paths, "openmetadata-service", repo_root=tmp_path
        )
        == []
    )


def test_wildcard_micrometer_import_and_static_timeunit_sleep_are_detected(
    tmp_path: Path,
) -> None:
    _write(
        tmp_path,
        "org/openmetadata/service/WildcardAndStaticUnitTest.java",
        """
        package org.openmetadata.service;
        import io.micrometer.core.instrument.*;
        import static java.util.concurrent.TimeUnit.SECONDS;
        class WildcardAndStaticUnitTest {
          void bad() throws Exception {
            SECONDS.sleep(1);
            Metrics.globalRegistry.clear();
          }
        }
        """,
    )
    findings, _ = guardrails.scan_service_tests(tmp_path, excluded=set())
    fqcn = "org.openmetadata.service.WildcardAndStaticUnitTest"
    assert fqcn in findings["no_thread_sleep"]
    assert fqcn in findings["no_global_metrics_registry"]


def test_all_surefire_and_failsafe_test_naming_patterns_are_scanned(
    tmp_path: Path,
) -> None:
    for rel in (
        "org/openmetadata/service/TestPrefix.java",
        "org/openmetadata/service/PluralTests.java",
        "org/openmetadata/service/LegacyTestCase.java",
    ):
        _write(
            tmp_path,
            rel,
            "class X { void t() throws Exception { Thread.sleep(1); } }",
        )
    findings, _ = guardrails.scan_service_tests(tmp_path, excluded=set())
    assert findings["no_thread_sleep"] == {
        "org.openmetadata.service.TestPrefix",
        "org.openmetadata.service.PluralTests",
        "org.openmetadata.service.LegacyTestCase",
    }

    it_root = tmp_path / "it"
    for rel in (
        "org/openmetadata/it/ITPrefix.java",
        "org/openmetadata/it/LegacyITCase.java",
    ):
        _write(
            it_root,
            rel,
            """
            import static java.util.concurrent.TimeUnit.*;
            class Y { void t() throws Exception { MILLISECONDS.sleep(5); } }
            """,
        )
    it_findings, _ = guardrails.scan_it_tests(it_root, excluded=set())
    assert it_findings["no_thread_sleep"] == {
        "org.openmetadata.it.ITPrefix",
        "org.openmetadata.it.LegacyITCase",
    }


def test_it_scan_catches_shared_entities_base_entity_it_service_pkg_and_nested_isolation(
    tmp_path: Path,
) -> None:
    _write(
        tmp_path,
        "org/openmetadata/it/tests/IntermediateEntityIT.java",
        """
        package org.openmetadata.it.tests;
        abstract class IntermediateEntityIT extends BaseEntityIT {}
        """,
    )
    _write(
        tmp_path,
        "org/openmetadata/it/tests/NewEntityIT.java",
        """
        package org.openmetadata.it.tests;
        class NewEntityIT extends IntermediateEntityIT {
          void t() {
            SharedEntities.instance();
          }
        }
        """,
    )
    _write(
        tmp_path,
        "org/openmetadata/service/leak/PackagePrivateIT.java",
        """
        package org.openmetadata.service.leak;
        import org.junit.jupiter.api.Nested;
        import org.junit.jupiter.api.parallel.Isolated;
        class PackagePrivateIT {
          private static final String PATH = "/v1/rdf/sparql/agent";
          @Nested
          @Isolated
          class OnlyNestedIsolated {}
        }
        """,
    )
    _write(
        tmp_path,
        "org/openmetadata/it/tests/IsolatedAgentIT.java",
        """
        package org.openmetadata.it.tests;
        import org.junit.jupiter.api.parallel.Isolated;
        @Isolated
        class IsolatedAgentIT {
          private static final String PATH = "/v1/rdf/sparql/agent";
        }
        """,
    )
    _write(
        tmp_path,
        "org/openmetadata/it/tests/RunsAloneAgentIT.java",
        """
        package org.openmetadata.it.tests;
        import org.junit.jupiter.api.Tag;
        import org.openmetadata.it.util.TestLane;
        @Tag(TestLane.RDF)
        @Tag(TestLane.SERIAL)
        class RunsAloneAgentIT {
          private static final String PATH = "/v1/rdf/sparql/agent";
        }
        """,
    )
    findings, paths = guardrails.scan_it_tests(tmp_path, excluded=set())
    assert "org.openmetadata.it.tests.NewEntityIT" in findings["no_new_base_entity_it"]
    assert "org.openmetadata.it.tests.NewEntityIT" in findings["no_shared_entities"]
    assert (
        "org.openmetadata.service.leak.PackagePrivateIT"
        in findings["no_it_in_service_package"]
    )
    # An agent caller runs alone through its lane tags; @Isolated no longer satisfies the rule.
    assert findings["rdf_agent_sparql_requires_isolation"] == {
        "org.openmetadata.service.leak.PackagePrivateIT",
        "org.openmetadata.it.tests.IsolatedAgentIT",
    }
    baseline = {
        rule: {"org.openmetadata.service.leak.PackagePrivateIT"} for rule in findings
    }
    errors = guardrails.compare_against_baseline(
        findings, baseline, paths, "openmetadata-integration-tests", repo_root=tmp_path
    )
    assert any("rdf_agent_sparql_requires_isolation" in err for err in errors)


def test_it_lock_on_a_named_shared_resource_is_allowed_and_any_other_lock_is_not(
    tmp_path: Path,
) -> None:
    _write(
        tmp_path,
        "org/openmetadata/it/util/SharedResourceLocks.java",
        """
        package org.openmetadata.it.util;
        public final class SharedResourceLocks {
          public static final String ROLE_POLICIES = "role:policies";
        }
        """,
    )
    header = "package org.openmetadata.it.tests;\n"
    classes = {
        "NamedIT": "@ResourceLock(\n    value = SharedResourceLocks.ROLE_POLICIES,\n"
        "    mode = ResourceAccessMode.READ)\nclass NamedIT {}",
        "UnknownConstantIT": "@ResourceLock(SharedResourceLocks.NOT_DECLARED)\n"
        "class UnknownConstantIT {}",
        "RawKeyIT": '@ResourceLock("role:policies")\nclass RawKeyIT {}',
        "GlobalIT": "@ResourceLock(Resources.GLOBAL)\nclass GlobalIT {}",
        "IsolatedIT": "@Isolated\nclass IsolatedIT {}",
        "SameThreadIT": "@Execution(ExecutionMode.SAME_THREAD)\nclass SameThreadIT {}",
    }
    for name, body in classes.items():
        _write(tmp_path, f"org/openmetadata/it/tests/{name}.java", header + body)

    findings, _ = guardrails.scan_it_tests(tmp_path, excluded=set())

    assert findings["no_isolated_lock"] == {
        f"org.openmetadata.it.tests.{name}" for name in classes if name != "NamedIT"
    }


def test_it_may_use_entity_constants_but_nothing_else_from_the_server(
    tmp_path: Path,
) -> None:
    header = "package org.openmetadata.it.tests;\n"
    classes = {
        "ConstantsIT": "import org.openmetadata.service.Entity;\n"
        "import static org.openmetadata.service.Entity.FIELD_OWNERS;\n"
        "class ConstantsIT { String type = Entity.TABLE; }",
        "ClientOnlyIT": "import org.openmetadata.sdk.client.OpenMetadataClient;\n"
        "class ClientOnlyIT {}",
        "EntityCallIT": "import org.openmetadata.service.Entity;\n"
        "class EntityCallIT { Object jdbi = Entity.getJdbi(); }",
        "EntityMethodImportIT": "import static org.openmetadata.service.Entity.getEntity;\n"
        "class EntityMethodImportIT {}",
        "RepositoryIT": "import org.openmetadata.service.jdbi3.EntityRepository;\n"
        "class RepositoryIT {}",
        "WildcardIT": "import org.openmetadata.service.*;\nclass WildcardIT {}",
        "FullNameCallIT": "class FullNameCallIT {\n"
        "  Object jdbi = org.openmetadata.service.Entity.getJdbi(); }",
        "FullNameConstantIT": "class FullNameConstantIT {\n"
        "  String type = org.openmetadata.service.Entity.TABLE; }",
        "MethodReferenceIT": "import org.openmetadata.service.Entity;\n"
        "class MethodReferenceIT { Supplier<?> jdbi = Entity::getJdbi; }",
        "CommentOnlyIT": "import org.openmetadata.service.Entity;\n"
        "class CommentOnlyIT {\n"
        "  // Entity.getSearchRepository() is null here, see org.openmetadata.service.jdbi3\n"
        "  String note = \"org.openmetadata.service.Entity.getJdbi()\";\n"
        "  String type = Entity.TABLE; }",
    }
    for name, body in classes.items():
        _write(tmp_path, f"org/openmetadata/it/tests/{name}.java", header + body)
    _write(
        tmp_path,
        "org/openmetadata/service/jdbi3/InServicePackageIT.java",
        "package org.openmetadata.service.jdbi3;\nclass InServicePackageIT {}",
    )

    findings, _ = guardrails.scan_it_tests(tmp_path, excluded=set())

    assert findings["no_service_internals"] == {
        "org.openmetadata.it.tests.EntityCallIT",
        "org.openmetadata.it.tests.EntityMethodImportIT",
        "org.openmetadata.it.tests.FullNameCallIT",
        "org.openmetadata.it.tests.MethodReferenceIT",
        "org.openmetadata.it.tests.RepositoryIT",
        "org.openmetadata.it.tests.WildcardIT",
        "org.openmetadata.service.jdbi3.InServicePackageIT",
    }


def test_it_shared_resource_locks_are_a_closed_list(tmp_path: Path) -> None:
    _write(
        tmp_path,
        "org/openmetadata/it/util/SharedResourceLocks.java",
        """
        package org.openmetadata.it.util;
        public final class SharedResourceLocks {
          public static final String ROLE_POLICIES = "role:policies";
          public static final String NEW_RESOURCE = "new:resource";
        }
        """,
    )
    findings, paths = guardrails.scan_it_tests(tmp_path, excluded=set())
    assert findings["shared_resource_locks"] == {"ROLE_POLICIES", "NEW_RESOURCE"}

    errors = guardrails.compare_against_baseline(
        findings,
        {"shared_resource_locks": {"ROLE_POLICIES"}},
        paths,
        "openmetadata-integration-tests",
        repo_root=tmp_path,
    )
    assert len(errors) == 1
    assert "NEW_RESOURCE" in errors[0] and "SharedResourceLocks.java" in errors[0]


def test_it_scan_sees_a_nested_generic_bound_and_an_inherited_shared_entities_accessor(
    tmp_path: Path,
) -> None:
    _write(
        tmp_path,
        "org/openmetadata/it/tests/BaseEntityIT.java",
        """
        package org.openmetadata.it.tests;
        public abstract class BaseEntityIT<T, K> {
          protected SharedEntities shared() { return null; }
        }
        """,
    )
    # A bound with its own type argument once hid the extends clause behind it.
    _write(
        tmp_path,
        "org/openmetadata/it/tests/BaseServiceIT.java",
        """
        package org.openmetadata.it.tests;
        public abstract class BaseServiceIT<T extends EntityInterface<?>, K extends CreateEntity>
            extends BaseEntityIT<T, K> {}
        """,
    )
    _write(
        tmp_path,
        "org/openmetadata/it/tests/NewServiceIT.java",
        """
        package org.openmetadata.it.tests;
        public class NewServiceIT extends BaseServiceIT<Service, CreateService> {
          void t() {
            useTag(shared().PII_SENSITIVE_TAG_LABEL);
          }
        }
        """,
    )
    findings, _ = guardrails.scan_it_tests(tmp_path, excluded=set())
    new_service = "org.openmetadata.it.tests.NewServiceIT"
    assert {new_service, "org.openmetadata.it.tests.BaseServiceIT"} <= findings[
        "no_new_base_entity_it"
    ]
    # NewServiceIT never names SharedEntities: it reaches it through the inherited shared().
    assert new_service in findings["no_shared_entities"]


def test_it_serial_lane_counts_tagged_classes_and_the_classes_that_inherit_the_tag(
    tmp_path: Path,
) -> None:
    _write(
        tmp_path,
        "org/openmetadata/it/tests/BaseSerialIT.java",
        """
        package org.openmetadata.it.tests;
        @Tag(TestLane.SERIAL)
        public abstract class BaseSerialIT {}
        """,
    )
    _write(
        tmp_path,
        "org/openmetadata/it/tests/ChildIT.java",
        "package org.openmetadata.it.tests;\nclass ChildIT extends BaseSerialIT {}\n",
    )
    # A tag on a nested class does not move the top-level class to the serial lane.
    _write(
        tmp_path,
        "org/openmetadata/it/tests/ConcurrentIT.java",
        """
        package org.openmetadata.it.tests;
        class ConcurrentIT {
          @Tag(TestLane.SERIAL)
          @Nested
          class Inner {}
        }
        """,
    )
    findings, paths = guardrails.scan_it_tests(tmp_path, excluded=set())
    assert findings["serial_lane"] == {
        "org.openmetadata.it.tests.BaseSerialIT",
        "org.openmetadata.it.tests.ChildIT",
    }

    errors = guardrails.compare_against_baseline(
        findings,
        {"serial_lane": {"org.openmetadata.it.tests.BaseSerialIT"}},
        paths,
        "openmetadata-integration-tests",
        repo_root=tmp_path,
    )
    assert len(errors) == 1 and "ChildIT" in errors[0], errors


def test_a_baseline_entry_without_a_current_finding_fails(tmp_path: Path) -> None:
    errors = guardrails.compare_against_baseline(
        {"no_thread_sleep": {"org.openmetadata.it.tests.StillSleepsIT"}},
        {
            "no_thread_sleep": {
                "org.openmetadata.it.tests.StillSleepsIT",
                "org.openmetadata.it.tests.FixedIT",
            }
        },
        {},
        "openmetadata-integration-tests",
        repo_root=tmp_path,
    )
    assert len(errors) == 1, errors
    assert "FixedIT" in errors[0] and "no longer violates" in errors[0]


def test_mutable_static_field_matcher_is_linear_on_adversarial_input() -> None:
    adversarial = "public" + "\t\tpublic" * 500 + "\n"
    start = time.monotonic()
    assert not guardrails.has_mutable_static_field(adversarial)
    assert time.monotonic() - start < 0.5


def test_load_baseline_fails_loudly_when_file_missing(tmp_path: Path) -> None:
    with pytest.raises(FileNotFoundError, match="missing.json"):
        guardrails.load_baseline(tmp_path / "missing.json")


def test_repo_baselines_are_valid_and_pass_current_tree() -> None:
    assert guardrails.main(["--module", "all"]) == 0
