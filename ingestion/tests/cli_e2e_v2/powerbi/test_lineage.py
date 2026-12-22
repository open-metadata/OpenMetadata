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
"""Data-model columns and lineage from Redshift tables, read through the admin scanner.

These are the only contracts that take an admin-API run (`ADMIN_CONTRACTS`), one each: the scanner is
the only source of a dataset's tables, columns and M expressions. Before ingesting, each test waits
until a scan of its own workspace reports the declared schema, which also guards against scanner lag.

Lineage resolves tables through the search index, scoped by `dbServicePrefixes`. Each lineage test
ingests the three `dev.dbt_jaffle` tables the datasets read into a database service it owns, waits
until search returns exactly those tables, and names that service in the prefix.
"""

import pytest

from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)

from ..features.dashboard.lineage import finds_exactly, lineage_neighbors_are, table_search_query
from ..runtime import expect
from .baseline import REDSHIFT_TABLES, REPORTS, REPORTS_BY_KEY
from .checks import catalog_and_types_match, column_lineage_is, datamodels_match, datamodels_query
from .connector import redshift_table_fqn, redshift_tables_invocation
from .expected import ALL_REPORTS, dashboard_types, owned_expected, owned_models


@pytest.mark.e2e_contract("datamodel.metadata")
def test_datamodels(cli, powerbi):
    powerbi.workspace.verify_scanned_schema()
    cli.run(powerbi.admin_invocation())
    expect.poll(datamodels_query(powerbi.om, powerbi.service_name)).satisfies(
        datamodels_match(owned_models(powerbi.workspace))
    )
    expected = owned_expected(powerbi.service_name, powerbi.workspace, datamodels=ALL_REPORTS)
    expect.poll(powerbi.catalog_query()).satisfies(
        catalog_and_types_match(expected, dashboard_types(powerbi.workspace))
    )


def _ingest_tables(cli, powerbi, service_name: str) -> dict[str, str]:
    cli.run(redshift_tables_invocation(service_name=service_name, server=powerbi.server))
    tables = {name: redshift_table_fqn(service_name, name) for name in REDSHIFT_TABLES}
    for fqn in tables.values():
        expect.poll(table_search_query(powerbi.om, fqn), timeout=60).satisfies(finds_exactly(fqn))
    return tables


def _lineage_options(*prefixes: str) -> DashboardServiceMetadataPipeline:
    return DashboardServiceMetadataPipeline(lineageInformation={"dbServicePrefixes": list(prefixes)})


def _check_datamodel_lineage(powerbi, tables: dict[str, str]) -> None:
    """Each dataset reads exactly its tables, column by column, and feeds exactly its report."""
    for report in REPORTS:
        model_fqn = powerbi.datamodel_fqn(report.key)
        expect.poll(powerbi.datamodel_lineage(report.key)).satisfies(
            lineage_neighbors_are(
                upstream=[("table", tables[table.redshift_table]) for table in report.tables],
                downstream=[("dashboard", powerbi.report_fqn(report.key))],
            )
        )
        for table in report.tables:
            source = tables[table.redshift_table]
            expect.poll(powerbi.datamodel_lineage(report.key)).satisfies(
                column_lineage_is(
                    source,
                    [
                        (f"{source}.{column.name}", f"{model_fqn}.{table.name}.{column.name}")
                        for column in table.columns
                    ],
                )
            )


@pytest.mark.e2e_contract("lineage.datamodel")
def test_datamodel_lineage(cli, powerbi, owned_service):
    database = owned_service(DatabaseService)
    tables = _ingest_tables(cli, powerbi, database)
    powerbi.workspace.verify_scanned_schema()
    cli.run(powerbi.admin_invocation(_lineage_options(database)))
    _check_datamodel_lineage(powerbi, tables)
    for report in REPORTS:
        expect.poll(powerbi.report_lineage(report.key)).satisfies(
            lineage_neighbors_are(
                upstream=[("dashboardDataModel", powerbi.datamodel_fqn(report.key))],
                downstream=[("chart", powerbi.page_fqn(report.key, page.name)) for page in report.pages],
            )
        )


@pytest.mark.e2e_contract("lineage.prefix-scope")
def test_lineage_follows_only_the_prefixed_service(cli, powerbi, owned_service):
    """Two database services hold the same tables; only the one the prefix names is linked."""
    decoy = owned_service(DatabaseService)
    target = owned_service(DatabaseService)
    _ingest_tables(cli, powerbi, decoy)
    tables = _ingest_tables(cli, powerbi, target)
    powerbi.workspace.verify_scanned_schema()
    cli.run(powerbi.admin_invocation(_lineage_options(target)))
    report = REPORTS_BY_KEY["lineagetest"]
    expect.poll(powerbi.datamodel_lineage(report.key)).satisfies(
        lineage_neighbors_are(
            upstream=[("table", tables[table.redshift_table]) for table in report.tables],
            downstream=[("dashboard", powerbi.report_fqn(report.key))],
        )
    )
