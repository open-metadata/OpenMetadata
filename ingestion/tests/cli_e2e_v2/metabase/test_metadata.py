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
"""Metabase dashboards, charts and their membership, filters, repeat ingestion and deletion."""

from dataclasses import replace

import pytest

from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.ingestion.ometa.utils import model_str

from ..features.dashboard.catalog import ExpectedDashboardCatalog, catalog_unchanged, dashboard_catalog_matches
from ..features.dashboard.entities import is_deleted
from ..runtime import expect
from .expected import DEFAULT_DASHBOARD, metabase_expected


@pytest.mark.e2e_contract("dashboard.metadata")
def test_catalog(cli, metabase):
    cli.run(metabase.invocation(DashboardServiceMetadataPipeline(includeTags=False, includeDataModels=False)))
    expected = metabase_expected(metabase.service_name, metabase.source)
    expect.poll(metabase.catalog_query()).satisfies(dashboard_catalog_matches(expected))


def _ids(snapshot) -> dict[str, object]:
    return {model_str(item.fullyQualifiedName): item.id for item in (*snapshot.dashboards, *snapshot.charts)}


@pytest.mark.e2e_contract("ingest.repeat")
def test_repeat_ingest_preserves_ids_and_updates_changed_fields(cli, metabase):
    """An unchanged re-run keeps every id and version; a changed field is updated in place."""
    expected = metabase_expected(metabase.service_name, metabase.source)
    cli.run(metabase.invocation())
    before = expect.poll(metabase.catalog_query()).satisfies(dashboard_catalog_matches(expected))
    cli.run(metabase.invocation())
    expect.poll(metabase.catalog_query()).satisfies(catalog_unchanged(expected, before))

    metabase.source.update_dashboard("sales", description="Revenue, refunds and transactions.")
    metabase.source.update_card("customers", description="Every customer, active or not.")
    cli.run(metabase.invocation(DashboardServiceMetadataPipeline(overrideMetadata=True)))
    sales = metabase.dashboard_fqn("sales").split(".", 1)[1]
    customers = metabase.chart_fqn("customers").split(".", 1)[1]
    updated = ExpectedDashboardCatalog(
        expected.service_name,
        tuple(
            replace(item, description="Revenue, refunds and transactions.") if item.name == sales else item
            for item in expected.dashboards
        ),
        tuple(
            replace(item, description="Every customer, active or not.") if item.name == customers else item
            for item in expected.charts
        ),
    )

    def check(snapshot):
        dashboard_catalog_matches(updated)(snapshot)
        assert _ids(snapshot) == _ids(before), "repeat ingestion replaced entities instead of updating them"

    expect.poll(metabase.catalog_query()).satisfies(check)


@pytest.mark.parametrize(
    "options, layout",
    [
        pytest.param(
            DashboardServiceMetadataPipeline(dashboardFilterPattern={"includes": ["^Sales overview$"]}),
            {"sales": ("revenue", "transactions")},
            id="dashboard-include-one",
            marks=pytest.mark.e2e_contract("filter.dashboard.include-one"),
        ),
        pytest.param(
            # Metabase lists "Sales overview" last. Its questions are not orphans: `transactions`
            # sits on no other dashboard and must not resurface under the default one.
            DashboardServiceMetadataPipeline(dashboardFilterPattern={"excludes": ["^Sales overview$"]}),
            {"health": ("customers", "revenue"), DEFAULT_DASHBOARD: ("statuses",)},
            id="dashboard-exclude-one",
            marks=pytest.mark.e2e_contract("filter.dashboard.exclude-one"),
        ),
        pytest.param(
            # The only orphan is filtered out, so there is nothing for a default dashboard to hold.
            DashboardServiceMetadataPipeline(chartFilterPattern={"includes": [".*Query.*"]}),
            {"sales": ("revenue", "transactions"), "health": ("revenue",)},
            id="chart-include",
            marks=pytest.mark.e2e_contract("filter.chart.include"),
        ),
        pytest.param(
            DashboardServiceMetadataPipeline(chartFilterPattern={"excludes": ["^Revenue.*"]}),
            {"sales": ("transactions",), "health": ("customers",), DEFAULT_DASHBOARD: ("statuses",)},
            id="chart-exclude",
            marks=pytest.mark.e2e_contract("filter.chart.exclude"),
        ),
        pytest.param(
            DashboardServiceMetadataPipeline(
                dashboardFilterPattern={"includes": ["^Sales.*", "^Customer.*"], "excludes": [".*health.*"]},
                chartFilterPattern={"includes": [".*Query.*"], "excludes": ["^Revenue.*"]},
            ),
            {"sales": ("transactions",)},
            id="mix",
            marks=pytest.mark.e2e_contract("filter.mix"),
        ),
    ],
)
def test_filters(options, layout, cli, metabase):
    cli.run(metabase.invocation(options))
    expected = metabase_expected(metabase.service_name, metabase.source, layout)
    expect.poll(metabase.catalog_query()).satisfies(dashboard_catalog_matches(expected))


@pytest.mark.e2e_contract("deletion.dashboards")
def test_removed_dashboard_is_marked_deleted(cli, metabase):
    cli.run(metabase.invocation())
    removed = expect.poll(metabase.dashboard_query("health")).satisfies(is_deleted(deleted=False))
    kept = expect.poll(metabase.dashboard_query("sales")).satisfies(is_deleted(deleted=False))
    unlinked = expect.poll(metabase.chart_query("customers")).satisfies(is_deleted(deleted=False))
    metabase.source.delete_dashboard("health")
    cli.run(metabase.invocation())
    assert expect.poll(metabase.dashboard_query("health")).satisfies(is_deleted(deleted=True)).id == removed.id
    assert expect.poll(metabase.dashboard_query("sales")).satisfies(is_deleted(deleted=False)).id == kept.id
    # Its only dashboard is gone but the question is not: it is now filed under the default dashboard.
    assert expect.poll(metabase.chart_query("customers")).satisfies(is_deleted(deleted=False)).id == unlinked.id
    expected = metabase_expected(
        metabase.service_name,
        metabase.source,
        {"sales": ("revenue", "transactions"), DEFAULT_DASHBOARD: ("statuses", "customers")},
    )
    expect.poll(metabase.catalog_query()).satisfies(dashboard_catalog_matches(expected))


@pytest.mark.e2e_contract("deletion.charts")
def test_removed_question_is_marked_deleted(cli, metabase):
    cli.run(metabase.invocation())
    removed = expect.poll(metabase.chart_query("transactions")).satisfies(is_deleted(deleted=False))
    kept = expect.poll(metabase.chart_query("revenue")).satisfies(is_deleted(deleted=False))
    metabase.source.delete_card("transactions")
    cli.run(metabase.invocation())
    assert expect.poll(metabase.chart_query("transactions")).satisfies(is_deleted(deleted=True)).id == removed.id
    assert expect.poll(metabase.chart_query("revenue")).satisfies(is_deleted(deleted=False)).id == kept.id
    expected = metabase_expected(
        metabase.service_name,
        metabase.source,
        {"sales": ("revenue",), "health": ("customers", "revenue"), DEFAULT_DASHBOARD: ("statuses",)},
    )
    expect.poll(metabase.catalog_query()).satisfies(dashboard_catalog_matches(expected))
