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
"""Redash workflow invocations bound to the test's owned instance and OM service."""

from __future__ import annotations

from dataclasses import dataclass
from typing import TYPE_CHECKING, Any

from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.data.chart import Chart
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.utils.fqn import quote_name

from ..features.dashboard.catalog import DashboardSnapshot, dashboard_catalog_query
from ..features.dashboard.config import dashboard_invocation
from ..features.dashboard.entities import entity_query
from ..features.dashboard.lineage import lineage_query
from ..server import Env
from .expected import TAG_CLASSIFICATION
from .source import REDASH_VERSION

if TYPE_CHECKING:
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    from ..runtime.cli import WorkflowInvocation
    from ..runtime.expect import Query
    from ..server import ServerConfig
    from .source import RedashSource


def _connection() -> dict[str, Any]:
    return {
        "type": "Redash",
        "hostPort": Env("E2E_REDASH_HOST_PORT").ref(),
        "username": Env("E2E_REDASH_USERNAME").ref(),
        "apiKey": Env("E2E_REDASH_API_KEY").ref(),
        "redashVersion": REDASH_VERSION,
    }


def redash_invocation(
    *,
    service_name: str,
    source: RedashSource,
    options: DashboardServiceMetadataPipeline,
    server: ServerConfig,
) -> WorkflowInvocation:
    source.require_active()
    if Env("E2E_REDASH_HOST_PORT").get() != source.instance.base_url:
        raise ValueError("Redash environment does not identify the source's fixture instance")
    if not isinstance(options, DashboardServiceMetadataPipeline):
        raise TypeError("options must be a DashboardServiceMetadataPipeline")
    return dashboard_invocation(
        source_type="redash",
        service_name=service_name,
        service_connection=_connection(),
        server=server,
        options=options,
    )


def tag_fqn(tag: str) -> str:
    return f"{quote_name(TAG_CLASSIFICATION)}.{quote_name(tag)}"


@dataclass(frozen=True)
class RedashContext:
    source: RedashSource
    service_name: str
    server: ServerConfig
    om: OpenMetadata

    def invocation(self, options: DashboardServiceMetadataPipeline | None = None) -> WorkflowInvocation:
        return redash_invocation(
            service_name=self.service_name,
            source=self.source,
            options=DashboardServiceMetadataPipeline() if options is None else options,
            server=self.server,
        )

    def dashboard_fqn(self, key: str) -> str:
        return f"{quote_name(self.service_name)}.{quote_name(str(self.source.dashboard_ids[key]))}"

    def chart_fqn(self, chart: str) -> str:
        """`chart` is `<dashboard>.<visualization>`: the widget placing one on the other."""
        return f"{quote_name(self.service_name)}.{quote_name(str(self.source.widget_ids[chart]))}"

    def catalog_query(self) -> Query[DashboardSnapshot]:
        return dashboard_catalog_query(self.om, self.service_name)

    def dashboard_query(self, key: str) -> Query[Any]:
        return entity_query(self.om, Dashboard, self.dashboard_fqn(key))

    def chart_query(self, chart: str) -> Query[Any]:
        return entity_query(self.om, Chart, self.chart_fqn(chart))

    def tag_query(self, tag: str) -> Query[Any]:
        return entity_query(self.om, Tag, tag_fqn(tag))

    def dashboard_lineage(self, key: str) -> Query[Any]:
        return lineage_query(self.om, Dashboard, self.dashboard_fqn(key))

    def chart_lineage(self, chart: str) -> Query[Any]:
        return lineage_query(self.om, Chart, self.chart_fqn(chart))
