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
"""QuickSight dashboards, sheets as charts, datasets as data models, filters, repeat ingestion and deletion."""

import pytest

from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.ingestion.ometa.utils import model_str

from ..features.dashboard.catalog import dashboard_catalog_matches
from ..features.dashboard.entities import is_deleted
from ..runtime import expect
from ..runtime.expect import Query
from .baseline import EXTRA_DASHBOARD, FULL_LAYOUT
from .expected import datamodel_columns, quicksight_expected

_NO_MODELS = DashboardServiceMetadataPipeline(includeDataModels=False)


@pytest.mark.e2e_contract("dashboard.metadata")
def test_catalog(cli, quicksight):
    cli.run(quicksight.invocation(_NO_MODELS))
    expected = quicksight_expected(quicksight.service_name, quicksight.source)
    expect.poll(quicksight.catalog_query()).satisfies(dashboard_catalog_matches(expected))


@pytest.mark.e2e_contract("datamodel.metadata")
def test_datasets_become_data_models(cli, quicksight):
    cli.run(quicksight.invocation())
    expected = quicksight_expected(quicksight.service_name, quicksight.source, datasets=("orders", "customers"))
    expect.poll(quicksight.catalog_query()).satisfies(dashboard_catalog_matches(expected))


def _columns_query(quicksight, dataset: str) -> Query:
    fqn = quicksight.datamodel_fqn(dataset)
    return Query(f"data model {fqn}", lambda: quicksight.om.get_by_name(DashboardDataModel, fqn, fields=["columns"]))


def _columns_are(expected: dict):
    def check(model) -> None:
        assert model is not None, "data model missing"
        actual = {model_str(column.name): column.dataType for column in model.columns or []}
        assert actual == expected, f"columns {actual}, expected {expected}"

    return check


@pytest.mark.e2e_contract("datamodel.columns")
def test_data_model_columns_and_types(cli, quicksight):
    cli.run(quicksight.invocation())
    for dataset in ("orders", "customers"):
        expect.poll(_columns_query(quicksight, dataset)).satisfies(_columns_are(datamodel_columns(dataset)))


def _ids(snapshot) -> dict[str, object]:
    return {model_str(item.fullyQualifiedName): item.id for item in (*snapshot.dashboards, *snapshot.charts)}


@pytest.mark.e2e_contract("ingest.repeat")
def test_repeat_ingest_keeps_ids_and_adds_a_new_dashboard(cli, quicksight):
    cli.run(quicksight.invocation(_NO_MODELS))
    first = quicksight_expected(quicksight.service_name, quicksight.source)
    before = expect.poll(quicksight.catalog_query()).satisfies(dashboard_catalog_matches(first))

    quicksight.source.create_dashboard(EXTRA_DASHBOARD)
    cli.run(quicksight.invocation(_NO_MODELS))
    layout = {**FULL_LAYOUT, EXTRA_DASHBOARD.key: tuple(sheet.key for sheet in EXTRA_DASHBOARD.sheets)}
    expected = quicksight_expected(quicksight.service_name, quicksight.source, layout)

    def check(snapshot):
        dashboard_catalog_matches(expected)(snapshot)
        after = _ids(snapshot)
        kept = {fqn: after.get(fqn) for fqn in _ids(before)}
        assert kept == _ids(before), "repeat ingestion replaced entities instead of updating them"

    expect.poll(quicksight.catalog_query()).satisfies(check)


def _filters(dashboard=None, chart=None) -> DashboardServiceMetadataPipeline:
    return DashboardServiceMetadataPipeline(
        includeDataModels=False, dashboardFilterPattern=dashboard, chartFilterPattern=chart
    )


@pytest.mark.parametrize(
    "dashboard_filter, chart_filter, layout",
    [
        pytest.param(
            {"includes": ["Sales Overview$"]},
            None,
            {"sales": FULL_LAYOUT["sales"]},
            id="dashboard-include-one",
            marks=pytest.mark.e2e_contract("filter.dashboard.include-one"),
        ),
        pytest.param(
            {"excludes": [".*Customer Health$"]},
            None,
            {"sales": FULL_LAYOUT["sales"]},
            id="dashboard-exclude-one",
            marks=pytest.mark.e2e_contract("filter.dashboard.exclude-one"),
        ),
        pytest.param(
            None,
            {"includes": ["^Rev.*"]},
            {"sales": ("revenue",), "people": ()},
            id="chart-include",
            marks=pytest.mark.e2e_contract("filter.chart.include"),
        ),
        pytest.param(
            None,
            {"excludes": ["^Segments$"]},
            {"sales": FULL_LAYOUT["sales"], "people": ()},
            id="chart-exclude",
            marks=pytest.mark.e2e_contract("filter.chart.exclude"),
        ),
        pytest.param(
            {"includes": [".*"], "excludes": [".*Health$"]},
            {"includes": ["^R.*"], "excludes": ["^Regions$"]},
            {"sales": ("revenue",)},
            id="mix",
            marks=pytest.mark.e2e_contract("filter.mix"),
        ),
    ],
)
def test_filters(dashboard_filter, chart_filter, layout, cli, quicksight):
    if dashboard_filter and "includes" in dashboard_filter:
        dashboard_filter = {
            **dashboard_filter,
            "includes": [quicksight.anchor(p) for p in dashboard_filter["includes"]],
        }
    cli.run(quicksight.invocation(_filters(dashboard_filter, chart_filter)))
    expected = quicksight_expected(quicksight.service_name, quicksight.source, layout)
    expect.poll(quicksight.catalog_query()).satisfies(dashboard_catalog_matches(expected))


@pytest.mark.e2e_contract("deletion.dashboards")
def test_deleted_dashboard_and_its_sheets_are_marked_deleted(cli, quicksight):
    cli.run(quicksight.invocation(_NO_MODELS))
    removed = expect.poll(quicksight.dashboard_query("people")).satisfies(is_deleted(deleted=False))
    sheet = expect.poll(quicksight.chart_query("people", "segments")).satisfies(is_deleted(deleted=False))
    kept = expect.poll(quicksight.dashboard_query("sales")).satisfies(is_deleted(deleted=False))
    quicksight.source.delete_dashboard("people")
    cli.run(quicksight.invocation(_NO_MODELS))
    assert expect.poll(quicksight.dashboard_query("people")).satisfies(is_deleted(deleted=True)).id == removed.id
    assert expect.poll(quicksight.chart_query("people", "segments")).satisfies(is_deleted(deleted=True)).id == sheet.id
    assert expect.poll(quicksight.dashboard_query("sales")).satisfies(is_deleted(deleted=False)).id == kept.id
    expected = quicksight_expected(quicksight.service_name, quicksight.source, {"sales": FULL_LAYOUT["sales"]})
    expect.poll(quicksight.catalog_query()).satisfies(dashboard_catalog_matches(expected))


@pytest.mark.e2e_contract("deletion.datamodels")
def test_deleted_dataset_is_marked_deleted(cli, quicksight):
    cli.run(quicksight.invocation())
    removed = expect.poll(quicksight.datamodel_query("customers")).satisfies(is_deleted(deleted=False))
    kept = expect.poll(quicksight.datamodel_query("orders")).satisfies(is_deleted(deleted=False))
    quicksight.source.delete_dashboard("people")
    quicksight.source.delete_dataset("customers")
    cli.run(quicksight.invocation())
    assert expect.poll(quicksight.datamodel_query("customers")).satisfies(is_deleted(deleted=True)).id == removed.id
    assert expect.poll(quicksight.datamodel_query("orders")).satisfies(is_deleted(deleted=False)).id == kept.id
