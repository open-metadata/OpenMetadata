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
"""StarRocks primary keys are read from information_schema.columns.COLUMN_KEY, not the Key flag of SHOW FULL COLUMNS"""

from copy import deepcopy
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest
from sqlalchemy.dialects.mysql.base import MySQLDialect
from sqlalchemy.exc import OperationalError

from metadata.generated.schema.entity.data.table import Constraint, ConstraintType
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.starrocks.metadata import StarRocksSource

STARROCKS_WORKFLOW_CONFIG = {
    "source": {
        "type": "starrocks",
        "serviceName": "local_starrocks",
        "serviceConnection": {"config": {"type": "StarRocks", "username": "root", "hostPort": "localhost:9030"}},
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "starrocks"},
        }
    },
}

# SHOW FULL COLUMNS column names from StarRocks:
# Field, Type, Collation, Null, Key, Default, Extra, Privileges, Comment
SHOW_FULL_COLUMNS_KEYS = [
    "Field",
    "Type",
    "Collation",
    "Null",
    "Key",
    "Default",
    "Extra",
    "Privileges",
    "Comment",
]


class _ShowColumnsResult:
    """Mimic a SQLAlchemy CursorResult for SHOW FULL COLUMNS: iterable of rows with a keys() method."""

    def __init__(self, rows):
        self._rows = rows

    def keys(self):
        return SHOW_FULL_COLUMNS_KEYS

    def __iter__(self):
        return iter(self._rows)


# SHOW FULL COLUMNS rows from StarRocks.
# StarRocks reports Key as "YES"/"NO" for key participation, never "PRI".
SHOW_FULL_COLUMNS_ROWS = {
    # PRIMARY KEY (dt, id)
    "t_pk_composite": [
        ("dt", "date", "", "NO", "YES", None, "", "", ""),
        ("id", "bigint", "", "NO", "YES", None, "", "", ""),
        ("name", "varchar(50)", "", "YES", "NO", None, "", "", "user name"),
    ],
    # PRIMARY KEY (id)
    "t_pk_single": [
        ("id", "bigint", "", "NO", "YES", None, "", "", ""),
        ("name", "varchar(50)", "", "YES", "NO", None, "", "", ""),
    ],
    # DUPLICATE KEY (k_date, k_id) — no primary key
    "t_dup": [
        ("k_date", "date", "", "NO", "YES", None, "", "", ""),
        ("k_id", "bigint", "", "NO", "YES", None, "", "", ""),
        ("c_int", "int", "", "YES", "NO", None, "", "", ""),
    ],
}

# information_schema.columns rows from StarRocks:
# COLUMN_NAME, COLUMN_DEFAULT, IS_NULLABLE, DATA_TYPE, CHARACTER_MAXIMUM_LENGTH,
# NUMERIC_PRECISION, NUMERIC_SCALE, COLUMN_TYPE, COLUMN_KEY, COLUMN_COMMENT, ORDINAL_POSITION
# COLUMN_KEY follows MySQL semantics: "PRI" for primary key columns, "" otherwise.
SCHEMA_COLUMN_INFO_ROWS = {
    "t_pk_composite": [
        SimpleNamespace(COLUMN_NAME="dt", COLUMN_KEY="PRI"),
        SimpleNamespace(COLUMN_NAME="id", COLUMN_KEY="PRI"),
        SimpleNamespace(COLUMN_NAME="name", COLUMN_KEY=""),
    ],
    "t_pk_single": [
        SimpleNamespace(COLUMN_NAME="id", COLUMN_KEY="PRI"),
        SimpleNamespace(COLUMN_NAME="name", COLUMN_KEY=""),
    ],
    "t_dup": [
        SimpleNamespace(COLUMN_NAME="k_date", COLUMN_KEY=""),
        SimpleNamespace(COLUMN_NAME="k_id", COLUMN_KEY=""),
        SimpleNamespace(COLUMN_NAME="c_int", COLUMN_KEY=""),
    ],
}


def _execute(statement, *args):
    """Answer the connector's queries with the rows StarRocks returns"""
    query = str(statement).strip()
    if "information_schema" in query:
        params = args[0] if args else {}
        table_name = params.get("table_name") if isinstance(params, dict) else None
        return SCHEMA_COLUMN_INFO_ROWS.get(table_name, [])
    # SHOW FULL COLUMNS FROM `schema`.`table`
    return _ShowColumnsResult(SHOW_FULL_COLUMNS_ROWS[query.rsplit(".", 1)[-1].strip("`")])


def _starrocks_source():
    config = deepcopy(STARROCKS_WORKFLOW_CONFIG["source"])
    with (
        patch("metadata.ingestion.source.database.common_db_source.create_connection"),
        patch("metadata.ingestion.source.database.common_db_source.CommonDbSourceService.test_connection"),
    ):
        source = StarRocksSource.create(config, MagicMock())
    source.engine.dialect = MySQLDialect()
    connection = source.engine.connect.return_value
    connection.__enter__.return_value = connection
    connection.execute.side_effect = _execute
    context = source.context.get()
    context.upsert("database_service", "local_starrocks")
    context.upsert("database", "default")
    context.upsert("database_schema", "om_verify")
    return source


@pytest.fixture
def starrocks_source():
    return _starrocks_source()


class TestPrimaryKeyConstraints:
    """Primary keys are read from information_schema.columns.COLUMN_KEY, not SHOW FULL COLUMNS' Key flag"""

    @pytest.mark.parametrize(
        ("table_name", "table_constraints", "column_constraints"),
        [
            pytest.param(
                "t_pk_composite",
                [(ConstraintType.PRIMARY_KEY, ["dt", "id"])],
                {"dt": Constraint.NOT_NULL, "id": Constraint.NOT_NULL, "name": Constraint.NULL},
                id="composite-primary-key",
            ),
            pytest.param(
                "t_pk_single",
                [],
                {"id": Constraint.PRIMARY_KEY, "name": Constraint.NULL},
                id="single-primary-key",
            ),
            pytest.param(
                "t_dup",
                [],
                {"k_date": Constraint.NOT_NULL, "k_id": Constraint.NOT_NULL, "c_int": Constraint.NULL},
                id="duplicate-key-no-primary-key",
            ),
        ],
    )
    def test_primary_key_from_column_key(self, starrocks_source, table_name, table_constraints, column_constraints):
        columns, constraints, _ = starrocks_source.get_columns_and_constraints(
            "om_verify", table_name, "default", inspector=None
        )

        assert [(constraint.constraintType, constraint.columns) for constraint in constraints] == table_constraints
        assert {model_str(column.name): column.constraint for column in columns} == column_constraints

    def test_column_key_query_uses_parameters(self, starrocks_source):
        """The information_schema.columns query must filter by schema and table name"""
        starrocks_source.get_columns_and_constraints("om_verify", "t_pk_composite", "default", inspector=None)

        calls = starrocks_source.engine.connect.return_value.execute.call_args_list
        schema_column_calls = [call for call in calls if "information_schema" in str(call.args[0])]
        assert len(schema_column_calls) == 1
        params = (
            schema_column_calls[0].args[1] if len(schema_column_calls[0].args) > 1 else schema_column_calls[0].kwargs
        )
        assert params == {"schema": "om_verify", "table_name": "t_pk_composite"}

    def test_information_schema_failure_keeps_table_without_primary_keys(self, starrocks_source):
        """A failing information_schema.columns query must not drop the table or its columns"""

        def execute(statement, *args):
            if "information_schema" in str(statement):
                raise OperationalError(str(statement), {}, Exception("Unknown table 'columns'"))
            return _execute(statement, *args)

        execute_mock = starrocks_source.engine.connect.return_value.execute
        execute_mock.side_effect = execute

        columns, constraints, _ = starrocks_source.get_columns_and_constraints(
            "om_verify", "t_pk_composite", "default", inspector=None
        )
        assert constraints == []
        assert Constraint.PRIMARY_KEY not in {column.constraint for column in columns}
        # Columns are still ingested (with NULL/NOT_NULL from SHOW FULL COLUMNS)
        assert {model_str(column.name) for column in columns} == {"dt", "id", "name"}

    def test_no_primary_key_columns_returns_empty_constraints(self, starrocks_source):
        """A table whose information_schema.columns rows have no PRI COLUMN_KEY gets no PK constraint"""
        columns, constraints, _ = starrocks_source.get_columns_and_constraints(
            "om_verify", "t_dup", "default", inspector=None
        )

        assert constraints == []
        assert Constraint.PRIMARY_KEY not in {column.constraint for column in columns}
