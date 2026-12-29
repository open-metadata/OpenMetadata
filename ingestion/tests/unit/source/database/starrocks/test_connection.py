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


def test_login_defers_schema_until_after_catalog_selection():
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
        == "mysql+pymysql://openmetadata_user:openmetadata_password@localhost:9030"
    )


@pytest.mark.parametrize(
    "options, catalog",
    [
        ({}, "default_catalog"),
        ({"catalog": None}, "default_catalog"),
        ({"catalog": ""}, "default_catalog"),
        ({"catalog": " "}, "default_catalog"),
        ({"catalog": "default_catalog"}, "default_catalog"),
        ({"catalog": " lake-prod "}, "lake-prod"),
        ({"catalog": "a`b"}, "a``b"),
    ],
)
@pytest.mark.parametrize("schema", [None, "sales"])
def test_catalog_on_each_checkout(options, catalog, schema):
    config = StarRocksConnectionConfig(username="reader", hostPort="localhost:9030", databaseSchema=schema, **options)
    engine = StarRocksConnection(config).client
    assert not engine.url.database
    assert config.databaseSchema == schema
    expected = [call(f"SET CATALOG `{catalog}`")]
    if schema:
        expected.append(call("USE `sales`"))
    with patch.object(engine.dialect, "initialize"), patch.object(engine.dialect, "connect") as connect:
        for _ in range(2):
            dbapi = connect.return_value = MagicMock()
            for _checkout in range(2):
                with engine.connect():
                    execute = dbapi.cursor.return_value.execute
                    assert execute.call_args_list[-len(expected) :] == expected
                    execute.reset_mock()
            engine.dispose()


def test_catalog_error_stops_connection():
    config = StarRocksConnectionConfig(username="reader", hostPort="localhost:9030", catalog="restricted")
    engine = StarRocksConnection(config).client
    with patch.object(engine.dialect, "initialize"), patch.object(engine.dialect, "connect") as connect:
        cursor = connect.return_value.cursor.return_value

        def reject_catalog(statement, *_):
            if statement.startswith("SET CATALOG"):
                raise RuntimeError("catalog unavailable")

        cursor.execute.side_effect = reject_catalog
        with pytest.raises(RuntimeError, match="catalog unavailable"):
            engine.connect()
        cursor.execute.assert_called_with("SET CATALOG `restricted`")
        cursor.close.assert_called()


@pytest.mark.parametrize("catalog", ["default_catalog", "lake"])
def test_connection_workflow_selects_catalog_before_access_check(catalog):
    config = StarRocksConnectionConfig(username="reader", hostPort="localhost:9030", catalog=catalog)
    connection = StarRocksConnection(config)
    engine = connection.client
    metadata = MagicMock()
    step = MagicMock(mandatory=True, shortCircuit=True, description="Check access", errorMessage="Access failed")
    step.name = "CheckAccess"
    metadata.get_by_name.return_value.steps = [step]
    with patch.object(engine.dialect, "initialize"), patch.object(engine.dialect, "connect") as connect:
        cursor = connect.return_value.cursor.return_value
        cursor.description = [("answer", 3, None, None, None, None, None)]
        cursor.fetchone.return_value = (42,)
        result = connection.test_connection(metadata, automation_workflow=MagicMock(), timeout_seconds=None)
        statements = [item.args[0] for item in cursor.execute.call_args_list]
        assert f"SET CATALOG `{catalog}`" in statements
        assert "SELECT" in statements[-1].upper()
        assert result.steps[0].passed, result.steps[0].errorLog
