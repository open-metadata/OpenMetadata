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
"""Exact lineage from Redshift tables through the template's data sources to its workbook.

The template's published datasource reads five Redshift tables through custom SQL. Each test
ingests exactly those tables into a database service it owns, waits until search returns them,
and names that service in `dbServicePrefixes`. The shared OM server may hold other copies of the
same tables, so every check names the owned service's FQNs: a lookup that wandered to another
service fails as an unexpected neighbour.
"""

import pytest

from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)

from ..features.dashboard.lineage import finds_exactly, lineage_neighbors_are, table_search_query
from ..runtime import expect
from . import baseline
from .baseline import normalized_sql
from .connector import redshift_invocation

pytestmark = pytest.mark.usefixtures("redshift_credentials")


def _ingest_tables(cli, template, service_name: str) -> list[tuple[str, str]]:
    cli.run(redshift_invocation(service_name=service_name, server=template.server))
    tables = [f"{service_name}.{database}.{schema}.{table}" for database, schema, table in baseline.UPSTREAM_TABLES]
    for fqn in tables:
        expect.poll(table_search_query(template.om, fqn), timeout=60).satisfies(finds_exactly(fqn))
    return [("table", fqn) for fqn in tables]


def _lineage_options(*prefixes: str) -> DashboardServiceMetadataPipeline:
    return DashboardServiceMetadataPipeline(lineageInformation={"dbServicePrefixes": list(prefixes)})


@pytest.mark.e2e_contract("lineage.dashboard")
def test_dashboard_lineage(cli, template, tableau_template, owned_service):
    database = owned_service(DatabaseService)
    _ingest_tables(cli, template, database)
    cli.run(template.invocation(_lineage_options(database)))
    workbook, catalog = tableau_template.workbook, tableau_template.catalog
    expect.poll(template.dashboard_lineage(workbook.luid)).satisfies(
        lineage_neighbors_are(
            upstream=[("dashboardDataModel", template.datamodel_fqn(catalog.embedded_datasource_id))],
            downstream=[("chart", template.fqn(view.luid)) for view in workbook.views],
        )
    )


@pytest.mark.e2e_contract("lineage.datamodel")
def test_datamodel_lineage_chain(cli, template, tableau_template, owned_service):
    """Tables -> published datasource -> embedded datasource -> workbook, with no shortcut edges."""
    database = owned_service(DatabaseService)
    tables = _ingest_tables(cli, template, database)
    cli.run(template.invocation(_lineage_options(database)))
    catalog = tableau_template.catalog
    published = ("dashboardDataModel", template.datamodel_fqn(catalog.published_datasource_id))
    embedded = ("dashboardDataModel", template.datamodel_fqn(catalog.embedded_datasource_id))
    expect.poll(template.datamodel_lineage(catalog.published_datasource_id)).satisfies(
        lineage_neighbors_are(upstream=tables, downstream=[embedded])
    )
    expect.poll(template.datamodel_lineage(catalog.embedded_datasource_id)).satisfies(
        lineage_neighbors_are(
            upstream=[published],
            downstream=[("dashboard", template.fqn(tableau_template.workbook.luid))],
        )
    )
    graph = template.datamodel_lineage(catalog.published_datasource_id).read()
    queries = {
        normalized_sql((edge.get("lineageDetails") or {}).get("sqlQuery") or "")
        for edge in graph["upstreamEdges"]
        if edge["toEntity"] == graph["entity"]["id"]
    }
    assert queries == {normalized_sql(baseline.CUSTOM_SQL)}, "every table edge must carry the custom SQL"


@pytest.mark.e2e_contract("lineage.prefix-scope")
def test_lineage_follows_only_the_prefixed_service(cli, template, tableau_template, owned_service):
    """Two services hold the same tables; only the one the prefix names is linked."""
    decoy = owned_service(DatabaseService)
    target = owned_service(DatabaseService)
    _ingest_tables(cli, template, decoy)
    tables = _ingest_tables(cli, template, target)
    cli.run(template.invocation(_lineage_options(target)))
    catalog = tableau_template.catalog
    expect.poll(template.datamodel_lineage(catalog.published_datasource_id)).satisfies(
        lineage_neighbors_are(
            upstream=tables,
            downstream=[("dashboardDataModel", template.datamodel_fqn(catalog.embedded_datasource_id))],
        )
    )
