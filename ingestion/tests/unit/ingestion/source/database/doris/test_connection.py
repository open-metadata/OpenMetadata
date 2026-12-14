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
"""Unit tests for Doris connection handling."""

import json
import sys
from pathlib import Path
from unittest.mock import MagicMock, patch

import pytest
from pydoris.sqlalchemy.dialect import DorisDialect
from sqlalchemy import DATETIME, TIMESTAMP, Column, Integer, MetaData, Table, select, text

from metadata.generated.schema.entity.services.connections.database.dorisConnection import (
    DorisConnection as DorisConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.database.dorisConnection import (
    DorisScheme,
)
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.source.database.doris.connection import DorisConnection
from metadata.ingestion.source.database.doris.queries import DORIS_TEST_GET_QUERIES
from metadata.utils.sqa_utils import dispatch_to_date_or_datetime

_SEED = (
    Path(__file__).resolve().parents[7]
    / "openmetadata-service/src/main/resources/json/data"
    / "testConnections/database/doris.json"
)


@pytest.fixture
def doris_connection_config() -> DorisConnectionConfig:
    return DorisConnectionConfig(
        username="openmetadata_user",
        password="openmetadata_password",
        hostPort="localhost:9030",
        databaseSchema="openmetadata_db",
        scheme=DorisScheme.doris,
    )


def test_doris_connection_is_base_connection():
    assert issubclass(DorisConnection, BaseConnection)


@pytest.mark.parametrize(
    "column_name",
    ["install", "uninstall", "account_lock", "tablet", "ordinary_column"],
)
def test_doris_identifiers_are_always_quoted(column_name: str, doris_connection_config: DorisConnectionConfig):
    table = Table(
        "events",
        MetaData(),
        Column("id", Integer),
        Column(column_name, Integer),
    )

    with DorisConnection(doris_connection_config) as owned:
        query = str(select(table.c.id, table.c[column_name]).compile(dialect=owned.client.dialect))

    assert "`events`.`id`" in query
    assert f"`events`.`{column_name}`" in query
    assert "FROM `events`" in query


@pytest.mark.parametrize(
    "column_type",
    [DATETIME(), TIMESTAMP()],
    ids=["datetime", "timestamp"],
)
def test_doris_time_partition_filter_uses_datetime_cast(column_type: DATETIME | TIMESTAMP):
    partition_boundary = dispatch_to_date_or_datetime(1, text("DAY"), column_type)

    query = str(partition_boundary.compile(dialect=DorisDialect()))

    assert query == "CAST(CURRENT_TIMESTAMP - interval '1' DAY AS DATETIME)"


def test_basic_auth_builds_doris_engine(
    doris_connection_config: DorisConnectionConfig,
):
    with DorisConnection(doris_connection_config) as owned:
        assert owned.client.dialect.name == "pydoris"
        assert (
            owned.client.url.render_as_string(hide_password=False)
            == "doris://openmetadata_user:openmetadata_password@localhost:9030/openmetadata_db"
        )


def test_doris_engine_does_not_need_mysqlclient(
    doris_connection_config: DorisConnectionConfig,
    monkeypatch: pytest.MonkeyPatch,
):
    monkeypatch.setitem(sys.modules, "MySQLdb", None)

    with DorisConnection(doris_connection_config) as owned:
        assert owned.client.dialect.driver == "pymysql"
        assert isinstance(owned.client.dialect, DorisDialect)


def test_test_connection_runs_the_steps_of_its_definition(doris_connection_config: DorisConnectionConfig):
    with (
        patch("metadata.ingestion.connections.test_connections.test_connection_steps") as run_steps,
        patch("metadata.ingestion.connections.test_connections.kill_active_connections"),
        DorisConnection(doris_connection_config) as owned,
    ):
        owned.test_connection(MagicMock())

    test_fn = run_steps.call_args.kwargs["test_fn"]
    assert set(test_fn) == {step["name"] for step in json.loads(_SEED.read_text())["steps"]}
    assert test_fn["GetQueries"].keywords["statement"] == DORIS_TEST_GET_QUERIES
