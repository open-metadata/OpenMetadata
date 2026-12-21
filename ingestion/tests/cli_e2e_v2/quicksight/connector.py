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
"""QuickSight and Athena workflow invocations bound to the test's owned run.

The account holds dashboards this suite does not own, so every QuickSight workflow carries a
dashboard filter anchored to the run's names, and every Athena workflow a schema filter anchored to
the run's Glue database. A filter a test asks for is only accepted when it stays inside the run.
"""

from __future__ import annotations

import re
from dataclasses import dataclass
from typing import TYPE_CHECKING, Any

from metadata.generated.schema.entity.data.chart import Chart
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
    DatabaseServiceMetadataPipeline,
)
from metadata.utils.fqn import quote_name

from ..features.dashboard.catalog import DashboardSnapshot, dashboard_catalog_query
from ..features.dashboard.config import dashboard_invocation
from ..features.dashboard.entities import entity_query
from ..features.dashboard.lineage import lineage_query
from ..features.database.config import database_invocation
from ..runtime.cli import QuotedRef
from ..server import Env
from .source import ACCOUNT_ENV, REGION_ENV, STAGING_DIR_ENV, WORKGROUP_ENV

if TYPE_CHECKING:
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    from ..runtime.cli import WorkflowInvocation
    from ..runtime.expect import Query
    from ..server import ServerConfig
    from .source import QuickSightSource

# The Athena connection's `databaseName`: OM names Athena's single catalog by this setting.
ATHENA_DATABASE = "e2e_catalog"


def _quicksight_connection() -> dict[str, Any]:
    return {
        "type": "QuickSight",
        "awsConfig": {"awsRegion": Env(REGION_ENV).ref()},
        "awsAccountId": QuotedRef(Env(ACCOUNT_ENV).ref()),
        "identityType": "IAM",
    }


def _athena_connection() -> dict[str, Any]:
    return {
        "type": "Athena",
        "awsConfig": {"awsRegion": Env(REGION_ENV).ref()},
        "s3StagingDir": Env(STAGING_DIR_ENV).ref(),
        "workgroup": Env(WORKGROUP_ENV).ref(),
        "databaseName": ATHENA_DATABASE,
        # pyathena defaults to "awsdatacatalog"; IAM matches catalog ARNs case-sensitively.
        "connectionArguments": {"catalog_name": "AwsDataCatalog"},
    }


def _owned_dashboard_filter(source: QuickSightSource, requested: dict[str, Any] | None) -> dict[str, list[str]]:
    """Every include must start with the run's anchor; with none requested, the anchor alone.

    The remainder is wrapped in a group so a top-level `|` cannot match outside the run.
    """
    anchor = f"^{re.escape(source.run_id)} "
    requested = requested or {}
    if requested.keys() - {"includes", "excludes"}:
        raise ValueError("Unsupported dashboard filter fields")
    includes = list(requested.get("includes") or [f"{anchor}.*"])
    if any(not pattern.startswith(anchor) for pattern in includes):
        raise ValueError("Dashboard include patterns must start with the run's anchor")
    scoped = [f"{anchor}(?:{pattern[len(anchor) :]})" for pattern in includes]
    return {"includes": scoped, "excludes": list(requested.get("excludes") or [])}


def quicksight_invocation(
    *,
    service_name: str,
    source: QuickSightSource,
    options: DashboardServiceMetadataPipeline,
    server: ServerConfig,
) -> WorkflowInvocation:
    source.require_active()
    if not isinstance(options, DashboardServiceMetadataPipeline):
        raise TypeError("options must be a DashboardServiceMetadataPipeline")
    if Env(ACCOUNT_ENV).get() != source.account.account_id or Env(REGION_ENV).get() != source.account.region:
        raise ValueError("QuickSight environment does not identify the source's account")
    data = options.model_dump(mode="json", exclude_none=True)
    data["dashboardFilterPattern"] = _owned_dashboard_filter(source, data.get("dashboardFilterPattern"))
    scoped = DashboardServiceMetadataPipeline.model_validate(data)
    return dashboard_invocation(
        source_type="quicksight",
        service_name=service_name,
        service_connection=_quicksight_connection(),
        server=server,
        options=scoped,
    )


def athena_tables_invocation(
    *, service_name: str, source: QuickSightSource, server: ServerConfig
) -> WorkflowInvocation:
    """Ingest exactly the run's Glue tables, so lineage has something to resolve to."""
    source.require_active()
    options = DatabaseServiceMetadataPipeline(
        schemaFilterPattern={"includes": [f"^{re.escape(source.database)}$"]},
        includeViews=False,
        includeStoredProcedures=False,
    )
    return database_invocation(
        source_type="athena",
        service_name=service_name,
        service_connection=_athena_connection(),
        server=server,
        options=options,
    )


@dataclass(frozen=True)
class QuickSightContext:
    source: QuickSightSource
    service_name: str
    server: ServerConfig
    om: OpenMetadata

    def invocation(self, options: DashboardServiceMetadataPipeline | None = None) -> WorkflowInvocation:
        return quicksight_invocation(
            service_name=self.service_name,
            source=self.source,
            options=DashboardServiceMetadataPipeline() if options is None else options,
            server=self.server,
        )

    def athena_invocation(self, database_service: str) -> WorkflowInvocation:
        return athena_tables_invocation(service_name=database_service, source=self.source, server=self.server)

    def anchor(self, pattern: str) -> str:
        """A dashboard filter pattern that only matches inside this run."""
        return f"^{re.escape(self.source.run_id)} {pattern}"

    def dashboard_fqn(self, key: str) -> str:
        return f"{quote_name(self.service_name)}.{quote_name(self.source.dashboard_id(key))}"

    def chart_fqn(self, dashboard: str, sheet: str) -> str:
        return f"{quote_name(self.service_name)}.{quote_name(self.source.sheet_id(dashboard, sheet))}"

    def datamodel_fqn(self, dataset: str) -> str:
        return f"{quote_name(self.service_name)}.model.{quote_name(self.source.dataset_id(dataset))}"

    def table_fqn(self, database_service: str, table: str) -> str:
        return ".".join(quote_name(part) for part in (database_service, ATHENA_DATABASE, self.source.database, table))

    def catalog_query(self) -> Query[DashboardSnapshot]:
        return dashboard_catalog_query(self.om, self.service_name)

    def dashboard_query(self, key: str) -> Query[Any]:
        return entity_query(self.om, Dashboard, self.dashboard_fqn(key))

    def chart_query(self, dashboard: str, sheet: str) -> Query[Any]:
        return entity_query(self.om, Chart, self.chart_fqn(dashboard, sheet))

    def datamodel_query(self, dataset: str) -> Query[Any]:
        return entity_query(self.om, DashboardDataModel, self.datamodel_fqn(dataset))

    def datamodel_lineage(self, dataset: str) -> Query[Any]:
        return lineage_query(self.om, DashboardDataModel, self.datamodel_fqn(dataset))
