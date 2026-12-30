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
"""Exact lineage from owned Postgres tables to Metabase charts and dashboards.

Dashboard lineage resolves tables through the search index, scoped by `dbServicePrefixes`. Each test
ingests the Postgres schema into a database service it owns, waits until search returns those
tables, and points the Metabase workflow at that service by name: an unscoped or wrongly scoped
run would link nothing, or link another service's copy of the same tables.
"""

import pytest

from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)

from ..features.dashboard.lineage import finds_exactly, lineage_neighbors_are, table_search_query
from ..features.database.pipelines import MetadataPipeline
from ..postgres.connector import postgres_invocation
from ..runtime import expect
from .expected import DEFAULT_DASHBOARD

_TABLES = ("customers", "transactions")


def _ingest_database(cli, metabase, postgres_source, service_name: str) -> dict[str, str]:
    """Ingest the owned schema into `service_name` and wait until search resolves its tables."""
    cli.run(
        postgres_invocation(
            service_name=service_name,
            sources=(postgres_source,),
            options=MetadataPipeline(),
            filters={},
            server=metabase.server,
        )
    )
    tables = {name: f"{service_name}.{postgres_source.database}.{postgres_source.schema}.{name}" for name in _TABLES}
    for fqn in tables.values():
        expect.poll(table_search_query(metabase.om, fqn), timeout=60).satisfies(finds_exactly(fqn))
    return tables


def _lineage_options(*prefixes: str) -> DashboardServiceMetadataPipeline:
    return DashboardServiceMetadataPipeline(lineageInformation={"dbServicePrefixes": list(prefixes)})


@pytest.mark.e2e_contract("lineage.dashboard")
def test_dashboard_lineage(cli, metabase, postgres_source, owned_service):
    database = owned_service(DatabaseService)
    tables = _ingest_database(cli, metabase, postgres_source, database)
    cli.run(metabase.invocation(_lineage_options(database)))
    customers = ("table", tables["customers"])
    transactions = ("table", tables["transactions"])
    layout = {
        "sales": ({customers, transactions}, ("revenue", "transactions")),
        "health": ({customers, transactions}, ("customers", "revenue")),
        DEFAULT_DASHBOARD: ({customers}, ("statuses",)),
    }
    for key, (tables, charts) in layout.items():
        expect.poll(metabase.dashboard_lineage(key)).satisfies(
            lineage_neighbors_are(
                upstream=tables,
                downstream=[("chart", metabase.chart_fqn(chart)) for chart in charts],
            )
        )


@pytest.mark.e2e_contract("lineage.chart")
def test_chart_lineage(cli, metabase, postgres_source, owned_service):
    database = owned_service(DatabaseService)
    tables = _ingest_database(cli, metabase, postgres_source, database)
    cli.run(metabase.invocation(_lineage_options(database)))
    customers = ("table", tables["customers"])
    transactions = ("table", tables["transactions"])
    layout = {
        "revenue": ({customers, transactions}, ("sales", "health")),
        "transactions": ({transactions}, ("sales",)),
        "customers": ({customers}, ("health",)),
        "statuses": ({customers}, (DEFAULT_DASHBOARD,)),
    }
    for key, (tables, dashboards) in layout.items():
        expect.poll(metabase.chart_lineage(key)).satisfies(
            lineage_neighbors_are(
                upstream=[*tables, *(("dashboard", metabase.dashboard_fqn(item)) for item in dashboards)],
            )
        )


@pytest.mark.e2e_contract("lineage.prefix-scope")
def test_lineage_follows_only_the_prefixed_service(cli, metabase, postgres_source, owned_service):
    """Two database services hold the same tables; only the one the prefix names is linked."""
    decoy = owned_service(DatabaseService)
    target = owned_service(DatabaseService)
    _ingest_database(cli, metabase, postgres_source, decoy)
    tables = _ingest_database(cli, metabase, postgres_source, target)
    cli.run(metabase.invocation(_lineage_options(target)))
    customers = ("table", tables["customers"])
    transactions = ("table", tables["transactions"])
    expect.poll(metabase.dashboard_lineage("sales")).satisfies(
        lineage_neighbors_are(
            upstream=[customers, transactions],
            downstream=[("chart", metabase.chart_fqn("revenue")), ("chart", metabase.chart_fqn("transactions"))],
        )
    )
    expect.poll(metabase.chart_lineage("revenue")).satisfies(
        lineage_neighbors_are(
            upstream=[
                customers,
                transactions,
                ("dashboard", metabase.dashboard_fqn("sales")),
                ("dashboard", metabase.dashboard_fqn("health")),
            ]
        )
    )
