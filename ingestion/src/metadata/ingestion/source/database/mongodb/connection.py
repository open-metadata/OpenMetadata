#  Copyright 2025 Collate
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
Source connection handler
"""

from functools import partial

from pydantic import BaseModel
from pymongo import MongoClient
from pymongo.driver_info import DriverInfo

from metadata.__version__ import get_client_version
from metadata.generated.schema.entity.automations.workflow import (
    Workflow as AutomationWorkflow,
)
from metadata.generated.schema.entity.services.connections.database.mongoDBConnection import (
    MongoDBConnection as MongoDBConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.testConnectionResult import (
    TestConnectionResult,
)
from metadata.ingestion.connections.builders import get_connection_url_common
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.connections.test_connections import test_connection_steps
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.utils.constants import THREE_MIN

# Identifies OpenMetadata in the MongoDB connection handshake
DRIVER_INFO = DriverInfo(name="OpenMetadata", version=get_client_version())


class MongoDBConnection(BaseConnection[MongoDBConnectionConfig, MongoClient]):
    def _get_client(self) -> MongoClient:
        connection = self.service_connection
        mongo_url = get_connection_url_common(connection)
        args = {}

        # Extended timeout configuration in connectionOptions:
        # serverSelectionTimeoutMS, connectTimeoutMS, socketTimeoutMS
        if connection.connectionOptions and connection.connectionOptions.root:
            args = connection.connectionOptions.root

        client = MongoClient(mongo_url, **{"driver": DRIVER_INFO, **args})  # pyright: ignore[reportArgumentType]
        self._on_close(client.close)
        return client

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
        service_connection = self.service_connection

        class SchemaHolder(BaseModel):
            database: str | None = None

        holder = SchemaHolder()

        def test_get_databases(client_: MongoClient, holder_: SchemaHolder, database_name: str | None = None):
            # If database name is provided, use it directly instead of listing all databases
            if database_name:
                holder_.database = database_name
            else:
                for database in client_.list_database_names():
                    holder_.database = database
                    break

        def test_get_collections(client_: MongoClient, holder_: SchemaHolder):
            database = client_.get_database(holder_.database)
            database.list_collection_names()

        test_fn = {
            "CheckAccess": client.server_info,
            "GetDatabases": partial(test_get_databases, client, holder, service_connection.databaseSchema),
            "GetCollections": partial(test_get_collections, client, holder),
        }

        return test_connection_steps(
            metadata=metadata,
            test_fn=test_fn,
            service_type=service_connection.type.value,  # pyright: ignore[reportOptionalMemberAccess]
            automation_workflow=automation_workflow,
            timeout_seconds=timeout_seconds,
        )
