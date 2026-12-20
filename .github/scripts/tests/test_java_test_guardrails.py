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
from pathlib import Path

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
    # Baseline grandfathers existing classes, so zero new violations when listed.
    baseline = {rule: {fqcn} for rule in findings}
    assert (
        guardrails.compare_against_baseline(
            findings, baseline, paths, "openmetadata-service", repo_root=tmp_path
        )
        == []
    )


def test_it_scan_catches_shared_entities_base_entity_it_service_pkg_and_unisolated_rdf_agent(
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
        class PackagePrivateIT {
          private static final String PATH = "/v1/rdf/sparql/agent";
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
    findings, paths = guardrails.scan_it_tests(tmp_path, excluded=set())
    assert "org.openmetadata.it.tests.NewEntityIT" in findings["no_new_base_entity_it"]
    assert "org.openmetadata.it.tests.NewEntityIT" in findings["no_shared_entities"]
    assert (
        "org.openmetadata.service.leak.PackagePrivateIT"
        in findings["no_it_in_service_package"]
    )
    assert findings["rdf_agent_sparql_requires_isolation"] == {
        "org.openmetadata.service.leak.PackagePrivateIT"
    }
    # rdf_agent_sparql_requires_isolation cannot be baselined away.
    baseline = {
        rule: {"org.openmetadata.service.leak.PackagePrivateIT"} for rule in findings
    }
    errors = guardrails.compare_against_baseline(
        findings, baseline, paths, "openmetadata-integration-tests", repo_root=tmp_path
    )
    assert any("rdf_agent_sparql_requires_isolation" in err for err in errors)


def test_repo_baselines_are_valid_and_pass_current_tree() -> None:
    assert guardrails.main(["--module", "all"]) == 0
