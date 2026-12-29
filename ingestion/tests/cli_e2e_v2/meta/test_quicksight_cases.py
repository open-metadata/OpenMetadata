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
"""Offline QuickSight scoping and cleanup: runs and teardown stay inside the run's owned names."""

import os
import re

import pytest
import yaml

from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)

from ..quicksight import source as source_module
from ..quicksight.baseline import DASHBOARDS, DATASETS, TABLES
from ..quicksight.connector import athena_tables_invocation, quicksight_invocation
from ..quicksight.source import QuickSightAccount, fresh_quicksight_source, require_owned
from ..runtime.cli import render_config
from ..server import ServerConfig

_SERVER = ServerConfig("http://127.0.0.1:1/api", "synthetic-token", "env")
_ACCOUNT_ID = "000000000000"
_REGION = "us-east-2"
_NEIGHBOUR = "cli-e2e-v2-quicksight-" + "b" * 32


class _MissingError(Exception):
    def __init__(self):
        super().__init__("missing")
        self.response = {"Error": {"Code": "ResourceNotFoundException"}}


class _Glue:
    def __init__(self):
        self.tables: dict[str, set[str]] = {_NEIGHBOUR: {"orders"}}

    # Keyword arguments arrive with boto3's capitalised names.
    def create_database(self, **kwargs):
        self.tables[kwargs["DatabaseInput"]["Name"]] = set()

    def create_table(self, **kwargs):
        self.tables[kwargs["DatabaseName"]].add(kwargs["TableInput"]["Name"])

    def get_paginator(self, _):
        tables = self.tables

        class _Paginator:
            def paginate(self, **kwargs):
                if kwargs["DatabaseName"] not in tables:
                    raise _MissingError
                yield {"TableList": [{"Name": name} for name in sorted(tables[kwargs["DatabaseName"]])]}

        return _Paginator()

    def delete_table(self, **kwargs):
        self.tables[kwargs["DatabaseName"]].discard(kwargs["Name"])

    def delete_database(self, **kwargs):
        if self.tables.pop(kwargs["Name"], None) is None:
            raise _MissingError


class _QuickSight:
    """In-memory QuickSight; fails the dashboard create whose ID ends with `fail_on`."""

    def __init__(self, fail_on=None):
        self.fail_on = fail_on
        self.items = {("dashboard", f"{_NEIGHBOUR}-sales"), ("dataset", f"{_NEIGHBOUR}-orders")}
        self.definitions = {}

    def list_dashboards(self, **_):
        return {"DashboardSummaryList": []}

    def create_data_source(self, **kwargs):
        self.items.add(("datasource", kwargs["DataSourceId"]))

    def describe_data_source(self, **_):
        return {"DataSource": {"Status": "CREATION_SUCCESSFUL"}}

    def create_data_set(self, **kwargs):
        self.items.add(("dataset", kwargs["DataSetId"]))

    def create_dashboard(self, **kwargs):
        if self.fail_on and kwargs["DashboardId"].endswith(self.fail_on):
            raise RuntimeError("injected create failure")
        self.items.add(("dashboard", kwargs["DashboardId"]))
        self.definitions[kwargs["DashboardId"]] = kwargs["Definition"]

    def describe_dashboard(self, **_):
        return {"Dashboard": {"Version": {"Status": "CREATION_SUCCESSFUL"}}}

    def _delete(self, kind, identifier):
        if (kind, identifier) not in self.items:
            raise _MissingError
        self.items.remove((kind, identifier))

    def delete_dashboard(self, **kwargs):
        self._delete("dashboard", kwargs["DashboardId"])

    def delete_data_set(self, **kwargs):
        self._delete("dataset", kwargs["DataSetId"])

    def delete_data_source(self, **kwargs):
        self._delete("datasource", kwargs["DataSourceId"])


def _account(glue=None, quicksight=None):
    return QuickSightAccount(
        _ACCOUNT_ID, _REGION, "primary", "cli-e2e-v2-bucket", glue or _Glue(), quicksight or _QuickSight()
    )


@pytest.fixture
def quicksight_env(monkeypatch):
    monkeypatch.setenv("E2E_QUICKSIGHT_AWS_ACCOUNTID", _ACCOUNT_ID)
    monkeypatch.setenv("E2E_QUICKSIGHT_REGION", _REGION)
    monkeypatch.setenv("E2E_QUICKSIGHT_ATHENA_S3STAGINGDIR", "s3://cli-e2e-v2-bucket/results/")
    monkeypatch.setenv("E2E_QUICKSIGHT_ATHENA_WORKGROUP", "primary")
    monkeypatch.setenv("OM_SERVER_URL", "http://127.0.0.1:1/api")
    monkeypatch.setenv("OM_JWT_TOKEN", "synthetic-token")


def test_source_creates_owned_content_and_removes_only_it():
    glue, quicksight = _Glue(), _QuickSight()
    neighbours = set(quicksight.items)
    with fresh_quicksight_source(_account(glue, quicksight)) as source:
        assert glue.tables[source.database] == set(TABLES)
        owned = quicksight.items - neighbours
        assert owned == {
            ("datasource", source.datasource_id),
            *(("dataset", source.dataset_id(key)) for key in DATASETS),
            *(("dashboard", source.dashboard_id(key)) for key in DASHBOARDS),
        }
        assert all(require_owned(identifier) for _, identifier in owned)
        sheets = [sheet["SheetId"] for definition in quicksight.definitions.values() for sheet in definition["Sheets"]]
        assert len(sheets) == len(set(sheets)), "sheet IDs become chart names and must be unique"
        assert all(require_owned(sheet) for sheet in sheets)
    assert quicksight.items == neighbours
    assert set(glue.tables) == {_NEIGHBOUR}
    with pytest.raises(ValueError, match="closed"):
        source.delete_dashboard("sales")


def test_failed_setup_removes_what_was_created_and_nothing_else():
    glue, quicksight = _Glue(), _QuickSight(fail_on="-people")
    neighbours = set(quicksight.items)
    with pytest.raises(RuntimeError, match="injected"), fresh_quicksight_source(_account(glue, quicksight)):
        pytest.fail("setup should not yield")
    assert quicksight.items == neighbours
    assert set(glue.tables) == {_NEIGHBOUR}


def test_deleting_one_dashboard_early_leaves_cleanup_working():
    quicksight = _QuickSight()
    neighbours = set(quicksight.items)
    with fresh_quicksight_source(_account(quicksight=quicksight)) as source:
        source.delete_dashboard("people")
        source.delete_dataset("customers")
        assert ("dashboard", source.dashboard_id("people")) not in quicksight.items
    assert quicksight.items == neighbours


@pytest.mark.parametrize(
    "identifier",
    ["", "cli-e2e-v2-other-" + "a" * 32, "cli-e2e-v2-quicksight-", "cli-e2e-v2-quicksight-" + "a" * 31, "sales"],
)
def test_cleanup_refuses_names_the_suite_does_not_own(identifier):
    quicksight = _QuickSight()
    with pytest.raises(ValueError, match="suite-owned"):
        source_module._delete_dashboard(_account(quicksight=quicksight), identifier)
    with pytest.raises(ValueError, match="suite-owned"):
        source_module._delete_database(_account(), identifier)


def test_invocation_anchors_dashboards_to_the_run(quicksight_env):
    with fresh_quicksight_source(_account()) as source:
        config = quicksight_invocation(
            service_name="e2e_service",
            source=source,
            options=DashboardServiceMetadataPipeline(dashboardFilterPattern={"excludes": [".*Health$"]}),
            server=_SERVER,
        ).config["source"]
    connection = config["serviceConnection"]["config"]
    assert connection["awsAccountId"] == "${E2E_QUICKSIGHT_AWS_ACCOUNTID}"
    assert connection["awsConfig"]["awsRegion"] == "${E2E_QUICKSIGHT_REGION}"
    assert config["sourceConfig"]["config"]["dashboardFilterPattern"] == {
        "includes": [f"^{re.escape(source.run_id)} (?:.*)"],
        "excludes": [".*Health$"],
    }


def test_rendered_account_id_stays_a_string_after_env_expansion(quicksight_env):
    """The CLI expands env vars before parsing YAML, so an unquoted all-digit id would load as an int."""
    with fresh_quicksight_source(_account()) as source:
        invocation = quicksight_invocation(
            service_name="e2e_service", source=source, options=DashboardServiceMetadataPipeline(), server=_SERVER
        )
    loaded = yaml.safe_load(os.path.expandvars(render_config(invocation.config)))
    assert loaded["source"]["serviceConnection"]["config"]["awsAccountId"] == _ACCOUNT_ID


@pytest.mark.parametrize("pattern", [".*", "^Sales.*", f"^{_NEIGHBOUR} .*"])
def test_invocation_refuses_includes_outside_the_run(quicksight_env, pattern):
    with fresh_quicksight_source(_account()) as source, pytest.raises(ValueError, match="anchor"):
        quicksight_invocation(
            service_name="e2e_service",
            source=source,
            options=DashboardServiceMetadataPipeline(dashboardFilterPattern={"includes": [pattern]}),
            server=_SERVER,
        )


def test_invocation_keeps_alternation_inside_the_run(quicksight_env):
    with fresh_quicksight_source(_account()) as source:
        anchor = f"^{re.escape(source.run_id)} "
        config = quicksight_invocation(
            service_name="e2e_service",
            source=source,
            options=DashboardServiceMetadataPipeline(dashboardFilterPattern={"includes": [f"{anchor}X|.*"]}),
            server=_SERVER,
        ).config["source"]
        (include,) = config["sourceConfig"]["config"]["dashboardFilterPattern"]["includes"]
        assert re.match(include, f"{source.run_id} X")
        assert not re.match(include, "Sales")
        assert not re.match(include, f"{_NEIGHBOUR} X")


def test_invocation_refuses_another_account(quicksight_env, monkeypatch):
    monkeypatch.setenv("E2E_QUICKSIGHT_AWS_ACCOUNTID", "111111111111")
    with fresh_quicksight_source(_account()) as source, pytest.raises(ValueError, match="does not identify"):
        quicksight_invocation(
            service_name="e2e_service", source=source, options=DashboardServiceMetadataPipeline(), server=_SERVER
        )


def test_athena_invocation_reads_only_the_run_database(quicksight_env):
    with fresh_quicksight_source(_account()) as source:
        config = athena_tables_invocation(service_name="e2e_db", source=source, server=_SERVER).config["source"]
    assert config["type"] == "athena"
    assert config["sourceConfig"]["config"]["schemaFilterPattern"]["includes"] == [f"^{re.escape(source.database)}$"]
    assert config["serviceConnection"]["config"]["s3StagingDir"] == "${E2E_QUICKSIGHT_ATHENA_S3STAGINGDIR}"
