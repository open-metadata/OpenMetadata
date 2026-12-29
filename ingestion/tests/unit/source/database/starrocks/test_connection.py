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
"""Unit tests for StarRocks connection handling."""

from unittest.mock import MagicMock, call, patch

import pytest

from metadata.generated.schema.entity.services.connections.database.starrocksConnection import (
    StarRocksConnection as StarRocksConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.database.starrocksConnection import (
    StarrocksScheme,
)
from metadata.ingestion.source.database.starrocks.connection import StarRocksConnection


def test_basic_auth_builds_expected_url():
    connection = StarRocksConnectionConfig(
        username="openmetadata_user",
        password="openmetadata_password",
        hostPort="localhost:9030",
        databaseSchema="openmetadata_db",
        scheme=StarrocksScheme.mysql_pymysql,
    )
    engine = StarRocksConnection(connection).client
    assert (
        engine.url.render_as_string(hide_password=False)
        == "mysql+pymysql://openmetadata_user:openmetadata_password@localhost:9030/openmetadata_db"
    )


@pytest.mark.parametrize("schema", [None, "sales"])
def test_external_catalog_on_each_physical_connection(schema):
    config = StarRocksConnectionConfig(
        username="reader", hostPort="localhost:9030", catalog="lake-prod", databaseSchema=schema
    )
    engine = StarRocksConnection(config).client
    assert not engine.url.database
    assert config.databaseSchema == schema
    expected = [call("SET CATALOG `lake-prod`")]
    if schema:
        expected.append(call("USE `sales`"))
    with patch.object(engine.dialect, "initialize"), patch.object(engine.dialect, "connect") as connect:
        for _ in range(2):
            dbapi = connect.return_value = MagicMock()
            with engine.connect():
                assert dbapi.cursor.return_value.execute.call_args_list[: len(expected)] == expected
            engine.dispose()


def test_catalog_error_stops_connection():
    config = StarRocksConnectionConfig(username="reader", hostPort="localhost:9030", catalog="restricted")
    engine = StarRocksConnection(config).client
    with patch.object(engine.dialect, "connect") as connect:
        cursor = connect.return_value.cursor.return_value
        cursor.execute.side_effect = RuntimeError("catalog unavailable")
        with pytest.raises(RuntimeError, match="catalog unavailable"):
            engine.connect()
        cursor.close.assert_called_once()
