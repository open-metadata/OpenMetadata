#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Checks on the test inventory that maps each test file to its import layer."""

import ast
import csv
import subprocess
import sys
from pathlib import Path
from textwrap import dedent

import pytest

from ingestion.scripts.python_test_inventory import classify_test, collect_test_functions, inventory, summarize

IMPORTLINTER = """
[importlinter]
root_packages =
    metadata

[importlinter:contract:layers]
name = Ingestion layers
type = layers
containers =
    metadata
layers =
    workflow : cli
    ingestion.source
    profiler : sampler
    utils : core
    generated
"""


@pytest.fixture
def ingestion(tmp_path: Path) -> Path:
    root = tmp_path / "ingestion"
    (root / ".importlinter").parent.mkdir(parents=True)
    (root / ".importlinter").write_text(IMPORTLINTER)
    for package in ("workflow", "profiler", "utils", "ingestion/source/database/mysql"):
        (root / "src/metadata" / package).mkdir(parents=True)
    return root


def write_test(root: Path, relative: str, body: str) -> None:
    path = root / "tests" / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(dedent(body))


def rows_by_path(root: Path) -> dict[str, dict]:
    return {row["path"]: row for row in inventory(root)}


def test_owner_is_the_highest_layer_the_test_imports(ingestion):
    write_test(
        ingestion,
        "unit/test_mysql.py",
        """
        from metadata.generated.schema.entity.data.table import Table
        from metadata.utils.fqn import build
        from metadata.ingestion.source.database.mysql.metadata import MysqlSource

        def test_it():
            assert MysqlSource(Table, build) == 1
        """,
    )
    row = rows_by_path(ingestion)["unit/test_mysql.py"]
    assert row["owner"] == "ingestion.source.database.mysql"
    assert row["layer"] == "ingestion.source"
    assert row["expected_dir"] == "unit/ingestion/source/database/mysql"
    assert row["status"] == "misplaced"


def test_test_under_its_mirrored_package_directory_is_placed(ingestion):
    write_test(
        ingestion,
        "unit/profiler/metrics/test_mean.py",
        """
        import metadata.profiler.metrics.mean as mean

        def test_mean():
            assert mean.compute([1, 3]) == 2
        """,
    )
    row = rows_by_path(ingestion)["unit/profiler/metrics/test_mean.py"]
    assert (row["owner"], row["status"]) == ("profiler", "placed")


def test_shared_connector_module_owns_at_connector_type_level(ingestion):
    write_test(
        ingestion,
        "integration/test_common.py",
        """
        from metadata.ingestion.source.database.common_db_source import CommonDbSourceService

        def test_common():
            assert CommonDbSourceService.name == "x"
        """,
    )
    row = rows_by_path(ingestion)["integration/test_common.py"]
    assert row["owner"] == "ingestion.source.database"
    assert row["expected_dir"] == "integration/ingestion/source/database"


def test_sibling_packages_in_one_layer_are_ambiguous(ingestion):
    write_test(
        ingestion,
        "unit/test_both.py",
        """
        from metadata.profiler.api import ProfilerWorkflow
        from metadata.sampler.sampler import Sampler

        def test_both():
            assert ProfilerWorkflow(Sampler) == 1
        """,
    )
    row = rows_by_path(ingestion)["unit/test_both.py"]
    assert row["status"] == "ambiguous"
    assert row["owner"] == "profiler sampler"


def test_connector_beats_its_shared_base_in_the_same_layer(ingestion):
    write_test(
        ingestion,
        "unit/test_mysql_base.py",
        """
        from metadata.ingestion.source.database.common_db_source import CommonDbSourceService
        from metadata.ingestion.source.database.mysql.metadata import MysqlSource

        def test_it():
            assert issubclass(MysqlSource, CommonDbSourceService)
        """,
    )
    row = rows_by_path(ingestion)["unit/test_mysql_base.py"]
    assert row["owner"] == "ingestion.source.database.mysql"


def test_connector_driven_through_a_workflow_is_owned_by_the_connector_its_directory_names(ingestion):
    write_test(
        ingestion,
        "integration/mysql/test_metadata.py",
        """
        from metadata.generated.schema.entity.data.table import Table
        from metadata.workflow.metadata import MetadataWorkflow

        def test_ingest():
            assert MetadataWorkflow.create({"type": "mysql"}).run() == [Table]
        """,
    )
    row = rows_by_path(ingestion)["integration/mysql/test_metadata.py"]
    assert row["owner"] == "ingestion.source.database.mysql"
    assert row["status"] == "misplaced"


def test_workflow_test_using_a_connector_stays_in_its_workflow_directory(ingestion):
    write_test(
        ingestion,
        "unit/workflow/test_base.py",
        """
        from metadata.ingestion.source.database.mysql.metadata import MysqlSource
        from metadata.workflow.base import BaseWorkflow

        def test_steps():
            assert BaseWorkflow(MysqlSource).steps == []
        """,
    )
    row = rows_by_path(ingestion)["unit/workflow/test_base.py"]
    assert (row["owner"], row["status"]) == ("workflow", "placed")


def test_sibling_import_does_not_unplace_a_test_in_one_siblings_directory(ingestion):
    write_test(
        ingestion,
        "unit/profiler/test_with_sampler.py",
        """
        from metadata.profiler.api import ProfilerWorkflow
        from metadata.sampler.sampler import Sampler

        def test_both():
            assert ProfilerWorkflow(Sampler) == 1
        """,
    )
    row = rows_by_path(ingestion)["unit/profiler/test_with_sampler.py"]
    assert (row["owner"], row["status"], row["also"]) == ("profiler", "placed", "sampler")


def test_directory_naming_a_layer_owns_a_test_that_imports_only_lower_layers(ingestion):
    write_test(
        ingestion,
        "integration/core/test_fixture_client.py",
        """
        from metadata.generated.schema.entity.data.table import Table

        def test_get(metadata):
            assert metadata.get_by_name(Table, "t").name == "t"
        """,
    )
    row = rows_by_path(ingestion)["integration/core/test_fixture_client.py"]
    assert (row["owner"], row["status"]) == ("core", "placed")


def test_nested_directory_named_like_a_layer_does_not_claim_the_test(ingestion):
    write_test(
        ingestion,
        "unit/observability/profiler/source/test_profiler_source.py",
        """
        from metadata.profiler.source.metadata import ProfilerSource

        def test_source():
            assert ProfilerSource.name == "x"
        """,
    )
    row = rows_by_path(ingestion)["unit/observability/profiler/source/test_profiler_source.py"]
    assert row["owner"] == "profiler"


def test_nested_directory_named_like_an_entrypoint_does_not_claim_the_test(ingestion):
    write_test(
        ingestion,
        "unit/observability/cli/test_metric_cli.py",
        """
        from metadata.profiler.metrics.registry import Metrics

        def test_metric():
            assert Metrics.MEAN.name == "mean"
        """,
    )
    assert rows_by_path(ingestion)["unit/observability/cli/test_metric_cli.py"]["owner"] == "profiler"


def test_connector_directory_wins_over_a_root_source_module_and_a_workflow_import(ingestion):
    write_test(
        ingestion,
        "integration/mysql/test_connection.py",
        """
        from metadata.ingestion.source.connections import get_connection
        from metadata.workflow.metadata import MetadataWorkflow

        def test_ingest():
            assert MetadataWorkflow.create({"type": "mysql"}).run() == [get_connection]
        """,
    )
    row = rows_by_path(ingestion)["integration/mysql/test_connection.py"]
    assert row["owner"] == "ingestion.source.database.mysql"


def test_layer_directory_under_the_legacy_metadata_directory_still_counts(ingestion):
    write_test(
        ingestion,
        "unit/metadata/core/test_fixture_client.py",
        """
        from metadata.generated.schema.entity.data.table import Table

        def test_get(metadata):
            assert metadata.get_by_name(Table, "t").name == "t"
        """,
    )
    assert rows_by_path(ingestion)["unit/metadata/core/test_fixture_client.py"]["owner"] == "core"


def test_shared_root_connector_module_used_as_a_fixture_does_not_own_the_test(ingestion):
    write_test(
        ingestion,
        "unit/observability/test_profiler_types.py",
        """
        from metadata.ingestion.source import sqa_types
        from metadata.profiler.metrics.registry import Metrics

        def test_metric():
            assert Metrics.MEAN(sqa_types.SQAMap).name() == "mean"
        """,
    )
    assert rows_by_path(ingestion)["unit/observability/test_profiler_types.py"]["owner"] == "profiler"


def test_directory_naming_an_imported_package_keeps_the_test_over_a_higher_import(ingestion):
    write_test(
        ingestion,
        "unit/profiler/test_profiler_workflow.py",
        """
        from metadata.profiler.api.models import ProfilerProcessorConfig
        from metadata.workflow.profiler import ProfilerWorkflow

        def test_config():
            assert ProfilerWorkflow(ProfilerProcessorConfig()).steps == []
        """,
    )
    row = rows_by_path(ingestion)["unit/profiler/test_profiler_workflow.py"]
    assert (row["owner"], row["status"]) == ("profiler", "placed")


def test_file_without_metadata_imports_is_unclassified(ingestion):
    write_test(
        ingestion,
        "unit/test_plain.py",
        """
        import json

        def test_plain():
            assert json.loads("1") == 1
        """,
    )
    assert rows_by_path(ingestion)["unit/test_plain.py"]["status"] == "unclassified"


def test_assertion_smells_are_counted_per_test_function(ingestion):
    write_test(
        ingestion,
        "unit/utils/test_smells.py",
        """
        from unittest import TestCase
        from unittest.mock import MagicMock, patch

        import pytest

        from metadata.utils import fqn


        def test_none():
            fqn.build()


        def test_mock_only():
            client = MagicMock()
            fqn.build(client)
            client.get.assert_called_once_with("x")


        def test_weak_only():
            result = fqn.build()
            assert result is not None
            assert result


        @patch("metadata.utils.a")
        @patch("metadata.utils.b")
        def test_heavy_mock(a, b):
            with patch("metadata.core.c"):
                assert fqn.build() == "x"


        def test_raises():
            with pytest.raises(ValueError):
                fqn.build()


        def test_delegated():
            assert_built(fqn.build())


        class TestCaseStyle(TestCase):
            def test_strong(self):
                self.assertEqual(fqn.build(), "x")

            def test_weak(self):
                self.assertIsNotNone(fqn.build())

            def test_true_of_a_comparison(self):
                self.assertTrue(fqn.build() == "x")


        def test_not_flag():
            failed = fqn.build()
            assert not failed
        """,
    )
    row = rows_by_path(ingestion)["unit/utils/test_smells.py"]
    assert row["tests"] == 10
    assert row["no_assertion"] == 1
    assert row["mock_only"] == 1
    assert row["weak_only"] == 3
    assert row["heavy_mock"] == 1


def test_assertion_strength_follows_the_asserted_expression_not_the_call_name():
    tree = ast.parse(
        dedent(
            """
            class TestFlags(TestCase):
                def test_true_of_comparison(self):
                    self.assertTrue(build() == "x")

                def test_false_of_name(self):
                    self.assertFalse(failed)

            def test_not_name():
                assert not failed

            def test_not_comparison():
                assert not build() == "x"
            """
        )
    )
    assert [classify_test(function) for function in collect_test_functions(tree)] == [
        set(),
        {"weak_only"},
        {"weak_only"},
        set(),
    ]


def test_summary_counts_files_by_status_and_layer(ingestion):
    write_test(ingestion, "unit/test_plain.py", "def test_plain():\n    assert 1 == 1\n")
    write_test(
        ingestion,
        "unit/utils/test_fqn.py",
        "from metadata.utils import fqn\n\ndef test_fqn():\n    assert fqn.build() == 'x'\n",
    )
    summary = summarize(inventory(ingestion))
    assert "| placed | 1 |" in summary
    assert "| unclassified | 1 |" in summary
    assert "| utils | 1 | 1 | 0 | 0 |" in summary


def test_overlay_edition_is_classified_against_both_source_trees(ingestion, tmp_path):
    extension = tmp_path / "extension"
    (extension / "src/metadata/ingestion/source/database/sapbw").mkdir(parents=True)
    write_test(
        extension,
        "unit/sapbw/test_sapbw.py",
        """
        from metadata.workflow.metadata import MetadataWorkflow

        def test_ingest():
            assert MetadataWorkflow.create({"type": "sapbw"}).run() == []
        """,
    )
    rows = inventory(ingestion, tests_root=extension / "tests", sources=[extension / "src/metadata"])
    assert [(row["path"], row["owner"]) for row in rows] == [
        ("unit/sapbw/test_sapbw.py", "ingestion.source.database.sapbw")
    ]


def test_cli_writes_csv_and_prints_the_summary(ingestion, tmp_path):
    write_test(
        ingestion,
        "unit/utils/test_fqn.py",
        "from metadata.utils import fqn\n\ndef test_fqn():\n    assert fqn.build() == 'x'\n",
    )
    output = tmp_path / "inventory.csv"
    script = Path(__file__).resolve().parents[2] / "scripts/python_test_inventory.py"
    result = subprocess.run(
        [sys.executable, str(script), "--root", str(ingestion), "--csv", str(output)],
        check=True,
        capture_output=True,
        text=True,
    )
    assert "| placed | 1 |" in result.stdout
    with output.open() as stream:
        assert [row["path"] for row in csv.DictReader(stream)] == ["unit/utils/test_fqn.py"]


def test_smell_check_fails_only_when_a_file_gains_smells(ingestion, tmp_path):
    write_test(
        ingestion, "unit/utils/test_fqn.py", "from metadata.utils import fqn\n\ndef test_fqn():\n    fqn.build()\n"
    )
    baseline = tmp_path / "baseline.json"
    script = Path(__file__).resolve().parents[2] / "scripts/python_test_inventory.py"

    def run(*args: str) -> subprocess.CompletedProcess:
        return subprocess.run(
            [sys.executable, str(script), "--root", str(ingestion), *args], capture_output=True, text=True, check=False
        )

    assert run("--write-baseline", str(baseline)).returncode == 0
    assert run("--check", str(baseline)).returncode == 0
    write_test(
        ingestion,
        "unit/utils/test_new.py",
        "from metadata.utils import fqn\n\ndef test_new():\n    assert fqn.build() is not None\n",
    )
    result = run("--check", str(baseline))
    assert result.returncode == 1
    assert "unit/utils/test_new.py: weak_only 0 -> 1" in result.stdout
    write_test(
        ingestion,
        "unit/utils/test_new.py",
        "from metadata.utils import fqn\n\ndef test_new():\n    assert fqn.build() == 'x'\n",
    )
    write_test(
        ingestion,
        "unit/utils/test_fqn.py",
        "from metadata.utils import fqn\n\ndef test_fqn():\n    assert fqn.build() == 'x'\n",
    )
    assert run("--check", str(baseline)).returncode == 0


def test_conftest_importing_a_connector_outside_its_directory_fails_the_check(ingestion, tmp_path):
    write_test(
        ingestion,
        "unit/utils/test_fqn.py",
        "from metadata.utils import fqn\n\ndef test_fqn():\n    assert fqn.x == 1\n",
    )
    connector_import = "from metadata.ingestion.source.database.mysql.metadata import MysqlSource\n"
    write_test(ingestion, "unit/ingestion/source/database/mysql/conftest.py", connector_import)
    baseline = tmp_path / "baseline.json"
    script = Path(__file__).resolve().parents[2] / "scripts/python_test_inventory.py"

    def run(*args: str) -> subprocess.CompletedProcess:
        return subprocess.run(
            [sys.executable, str(script), "--root", str(ingestion), *args], capture_output=True, text=True, check=False
        )

    assert run("--write-baseline", str(baseline)).returncode == 0
    assert run("--check", str(baseline)).returncode == 0
    write_test(ingestion, "unit/workflow/conftest.py", connector_import)
    result = run("--check", str(baseline))
    assert result.returncode == 1
    assert "unit/workflow/conftest.py: imports ingestion.source.database.mysql" in result.stdout


def test_only_functions_pytest_collects_are_counted():
    tree = ast.parse(
        dedent(
            """
            import pytest
            from unittest import TestCase

            class OverrideConnection:
                def test_connection(self):
                    pass

            @pytest.fixture
            def test_connection():
                return 1

            class TestCollected:
                def test_one(self):
                    assert 1 == 1

            class Legacy(TestCase):
                def test_two(self):
                    self.assertEqual(1, 1)

            def test_three():
                assert 1 == 1
            """
        )
    )
    assert [function.name for function in collect_test_functions(tree)] == ["test_one", "test_two", "test_three"]


def test_smell_totals_may_not_grow_over_the_base_baseline_even_when_the_baseline_is_rewritten(ingestion, tmp_path):
    write_test(
        ingestion,
        "unit/utils/test_fqn.py",
        "from metadata.utils import fqn\n\ndef test_fqn():\n    assert fqn.build() == 'x'\n",
    )
    base = tmp_path / "base.json"
    script = Path(__file__).resolve().parents[2] / "scripts/python_test_inventory.py"

    def run(*args: str) -> subprocess.CompletedProcess:
        return subprocess.run(
            [sys.executable, str(script), "--root", str(ingestion), *args], capture_output=True, text=True, check=False
        )

    assert run("--write-baseline", str(base)).returncode == 0
    write_test(
        ingestion, "unit/utils/test_new.py", "from metadata.utils import fqn\n\ndef test_new():\n    fqn.build()\n"
    )
    rewritten = tmp_path / "rewritten.json"
    run("--write-baseline", str(rewritten))
    result = run("--check", str(rewritten), "--check-total", str(base))
    assert result.returncode == 1
    assert "no_assertion total 0 -> 1" in result.stdout
