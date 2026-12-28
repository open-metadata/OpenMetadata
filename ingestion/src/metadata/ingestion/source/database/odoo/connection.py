#  Copyright 2025 OpenMetadata
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""
Odoo connection handler
"""

from functools import partial

from metadata.generated.schema.entity.automations.workflow import (
    Workflow as AutomationWorkflow,
)
from metadata.generated.schema.entity.services.connections.database.odooConnection import (
    OdooConnection as OdooConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.testConnectionResult import (
    TestConnectionResult,
)
from metadata.generated.schema.security.ssl.verifySSLConfig import VerifySSL
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.connections.test_connections import test_connection_steps
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.odoo.client import OdooApiException, OdooClient
from metadata.utils.constants import THREE_MIN
from metadata.utils.ssl_registry import get_verify_ssl_fn


def test_list_models(client: OdooClient) -> None:
    """
    Fails when the user cannot read ir.model
    """
    next(client.list_models(), None)


def test_list_fields(client: OdooClient) -> None:
    """
    Fails when the user cannot read ir.model.fields. A database without any model cannot be ingested either.
    """
    first_model = next(client.list_models(), None)
    if first_model is None:
        raise OdooApiException("The Odoo user can read no model; check its access rights.")
    next(client.list_fields(first_model["model"]), None)


def resolve_verify(config: OdooConnectionConfig) -> bool | str:
    """
    `requests` needs True to verify against the system CAs, so the registry's None
    (no SSL configuration) is not usable as-is
    """
    verify = get_verify_ssl_fn(config.verifySSL or VerifySSL.no_ssl)(config.sslConfig)
    return True if verify is None else verify


class OdooConnection(BaseConnection[OdooConnectionConfig, OdooClient]):
    def _get_client(self) -> OdooClient:
        return OdooClient(self.service_connection, verify=resolve_verify(self.service_connection))

    def test_connection(
        self,
        metadata: OpenMetadata,
        automation_workflow: AutomationWorkflow | None = None,
        timeout_seconds: int | None = THREE_MIN,
    ) -> TestConnectionResult:
        """
        Test connection. This can be executed either as part
        of a metadata workflow or during an Automation Workflow
        """
        client = self.client
        test_fn = {
            "CheckAccess": client.test_access,
            "GetModels": partial(test_list_models, client),
            "GetFields": partial(test_list_fields, client),
        }

        return test_connection_steps(
            metadata=metadata,
            test_fn=test_fn,
            service_type=self.service_connection.type.value,  # pyright: ignore[reportOptionalMemberAccess]
            automation_workflow=automation_workflow,
            timeout_seconds=timeout_seconds,
        )
