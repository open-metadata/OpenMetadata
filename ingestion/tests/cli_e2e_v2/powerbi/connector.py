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
"""PowerBI and Redshift workflow invocations, scoped to what the test owns or only reads.

Every PowerBI run carries an anchored project filter for exactly one workspace: the test's own, or
the shared source workspace for the check-only dashboard, whose dashboard filter must then name only
the fixture. Admin APIs are rationed: a test context allows one admin run, and only the contracts in
`ADMIN_CONTRACTS` take one, because the tenant's admin listing is capped at 50 calls per hour.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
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
from ..runtime.ci import mask_secrets
from ..server import Env
from .baseline import (
    REDSHIFT_DATABASE,
    REDSHIFT_SCHEMA,
    REDSHIFT_TABLES,
    SOURCE_WORKSPACE_NAME,
    TILE_DASHBOARD,
)
from .source import CLIENT_ID_ENV, CLIENT_SECRET_ENV, TENANT_ID_ENV

if TYPE_CHECKING:
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    from ..runtime.cli import WorkflowInvocation
    from ..runtime.expect import Query
    from ..server import ServerConfig
    from .source import OwnedWorkspace

REDSHIFT_HOST_PORT_ENV = "E2E_REDSHIFT_HOST_PORT"
REDSHIFT_USERNAME_ENV = "E2E_REDSHIFT_USERNAME"
REDSHIFT_PASSWORD_ENV = "E2E_REDSHIFT_PASSWORD"
REDSHIFT_DATABASE_ENV = "E2E_REDSHIFT_DB"

ADMIN_CONTRACTS = frozenset({"datamodel.metadata", "lineage.datamodel", "lineage.prefix-scope"})
"""The only contracts that read the admin scanner: data-model columns and table lineage come from nowhere else."""

_ANCHORED_LITERAL = re.compile(r"^\^[A-Za-z0-9 _-]+\$$")


def _powerbi_connection(*, admin: bool) -> dict[str, Any]:
    return {
        "type": "PowerBI",
        "clientId": Env(CLIENT_ID_ENV).ref(),
        "clientSecret": Env(CLIENT_SECRET_ENV).ref(),
        "tenantId": Env(TENANT_ID_ENV).ref(),
        "scope": ["https://analysis.windows.net/powerbi/api/.default"],
        "useAdminApis": admin,
    }


def require_anchored_literal(pattern: str) -> None:
    """The connector turns `^name$` into an OData `trim(name) eq 'name'` without unescaping, so the
    name must be a plain literal: anything else could match more, or nothing."""
    if not _ANCHORED_LITERAL.match(pattern):
        raise ValueError(f"project filter {pattern!r} must be an anchored plain name")


def powerbi_invocation(
    *,
    service_name: str,
    project: str,
    options: DashboardServiceMetadataPipeline,
    server: ServerConfig,
    admin: bool,
) -> WorkflowInvocation:
    if not isinstance(options, DashboardServiceMetadataPipeline):
        raise TypeError("options must be a DashboardServiceMetadataPipeline")
    if options.projectFilterPattern is not None:
        raise ValueError("the project filter is set from the owned workspace, not by the test")
    require_anchored_literal(project)
    scoped = DashboardServiceMetadataPipeline.model_validate(
        {**options.model_dump(mode="json", exclude_none=True), "projectFilterPattern": {"includes": [project]}}
    )
    return dashboard_invocation(
        source_type="powerbi",
        service_name=service_name,
        service_connection=_powerbi_connection(admin=admin),
        server=server,
        options=scoped,
    )


TILE_DASHBOARD_FILTER = (f"^{TILE_DASHBOARD.display_name}$", f"^{TILE_DASHBOARD.tiles[0].report_key}$")


def check_only_invocation(
    *, service_name: str, options: DashboardServiceMetadataPipeline, server: ServerConfig
) -> WorkflowInvocation:
    """The shared source workspace, narrowed to the tile dashboard and its report, without admin APIs."""
    pattern = options.dashboardFilterPattern
    if pattern is None or tuple(pattern.includes or ()) != TILE_DASHBOARD_FILTER or pattern.excludes:
        raise ValueError(f"the shared workspace is read only through dashboardFilterPattern {TILE_DASHBOARD_FILTER}")
    if options.includeDataModels is not False:
        raise ValueError("the shared workspace's data models are not part of the fixture")
    return powerbi_invocation(
        service_name=service_name,
        project=f"^{SOURCE_WORKSPACE_NAME}$",
        options=options,
        server=server,
        admin=False,
    )


def redshift_tables_invocation(*, service_name: str, server: ServerConfig) -> WorkflowInvocation:
    """Read-only ingestion of exactly the tables the fixture datasets read, into a service the test owns."""
    options = MetadataPipeline(
        schemaFilterPattern={"includes": [f"^{REDSHIFT_SCHEMA}$"]},
        tableFilterPattern={"includes": [f"^{table}$" for table in REDSHIFT_TABLES]},
        includeViews=False,
        includeStoredProcedures=False,
        includeDDL=False,
    )
    mask_secrets(Env(REDSHIFT_PASSWORD_ENV).get(), Env(REDSHIFT_HOST_PORT_ENV).get())
    if Env(REDSHIFT_DATABASE_ENV).get() != REDSHIFT_DATABASE:
        raise ValueError(f"{REDSHIFT_DATABASE_ENV} must be {REDSHIFT_DATABASE}: the fixture datasets read it")
    return database_invocation(
        source_type="redshift",
        service_name=service_name,
        service_connection={
            "type": "Redshift",
            "hostPort": Env(REDSHIFT_HOST_PORT_ENV).ref(),
            "username": Env(REDSHIFT_USERNAME_ENV).ref(),
            "authType": {"password": Env(REDSHIFT_PASSWORD_ENV).ref()},
            "database": Env(REDSHIFT_DATABASE_ENV).ref(),
            "sslMode": "require",
        },
        server=server,
        options=options,
    )


def redshift_table_fqn(service_name: str, table: str) -> str:
    return ".".join(quote_name(part) for part in (service_name, REDSHIFT_DATABASE, REDSHIFT_SCHEMA, table))


@dataclass
class PowerBIContext:
    workspace: OwnedWorkspace
    service_name: str
    server: ServerConfig
    om: OpenMetadata
    _admin_runs: int = field(default=0, repr=False)

    def invocation(self, options: DashboardServiceMetadataPipeline | None = None) -> WorkflowInvocation:
        return self._invocation(options, admin=False)

    def admin_invocation(self, options: DashboardServiceMetadataPipeline | None = None) -> WorkflowInvocation:
        """At most one per test; each costs two calls of the tenant's hourly admin quota."""
        if self._admin_runs:
            raise RuntimeError("a PowerBI test may take one admin-API run")
        self._admin_runs += 1
        return self._invocation(options, admin=True)

    def _invocation(self, options: DashboardServiceMetadataPipeline | None, *, admin: bool) -> WorkflowInvocation:
        self.workspace.require_active()
        return powerbi_invocation(
            service_name=self.service_name,
            project=self.workspace.project_pattern,
            options=DashboardServiceMetadataPipeline() if options is None else options,
            server=self.server,
            admin=admin,
        )

    def _fqn(self, name: str) -> str:
        return f"{quote_name(self.service_name)}.{quote_name(name)}"

    def report_fqn(self, key: str) -> str:
        return self._fqn(self.workspace.report_ids[key])

    def dashboard_fqn(self) -> str:
        assert self.workspace.dashboard_id is not None
        return self._fqn(self.workspace.dashboard_id)

    def page_fqn(self, key: str, page: str) -> str:
        return self._fqn(f"{self.workspace.report_ids[key]}_{page}")

    def datamodel_fqn(self, key: str) -> str:
        return f"{quote_name(self.service_name)}.model.{quote_name(self.workspace.dataset_ids[key])}"

    def catalog_query(self) -> Query[DashboardSnapshot]:
        return dashboard_catalog_query(self.om, self.service_name)

    def report_query(self, key: str) -> Query[Any]:
        return entity_query(self.om, Dashboard, self.report_fqn(key))

    def dashboard_query(self) -> Query[Any]:
        return entity_query(self.om, Dashboard, self.dashboard_fqn())

    def page_query(self, key: str, page: str) -> Query[Any]:
        return entity_query(self.om, Chart, self.page_fqn(key, page))

    def datamodel_query(self, key: str) -> Query[Any]:
        return entity_query(self.om, DashboardDataModel, self.datamodel_fqn(key))

    def report_lineage(self, key: str) -> Query[Any]:
        return lineage_query(self.om, Dashboard, self.report_fqn(key))

    def datamodel_lineage(self, key: str) -> Query[Any]:
        return lineage_query(self.om, DashboardDataModel, self.datamodel_fqn(key))
