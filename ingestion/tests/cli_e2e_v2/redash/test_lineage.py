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
"""Exact lineage from owned Postgres tables to Redash dashboards, and from dashboards to their charts.

The connector parses each widget's query SQL and finds the tables through the search index, scoped
by `dbServicePrefixes`. Each test ingests the Postgres schema into a database service it owns, waits
until search returns those tables, and points the Redash workflow at that service by name: an
unscoped or wrongly scoped run would link nothing, or another service's copy of the same tables.
Redash links tables to the dashboard only; a chart's one upstream node is its dashboard.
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
from .expected import FULL_LAYOUT

_TABLES = ("customers", "transactions")


def _ingest_database(cli, redash, postgres_source, service_name: str) -> dict[str, tuple[str, str]]:
    """Ingest the owned schema into `service_name` and wait until search resolves its tables."""
    cli.run(
        postgres_invocation(
            service_name=service_name,
            sources=(postgres_source,),
            options=MetadataPipeline(),
            filters={},
            server=redash.server,
        )
    )
    tables = {name: f"{service_name}.{postgres_source.database}.{postgres_source.schema}.{name}" for name in _TABLES}
    for fqn in tables.values():
        expect.poll(table_search_query(redash.om, fqn), timeout=60).satisfies(finds_exactly(fqn))
    return {name: ("table", fqn) for name, fqn in tables.items()}


def _lineage_options(*prefixes: str) -> DashboardServiceMetadataPipeline:
    return DashboardServiceMetadataPipeline(lineageInformation={"dbServicePrefixes": list(prefixes)})


def _dashboard_lineage_is(redash, tables) -> None:
    # `sales` reads transactions and, through the revenue join, customers; `health` reads both too.
    for key, visualizations in FULL_LAYOUT.items():
        expect.poll(redash.dashboard_lineage(key)).satisfies(
            lineage_neighbors_are(
                upstream=[tables["customers"], tables["transactions"]],
                downstream=[("chart", redash.chart_fqn(f"{key}.{item}")) for item in visualizations],
            )
        )


@pytest.mark.e2e_contract("lineage.dashboard")
def test_dashboard_lineage(cli, redash, postgres_source, owned_service):
    database = owned_service(DatabaseService)
    tables = _ingest_database(cli, redash, postgres_source, database)
    cli.run(redash.invocation(_lineage_options(database)))
    _dashboard_lineage_is(redash, tables)


@pytest.mark.e2e_contract("lineage.chart")
def test_chart_lineage(cli, redash, postgres_source, owned_service):
    database = owned_service(DatabaseService)
    _ingest_database(cli, redash, postgres_source, database)
    cli.run(redash.invocation(_lineage_options(database)))
    for key, visualizations in FULL_LAYOUT.items():
        for item in visualizations:
            expect.poll(redash.chart_lineage(f"{key}.{item}")).satisfies(
                lineage_neighbors_are(upstream=[("dashboard", redash.dashboard_fqn(key))])
            )


@pytest.mark.e2e_contract("lineage.prefix-scope")
def test_lineage_follows_only_the_prefixed_service(cli, redash, postgres_source, owned_service):
    """Two database services hold the same tables; only the one the prefix names is linked."""
    decoy = owned_service(DatabaseService)
    target = owned_service(DatabaseService)
    _ingest_database(cli, redash, postgres_source, decoy)
    tables = _ingest_database(cli, redash, postgres_source, target)
    cli.run(redash.invocation(_lineage_options(target)))
    _dashboard_lineage_is(redash, tables)
