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
"""Lineage from the run's Glue tables, ingested by the Athena connector, through datasets to dashboards.

Each test ingests exactly the run's Glue tables into a database service it owns, waits until search
returns them, and names that service in `dbServicePrefixes`. A lookup that wandered to another
service fails as an unexpected neighbour.
"""

import pytest

from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)

from ..features.dashboard.lineage import finds_exactly, lineage_neighbors_are, table_search_query
from ..runtime import expect
from .baseline import TABLES


@pytest.mark.e2e_contract("lineage.datamodel")
def test_table_to_dataset_to_dashboard(cli, quicksight, owned_service):
    database = owned_service(DatabaseService)
    cli.run(quicksight.athena_invocation(database))
    for table in TABLES:
        fqn = quicksight.table_fqn(database, table)
        expect.poll(table_search_query(quicksight.om, fqn), timeout=60).satisfies(finds_exactly(fqn))
    cli.run(
        quicksight.invocation(DashboardServiceMetadataPipeline(lineageInformation={"dbServicePrefixes": [database]}))
    )
    for dataset, table, dashboard in (("orders", "orders", "sales"), ("customers", "customers", "people")):
        expect.poll(quicksight.datamodel_lineage(dataset)).satisfies(
            lineage_neighbors_are(
                upstream=[("table", quicksight.table_fqn(database, table))],
                downstream=[("dashboard", quicksight.dashboard_fqn(dashboard))],
            )
        )


@pytest.mark.e2e_contract("lineage.prefix-scope")
def test_lineage_follows_only_the_prefixed_service(cli, quicksight, owned_service):
    """Two database services hold the same Glue tables; only the one the prefix names is linked."""
    decoy = owned_service(DatabaseService)
    target = owned_service(DatabaseService)
    for database in (decoy, target):
        cli.run(quicksight.athena_invocation(database))
        for table in TABLES:
            fqn = quicksight.table_fqn(database, table)
            expect.poll(table_search_query(quicksight.om, fqn), timeout=60).satisfies(finds_exactly(fqn))
    cli.run(quicksight.invocation(DashboardServiceMetadataPipeline(lineageInformation={"dbServicePrefixes": [target]})))
    for dataset, table, dashboard in (("orders", "orders", "sales"), ("customers", "customers", "people")):
        expect.poll(quicksight.datamodel_lineage(dataset)).satisfies(
            lineage_neighbors_are(
                upstream=[("table", quicksight.table_fqn(target, table))],
                downstream=[("dashboard", quicksight.dashboard_fqn(dashboard))],
            )
        )
