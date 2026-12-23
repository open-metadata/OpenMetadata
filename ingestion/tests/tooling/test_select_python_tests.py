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
"""Checks on affected-test selection for the ingestion unit and integration suites."""

import subprocess
import sys
from pathlib import Path
from textwrap import dedent

import pytest

from ingestion.scripts.select_python_tests import select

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
ignore_imports =
    metadata.config.settings -> metadata
    metadata.utils.helpers -> metadata.ingestion.source.database.column_helpers
"""


@pytest.fixture
def repo(tmp_path: Path) -> Path:
    ingestion = tmp_path / "ingestion"
    ingestion.mkdir()
    (ingestion / ".importlinter").write_text(IMPORTLINTER)
    sources = {
        "workflow/metadata.py": "",
        "profiler/api.py": "",
        "sampler/sampler.py": "",
        "utils/fqn.py": "",
        "ingestion/source/database/column_helpers.py": "",
        "ingestion/source/database/mysql/metadata.py": "",
        "ingestion/source/database/mariadb/metadata.py": "from metadata.ingestion.source.database.mysql.metadata import X\n",
        "ingestion/source/database/postgres/metadata.py": "",
        "ingestion/source/dashboard/looker/metadata.py": "",
        "sampler/models.py": "",
        "sampler/databricks_sampler.py": "from metadata.ingestion.source.database.postgres.metadata import X\n",
        "utils/client.py": "from metadata.sampler.models import Y\n",
    }
    for path, text in sources.items():
        (ingestion / "src/metadata" / path).parent.mkdir(parents=True, exist_ok=True)
        (ingestion / "src/metadata" / path).write_text(text)
    tests = {
        "unit/ingestion/source/database/mysql/test_mysql.py": "metadata.ingestion.source.database.mysql.metadata",
        "unit/ingestion/source/database/mariadb/test_mariadb.py": "metadata.ingestion.source.database.mariadb.metadata",
        "unit/ingestion/source/database/postgres/test_postgres.py": "metadata.ingestion.source.database.postgres.metadata",
        "unit/ingestion/source/dashboard/looker/test_looker.py": "metadata.ingestion.source.dashboard.looker.metadata",
        "unit/workflow/test_workflow.py": "metadata.workflow.metadata",
        "unit/profiler/test_profiler.py": "metadata.profiler.api",
        "unit/sampler/test_sampler.py": "metadata.sampler.sampler",
        "unit/utils/test_fqn.py": "metadata.utils.fqn",
        "unit/utils/test_mysql_fqn.py": "metadata.ingestion.source.database.mysql.metadata\nimport metadata.utils.fqn",
        "integration/ingestion/source/database/mysql/test_mysql_it.py": "metadata.workflow.metadata",
        "unit/utils/test_client.py": "metadata.utils.client",
        "unit/sampler/test_databricks_sampler.py": "metadata.sampler.databricks_sampler",
        "unit/ingestion/source/database/postgres/test_postgres_lineage.py": "ingestion.tests.unit.ingestion.source.database.postgres.test_postgres",
    }
    for path, module in tests.items():
        test = ingestion / "tests" / path
        test.parent.mkdir(parents=True, exist_ok=True)
        test.write_text(f"import {module}\n\ndef test_it():\n    assert True\n")
    (ingestion / "tests/unit/ingestion/source/database/mysql/conftest.py").write_text("")
    (ingestion / "tests/unit/resources/datasets").mkdir(parents=True)
    (ingestion / "tests/unit/resources/datasets/glue.json").write_text("{}")
    return tmp_path


def selected(repo: Path, *changed: str) -> set[str]:
    result = select(repo, list(changed))
    assert not result.everything, result.reasons
    return set(result.tests)


def test_connector_change_selects_its_tests_its_importers_and_entrypoints(repo):
    assert selected(repo, "ingestion/src/metadata/ingestion/source/database/mysql/metadata.py") == {
        "unit/ingestion/source/database/mysql/test_mysql.py",
        "unit/ingestion/source/database/mariadb/test_mariadb.py",
        "unit/utils/test_mysql_fqn.py",
        "unit/workflow/test_workflow.py",
        "integration/ingestion/source/database/mysql/test_mysql_it.py",
    }


def test_resource_file_in_a_connector_selects_that_connector(repo):
    tests = selected(repo, "ingestion/src/metadata/ingestion/source/dashboard/looker/queries.sql")
    assert "unit/ingestion/source/dashboard/looker/test_looker.py" in tests
    assert "unit/ingestion/source/database/mysql/test_mysql.py" not in tests


def test_shared_connector_type_module_selects_every_connector_of_that_type(repo):
    tests = selected(repo, "ingestion/src/metadata/ingestion/source/database/common_db_source.py")
    assert {
        "unit/ingestion/source/database/mysql/test_mysql.py",
        "unit/ingestion/source/database/mariadb/test_mariadb.py",
        "unit/ingestion/source/database/postgres/test_postgres.py",
    } <= tests
    assert "unit/ingestion/source/dashboard/looker/test_looker.py" not in tests


def test_framework_change_selects_its_layer_and_every_higher_layer(repo):
    tests = selected(repo, "ingestion/src/metadata/profiler/api.py")
    assert {
        "unit/profiler/test_profiler.py",
        "unit/sampler/test_sampler.py",
        "unit/ingestion/source/dashboard/looker/test_looker.py",
        "unit/workflow/test_workflow.py",
    } <= tests
    assert "unit/utils/test_fqn.py" not in tests


def test_changed_test_and_helper_directory_are_selected(repo):
    assert selected(
        repo,
        "ingestion/tests/unit/utils/test_fqn.py",
        "ingestion/tests/unit/ingestion/source/database/mysql/conftest.py",
    ) == {"unit/utils/test_fqn.py", "unit/ingestion/source/database/mysql/test_mysql.py"}


def test_deleting_an_imported_test_module_selects_its_importers(repo):
    (repo / "ingestion/tests/unit/ingestion/source/database/postgres/test_postgres.py").unlink()
    tests = selected(repo, "ingestion/tests/unit/ingestion/source/database/postgres/test_postgres.py")
    assert "unit/ingestion/source/database/postgres/test_postgres_lineage.py" in tests


def test_deleting_a_test_nothing_imports_runs_everything_rather_than_nothing(repo):
    result = select(repo, ["ingestion/tests/unit/utils/test_removed.py"])
    assert result.everything


def test_a_module_imported_by_name_in_a_string_is_followed(repo):
    test = repo / "ingestion/tests/unit/utils/test_dynamic.py"
    test.write_text(
        "from importlib import import_module\n\n"
        "def test_it():\n"
        "    assert import_module('metadata.ingestion.source.dashboard.looker.metadata')\n"
    )
    tests = selected(repo, "ingestion/src/metadata/ingestion/source/dashboard/looker/metadata.py")
    assert "unit/utils/test_dynamic.py" in tests


def test_changes_outside_python_select_nothing(repo):
    assert selected(repo, "openmetadata-ui/src/main/resources/ui/src/App.tsx", "ingestion/README.md") == set()


def test_a_change_reaches_tests_through_the_modules_that_import_it(repo):
    tests = selected(repo, "ingestion/src/metadata/sampler/models.py")
    assert "unit/utils/test_client.py" in tests


def test_a_connector_change_reaches_tests_of_lower_layers_that_import_it(repo):
    tests = selected(repo, "ingestion/src/metadata/ingestion/source/database/postgres/metadata.py")
    assert "unit/sampler/test_databricks_sampler.py" in tests


def test_a_changed_test_module_selects_the_tests_that_import_it(repo):
    tests = selected(repo, "ingestion/tests/unit/ingestion/source/database/postgres/test_postgres.py")
    assert tests == {
        "unit/ingestion/source/database/postgres/test_postgres.py",
        "unit/ingestion/source/database/postgres/test_postgres_lineage.py",
    }


def test_shared_test_data_outside_a_test_directory_runs_everything(repo):
    result = select(repo, ["ingestion/tests/unit/resources/datasets/glue.json"])
    assert result.everything
    assert "shared test data" in result.reasons[0]


def test_a_python_change_that_selects_nothing_runs_everything(repo):
    result = select(repo, ["ingestion/tests/unit/helpers_without_tests/factory.py"])
    assert result.everything
    assert "no test" in result.reasons[0]


def test_a_moved_module_counts_its_old_path(repo):
    def git(*args: str) -> None:
        subprocess.run(
            ["git", "-c", "user.email=t@t", "-c", "user.name=t", *args], cwd=repo, check=True, capture_output=True
        )

    git("init", "-q", "-b", "main")
    git("add", ".")
    git("commit", "-q", "-m", "base")
    git("mv", "ingestion/src/metadata/utils/fqn.py", "ingestion/src/metadata/ingestion/source/database/mysql/fqn.py")
    result = select(repo, base="main")
    assert result.everything
    assert "utils/fqn.py" in result.reasons[0]


@pytest.mark.parametrize(
    ("changed", "reason"),
    [
        ("ingestion/src/metadata/utils/fqn.py", "primitives"),
        ("ingestion/src/metadata/generated/schema/table.py", "generated"),
        ("ingestion/src/metadata/ingestion/source/database/column_helpers.py", "imported upward"),
        ("ingestion/src/metadata/ingestion/models/custom_pydantic.py", "unlayered"),
        ("ingestion/tests/unit/conftest.py", "suite setup"),
        ("ingestion/src/_openmetadata_testutils/helpers.py", "suite setup"),
        ("ingestion/pyproject.toml", "build"),
        ("openmetadata-spec/src/main/resources/json/schema/entity/data/table.json", "build"),
        ("ingestion/scripts/select_python_tests.py", "selector"),
        ("ingestion/.importlinter", "selector"),
        ("Makefile", "unrecognised"),
    ],
)
def test_shared_or_unrecognised_change_runs_everything(repo, changed, reason):
    result = select(repo, [changed])
    assert result.everything
    assert reason in result.reasons[0]


def test_cli_prints_pytest_paths_per_suite_or_all(repo):
    script = Path(__file__).resolve().parents[2] / "scripts/select_python_tests.py"

    def run(*args: str) -> str:
        return subprocess.run(
            [sys.executable, str(script), "--repo", str(repo), *args], check=True, capture_output=True, text=True
        ).stdout.strip()

    assert (
        run("--suite", "unit", "--changed", "ingestion/tests/unit/utils/test_fqn.py") == "tests/unit/utils/test_fqn.py"
    )
    assert run("--suite", "integration", "--changed", "ingestion/tests/unit/utils/test_fqn.py") == ""
    assert run("--suite", "unit", "--changed", "ingestion/pyproject.toml") == "ALL"


def test_git_diff_against_a_base_counts_committed_and_uncommitted_changes(repo):
    def git(*args: str) -> None:
        subprocess.run(["git", *args], cwd=repo, check=True, capture_output=True)

    git("init", "-q", "-b", "main")
    git("-c", "user.email=t@t", "-c", "user.name=t", "add", ".")
    git("-c", "user.email=t@t", "-c", "user.name=t", "commit", "-q", "-m", "base")
    (repo / "ingestion/tests/unit/sampler/test_sampler.py").write_text(
        dedent("""
        import metadata.sampler.sampler

        def test_it():
            assert metadata.sampler.sampler
    """)
    )
    result = select(repo, base="main")
    assert set(result.tests) == {"unit/sampler/test_sampler.py"}


def test_layer_contract_check_runs_for_every_python_change(repo):
    (repo / "ingestion/tests/unit/test_import_layers.py").write_text("def test_layers():\n    assert True\n")
    result = select(repo, ["ingestion/src/metadata/ingestion/source/database/mysql/metadata.py"])
    assert result.tests["unit/test_import_layers.py"] == "layer contract check runs on every Python change"
    assert "unit/test_import_layers.py" not in selected(
        repo, "ingestion/src/metadata/ingestion/source/dashboard/looker/queries.sql"
    )
    assert select(repo, ["ingestion/tests/unit/helpers_without_tests/factory.py"]).everything


def test_conftest_imports_count_as_imports_of_every_test_in_its_scope(repo):
    scope = repo / "ingestion/tests/unit/sink"
    (scope / "nested").mkdir(parents=True)
    (scope / "conftest.py").write_text("from metadata.ingestion.source.database.mariadb.metadata import X\n")
    (scope / "nested/test_sink.py").write_text("def test_sink():\n    assert True\n")
    (repo / "ingestion/tests/unit/test_outside.py").write_text("def test_outside():\n    assert True\n")
    tests = selected(repo, "ingestion/src/metadata/ingestion/source/database/mysql/metadata.py")
    assert "unit/sink/nested/test_sink.py" in tests
    assert "unit/test_outside.py" not in tests
