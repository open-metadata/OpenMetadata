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
Test Mssql using the topology
"""

import re
import types
from collections import namedtuple
from datetime import datetime
from decimal import Decimal
from unittest import TestCase
from unittest.mock import MagicMock, patch

import pytest
from sqlalchemy.types import INTEGER, VARCHAR, BigInteger, Integer, Numeric

import metadata.ingestion.source.database.mssql.utils as mssql_dialet
from metadata.generated.schema.api.data.createDatabase import CreateDatabaseRequest
from metadata.generated.schema.api.data.createDatabaseSchema import (
    CreateDatabaseSchemaRequest,
)
from metadata.generated.schema.api.data.createTable import CreateTableRequest
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.storedProcedure import Language
from metadata.generated.schema.entity.data.table import (
    Column,
    ColumnName,
    DataType,
    TableType,
)
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseConnection,
    DatabaseService,
    DatabaseServiceType,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.basic import (
    EntityName,
    FullyQualifiedEntityName,
    Markdown,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.mssql.lineage import MssqlLineageSource
from metadata.ingestion.source.database.mssql.metadata import MssqlSource
from metadata.ingestion.source.database.mssql.models import MssqlStoredProcedure
from metadata.ingestion.source.database.mssql.queries import (
    MSSQL_GET_DATABASE_COMMENTS,
    MSSQL_GET_FOREIGN_KEY,
    MSSQL_GET_INDEXED_VIEWS,
    MSSQL_GET_SCHEMA_COMMENTS,
    MSSQL_GET_STORED_PROCEDURE_COMMENTS,
    MSSQL_GET_STORED_PROCEDURES,
    MSSQL_SQL_STATEMENT,
    MSSQL_SQL_STATEMENT_CURRENT_DB,
    MSSQL_SQL_STATEMENT_FROM_QUERY_STORE,
    MSSQL_SQL_STATEMENT_FROM_TABLE,
    MSSQL_TEST_GET_QUERIES_FROM_TABLE,
)
from metadata.ingestion.source.database.mssql.usage import MssqlUsageSource
from metadata.ingestion.source.database.stored_procedures_mixin import (
    StoredProcedureLineageMixin,
)
from metadata.utils.sqa_utils import update_mssql_ischema_names

mock_mssql_config = {
    "source": {
        "type": "mssql",
        "serviceName": "test2",
        "serviceConnection": {
            "config": {
                "type": "Mssql",
                "database": "test_database",
                "username": "username",
                "password": "password",
                "hostPort": "localhost:1466",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "mssql"},
        }
    },
}

MOCK_DATABASE_SERVICE = DatabaseService(
    id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb",
    name="mssql_source_test",
    connection=DatabaseConnection(),
    serviceType=DatabaseServiceType.Mssql,
)

MOCK_DATABASE = Database(
    id="a58b1856-729c-493b-bc87-6d2269b43ec0",
    name="sample_database",
    fullyQualifiedName="mssql_source_test.sample_database",
    displayName="sample_database",
    description="",
    service=EntityReference(id="85811038-099a-11ed-861d-0242ac120002", type="databaseService"),
)

MOCK_DATABASE_SCHEMA = DatabaseSchema(
    id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb",
    name="sample.schema",
    fullyQualifiedName="mssql_source_test.sample_database.sample.schema",
    service=EntityReference(id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb", type="database"),
    database=EntityReference(
        id="a58b1856-729c-493b-bc87-6d2269b43ec0",
        type="database",
    ),
)

MOCK_COLUMN_VALUE = [
    {
        "name": "sample_col_1",
        "type": VARCHAR(),
        "nullable": True,
        "default": None,
        "autoincrement": False,
        "system_data_type": "varchar(50)",
        "comment": None,
    },
    {
        "name": "sample_col_2",
        "type": INTEGER(),
        "nullable": True,
        "default": None,
        "autoincrement": False,
        "system_data_type": "int",
        "comment": None,
    },
    {
        "name": "sample_col_3",
        "type": VARCHAR(),
        "nullable": True,
        "default": None,
        "autoincrement": False,
        "system_data_type": "varchar(50)",
        "comment": None,
    },
    {
        "name": "sample_col_4",
        "type": VARCHAR(),
        "nullable": True,
        "default": None,
        "autoincrement": False,
        "comment": None,
        "system_data_type": "varchar(50)",
    },
]

EXPECTED_DATABASE = [
    CreateDatabaseRequest(
        name=EntityName("sample_database"),
        service=FullyQualifiedEntityName("mssql_source_test"),
        default=False,
    )
]

EXPECTED_DATABASE_SCHEMA = [
    CreateDatabaseSchemaRequest(
        name=EntityName("sample.schema"),
        database=FullyQualifiedEntityName("mssql_source_test.sample_database"),
    )
]

EXPECTED_TABLE = [
    CreateTableRequest(
        name=EntityName("sample_table"),
        tableType=TableType.Regular.name,
        columns=[
            Column(
                name=ColumnName("sample_col_1"),
                dataType=DataType.VARCHAR.name,
                dataLength=1,
                dataTypeDisplay="varchar(50)",
                constraint="NULL",
                tags=None,
            ),
            Column(
                name=ColumnName("sample_col_2"),
                dataType=DataType.INT.name,
                dataLength=1,
                dataTypeDisplay="int",
                constraint="NULL",
                tags=None,
            ),
            Column(
                name=ColumnName("sample_col_3"),
                dataType=DataType.VARCHAR.name,
                dataLength=1,
                dataTypeDisplay="varchar(50)",
                constraint="NULL",
                tags=None,
            ),
            Column(
                name=ColumnName("sample_col_4"),
                dataType=DataType.VARCHAR.name,
                dataLength=1,
                dataTypeDisplay="varchar(50)",
                constraint="NULL",
                tags=None,
            ),
        ],
        tableConstraints=[],
        databaseSchema=FullyQualifiedEntityName('mssql_source_test.sample_database."sample.schema"'),
    )
]


# Where the connection points before the run walks to its first database.
ENTRY_POINT_DATABASE = "<entry point>"


class MssqlUnitTest(TestCase):
    """
    Implements the necessary methods to extract
    Mssql Unit Test
    """

    @patch("metadata.ingestion.source.database.common_db_source.CommonDbSourceService.test_connection")
    def setUp(self, test_connection) -> None:
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_mssql_config)
        self.mssql = MssqlSource.create(
            mock_mssql_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        self.mssql.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        self.thread_id = self.mssql.context.get_current_thread_id()
        self.mssql._inspector_map[self.thread_id] = types.SimpleNamespace()
        self.mssql._inspector_map[self.thread_id].get_columns = lambda table_name, schema_name, table_type, db_name: (
            MOCK_COLUMN_VALUE
        )
        self.mssql._inspector_map[self.thread_id].get_pk_constraint = lambda table_name, schema_name: []
        self.mssql._inspector_map[self.thread_id].get_unique_constraints = lambda table_name, schema_name: []
        self.mssql._inspector_map[self.thread_id].get_foreign_keys = lambda table_name, schema_name: []

    def test_yield_database(self):
        assert [either.right for either in self.mssql.yield_database(MOCK_DATABASE.name.root)] == EXPECTED_DATABASE

    @mssql_dialet.db_plus_owner
    def mock_function(self, connection, tablename, dbname, owner, schema, **kw):  # pylint: disable=unused-argument
        # Mock function for testing
        return schema

    def test_schema_with_dot(self):
        # Test when the schema contains a dot
        result = self.mock_function(  # pylint: disable=no-value-for-parameter
            "mock_dialect",
            "mock_connection",
            "your.schema",
        )
        self.assertEqual(result, "[your.schema]")

    def test_yield_schema(self):
        self.mssql.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        assert EXPECTED_DATABASE_SCHEMA == [  # noqa: SIM300
            either.right for either in self.mssql.yield_database_schema(model_str(MOCK_DATABASE_SCHEMA.name))
        ]

    def test_yield_table(self):
        self.mssql.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        self.mssql.context.get().__dict__["database_schema"] = MOCK_DATABASE_SCHEMA.name.root
        assert [either.right for either in self.mssql.yield_table(("sample_table", "Regular"))] == EXPECTED_TABLE

    def test_get_stored_procedures(self):
        """
        Test that stored procedures are filtered correctly
        """
        self.mssql.source_config.includeStoredProcedures = True
        self.mssql.source_config.storedProcedureFilterPattern = FilterPattern(excludes=["sp_exclude"])
        self.mssql.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        self.mssql.context.get().__dict__["database_schema"] = MOCK_DATABASE_SCHEMA.name.root

        mock_engine = MagicMock()
        self.mssql.engine = mock_engine

        # Mock rows as objects with _asdict() to mimic SQLAlchemy Row
        row1 = MagicMock()
        row1._asdict.return_value = {
            "name": "sp_include",
            "definition": "def1",
            "language": "SQL",
            "owner": "owner",
        }
        row2 = MagicMock()
        row2._asdict.return_value = {
            "name": "sp_exclude",
            "definition": "def2",
            "language": "SQL",
            "owner": "owner",
        }

        mock_conn = MagicMock()
        mock_conn.execute.return_value.all.return_value = [row1, row2]
        mock_engine.connect.return_value.__enter__ = MagicMock(return_value=mock_conn)
        mock_engine.connect.return_value.__exit__ = MagicMock(return_value=False)

        results = list(self.mssql.get_stored_procedures())

        self.assertEqual(len(results), 1)
        self.assertEqual(results[0].name, "sp_include")

        # The executed SQL must scope sys.procedures by the routine's schema so a
        # same-named procedure in another schema cannot fan out and override the
        # definition (regression guard for the cross-schema join bug).
        executed_sql = str(mock_conn.execute.call_args.args[0])
        self.assertIn("sch.name = r.ROUTINE_SCHEMA", executed_sql)
        # The database and schema predicates are passed as bound parameters, not
        # interpolated into the SQL. This keeps names containing apostrophes (legal
        # SQL Server delimited identifiers like [O'Brien]) from breaking the query.
        self.assertIn(":database_name", executed_sql)
        self.assertIn(":schema_name", executed_sql)
        self.assertNotIn(f"'{MOCK_DATABASE.name.root}'", executed_sql)
        self.assertNotIn(f"'{MOCK_DATABASE_SCHEMA.name.root}'", executed_sql)
        executed_params = mock_conn.execute.call_args.args[1]
        self.assertEqual(
            executed_params,
            {
                "database_name": MOCK_DATABASE.name.root,
                "schema_name": MOCK_DATABASE_SCHEMA.name.root,
            },
        )

    def test_get_stored_procedures_with_apostrophe_in_schema_name(self):
        """
        A schema or database name containing an apostrophe (a legal SQL Server
        delimited identifier, e.g. ``[O'Brien]``) must not break stored-procedure
        ingestion.

        The old implementation interpolated the names into single-quoted T-SQL
        string literals via ``.format()``, so ``ROUTINE_SCHEMA = 'O'Brien'``
        produced a syntax error and the procedures for that schema silently
        vanished from the catalogue. The fix passes the names as bound
        parameters, which keeps the apostrophe out of the SQL text entirely.
        """
        apostrophe_database = "O'Brien_db"
        apostrophe_schema = "O'Brien"
        self.mssql.source_config.includeStoredProcedures = True
        self.mssql.source_config.storedProcedureFilterPattern = None
        self.mssql.context.get().__dict__["database"] = apostrophe_database
        self.mssql.context.get().__dict__["database_schema"] = apostrophe_schema

        mock_engine = MagicMock()
        self.mssql.engine = mock_engine

        row = MagicMock()
        row._asdict.return_value = {
            "name": "sp_apostrophe_schema",
            "definition": "def1",
            "language": "SQL",
            "owner": "owner",
        }

        mock_conn = MagicMock()
        mock_conn.execute.return_value.all.return_value = [row]
        mock_engine.connect.return_value.__enter__ = MagicMock(return_value=mock_conn)
        mock_engine.connect.return_value.__exit__ = MagicMock(return_value=False)

        results = list(self.mssql.get_stored_procedures())

        # The procedure for the apostrophe-named schema must be yielded: the
        # bound-parameter call must not raise, so the producer is not dropped.
        self.assertEqual(len(results), 1)
        self.assertEqual(results[0].name, "sp_apostrophe_schema")

        # The apostrophe must travel in the params dict, never in the SQL text.
        # Interpolating it (``ROUTINE_SCHEMA = 'O'Brien'``) is the regression we
        # guard against: it would create an unbalanced string literal.
        executed_sql = str(mock_conn.execute.call_args.args[0])
        executed_params = mock_conn.execute.call_args.args[1]
        self.assertNotIn(apostrophe_schema, executed_sql)
        self.assertNotIn(apostrophe_database, executed_sql)
        self.assertEqual(
            executed_params,
            {
                "database_name": apostrophe_database,
                "schema_name": apostrophe_schema,
            },
        )

    def test_get_stored_procedures_degrades_gracefully_on_query_failure(self):
        """A permission/syntax failure listing stored procedures for one schema
        is reported as a warning, not a hard failure that tanks the workflow's
        success percentage - the rest of ingestion is unaffected."""
        self.mssql.source_config.includeStoredProcedures = True
        self.mssql.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        self.mssql.context.get().__dict__["database_schema"] = MOCK_DATABASE_SCHEMA.name.root
        self.mssql.status = MagicMock()

        mock_engine = MagicMock()
        mock_engine.connect.side_effect = Exception("The SELECT permission was denied on sql_modules")
        self.mssql.engine = mock_engine

        results = list(self.mssql.get_stored_procedures())

        self.assertEqual(results, [])
        self.mssql.status.warning.assert_called_once()
        self.mssql.status.failed.assert_not_called()


class TestUpdateMssqlIschemaNames:
    """Verify update_mssql_ischema_names mutates the dict in-place and returns None."""

    @patch("metadata.ingestion.source.database.common_db_source.CommonDbSourceService.test_connection")
    def setup_method(self, _method, test_connection):
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_mssql_config)
        self.mssql = MssqlSource.create(
            mock_mssql_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )

    EXPECTED_MSSQL_TYPES = [  # noqa: RUF012
        "nvarchar",
        "nchar",
        "ntext",
        "bit",
        "image",
        "binary",
        "smallmoney",
        "money",
        "real",
        "smalldatetime",
        "datetime2",
        "datetimeoffset",
        "sql_variant",
        "uniqueidentifier",
        "xml",
        "hierarchyid",
        "geography",
        "geometry",
    ]

    def test_returns_none(self):
        result = update_mssql_ischema_names({})
        assert result is None

    def test_mutates_dict_in_place(self):
        target = {}
        update_mssql_ischema_names(target)
        for type_key in self.EXPECTED_MSSQL_TYPES:
            assert type_key in target, f"'{type_key}' was not added by update_mssql_ischema_names"

    def test_all_added_types_are_not_none(self):
        target = {}
        update_mssql_ischema_names(target)
        for type_key in self.EXPECTED_MSSQL_TYPES:
            assert target[type_key] is not None, f"'{type_key}' was mapped to None"
            expected_name = "UUID" if type_key == "uniqueidentifier" else type_key.upper()
            assert repr(target[type_key]()) == f"{expected_name}()"

    def test_does_not_overwrite_existing_entries(self):
        sentinel = object()
        target = {"existing_key": sentinel}
        update_mssql_ischema_names(target)
        assert target["existing_key"] is sentinel

    def _setup_stored_procedure_context(self):
        self.mssql.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        self.mssql.context.get().__dict__["database_schema"] = MOCK_DATABASE_SCHEMA.name.root
        self.mssql.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        self.mssql.stored_procedure_desc_map = {}
        self.mssql.encrypted_procedures_cache = {}

    def test_yield_stored_procedure_encrypted_no_definition(self):
        """Encrypted procedure with no definition gets the encrypted message as code"""
        self._setup_stored_procedure_context()
        cache_key = (MOCK_DATABASE.name.root, MOCK_DATABASE_SCHEMA.name.root)
        self.mssql.encrypted_procedures_cache[cache_key] = {"sp_encrypted"}

        sp = MssqlStoredProcedure(name="sp_encrypted", language="SQL", definition=None)
        results = [either.right for either in self.mssql.yield_stored_procedure(sp)]

        assert len(results) == 1
        assert results[0].description is None
        assert results[0].storedProcedureCode.code == (
            "-- Unable to fetch code as this is an encrypted stored procedure"
        )

    def test_yield_stored_procedure_encrypted_with_description(self):
        """Encrypted procedure with existing description preserves description, sets code"""
        self._setup_stored_procedure_context()
        self.mssql.stored_procedure_desc_map[
            (
                MOCK_DATABASE.name.root,
                MOCK_DATABASE_SCHEMA.name.root,
                "sp_encrypted",
            )
        ] = "My procedure description"
        cache_key = (MOCK_DATABASE.name.root, MOCK_DATABASE_SCHEMA.name.root)
        self.mssql.encrypted_procedures_cache[cache_key] = {"sp_encrypted"}

        sp = MssqlStoredProcedure(name="sp_encrypted", language="SQL", definition=None)
        results = [either.right for either in self.mssql.yield_stored_procedure(sp)]

        assert len(results) == 1
        assert results[0].description == Markdown("My procedure description")
        assert results[0].storedProcedureCode.code == (
            "-- Unable to fetch code as this is an encrypted stored procedure"
        )

    def test_yield_stored_procedure_not_encrypted(self):
        """Non-encrypted procedure keeps its definition as code, no encrypted message"""
        self._setup_stored_procedure_context()
        cache_key = (MOCK_DATABASE.name.root, MOCK_DATABASE_SCHEMA.name.root)
        self.mssql.encrypted_procedures_cache[cache_key] = set()

        sp = MssqlStoredProcedure(
            name="sp_normal",
            language="SQL",
            definition="CREATE PROC sp_normal AS SELECT 1",
        )
        results = [either.right for either in self.mssql.yield_stored_procedure(sp)]

        assert len(results) == 1
        assert results[0].description is None
        assert results[0].storedProcedureCode.code == "CREATE PROC sp_normal AS SELECT 1"

    def test_get_encrypted_procedures_caches_per_schema(self):
        """_get_encrypted_procedures queries once per schema and caches"""
        self._setup_stored_procedure_context()

        mock_engine = MagicMock()
        self.mssql.engine = mock_engine

        row = MagicMock()
        row.procedure_name = "sp_secret"
        mock_conn = MagicMock()
        mock_conn.execute.return_value.all.return_value = [row]
        mock_engine.connect.return_value.__enter__ = MagicMock(return_value=mock_conn)
        mock_engine.connect.return_value.__exit__ = MagicMock(return_value=False)

        database = MOCK_DATABASE.name.root
        schema = MOCK_DATABASE_SCHEMA.name.root
        result1 = self.mssql._get_encrypted_procedures(database, schema)
        result2 = self.mssql._get_encrypted_procedures(database, schema)

        assert result1 == {"sp_secret"}
        assert result1 == result2
        mock_conn.execute.assert_called_once()

    def test_get_encrypted_procedures_handles_error(self):
        """_get_encrypted_procedures returns empty set on query failure"""
        self._setup_stored_procedure_context()

        mock_engine = MagicMock()
        self.mssql.engine = mock_engine

        mock_conn = MagicMock()
        mock_conn.execute.side_effect = Exception("connection error")
        mock_engine.connect.return_value.__enter__ = MagicMock(return_value=mock_conn)
        mock_engine.connect.return_value.__exit__ = MagicMock(return_value=False)

        result = self.mssql._get_encrypted_procedures("test_db", "dbo")

        assert result == set()

    def test_load_description_maps_degrades_gracefully(self):
        """A failing description query is isolated: it is logged, not raised, and the
        remaining independent description loads still run so ingestion continues"""
        self.mssql.encrypted_procedures_cache = {("db", "dbo"): {"sp"}}

        with (
            patch.object(MssqlSource, "set_schema_description_map", side_effect=Exception("boom")) as schema_map,
            patch.object(MssqlSource, "set_database_description_map") as database_map,
            patch.object(MssqlSource, "set_stored_procedure_description_map") as procedure_map,
        ):
            # Must not raise even though the first description query failed
            self.mssql._load_description_maps()

        # A failure in one load must not skip the other independent loads
        schema_map.assert_called_once()
        database_map.assert_called_once()
        procedure_map.assert_called_once()
        assert self.mssql.encrypted_procedures_cache == {}

    def test_load_description_maps_resets_encrypted_cache(self):
        """The per-database encrypted-procedure cache is reset on each database"""
        self.mssql.encrypted_procedures_cache = {("db", "dbo"): {"sp"}}

        with (
            patch.object(MssqlSource, "set_schema_description_map"),
            patch.object(MssqlSource, "set_database_description_map"),
            patch.object(MssqlSource, "set_stored_procedure_description_map"),
        ):
            self.mssql._load_description_maps()

        assert self.mssql.encrypted_procedures_cache == {}

    def test_failed_database_recorded_in_status(self):
        """A database that fails to connect is recorded in status and not yielded"""
        self.mssql.config.serviceConnection.root.config.ingestAllDatabases = True
        self.mssql.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        self.mssql.status = MagicMock()

        with (
            patch.object(MssqlSource, "get_database_names_raw", return_value=iter(["bad_db"])),
            patch.object(MssqlSource, "_load_description_maps"),
            patch.object(MssqlSource, "set_inspector", side_effect=Exception("cannot connect")),
        ):
            yielded = list(self.mssql.get_database_names())

        assert yielded == []
        self.mssql.status.failed.assert_called_once()

    def test_failed_single_database_recorded_in_status(self):
        """In single-database mode a connection failure is recorded in status and not
        yielded, matching the ingest-all-databases branch instead of aborting the run."""
        self.mssql.config.serviceConnection.root.config.ingestAllDatabases = False
        self.mssql.config.serviceConnection.root.config.database = "only_db"
        self.mssql.status = MagicMock()

        with (
            patch.object(MssqlSource, "_load_description_maps"),
            patch.object(MssqlSource, "set_inspector", side_effect=Exception("cannot connect")),
        ):
            yielded = list(self.mssql.get_database_names())

        assert yielded == []
        self.mssql.status.failed.assert_called_once()

    def _record_which_database_each_load_reads(self):
        """
        Stand in for the connection: `set_inspector` moves it, the description
        loaders record where it was pointing when they ran. That pairing is the
        property under test - reading before the move records the database the
        run has just left, which is what left every database undocumented.

        Whether the inspector truly repoints, and whether the descriptions that
        come back belong to that database, is asserted against a real server in
        tests/integration/ingestion/source/database/mssql/test_reflection.py.
        """
        connection = {"database": ENTRY_POINT_DATABASE}
        read_from = []

        def switch(database_name):
            connection["database"] = database_name

        def load():
            read_from.append(connection["database"])

        return (
            read_from,
            patch.object(MssqlSource, "set_inspector", side_effect=switch),
            patch.object(MssqlSource, "_load_description_maps", side_effect=load),
        )

    def test_descriptions_are_read_from_each_database_after_connecting_to_it(self):
        """Every description query reads the connected database (they select
        DB_NAME()), so a load that runs before the switch reads the previous
        database and no lookup can match the maps it builds."""
        self.mssql.config.serviceConnection.root.config.ingestAllDatabases = True
        self.mssql.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        read_from, switching, loading = self._record_which_database_each_load_reads()

        with (
            patch.object(MssqlSource, "get_database_names_raw", return_value=iter(["db_one", "db_two"])),
            switching,
            loading,
        ):
            yielded = list(self.mssql.get_database_names())

        assert yielded == ["db_one", "db_two"]
        assert read_from == yielded

    def test_descriptions_are_read_after_connecting_for_a_single_database(self):
        """The single-database path holds the same property as the multi-database one."""
        self.mssql.config.serviceConnection.root.config.ingestAllDatabases = False
        configured_database = self.mssql.config.serviceConnection.root.config.database
        read_from, switching, loading = self._record_which_database_each_load_reads()

        with switching, loading:
            yielded = list(self.mssql.get_database_names())

        assert yielded == [configured_database]
        assert read_from == yielded

    @staticmethod
    def _inspector_listing(*view_names):
        return property(lambda _self: types.SimpleNamespace(get_view_names=lambda schema_name: list(view_names)))

    def test_indexed_views_are_reported_as_materialized_views(self):
        """An indexed view is persisted and engine-maintained, so calling it a plain
        view understates it."""
        with (
            patch.object(
                MssqlSource,
                "inspector",
                new_callable=lambda: self._inspector_listing("plain_view", "indexed_view"),
            ),
            patch.object(MssqlSource, "_get_indexed_views", return_value={"indexed_view"}),
        ):
            views = self.mssql.query_view_names_and_types("sales")

        assert [(view.name, view.type_) for view in views] == [
            ("plain_view", TableType.View),
            ("indexed_view", TableType.MaterializedView),
        ]

    def test_a_failure_to_detect_indexed_views_leaves_them_as_plain_views(self):
        """The finer type is optional metadata: losing it must not lose the views."""
        self.mssql.engine = _raising_engine()

        with patch.object(MssqlSource, "inspector", new_callable=lambda: self._inspector_listing("plain_view")):
            views = self.mssql.query_view_names_and_types("sales")

        assert [(view.name, view.type_) for view in views] == [("plain_view", TableType.View)]

    def test_indexed_view_query_matches_only_a_unique_clustered_index(self):
        """That index is what makes a view indexed, and nothing else must match."""
        assert "i.type = 1" in MSSQL_GET_INDEXED_VIEWS
        assert "i.is_unique = 1" in MSSQL_GET_INDEXED_VIEWS


class TestMssqlClrStoredProcedures:
    """CLR (assembly) stored procedures -- ``sys.objects.type = 'PC'`` -- have
    no row in ``sys.sql_modules`` (their definition lives in
    ``sys.assembly_modules``), so an INNER JOIN to ``sys.sql_modules`` silently
    drops them from the catalogue. The stored-procedure query must LEFT JOIN
    ``sys.sql_modules`` so CLR procedures survive with ``definition = NULL`` and
    ``ROUTINE_BODY = 'EXTERNAL'``, which maps to ``Language.External``.

    Regression guard for the data loss introduced when the 4000-char
    truncation fix (PR #16002) swapped ``ROUTINE_DEFINITION`` for an INNER JOIN
    to ``sys.sql_modules``.
    """

    @patch("metadata.ingestion.source.database.common_db_source.CommonDbSourceService.test_connection")
    def setup_method(self, _method, test_connection):
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_mssql_config)
        self.mssql = MssqlSource.create(
            mock_mssql_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )

    def _setup_stored_procedure_context(self):
        self.mssql.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        self.mssql.context.get().__dict__["database_schema"] = MOCK_DATABASE_SCHEMA.name.root
        self.mssql.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        self.mssql.stored_procedure_desc_map = {}
        self.mssql.encrypted_procedures_cache = {}

    def test_get_stored_procedures_query_keeps_clr_procedures(self):
        """The stored-procedure query must LEFT JOIN sys.sql_modules so CLR
        procedures (sys.objects.type='PC', absent from sys.sql_modules) survive
        with definition=NULL instead of being dropped by an INNER JOIN."""
        assert "LEFT JOIN sys.sql_modules" in MSSQL_GET_STORED_PROCEDURES
        # Every JOIN to sys.sql_modules must be a LEFT JOIN. A bare INNER JOIN
        # would silently drop CLR (type PC) procedures which have no
        # sys.sql_modules row. "LEFT JOIN sys.sql_modules" also contains the
        # substring "JOIN sys.sql_modules", so equality proves each join is a
        # LEFT join rather than an INNER one.
        all_joins = MSSQL_GET_STORED_PROCEDURES.count("JOIN sys.sql_modules")
        left_joins = MSSQL_GET_STORED_PROCEDURES.count("LEFT JOIN sys.sql_modules")
        assert all_joins == left_joins

    def test_get_stored_procedures_yields_clr_row_as_external(self):
        """A CLR procedure surfaces from INFORMATION_SCHEMA.ROUTINES with
        ROUTINE_BODY='EXTERNAL' and, thanks to the LEFT JOIN, definition=NULL.
        The producer must parse and yield that row -- it must not be silently
        dropped before reaching Python."""
        self._setup_stored_procedure_context()
        row = MagicMock()
        row._asdict.return_value = {
            "name": "sp_clr_proc",
            "definition": None,
            "language": "EXTERNAL",
            "owner": None,
        }

        self.mssql.source_config.includeStoredProcedures = True
        self.mssql.source_config.storedProcedureFilterPattern = None

        mock_engine = MagicMock()
        self.mssql.engine = mock_engine
        mock_conn = MagicMock()
        mock_conn.execute.return_value.all.return_value = [row]
        mock_engine.connect.return_value.__enter__ = MagicMock(return_value=mock_conn)
        mock_engine.connect.return_value.__exit__ = MagicMock(return_value=False)

        results = list(self.mssql.get_stored_procedures())

        assert len(results) == 1
        assert results[0].name == "sp_clr_proc"
        assert results[0].language == "EXTERNAL"
        assert results[0].definition is None

    def test_yield_stored_procedure_external_language_keeps_none_code(self):
        """A CLR (EXTERNAL) stored procedure carries no T-SQL definition, so its
        code is None and its language is Language.External -- the now-live
        EXTERNAL arm of STORED_PROC_LANGUAGE_MAP. A CLR procedure is never
        encrypted (OBJECTPROPERTY IsEncrypted is only true for T-SQL WITH
        ENCRYPTION), so the encrypted branch must not substitute a placeholder
        and code stays None."""
        self._setup_stored_procedure_context()
        cache_key = (MOCK_DATABASE.name.root, MOCK_DATABASE_SCHEMA.name.root)
        self.mssql.encrypted_procedures_cache[cache_key] = set()

        sp = MssqlStoredProcedure(name="sp_clr_proc", language="EXTERNAL", definition=None)
        results = [either.right for either in self.mssql.yield_stored_procedure(sp)]

        assert len(results) == 1
        assert results[0].storedProcedureCode.language == Language.External
        assert results[0].storedProcedureCode.code is None

    def test_yield_stored_procedure_external_language_not_substituted_by_encrypted_cache(self):
        """An EXTERNAL procedure whose name is not in the encrypted cache keeps
        code=None. This guards the boundary between the encrypted placeholder
        path (T-SQL WITH ENCRYPTION) and the CLR path: a CLR procedure must
        never pick up the encrypted-procedure placeholder."""
        self._setup_stored_procedure_context()
        cache_key = (MOCK_DATABASE.name.root, MOCK_DATABASE_SCHEMA.name.root)
        # The encrypted cache holds a *different* procedure name.
        self.mssql.encrypted_procedures_cache[cache_key] = {"sp_encrypted_sql"}

        sp = MssqlStoredProcedure(name="sp_clr_proc", language="EXTERNAL", definition=None)
        results = [either.right for either in self.mssql.yield_stored_procedure(sp)]

        assert len(results) == 1
        assert results[0].storedProcedureCode.language == Language.External
        assert results[0].storedProcedureCode.code is None
        assert results[0].storedProcedureCode.code != (
            "-- Unable to fetch code as this is an encrypted stored procedure"
        )


class MssqlIdentityColumnTest(TestCase):
    """Regression tests for identity column reflection.

    BigInteger identity columns previously crashed with
    ``module 'sqlalchemy.util.compat' has no attribute 'long_type'`` on
    SQLAlchemy 2.0, dropping every column of the affected table.
    """

    def test_bigint_identity_returns_int_values(self):
        result = mssql_dialet.get_identity_values(BigInteger(), Decimal("1"), Decimal("1"))

        assert result == {"start": 1, "increment": 1}
        assert isinstance(result["start"], int)
        assert isinstance(result["increment"], int)

    def test_int_identity_returns_int_values(self):
        result = mssql_dialet.get_identity_values(Integer(), Decimal("5"), Decimal("2"))

        assert result == {"start": 5, "increment": 2}
        assert isinstance(result["start"], int)
        assert isinstance(result["increment"], int)

    def test_non_integer_identity_keeps_original_values(self):
        start, increment = Decimal("1.0"), Decimal("1.0")
        result = mssql_dialet.get_identity_values(Numeric(), start, increment)

        assert result == {"start": start, "increment": increment}

    def test_missing_seed_returns_empty_dict(self):
        assert mssql_dialet.get_identity_values(BigInteger(), None, Decimal("1")) == {}
        assert mssql_dialet.get_identity_values(BigInteger(), Decimal("1"), None) == {}


class TestMssqlForeignKeyReferredDatabase:
    """``get_foreign_keys`` must report the database holding the referred table.

    Without it the caller builds the referred FQN with a ``None`` database and the
    constraint is dropped.
    """

    @staticmethod
    def _fk_row(constraint_name, constrained_column, referred_column):
        return (
            "sales",  # constraint schema
            constraint_name,
            1,  # ordinal position
            constrained_column,
            "sales",  # referred schema
            "customers",
            referred_column,
            None,  # match rule
            "NO ACTION",
            "NO ACTION",
            "my_catalog",  # DB_NAME()
        )

    def _foreign_keys(self, rows):
        from sqlalchemy.dialects.mssql.base import MSDialect

        connection = MagicMock()
        connection.execute.return_value.fetchall.return_value = rows

        return mssql_dialet.get_foreign_keys(MSDialect(), connection, "orders", schema="sales")

    def test_referred_database_comes_from_the_query(self):
        keys = self._foreign_keys([self._fk_row("fk_orders_customer", "customer_id", "id")])

        assert [key["referred_database"] for key in keys] == ["my_catalog"]

    def test_query_selects_the_database_name(self):
        assert "DB_NAME() AS referred_database" in MSSQL_GET_FOREIGN_KEY

    def test_multi_column_key_is_still_grouped(self):
        (key,) = self._foreign_keys(
            [
                self._fk_row("fk_orders_customer", "customer_id", "id"),
                self._fk_row("fk_orders_customer", "customer_region", "region"),
            ]
        )

        assert key["name"] == "fk_orders_customer"
        assert key["referred_table"] == "customers"
        assert key["constrained_columns"] == ["customer_id", "customer_region"]
        assert key["referred_columns"] == ["id", "region"]


class TestMssqlTemporalPeriodColumns:
    """``get_columns`` must reflect SYSTEM_TIME period columns.

    Skipping them left system-versioned tables missing their SysStartTime/SysEndTime
    pair from the catalogue entirely.
    """

    @staticmethod
    def _row(name, data_type="datetime2", generated_always_type=0):
        values = {
            "column_name": name,
            "data_type": data_type,
            "is_nullable": "NO",
            "character_maximum_length": None,
            "numeric_precision": None,
            "numeric_scale": None,
            "column_default": None,
            "collation_name": None,
            "generated_always_type": generated_always_type,
        }

        class _Mapping:
            """Rows come back keyed by the column expression, as cursor.mappings() gives them."""

            def __getitem__(self, key):
                return values.get(getattr(key, "key", key))

        return _Mapping()

    def _get_columns(self, rows):
        from sqlalchemy.dialects.mssql.base import MSDialect

        connection = MagicMock()
        connection.execution_options.return_value.execute.return_value.mappings.return_value = rows

        return mssql_dialet.get_columns(MSDialect(), connection, "orders", schema="sales")

    def test_period_columns_are_reflected(self):
        cols = self._get_columns(
            [
                self._row("id", data_type="int"),
                self._row("SysStartTime", generated_always_type=1),
                self._row("SysEndTime", generated_always_type=2),
            ]
        )

        assert [col["name"] for col in cols] == ["id", "SysStartTime", "SysEndTime"]

    def test_a_table_without_period_columns_is_unaffected(self):
        cols = self._get_columns([self._row("id", data_type="int"), self._row("name", data_type="varchar")])

        assert [col["name"] for col in cols] == ["id", "name"]


class TestMssqlQueryStoreSelection:
    """Auto-detection of Query Store vs plan-cache DMVs for MSSQL lineage and usage."""

    _QueryStoreRow = namedtuple("_QueryStoreRow", ["actual_state", "readonly_reason"])

    @classmethod
    def _engine_with_query_store_state(cls, actual_state, readonly_reason=0):
        engine = MagicMock()
        conn = engine.connect.return_value.__enter__.return_value
        # None actual_state simulates an empty result set (no rows).
        if actual_state is None:
            conn.execute.return_value.fetchone.return_value = None
        else:
            # A namedtuple mirrors the real sqlalchemy Row: supports both row[0]
            # and row.actual_state, like the code under test relies on.
            conn.execute.return_value.fetchone.return_value = cls._QueryStoreRow(actual_state, readonly_reason)
        return engine

    def test_query_store_enabled_when_read_write(self):
        assert mssql_dialet.is_query_store_enabled(self._engine_with_query_store_state(2)) is True

    def test_query_store_enabled_when_read_only(self):
        assert mssql_dialet.is_query_store_enabled(self._engine_with_query_store_state(1)) is True

    def test_query_store_disabled_when_off(self):
        assert mssql_dialet.is_query_store_enabled(self._engine_with_query_store_state(0)) is False

    def test_query_store_disabled_when_error_state(self):
        assert mssql_dialet.is_query_store_enabled(self._engine_with_query_store_state(3)) is False

    def test_query_store_disabled_when_null_state(self):
        assert mssql_dialet.is_query_store_enabled(self._engine_with_query_store_state(None)) is False

    def test_query_store_disabled_when_engine_missing(self):
        assert mssql_dialet.is_query_store_enabled(None) is False

    def test_query_store_disabled_when_probe_errors(self):
        engine = MagicMock()
        engine.connect.side_effect = Exception("VIEW DATABASE STATE denied")

        assert mssql_dialet.is_query_store_enabled(engine) is False

    def test_query_store_disabled_on_ag_secondary(self):
        # readonly_reason == 8 means this is a readable AG secondary.  The replica's
        # Query Store contains only the primary's workload, so we must not use it.
        engine = self._engine_with_query_store_state(1, readonly_reason=8)
        assert mssql_dialet.is_query_store_enabled(engine) is False

    def test_query_store_disabled_on_ag_secondary_combined_bits(self):
        # readonly_reason may have the AG-secondary bit (8) combined with other bits.
        # e.g. 8 | 4 = 12.  The bitwise check must catch this; equality would not.
        engine = self._engine_with_query_store_state(1, readonly_reason=12)
        assert mssql_dialet.is_query_store_enabled(engine) is False

    def test_query_store_enabled_on_read_write_ag_secondary_false(self):
        # readonly_reason == 0 — normal read-write database, Query Store is usable.
        engine = self._engine_with_query_store_state(2, readonly_reason=0)
        assert mssql_dialet.is_query_store_enabled(engine) is True

    def test_query_store_enabled_when_readonly_reason_is_null(self):
        # On some SQL Server editions/configs, readonly_reason is SQL NULL for a healthy
        # READ_WRITE database.  None & 8 raises TypeError; (None or 0) & 8 == 0 (not AG secondary).
        engine = self._engine_with_query_store_state(2, readonly_reason=None)
        assert mssql_dialet.is_query_store_enabled(engine) is True

    def test_query_store_enabled_on_read_only_non_ag(self):
        # readonly_reason == 1 — explicit SET READ_ONLY, not an AG secondary.
        # Query Store still reflects this database's own workload.
        engine = self._engine_with_query_store_state(1, readonly_reason=1)
        assert mssql_dialet.is_query_store_enabled(engine) is True

    @staticmethod
    def _lineage_source(query_store_enabled):
        source = MssqlLineageSource.__new__(MssqlLineageSource)
        source._query_store_enabled = query_store_enabled
        source.service_connection = MagicMock(queryHistoryTable=None)
        return source

    def test_uses_query_store_probes_once_and_caches(self):
        source = self._lineage_source(None)
        source.engine = MagicMock()
        with patch(
            "metadata.ingestion.source.database.mssql.query_parser.is_query_store_enabled",
            return_value=True,
        ) as probe:
            assert source.uses_query_store() is True
            assert source.uses_query_store() is True

        probe.assert_called_once()

    def test_resolve_query_log_statement_prefers_query_store(self):
        assert self._lineage_source(True).resolve_query_log_statement() == MSSQL_SQL_STATEMENT_FROM_QUERY_STORE

    def test_resolve_query_log_statement_falls_back_to_dmv(self):
        assert self._lineage_source(False).resolve_query_log_statement() == MSSQL_SQL_STATEMENT

    def test_usage_source_shares_query_store_selection(self):
        source = MssqlUsageSource.__new__(MssqlUsageSource)
        source._query_store_enabled = True
        source.service_connection = MagicMock(queryHistoryTable=None)

        assert source.resolve_query_log_statement() == MSSQL_SQL_STATEMENT_FROM_QUERY_STORE

    def test_stored_procedure_statement_uses_query_store(self):
        source = self._lineage_source(True)
        source.engine = MagicMock()
        source.source_config = MagicMock(queryLogDuration=1)
        with patch(
            "metadata.ingestion.source.database.mssql.lineage.get_sqlalchemy_engine_dateformat",
            return_value=None,
        ):
            statement = source.get_stored_procedure_sql_statement()

        assert "sys.query_store_query" in statement
        assert "object_id <> 0" in statement

    def test_stored_procedure_statement_falls_back_to_dmv(self):
        source = self._lineage_source(False)
        source.engine = MagicMock()
        source.source_config = MagicMock(queryLogDuration=1)
        with patch(
            "metadata.ingestion.source.database.mssql.lineage.get_sqlalchemy_engine_dateformat",
            return_value=None,
        ):
            statement = source.get_stored_procedure_sql_statement()

        assert "sys.dm_exec_procedure_stats" in statement


class TestMssqlDateformatProbe:
    """get_sqlalchemy_engine_dateformat: falls back to the caller's documented
    default instead of crashing source/usage/lineage construction when the
    DBCC USEROPTIONS probe itself fails (e.g. a transient connection issue)."""

    def test_returns_dateformat_value(self):
        engine = MagicMock()
        conn = engine.connect.return_value.__enter__.return_value
        row = MagicMock()
        row._asdict.return_value = {"Set Option": "dateformat", "Value": "ymd"}
        conn.execute.return_value.all.return_value = [row]

        assert mssql_dialet.get_sqlalchemy_engine_dateformat(engine) == "ymd"

    def test_returns_none_when_probe_errors(self):
        engine = MagicMock()
        engine.connect.side_effect = Exception("connection reset")

        assert mssql_dialet.get_sqlalchemy_engine_dateformat(engine) is None


class TestMssqlPerDatabaseQueryStore:
    """Per-database Query Store engine iteration for ingest-all-databases runs."""

    @staticmethod
    def _source(query_store_enabled, ingest_all_databases, query_history_table=None):
        source = MssqlLineageSource.__new__(MssqlLineageSource)
        source._query_store_enabled = query_store_enabled
        source.engine = MagicMock()
        source.service_connection = MagicMock(
            ingestAllDatabases=ingest_all_databases, queryHistoryTable=query_history_table
        )
        return source

    def test_query_history_table_read_once_instead_of_query_store(self):
        source = self._source(query_store_enabled=True, ingest_all_databases=True, query_history_table="dbo.qh")
        source.source_config = MagicMock(resultLimit=10, filterCondition=None)
        source._databases_to_scan = lambda: pytest.fail("a query history table must not scan databases")

        with patch(
            "metadata.ingestion.source.database.mssql.lineage.get_sqlalchemy_engine_dateformat",
            return_value=None,
        ):
            statements = [
                source.get_sql_statement(datetime(2026, 1, 1), datetime(2026, 1, 2)) for _ in source.get_engine()
            ]

        assert len(statements) == 1
        assert "FROM dbo.qh AS h" in statements[0]
        assert "TOP 10" in statements[0]
        assert "lower(t.text) LIKE '%%select%%into%%'" in statements[0]
        assert "sys.query_store" not in statements[0]

    def test_test_connection_probes_every_column_the_run_reads(self):
        run_columns = re.findall(r"^\s+h\.(\w+),?$", MSSQL_SQL_STATEMENT_FROM_TABLE, re.MULTILINE)
        select_list = MSSQL_TEST_GET_QUERIES_FROM_TABLE.split("TOP 1")[1].split("FROM")[0]

        assert len(run_columns) == 9
        assert [column.strip() for column in select_list.split(",")] == run_columns

    def test_query_history_table_keeps_stored_procedures_per_database(self):
        source = self._source(query_store_enabled=True, ingest_all_databases=True, query_history_table="dbo.qh")
        db_engine = MagicMock()
        source._databases_to_scan = lambda: iter(["SalesDW"])
        source._engine_for_database = lambda database: db_engine

        with patch(
            "metadata.ingestion.source.database.mssql.query_parser.is_query_store_enabled",
            return_value=True,
        ):
            assert list(source.get_stored_procedure_engines()) == [db_engine]

    def test_single_engine_when_not_ingest_all_databases(self):
        source = self._source(query_store_enabled=True, ingest_all_databases=False)

        assert list(source.get_engine()) == [source.engine]

    def test_per_database_even_when_initial_database_lacks_query_store(self):
        # Routing is decided per database, not by the initial connection: an ingest-all
        # run reaches every database even when the connection database has Query Store
        # off, so a Query Store database is never missed.
        source = self._source(query_store_enabled=False, ingest_all_databases=True)
        db_engines = {"NoQsInit": MagicMock(), "HasQs": MagicMock()}
        source._databases_to_scan = lambda: iter(["NoQsInit", "HasQs"])
        source._engine_for_database = lambda database: db_engines[database]

        with patch(
            "metadata.ingestion.source.database.mssql.query_parser.is_query_store_enabled",
            side_effect=lambda engine: engine is db_engines["HasQs"],
        ):
            engines = list(source.get_engine())

        assert engines == [db_engines["NoQsInit"], db_engines["HasQs"]]
        db_engines["NoQsInit"].dispose.assert_called_once()
        db_engines["HasQs"].dispose.assert_called_once()

    def test_per_database_engines_when_query_store_and_ingest_all(self):
        source = self._source(query_store_enabled=True, ingest_all_databases=True)
        db_engines = {"SalesDW": MagicMock(), "Inventory": MagicMock()}
        source._databases_to_scan = lambda: iter(["SalesDW", "Inventory"])
        source._engine_for_database = lambda database: db_engines[database]

        with patch(
            "metadata.ingestion.source.database.mssql.query_parser.is_query_store_enabled",
            return_value=True,
        ):
            engines = list(source.get_engine())

        assert engines == [db_engines["SalesDW"], db_engines["Inventory"]]
        db_engines["SalesDW"].dispose.assert_called_once()
        db_engines["Inventory"].dispose.assert_called_once()

    def test_each_database_routed_by_its_own_query_store(self):
        # Hybrid completeness: the Query Store database is read via Query Store, the
        # non-Query-Store database via its own DB-scoped DMV read. Every database is
        # covered and the Query Store one is never downgraded because the other lacks it.
        source = self._source(query_store_enabled=True, ingest_all_databases=True)
        source.sql_stmt = MSSQL_SQL_STATEMENT
        engines = {"QsDb": MagicMock(), "DmvDb": MagicMock()}
        source._databases_to_scan = lambda: iter(["QsDb", "DmvDb"])
        source._engine_for_database = lambda database: engines[database]

        with patch(
            "metadata.ingestion.source.database.mssql.query_parser.is_query_store_enabled",
            side_effect=lambda engine: engine is engines["QsDb"],
        ):
            routed = [(engine, source.resolve_query_log_statement()) for engine in source.get_engine()]

        assert routed == [
            (engines["QsDb"], MSSQL_SQL_STATEMENT_FROM_QUERY_STORE),
            (engines["DmvDb"], MSSQL_SQL_STATEMENT_CURRENT_DB),
        ]
        engines["QsDb"].dispose.assert_called_once()
        engines["DmvDb"].dispose.assert_called_once()

    def test_stored_procedure_statement_routes_by_active_query_store(self):
        source = self._source(query_store_enabled=True, ingest_all_databases=True)
        source.source_config = MagicMock(queryLogDuration=1)
        with patch(
            "metadata.ingestion.source.database.mssql.lineage.get_sqlalchemy_engine_dateformat",
            return_value=None,
        ):
            source._active_query_store = True
            qs_statement = source.get_stored_procedure_sql_statement()
            source._active_query_store = False
            dmv_statement = source.get_stored_procedure_sql_statement()

        assert "sys.query_store_query" in qs_statement
        assert "sys.dm_exec_procedure_stats" in dmv_statement

    def test_databases_to_scan_applies_database_filter(self):
        source = self._source(query_store_enabled=True, ingest_all_databases=True)
        source.source_config = MagicMock(databaseFilterPattern=FilterPattern(includes=["^SalesDW$", "^Inventory$"]))
        conn = source.engine.connect.return_value.__enter__.return_value
        conn.execute.return_value.fetchall.return_value = [
            ("SalesDW",),
            ("Inventory",),
            ("Archive",),
        ]

        assert list(source._databases_to_scan()) == ["SalesDW", "Inventory"]

    def test_falls_back_to_single_engine_when_database_enumeration_fails(self):
        """A transient failure listing databases (network blip, timeout) must not
        crash the whole ingest-all-databases run - it falls back to the single,
        already-connected engine instead."""
        source = self._source(query_store_enabled=True, ingest_all_databases=True)
        source.engine.connect.side_effect = Exception("connection reset")

        assert list(source.get_engine()) == [source.engine]

    def test_skips_database_when_engine_construction_fails(self):
        """A database whose engine cannot be built (e.g. login denied on that specific
        database) is skipped; the remaining databases are still processed - one bad
        database must not kill query history for the rest of the ingest-all-databases run."""
        source = self._source(query_store_enabled=True, ingest_all_databases=True)
        source._databases_to_scan = lambda: iter(["BadDb", "GoodDb"])
        good_engine = MagicMock()

        def build(database):
            if database == "BadDb":
                raise RuntimeError("login failed for user on BadDb")
            return good_engine

        source._engine_for_database = build

        with patch(
            "metadata.ingestion.source.database.mssql.query_parser.is_query_store_enabled",
            return_value=True,
        ):
            engines = list(source.get_engine())

        assert engines == [good_engine]
        good_engine.dispose.assert_called_once()

    def test_falls_back_to_dmv_when_no_user_databases_scanned(self):
        source = self._source(query_store_enabled=True, ingest_all_databases=True)
        source._databases_to_scan = lambda: iter([])

        assert list(source.get_engine()) == [source.engine]

    def test_stored_procedure_engines_follow_get_engine(self):
        source = self._source(query_store_enabled=True, ingest_all_databases=False)

        assert list(source.get_stored_procedure_engines()) == [source.engine]

    def test_mixin_default_stored_procedure_engines_is_single(self):
        fake_source = types.SimpleNamespace(engine=MagicMock())

        engines = list(StoredProcedureLineageMixin.get_stored_procedure_engines(fake_source))

        assert engines == [fake_source.engine]


def _raising_engine():
    """An engine whose connect() fails, for the degraded paths."""
    engine = MagicMock()
    engine.connect.side_effect = Exception("cannot connect")
    return engine


class TestMssqlUniqueConstraints:
    """``get_unique_constraints`` must report the UNIQUE constraints on a table.

    SQLAlchemy's MSSQL dialect does not reflect them and the base dialect raises
    NotImplementedError, which the catalogue swallows, so they were dropped.
    """

    @staticmethod
    def _row(constraint_name, column_name):
        return {"CONSTRAINT_NAME": constraint_name, "COLUMN_NAME": column_name}

    @staticmethod
    def _unique_constraints(rows):
        from sqlalchemy.dialects.mssql.base import MSDialect

        connection = MagicMock()
        connection.execution_options.return_value.execute.return_value.mappings.return_value = rows

        return mssql_dialet.get_unique_constraints(MSDialect(), connection, "orders", schema="sales")

    def test_a_single_column_constraint_is_reported(self):
        assert self._unique_constraints([self._row("uq_orders_code", "code")]) == [
            {"name": "uq_orders_code", "column_names": ["code"]}
        ]

    def test_a_composite_constraint_keeps_its_key_order(self):
        constraints = self._unique_constraints(
            [
                self._row("uq_orders_region_code", "region"),
                self._row("uq_orders_region_code", "code"),
            ]
        )

        assert constraints == [{"name": "uq_orders_region_code", "column_names": ["region", "code"]}]

    def test_constraints_are_reported_separately(self):
        constraints = self._unique_constraints([self._row("uq_orders_code", "code"), self._row("uq_orders_ref", "ref")])

        assert [constraint["name"] for constraint in constraints] == ["uq_orders_code", "uq_orders_ref"]

    def test_a_table_without_unique_constraints_reports_none(self):
        assert self._unique_constraints([]) == []

    def test_only_unique_constraints_are_selected(self):
        """Primary and foreign keys live in the same view and are read elsewhere."""
        from sqlalchemy.dialects.mssql.base import MSDialect

        connection = MagicMock()
        connection.execution_options.return_value.execute.return_value.mappings.return_value = []

        mssql_dialet.get_unique_constraints(MSDialect(), connection, "orders", schema="sales")

        (query,), _ = connection.execution_options.return_value.execute.call_args
        compiled = str(query.compile(dialect=MSDialect(), compile_kwargs={"literal_binds": True}))

        assert "[CONSTRAINT_TYPE] = N'UNIQUE'" in compiled
        assert "[C].[TABLE_NAME] = N'orders'" in compiled
        assert "[C].[TABLE_SCHEMA] = N'sales'" in compiled


class TestMssqlDescriptionCasing:
    """Only the database name is case-folded in the description maps.

    In single-database mode ``get_database_names`` yields the user-configured
    database name verbatim into ``context.database``, while the description maps
    are keyed by ``DB_NAME()`` (the server-stored casing). On a case-insensitive
    collation the connection succeeds even when those casings differ, but Python
    dict lookups are case-sensitive, so without folding the database name every
    description from extended properties is silently dropped.

    Schema and stored-procedure names are *not* folded: both the map keys and the
    lookup values come from the server catalogue (``sys.schemas.name``,
    ``sys.procedures.name``), so they already match, and a case-sensitive
    collation can hold two distinct objects that differ only in casing — folding
    them would silently drop one of the two descriptions.
    """

    SERVER_DB = "northwind"
    SERVER_SCHEMA = "Sales"
    SERVER_PROC = "GetOrders"
    DB_DESC = "Northwind database description"
    SCHEMA_DESC = "Sales schema description"
    PROC_DESC = "Fetch the order identifiers"

    @patch("metadata.ingestion.source.database.common_db_source.CommonDbSourceService.test_connection")
    def setup_method(self, _method, test_connection):
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_mssql_config)
        self.mssql = MssqlSource.create(
            mock_mssql_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )

    @staticmethod
    def _row(**fields):
        return types.SimpleNamespace(**fields)

    def _engine_with_description_rows(
        self,
        *,
        database_name=SERVER_DB,
        schema_name=SERVER_SCHEMA,
        stored_procedure=SERVER_PROC,
        db_desc=DB_DESC,
        schema_desc=SCHEMA_DESC,
        proc_desc=PROC_DESC,
    ):
        """Engine mock that returns the right rows for each description query.

        ``set_*`` methods each call ``conn.execute(text(QUERY)).all()``, so the
        side-effect dispatches on the SQL text to give each the rows it expects.
        """
        mock_engine = MagicMock()
        mock_conn = MagicMock()

        def execute(query, *args, **kwargs):
            result = MagicMock()
            sql_text = str(query)
            if MSSQL_GET_DATABASE_COMMENTS in sql_text:
                result.all.return_value = [self._row(DATABASE_NAME=database_name, COMMENT=db_desc)]
            elif MSSQL_GET_SCHEMA_COMMENTS in sql_text:
                result.all.return_value = [
                    self._row(DATABASE_NAME=database_name, SCHEMA_NAME=schema_name, COMMENT=schema_desc)
                ]
            elif MSSQL_GET_STORED_PROCEDURE_COMMENTS in sql_text:
                result.all.return_value = [
                    self._row(
                        DATABASE_NAME=database_name,
                        SCHEMA_NAME=schema_name,
                        STORED_PROCEDURE=stored_procedure,
                        COMMENT=proc_desc,
                    )
                ]
            else:
                result.all.return_value = []
            return result

        mock_conn.execute.side_effect = execute
        mock_engine.connect.return_value.__enter__ = MagicMock(return_value=mock_conn)
        mock_engine.connect.return_value.__exit__ = MagicMock(return_value=False)
        self.mssql.engine = mock_engine
        return mock_engine

    def test_database_desc_map_keys_are_casefolded_on_load(self):
        """``set_database_description_map`` folds ``DB_NAME()`` casing so any
        lookup casing can match, not just the exact server-stored one."""
        self._engine_with_description_rows(database_name="MyDatabase", db_desc="db desc")
        self.mssql.set_database_description_map()
        assert self.mssql.database_desc_map == {"mydatabase": "db desc"}

    def test_schema_desc_map_database_key_is_casefolded_on_load(self):
        """Only the database name is folded; the schema name keeps its server casing."""
        self._engine_with_description_rows(
            database_name="MyDatabase", schema_name="MySchema", schema_desc="schema desc"
        )
        self.mssql.set_schema_description_map()
        assert self.mssql.schema_desc_map == {("mydatabase", "MySchema"): "schema desc"}

    def test_stored_procedure_desc_map_database_key_is_casefolded_on_load(self):
        """Only the database name is folded; schema and procedure names keep their server casing."""
        self._engine_with_description_rows(
            database_name="MyDatabase",
            schema_name="MySchema",
            stored_procedure="GetOrders",
            proc_desc="proc desc",
        )
        self.mssql.set_stored_procedure_description_map()
        assert self.mssql.stored_procedure_desc_map == {("mydatabase", "MySchema", "GetOrders"): "proc desc"}

    def test_schema_desc_map_does_not_fold_distinct_schemas(self):
        """A case-sensitive collation can hold two schemas that differ only in
        casing; folding would silently drop one description. Both must survive."""
        engine = MagicMock()
        conn = MagicMock()

        def execute(query, *args, **kwargs):
            result = MagicMock()
            if MSSQL_GET_SCHEMA_COMMENTS in str(query):
                result.all.return_value = [
                    self._row(DATABASE_NAME="MyDatabase", SCHEMA_NAME="MySchema", COMMENT="upper desc"),
                    self._row(DATABASE_NAME="MyDatabase", SCHEMA_NAME="myschema", COMMENT="lower desc"),
                ]
            else:
                result.all.return_value = []
            return result

        conn.execute.side_effect = execute
        engine.connect.return_value.__enter__ = MagicMock(return_value=conn)
        engine.connect.return_value.__exit__ = MagicMock(return_value=False)
        self.mssql.engine = engine

        self.mssql.set_schema_description_map()
        assert self.mssql.schema_desc_map == {
            ("mydatabase", "MySchema"): "upper desc",
            ("mydatabase", "myschema"): "lower desc",
        }

    def test_stored_procedure_desc_map_does_not_fold_distinct_procedures(self):
        """A case-sensitive collation can hold two procedures that differ only in
        casing; folding would silently drop one description. Both must survive."""
        engine = MagicMock()
        conn = MagicMock()

        def execute(query, *args, **kwargs):
            result = MagicMock()
            if MSSQL_GET_STORED_PROCEDURE_COMMENTS in str(query):
                result.all.return_value = [
                    self._row(
                        DATABASE_NAME="MyDatabase",
                        SCHEMA_NAME="Sales",
                        STORED_PROCEDURE="GetOrders",
                        COMMENT="upper proc desc",
                    ),
                    self._row(
                        DATABASE_NAME="MyDatabase",
                        SCHEMA_NAME="Sales",
                        STORED_PROCEDURE="getorders",
                        COMMENT="lower proc desc",
                    ),
                ]
            else:
                result.all.return_value = []
            return result

        conn.execute.side_effect = execute
        engine.connect.return_value.__enter__ = MagicMock(return_value=conn)
        engine.connect.return_value.__exit__ = MagicMock(return_value=False)
        self.mssql.engine = engine

        self.mssql.set_stored_procedure_description_map()
        assert self.mssql.stored_procedure_desc_map == {
            ("mydatabase", "Sales", "GetOrders"): "upper proc desc",
            ("mydatabase", "Sales", "getorders"): "lower proc desc",
        }

    def test_get_database_description_resolves_across_casing(self):
        """Any casing of the database name must resolve to the description, not
        only the exact casing ``DB_NAME()`` reported."""
        self._engine_with_description_rows()
        self.mssql.set_database_description_map()
        for lookup_casing in ["Northwind", "NORTHWIND", "northwind", "NoRtHwInD"]:
            assert self.mssql.get_database_description(lookup_casing) == self.DB_DESC, (
                f"get_database_description({lookup_casing!r}) should resolve"
            )

    def test_get_database_description_returns_none_for_unknown(self):
        self._engine_with_description_rows()
        self.mssql.set_database_description_map()
        assert self.mssql.get_database_description("other_db") is None

    def test_get_schema_description_resolves_across_database_casing(self):
        """``context.database`` carries the user-configured casing; the getter
        must still resolve against the server-cased map key because the database
        component is folded. Schema names are exact (both sides come from the
        server), so the server casing must be used."""
        self._engine_with_description_rows()
        self.mssql.set_schema_description_map()
        self.mssql.context.get().__dict__["database"] = "Northwind"
        assert self.mssql.get_schema_description("Sales") == self.SCHEMA_DESC
        # Database casing also varies on the context side
        self.mssql.context.get().__dict__["database"] = "NORTHWIND"
        assert self.mssql.get_schema_description("Sales") == self.SCHEMA_DESC

    def test_get_schema_description_returns_none_for_unknown_schema(self):
        """Schema names are matched exactly, so a differently-cased schema name does not resolve."""
        self._engine_with_description_rows()
        self.mssql.set_schema_description_map()
        self.mssql.context.get().__dict__["database"] = "Northwind"
        assert self.mssql.get_schema_description("SALES") is None

    def test_get_stored_procedure_description_resolves_across_database_casing(self):
        """The database component of the key is folded, so a database casing
        mismatch resolves. Schema and procedure names are exact (both sides come
        from the server), so the server casing must be used."""
        self._engine_with_description_rows()
        self.mssql.set_stored_procedure_description_map()
        self.mssql.context.get().__dict__["database"] = "Northwind"
        self.mssql.context.get().__dict__["database_schema"] = "Sales"
        assert self.mssql.get_stored_procedure_description("GetOrders") == Markdown(self.PROC_DESC)
        # Database casing also varies on the context side
        self.mssql.context.get().__dict__["database"] = "NORTHWIND"
        assert self.mssql.get_stored_procedure_description("GetOrders") == Markdown(self.PROC_DESC)

    def test_get_stored_procedure_description_returns_none_for_mismatched_casing(self):
        """Schema and procedure names are matched exactly, so a differently-cased
        schema or procedure name does not resolve (and does not collide with the
        server-cased entry)."""
        self._engine_with_description_rows()
        self.mssql.set_stored_procedure_description_map()
        self.mssql.context.get().__dict__["database"] = "Northwind"
        self.mssql.context.get().__dict__["database_schema"] = "SALES"
        assert self.mssql.get_stored_procedure_description("GetOrders") is None
        self.mssql.context.get().__dict__["database_schema"] = "Sales"
        assert self.mssql.get_stored_procedure_description("getorders") is None

    def test_get_stored_procedure_description_returns_none_for_unknown(self):
        self._engine_with_description_rows()
        self.mssql.set_stored_procedure_description_map()
        self.mssql.context.get().__dict__["database"] = "Northwind"
        self.mssql.context.get().__dict__["database_schema"] = "Sales"
        assert self.mssql.get_stored_procedure_description("other_proc") is None

    def test_single_database_mode_attaches_descriptions_despite_casing_mismatch(self):
        """The exact bug scenario: ``ingestAllDatabases=False`` with a configured
        database name whose casing differs from the server-stored name. The
        description maps are keyed by ``DB_NAME()`` (server casing) while the
        single-database path yields the user-configured casing, which the topology
        writes into ``context.database``. All three description types must resolve
        despite the mismatch."""
        self.mssql.config.serviceConnection.root.config.ingestAllDatabases = False
        user_cased_db = "Northwind"
        self.mssql.config.serviceConnection.root.config.database = user_cased_db

        # Server stores the database name in a different casing
        self._engine_with_description_rows(database_name=self.SERVER_DB)

        with patch.object(MssqlSource, "set_inspector"):
            yielded = list(self.mssql.get_database_names())

        assert yielded == [user_cased_db]

        # The topology sets context from the yielded name (user casing)
        self.mssql.context.get().__dict__["database"] = user_cased_db
        self.mssql.context.get().__dict__["database_schema"] = self.SERVER_SCHEMA
        self.mssql.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root

        # All three description types resolve despite the casing mismatch
        assert self.mssql.get_database_description(user_cased_db) == self.DB_DESC
        assert self.mssql.get_schema_description(self.SERVER_SCHEMA) == self.SCHEMA_DESC
        assert self.mssql.get_stored_procedure_description(self.SERVER_PROC) == Markdown(self.PROC_DESC)

    def test_matching_casing_still_resolves(self):
        """No regression: when the configured casing matches the server casing,
        descriptions still attach exactly as before the case-folding fix."""
        self._engine_with_description_rows()
        self.mssql.set_database_description_map()
        self.mssql.set_schema_description_map()
        self.mssql.set_stored_procedure_description_map()

        self.mssql.context.get().__dict__["database"] = self.SERVER_DB
        self.mssql.context.get().__dict__["database_schema"] = self.SERVER_SCHEMA

        assert self.mssql.get_database_description(self.SERVER_DB) == self.DB_DESC
        assert self.mssql.get_schema_description(self.SERVER_SCHEMA) == self.SCHEMA_DESC
        assert self.mssql.get_stored_procedure_description(self.SERVER_PROC) == Markdown(self.PROC_DESC)

    def test_multi_database_names_match_yields_server_casing(self):
        """In multi-database mode the names come from ``master.sys.databases``
        (same source/casing as ``DB_NAME()``), so the case-folding is a no-op and
        must not change resolution behaviour."""
        self._engine_with_description_rows(database_name="TestDB")
        self.mssql.set_database_description_map()
        self.mssql.set_schema_description_map()
        self.mssql.set_stored_procedure_description_map()

        # Name yielded by get_database_names in multi-database mode
        self.mssql.context.get().__dict__["database"] = "TestDB"
        self.mssql.context.get().__dict__["database_schema"] = self.SERVER_SCHEMA

        assert self.mssql.get_database_description("TestDB") == self.DB_DESC
        assert self.mssql.get_schema_description(self.SERVER_SCHEMA) == self.SCHEMA_DESC
        assert self.mssql.get_stored_procedure_description(self.SERVER_PROC) == Markdown(self.PROC_DESC)
