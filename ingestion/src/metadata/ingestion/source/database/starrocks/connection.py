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

from contextlib import closing

from sqlalchemy import event
from sqlalchemy.engine import Engine

from metadata.generated.schema.entity.automations.workflow import (
    Workflow as AutomationWorkflow,
)
from metadata.generated.schema.entity.services.connections.database.starrocksConnection import (
    StarRocksConnection as StarRocksConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.testConnectionResult import (
    TestConnectionResult,
)
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.connections.strategies import BasicAuthStrategy
from metadata.ingestion.connections.test_connections import (
    test_connection_db_schema_sources,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.starrocks.queries import (
    STARROCKS_SQL_STATEMENT_TEST,
)
from metadata.ingestion.source.database.starrocks.utils import external_catalog
from metadata.utils.constants import THREE_MIN


class StarRocksConnection(BaseConnection[StarRocksConnectionConfig, Engine]):
    def _get_client(self) -> Engine:
        """
        Return the SQLAlchemy Engine for StarRocks.
        """
        config = self.service_connection
        catalog = external_catalog(config.catalog)
        if not catalog:
            return BasicAuthStrategy(config).build()

        # PyMySQL would select the schema in the internal catalog during login.
        engine = BasicAuthStrategy(config.model_copy(update={"databaseSchema": None})).build()
        quote = engine.dialect.identifier_preparer.quote_identifier
        statements = [f"SET CATALOG {quote(catalog)}"]
        if config.databaseSchema:
            statements.append(f"USE {quote(config.databaseSchema)}")

        # Catalog selection is session-local, including on pool reconnects.
        @event.listens_for(engine, "connect", insert=True)
        def select_catalog(dbapi_connection, _connection_record):
            with closing(dbapi_connection.cursor()) as cursor:
                for statement in statements:
                    cursor.execute(statement)

        return engine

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
        queries = {
            "GetQueries": STARROCKS_SQL_STATEMENT_TEST.format(
                audit_catalog="default_catalog." if external_catalog(self.service_connection.catalog) else ""
            )
        }
        return test_connection_db_schema_sources(
            metadata=metadata,
            engine=self.client,
            service_connection=self.service_connection,
            automation_workflow=automation_workflow,
            queries=queries,
            timeout_seconds=timeout_seconds,
        )
