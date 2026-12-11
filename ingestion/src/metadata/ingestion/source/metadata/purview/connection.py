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
"""Purview service connection."""

from metadata.generated.schema.entity.automations.workflow import Workflow as AutomationWorkflow
from metadata.generated.schema.entity.services.connections.metadata.purviewConnection import (
    PurviewConnection as PurviewConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.metadata.purviewConnection import (
    PurviewType,
)
from metadata.generated.schema.entity.services.connections.testConnectionResult import TestConnectionResult
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.connections.test_connections import test_connection_steps
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.metadata.purview.client import PurviewClient
from metadata.utils.constants import THREE_MIN


class PurviewConnection(BaseConnection[PurviewConnectionConfig, PurviewClient]):
    def _get_client(self) -> PurviewClient:
        return PurviewClient(self.service_connection)

    def test_connection(
        self,
        metadata: OpenMetadata,
        automation_workflow: AutomationWorkflow | None = None,
        timeout_seconds: int | None = THREE_MIN,
    ) -> TestConnectionResult:
        return test_connection_steps(
            metadata=metadata,
            test_fn={"ReadCuratedMetadata": self.client.test_connection},
            service_type=(self.service_connection.type or PurviewType.Purview).value,
            automation_workflow=automation_workflow,
            timeout_seconds=timeout_seconds,
        )
