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
"""Owned PowerBI reports, pages, dashboards and datasets: catalog, filters, repeat ingestion, deletion.

Every run here uses the workspace APIs only; none spends the tenant's admin quota.
"""

from dataclasses import replace

import pytest

from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)

from ..features.dashboard.entities import is_deleted
from ..runtime import expect
from .checks import catalog_and_types_match
from .expected import ALL_REPORTS, dashboard_types, owned_expected

_NO_MODELS = {"includeDataModels": False}


def _options(**fields) -> DashboardServiceMetadataPipeline:
    return DashboardServiceMetadataPipeline.model_validate(fields)


@pytest.mark.e2e_contract("dashboard.metadata")
def test_catalog(cli, powerbi):
    cli.run(powerbi.invocation(_options(**_NO_MODELS)))
    expected = owned_expected(powerbi.service_name, powerbi.workspace)
    expect.poll(powerbi.catalog_query()).satisfies(
        catalog_and_types_match(expected, dashboard_types(powerbi.workspace))
    )


@pytest.mark.e2e_contract("ingest.repeat")
def test_repeat_ingest_keeps_ids_and_versions(cli, powerbi):
    """Nothing changed in PowerBI, so the second run must neither recreate nor patch anything."""
    expected = owned_expected(powerbi.service_name, powerbi.workspace, datamodels=ALL_REPORTS)
    check = catalog_and_types_match(expected, dashboard_types(powerbi.workspace))
    cli.run(powerbi.invocation())
    before = expect.poll(powerbi.catalog_query()).satisfies(check).identities()
    cli.run(powerbi.invocation())

    def unchanged(snapshot) -> None:
        check(snapshot)
        assert snapshot.identities() == before, "repeat ingestion recreated or re-versioned unchanged entities"

    expect.poll(powerbi.catalog_query()).satisfies(unchanged)


@pytest.mark.e2e_contract("ingest.update")
def test_changed_report_keeps_its_id_and_replaces_its_pages(cli, powerbi):
    """`lineagetest` takes the single page of `pie_chart_redshift_lineage`: its first page, which shares
    the internal name `ReportSection`, is renamed, and its second page is gone."""
    cli.run(powerbi.invocation(_options(**_NO_MODELS)))
    report = expect.poll(powerbi.report_query("lineagetest")).satisfies(is_deleted(deleted=False))
    kept = expect.poll(powerbi.page_query("lineagetest", "ReportSection")).satisfies(is_deleted(deleted=False))
    dropped = expect.poll(powerbi.page_query("lineagetest", "ReportSectiona6ccd421ac8304526a0f")).satisfies(
        is_deleted(deleted=False)
    )

    powerbi.workspace.copy_report_content("lineagetest", "pie_chart_redshift_lineage")
    # Without overrideMetadata, a display name already in OM is kept, as for every connector.
    cli.run(powerbi.invocation(_options(**_NO_MODELS, overrideMetadata=True)))

    assert expect.poll(powerbi.report_query("lineagetest")).satisfies(is_deleted(deleted=False)).id == report.id
    assert expect.poll(powerbi.page_query("lineagetest", "ReportSection")).satisfies(is_deleted(deleted=False)).id == (
        kept.id
    )
    assert (
        expect.poll(powerbi.page_query("lineagetest", "ReportSectiona6ccd421ac8304526a0f"))
        .satisfies(is_deleted(deleted=True))
        .id
        == dropped.id
    )
    before = owned_expected(powerbi.service_name, powerbi.workspace, pages={"lineagetest": ("lineagetest1",)})
    renamed = f"{powerbi.workspace.report_ids['lineagetest']}_ReportSection"
    expected = replace(
        before,
        charts=tuple(
            replace(chart, display_name="Page 1") if chart.name == renamed else chart for chart in before.charts
        ),
    )
    expect.poll(powerbi.catalog_query()).satisfies(
        catalog_and_types_match(expected, dashboard_types(powerbi.workspace))
    )


@pytest.mark.parametrize(
    "fields, layout",
    [
        pytest.param(
            {"dashboardFilterPattern": {"includes": ["^redshift_report_lineage$"]}},
            {"reports": ("redshift_report_lineage",), "dashboard": False},
            id="dashboard-include-one",
            marks=pytest.mark.e2e_contract("filter.dashboard.include-one"),
        ),
        pytest.param(
            {"dashboardFilterPattern": {"excludes": ["^lineagetest$"]}},
            {"reports": ("redshift_report_lineage", "pie_chart_redshift_lineage")},
            id="dashboard-exclude-one",
            marks=pytest.mark.e2e_contract("filter.dashboard.exclude-one"),
        ),
        pytest.param(
            # Page names repeat across reports (`ReportSection`), so the filter matches display names.
            {"chartFilterPattern": {"includes": ["^Page 1$", "^test2$"]}},
            {
                "pages": {
                    "lineagetest": ("test2",),
                    "redshift_report_lineage": (),
                    "pie_chart_redshift_lineage": ("Page 1",),
                }
            },
            id="chart-include",
            marks=pytest.mark.e2e_contract("filter.chart.include"),
        ),
        pytest.param(
            {"chartFilterPattern": {"excludes": ["^sum of customers$"]}},
            {"pages": {"redshift_report_lineage": ("count of status by year",)}},
            id="chart-exclude",
            marks=pytest.mark.e2e_contract("filter.chart.exclude"),
        ),
        pytest.param(
            # Each include and each exclude drops something: the dashboard include drops the empty
            # dashboard and its exclude `lineagetest`; of the remaining reports' pages, the page
            # include drops `Page 1` and its exclude `sum of customers`.
            {
                "dashboardFilterPattern": {"includes": [".*lineage.*"], "excludes": ["^lineagetest$"]},
                "chartFilterPattern": {"includes": ["^count.*", "^sum.*"], "excludes": ["^sum of.*"]},
            },
            {
                "reports": ("redshift_report_lineage", "pie_chart_redshift_lineage"),
                "pages": {
                    "redshift_report_lineage": ("count of status by year",),
                    "pie_chart_redshift_lineage": (),
                },
                "dashboard": False,
            },
            id="mix",
            marks=pytest.mark.e2e_contract("filter.mix"),
        ),
    ],
)
def test_filters(fields, layout, cli, powerbi):
    cli.run(powerbi.invocation(_options(**_NO_MODELS, **fields)))
    expected = owned_expected(powerbi.service_name, powerbi.workspace, **layout)
    types = dashboard_types(
        powerbi.workspace,
        reports=layout.get("reports", ALL_REPORTS),
        dashboard=layout.get("dashboard", True),
    )
    expect.poll(powerbi.catalog_query()).satisfies(catalog_and_types_match(expected, types))


@pytest.mark.e2e_contract("filter.datamodel.include-one")
def test_datamodel_filter(cli, powerbi):
    cli.run(powerbi.invocation(_options(dataModelFilterPattern={"includes": ["^pie_chart_redshift_lineage$"]})))
    expected = owned_expected(powerbi.service_name, powerbi.workspace, datamodels=("pie_chart_redshift_lineage",))
    expect.poll(powerbi.catalog_query()).satisfies(
        catalog_and_types_match(expected, dashboard_types(powerbi.workspace))
    )


@pytest.mark.e2e_contract("deletion.dashboards")
def test_removed_report_and_dashboard_are_marked_deleted(cli, powerbi):
    cli.run(powerbi.invocation(_options(**_NO_MODELS)))
    report = expect.poll(powerbi.report_query("redshift_report_lineage")).satisfies(is_deleted(deleted=False))
    dashboard = expect.poll(powerbi.dashboard_query()).satisfies(is_deleted(deleted=False))
    pages = {
        name: expect.poll(powerbi.page_query("redshift_report_lineage", name)).satisfies(is_deleted(deleted=False))
        for name in ("ReportSection", "ReportSection6937772d99d42eb76e55")
    }
    kept = expect.poll(powerbi.report_query("lineagetest")).satisfies(is_deleted(deleted=False))

    powerbi.workspace.delete_report("redshift_report_lineage")
    powerbi.workspace.delete_dashboard()
    cli.run(powerbi.invocation(_options(**_NO_MODELS)))

    assert (
        expect.poll(powerbi.report_query("redshift_report_lineage")).satisfies(is_deleted(deleted=True)).id == report.id
    )
    assert expect.poll(powerbi.dashboard_query()).satisfies(is_deleted(deleted=True)).id == dashboard.id
    for name, page in pages.items():
        assert (
            expect.poll(powerbi.page_query("redshift_report_lineage", name)).satisfies(is_deleted(deleted=True)).id
            == page.id
        )
    assert expect.poll(powerbi.report_query("lineagetest")).satisfies(is_deleted(deleted=False)).id == kept.id
    remaining = ("lineagetest", "pie_chart_redshift_lineage")
    expected = owned_expected(powerbi.service_name, powerbi.workspace, reports=remaining, dashboard=False)
    types = dashboard_types(powerbi.workspace, reports=remaining, dashboard=False)
    expect.poll(powerbi.catalog_query()).satisfies(catalog_and_types_match(expected, types))


@pytest.mark.e2e_contract("deletion.datamodels")
def test_removed_dataset_is_marked_deleted_with_its_report(cli, powerbi):
    """PowerBI deletes a dataset's reports with it, so the report and its page go too."""
    cli.run(powerbi.invocation())
    model = expect.poll(powerbi.datamodel_query("pie_chart_redshift_lineage")).satisfies(is_deleted(deleted=False))
    report = expect.poll(powerbi.report_query("pie_chart_redshift_lineage")).satisfies(is_deleted(deleted=False))
    page = expect.poll(powerbi.page_query("pie_chart_redshift_lineage", "ReportSection")).satisfies(
        is_deleted(deleted=False)
    )
    kept = expect.poll(powerbi.datamodel_query("lineagetest")).satisfies(is_deleted(deleted=False))

    powerbi.workspace.delete_dataset("pie_chart_redshift_lineage")
    cli.run(powerbi.invocation())

    assert (
        expect.poll(powerbi.datamodel_query("pie_chart_redshift_lineage")).satisfies(is_deleted(deleted=True)).id
        == model.id
    )
    assert (
        expect.poll(powerbi.report_query("pie_chart_redshift_lineage")).satisfies(is_deleted(deleted=True)).id
        == report.id
    )
    assert (
        expect.poll(powerbi.page_query("pie_chart_redshift_lineage", "ReportSection"))
        .satisfies(is_deleted(deleted=True))
        .id
        == page.id
    )
    assert expect.poll(powerbi.datamodel_query("lineagetest")).satisfies(is_deleted(deleted=False)).id == kept.id
    remaining = ("lineagetest", "redshift_report_lineage")
    expected = owned_expected(powerbi.service_name, powerbi.workspace, reports=remaining, datamodels=remaining)
    types = dashboard_types(powerbi.workspace, reports=remaining)
    expect.poll(powerbi.catalog_query()).satisfies(catalog_and_types_match(expected, types))
