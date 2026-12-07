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

import pytest

from metadata.generated.schema.entity.services.connections.database.oracleConnection import (
    OracleConnection as OracleConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.database.oracleConnection import (
    OracleDatabaseSchema,
    OracleServiceName,
)
from metadata.ingestion.source.database.oracle.connection import OracleConnection


@pytest.mark.parametrize(
    "connection_type",
    [
        OracleServiceName(oracleServiceName="my_service"),
        OracleDatabaseSchema(databaseSchema="my_schema"),
    ],
)
def test_connection_url_requires_host_port_without_tns(connection_type):
    connection = OracleConnectionConfig(
        username="admin",
        password="password",
        oracleConnectionType=connection_type,
    )

    with pytest.raises(ValueError, match="hostPort is required"):
        OracleConnection.get_connection_url(connection)
