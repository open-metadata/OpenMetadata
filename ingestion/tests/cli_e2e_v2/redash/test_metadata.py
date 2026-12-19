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
"""Redash dashboards, charts, tags and their membership, filters, repeat ingestion and deletion."""

from dataclasses import replace

import pytest

from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.ingestion.ometa.utils import model_str

from ..features.dashboard.catalog import ExpectedDashboardCatalog, catalog_unchanged, dashboard_catalog_matches
from ..features.dashboard.entities import is_deleted
from ..runtime import expect
from .expected import TAG_CLASSIFICATION, redash_expected


@pytest.mark.e2e_contract("dashboard.metadata")
def test_catalog(cli, redash):
    cli.run(redash.invocation(DashboardServiceMetadataPipeline(includeDataModels=False)))
    expected = redash_expected(redash.service_name, redash.source)
    expect.poll(redash.catalog_query()).satisfies(dashboard_catalog_matches(expected))


def _tag_is(description: str):
    def check(tag) -> None:
        assert tag is not None, "tag missing"
        assert tag.deleted is False, "tag deleted"
        assert model_str(tag.description) == description, f"description {tag.description!r}"
        assert model_str(tag.classification.name) == TAG_CLASSIFICATION, f"classification {tag.classification}"

    return check


def _absent(entity) -> None:
    assert entity is None, f"expected no entity, found {model_str(entity.fullyQualifiedName)}"


@pytest.mark.e2e_contract("tags.classification")
def test_dashboard_tags_become_redash_tags(cli, redash):
    cli.run(redash.invocation())
    for tag in sorted(redash.source.all_tags):
        expect.poll(redash.tag_query(tag)).satisfies(_tag_is("Redash Tag"))


@pytest.mark.e2e_contract("tags.excluded")
def test_include_tags_off_writes_no_tags(cli, redash):
    cli.run(redash.invocation(DashboardServiceMetadataPipeline(includeTags=False)))
    expected = redash_expected(redash.service_name, redash.source, tags=False)
    expect.poll(redash.catalog_query()).satisfies(dashboard_catalog_matches(expected))
    for tag in sorted(redash.source.all_tags):
        expect.poll(redash.tag_query(tag)).satisfies(_absent)


def _ids(snapshot) -> dict[str, object]:
    return {model_str(item.fullyQualifiedName): item.id for item in (*snapshot.dashboards, *snapshot.charts)}


@pytest.mark.e2e_contract("ingest.repeat")
def test_repeat_ingest_preserves_ids_and_updates_changed_fields(cli, redash):
    """An unchanged re-run keeps every id and version; a changed field is updated in place."""
    source = redash.source
    expected = redash_expected(redash.service_name, source)
    cli.run(redash.invocation())
    before = expect.poll(redash.catalog_query()).satisfies(dashboard_catalog_matches(expected))
    cli.run(redash.invocation())
    expect.poll(redash.catalog_query()).satisfies(catalog_unchanged(expected, before))

    source.update_dashboard("sales", name="Sales and Revenue", tags=[source.tag("sales")])
    source.update_visualization("customers_table", description="Every customer, active or not.")
    cli.run(redash.invocation(DashboardServiceMetadataPipeline(overrideMetadata=True)))
    sales = str(source.dashboard_ids["sales"])
    customers = str(source.widget_ids["health.customers_table"])
    updated = ExpectedDashboardCatalog(
        expected.service_name,
        tuple(
            replace(
                item,
                display_name="Sales and Revenue",
                tags=frozenset({f"{TAG_CLASSIFICATION}.{source.tag('sales')}"}),
            )
            if item.name == sales
            else item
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

    expect.poll(redash.catalog_query()).satisfies(check)


@pytest.mark.parametrize(
    "options, layout",
    [
        pytest.param(
            DashboardServiceMetadataPipeline(dashboardFilterPattern={"includes": ["^Sales Overview$"]}),
            {"sales": ("revenue_bars", "transactions_line")},
            id="dashboard-include-one",
            marks=pytest.mark.e2e_contract("filter.dashboard.include-one"),
        ),
        pytest.param(
            DashboardServiceMetadataPipeline(dashboardFilterPattern={"excludes": ["^Sales Overview$"]}),
            {"health": ("customers_table", "revenue_table")},
            id="dashboard-exclude-one",
            marks=pytest.mark.e2e_contract("filter.dashboard.exclude-one"),
        ),
        pytest.param(
            # Charts are matched by their query's name, so one query's widgets pass or fail together.
            DashboardServiceMetadataPipeline(chartFilterPattern={"includes": [".*Revenue.*"]}),
            {"sales": ("revenue_bars",), "health": ("revenue_table",)},
            id="chart-include",
            marks=pytest.mark.e2e_contract("filter.chart.include"),
        ),
        pytest.param(
            DashboardServiceMetadataPipeline(chartFilterPattern={"excludes": ["^Transactions.*"]}),
            {"sales": ("revenue_bars",), "health": ("customers_table", "revenue_table")},
            id="chart-exclude",
            marks=pytest.mark.e2e_contract("filter.chart.exclude"),
        ),
        pytest.param(
            DashboardServiceMetadataPipeline(
                dashboardFilterPattern={"includes": ["^Sales.*", "^Customer.*"], "excludes": [".*Health.*"]},
                chartFilterPattern={"includes": [".*Query.*"], "excludes": ["^Revenue.*"]},
            ),
            {"sales": ("transactions_line",)},
            id="mix",
            marks=pytest.mark.e2e_contract("filter.mix"),
        ),
    ],
)
def test_filters(options, layout, cli, redash):
    cli.run(redash.invocation(options))
    expected = redash_expected(redash.service_name, redash.source, layout)
    expect.poll(redash.catalog_query()).satisfies(dashboard_catalog_matches(expected))


@pytest.mark.e2e_contract("deletion.dashboards")
def test_archived_dashboard_is_marked_deleted(cli, redash):
    cli.run(redash.invocation())
    removed = expect.poll(redash.dashboard_query("health")).satisfies(is_deleted(deleted=False))
    kept = expect.poll(redash.dashboard_query("sales")).satisfies(is_deleted(deleted=False))
    widget = expect.poll(redash.chart_query("health.customers_table")).satisfies(is_deleted(deleted=False))
    redash.source.archive_dashboard("health")
    cli.run(redash.invocation())
    assert expect.poll(redash.dashboard_query("health")).satisfies(is_deleted(deleted=True)).id == removed.id
    assert expect.poll(redash.dashboard_query("sales")).satisfies(is_deleted(deleted=False)).id == kept.id
    # A widget lives on one dashboard only, so its chart goes with it.
    assert expect.poll(redash.chart_query("health.customers_table")).satisfies(is_deleted(deleted=True)).id == widget.id
    expected = redash_expected(redash.service_name, redash.source, {"sales": ("revenue_bars", "transactions_line")})
    expect.poll(redash.catalog_query()).satisfies(dashboard_catalog_matches(expected))


@pytest.mark.e2e_contract("deletion.charts")
def test_removed_widget_is_marked_deleted(cli, redash):
    cli.run(redash.invocation())
    removed = expect.poll(redash.chart_query("sales.transactions_line")).satisfies(is_deleted(deleted=False))
    kept = expect.poll(redash.chart_query("sales.revenue_bars")).satisfies(is_deleted(deleted=False))
    redash.source.delete_widget("sales.transactions_line")
    cli.run(redash.invocation())
    assert (
        expect.poll(redash.chart_query("sales.transactions_line")).satisfies(is_deleted(deleted=True)).id == removed.id
    )
    assert expect.poll(redash.chart_query("sales.revenue_bars")).satisfies(is_deleted(deleted=False)).id == kept.id
    expected = redash_expected(
        redash.service_name,
        redash.source,
        {"sales": ("revenue_bars",), "health": ("customers_table", "revenue_table")},
    )
    expect.poll(redash.catalog_query()).satisfies(dashboard_catalog_matches(expected))
