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
"""Copies the test publishes into its own project: repeat ingestion, deletion and filters.

Workbooks, views and tags come from Tableau's REST API and are visible as soon as they are
published, so these runs leave data models off: the Metadata API would not have indexed the copies
yet, and the expected catalogs declare no data models so a late index would fail loudly.
"""

import pytest

from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.ingestion.ometa.utils import model_str

from ..features.dashboard.catalog import catalog_unchanged, dashboard_catalog_matches
from ..features.dashboard.entities import is_deleted
from ..runtime import expect
from . import baseline
from .checks import tags_are
from .conftest import CONTROL_WORKBOOK
from .expected import tableau_expected, tag_fqns

_OPTIONS = {"includeDataModels": False}


def _options(**filters) -> DashboardServiceMetadataPipeline:
    return DashboardServiceMetadataPipeline(**_OPTIONS, **filters)


def _ids(snapshot) -> dict[str, object]:
    return {model_str(item.fullyQualifiedName): item.id for item in (*snapshot.dashboards, *snapshot.charts)}


def _tags(owned, workbooks) -> dict[str, frozenset[str]]:
    tags = {}
    for workbook in workbooks:
        tags[owned.fqn(workbook.luid)] = tag_fqns(workbook.tags)
        tags |= {owned.fqn(view.luid): tag_fqns(view.tags) for view in workbook.views}
    return tags


@pytest.mark.e2e_contract("ingest.repeat")
def test_repeat_ingest_preserves_ids_and_updates_name_and_tags(cli, owned, owned_content):
    """An unchanged re-run keeps every id and version; a renamed, retagged workbook is updated in place."""
    workbooks = owned_content.workbooks
    cli.run(owned.invocation(_options()))
    expected = tableau_expected(owned.service_name, [(workbooks["primary"], None), (workbooks["control"], None)])
    before = expect.poll(owned.catalog_query()).satisfies(dashboard_catalog_matches(expected))
    cli.run(owned.invocation(_options()))
    expect.poll(owned.catalog_query()).satisfies(catalog_unchanged(expected, before))

    renamed = owned_content.rename_workbook("primary", f"{baseline.WORKBOOK_NAME} renamed")
    retagged = owned_content.retag_workbook("primary", add={"renamed"}, remove={"workbook"})
    assert renamed.luid == retagged.luid and retagged.tags == frozenset({"Analytics", "renamed"})
    cli.run(owned.invocation(_options(overrideMetadata=True)))

    updated = tableau_expected(owned.service_name, [(retagged, None), (workbooks["control"], None)])

    def check(snapshot):
        dashboard_catalog_matches(updated)(snapshot)
        assert _ids(snapshot) == _ids(before), "repeat ingestion replaced entities instead of updating them"

    expect.poll(owned.catalog_query()).satisfies(check)
    expect.poll(owned.tagged_query()).satisfies(tags_are(_tags(owned, [retagged, workbooks["control"]])))


@pytest.mark.e2e_contract("deletion.dashboards")
def test_deleted_workbook_is_marked_deleted(cli, owned, owned_content):
    primary, control = owned_content.workbooks["primary"], owned_content.workbooks["control"]
    cli.run(owned.invocation(_options()))
    removed = expect.poll(owned.dashboard_query(control.luid)).satisfies(is_deleted(deleted=False))
    kept = expect.poll(owned.dashboard_query(primary.luid)).satisfies(is_deleted(deleted=False))
    owned_content.delete_workbook("control")
    cli.run(owned.invocation(_options()))
    assert expect.poll(owned.dashboard_query(control.luid)).satisfies(is_deleted(deleted=True)).id == removed.id
    assert expect.poll(owned.dashboard_query(primary.luid)).satisfies(is_deleted(deleted=False)).id == kept.id
    expected = tableau_expected(owned.service_name, [(primary, None)])
    expect.poll(owned.catalog_query()).satisfies(dashboard_catalog_matches(expected))


@pytest.mark.e2e_contract("deletion.charts")
def test_views_of_a_deleted_workbook_are_marked_deleted(cli, owned, owned_content):
    primary, control = owned_content.workbooks["primary"], owned_content.workbooks["control"]
    cli.run(owned.invocation(_options()))
    removed = {
        view.luid: expect.poll(owned.chart_query(view.luid)).satisfies(is_deleted(deleted=False)).id
        for view in control.views
    }
    kept = {
        view.luid: expect.poll(owned.chart_query(view.luid)).satisfies(is_deleted(deleted=False)).id
        for view in primary.views
    }
    owned_content.delete_workbook("control")
    cli.run(owned.invocation(_options()))
    for luid, entity_id in removed.items():
        assert expect.poll(owned.chart_query(luid)).satisfies(is_deleted(deleted=True)).id == entity_id
    for luid, entity_id in kept.items():
        assert expect.poll(owned.chart_query(luid)).satisfies(is_deleted(deleted=False)).id == entity_id


@pytest.mark.parametrize(
    "filters, layout",
    [
        pytest.param(
            {"dashboardFilterPattern": {"includes": [f"^{CONTROL_WORKBOOK}$"]}},
            {"control": None},
            id="dashboard-include-one",
            marks=pytest.mark.e2e_contract("filter.dashboard.include-one"),
        ),
        pytest.param(
            {"dashboardFilterPattern": {"excludes": [f"^{CONTROL_WORKBOOK}$"]}},
            {"primary": None},
            id="dashboard-exclude-one",
            marks=pytest.mark.e2e_contract("filter.dashboard.exclude-one"),
        ),
        pytest.param(
            {"chartFilterPattern": {"includes": [".*Measure Sheet$"]}},
            {
                "primary": ("Category Measure Sheet", "Product Measure Sheet"),
                "control": ("Category Measure Sheet", "Product Measure Sheet"),
            },
            id="chart-include",
            marks=pytest.mark.e2e_contract("filter.chart.include"),
        ),
        pytest.param(
            {"chartFilterPattern": {"excludes": ["^Sales Story$", "^Calculated sheet$"]}},
            {
                "primary": ("Category Measure Sheet", "Product Measure Sheet", "Product vs Category Dashboard"),
                "control": ("Category Measure Sheet", "Product Measure Sheet", "Product vs Category Dashboard"),
            },
            id="chart-exclude",
            marks=pytest.mark.e2e_contract("filter.chart.exclude"),
        ),
    ],
)
def test_filters(filters, layout, cli, owned, owned_content):
    cli.run(owned.invocation(_options(**filters)))
    expected = tableau_expected(
        owned.service_name, [(owned_content.workbooks[key], views) for key, views in layout.items()]
    )
    expect.poll(owned.catalog_query()).satisfies(dashboard_catalog_matches(expected))
