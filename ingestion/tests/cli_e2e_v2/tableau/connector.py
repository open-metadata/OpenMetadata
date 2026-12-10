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
"""Tableau and Redshift workflow invocations, always scoped to one project the test may read."""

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
from metadata.utils.fqn import quote_name

from ..features.dashboard.catalog import DashboardSnapshot, dashboard_catalog_query
from ..features.dashboard.config import dashboard_invocation
from ..features.dashboard.entities import entity_query
from ..features.dashboard.lineage import lineage_query
from ..features.database.config import database_invocation
from ..features.database.pipelines import MetadataPipeline
from ..server import Env
from . import baseline
from .checks import TaggedSnapshot, tagged_catalog_query
from .source import API_VERSION

if TYPE_CHECKING:
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    from ..runtime.cli import WorkflowInvocation
    from ..runtime.expect import Query
    from ..server import ServerConfig


def _connection() -> dict[str, Any]:
    return {
        "type": "Tableau",
        "authType": {
            "personalAccessTokenName": Env("E2E_TABLEAU_PAT_NAME").ref(),
            "personalAccessTokenSecret": Env("E2E_TABLEAU_PAT_SECRET").ref(),
        },
        "hostPort": Env("E2E_TABLEAU_HOST_PORT").ref(),
        "siteName": Env("E2E_TABLEAU_SITE").ref(),
        "apiVersion": API_VERSION,
    }


def tableau_invocation(
    *,
    service_name: str,
    project: str,
    options: DashboardServiceMetadataPipeline,
    server: ServerConfig,
    workbook: str | None = None,
) -> WorkflowInvocation:
    """A Tableau run limited to exactly one project and, when given, exactly one workbook in it.

    The site holds other teams' content; the template project holds more than the template.
    """
    if not isinstance(options, DashboardServiceMetadataPipeline):
        raise TypeError("options must be a DashboardServiceMetadataPipeline")
    if options.projectFilterPattern is not None:
        raise ValueError("the project scope is set by the context, not by the test")
    update: dict[str, Any] = {"projectFilterPattern": {"includes": [f"^{re.escape(project)}$"]}}
    if workbook is not None:
        if options.dashboardFilterPattern is not None:
            raise ValueError("this context is scoped to one workbook; it takes no dashboard filter")
        update["dashboardFilterPattern"] = {"includes": [f"^{re.escape(workbook)}$"]}
    lineage = options.lineageInformation
    if lineage is not None and lineage.dbServicePrefixes is None:
        raise ValueError("lineageInformation must name the owned database service in dbServicePrefixes")
    scoped = options.model_copy(update=update)
    return dashboard_invocation(
        source_type="tableau",
        service_name=service_name,
        service_connection=_connection(),
        server=server,
        options=DashboardServiceMetadataPipeline.model_validate(scoped.model_dump(exclude_none=True)),
    )


def redshift_invocation(*, service_name: str, server: ServerConfig) -> WorkflowInvocation:
    """Exactly the template's five upstream tables, read-only, into an owned database service."""
    schemas = sorted({schema for _, schema, _ in baseline.UPSTREAM_TABLES})
    tables = sorted({table for _, _, table in baseline.UPSTREAM_TABLES})
    return database_invocation(
        source_type="redshift",
        service_name=service_name,
        service_connection={
            "type": "Redshift",
            "hostPort": Env("E2E_REDSHIFT_HOST_PORT").ref(),
            "username": Env("E2E_REDSHIFT_USERNAME").ref(),
            "authType": {"password": Env("E2E_REDSHIFT_PASSWORD").ref()},
            "database": Env("E2E_REDSHIFT_DB").ref(),
            "sslMode": "require",
        },
        server=server,
        options=MetadataPipeline(
            schemaFilterPattern={"includes": [f"^{schema}$" for schema in schemas]},
            tableFilterPattern={"includes": [f"^{table}$" for table in tables]},
            includeViews=False,
            includeStoredProcedures=False,
            includeDDL=False,
        ),
    )


@dataclass(frozen=True)
class TableauContext:
    """Workflows and reads for one owned OM service over one Tableau project."""

    service_name: str
    project: str
    server: ServerConfig
    om: OpenMetadata
    workbook: str | None = None

    def invocation(self, options: DashboardServiceMetadataPipeline | None = None) -> WorkflowInvocation:
        return tableau_invocation(
            service_name=self.service_name,
            project=self.project,
            options=DashboardServiceMetadataPipeline() if options is None else options,
            server=self.server,
            workbook=self.workbook,
        )

    def fqn(self, name: str) -> str:
        return f"{quote_name(self.service_name)}.{quote_name(name)}"

    def datamodel_fqn(self, name: str) -> str:
        return f"{quote_name(self.service_name)}.model.{quote_name(name)}"

    def catalog_query(self) -> Query[DashboardSnapshot]:
        return dashboard_catalog_query(self.om, self.service_name)

    def tagged_query(self) -> Query[TaggedSnapshot]:
        return tagged_catalog_query(self.om, self.service_name)

    def dashboard_query(self, luid: str) -> Query[Any]:
        return entity_query(self.om, Dashboard, self.fqn(luid))

    def chart_query(self, luid: str) -> Query[Any]:
        return entity_query(self.om, Chart, self.fqn(luid))

    def dashboard_lineage(self, luid: str) -> Query[Any]:
        return lineage_query(self.om, Dashboard, self.fqn(luid))

    def datamodel_lineage(self, name: str) -> Query[Any]:
        return lineage_query(self.om, DashboardDataModel, self.datamodel_fqn(name))
