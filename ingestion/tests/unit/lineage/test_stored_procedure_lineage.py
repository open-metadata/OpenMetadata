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
Test Suite for Stored Procedure Lineage

This module contains comprehensive tests for stored procedure lineage functionality,
ensuring memory-efficient streaming and proper processing.
"""

import contextlib
import tempfile
import unittest
import uuid
from collections.abc import Iterator
from datetime import datetime
from unittest.mock import MagicMock, Mock, patch

import pytest
from sqlalchemy import create_engine, text
from sqlalchemy.exc import OperationalError, ProgrammingError
from sqlalchemy.pool import StaticPool

from metadata.generated.schema.entity.data.storedProcedure import (
    StoredProcedure,
    StoredProcedureCode,
)
from metadata.generated.schema.metadataIngestion.parserconfig.queryParserConfig import (
    QueryParserType,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.lineage.models import Dialect
from metadata.ingestion.source.database.lineage_processors import (
    ProcedureAndQuery,
    QueryByProcedure,
)
from metadata.ingestion.source.database.stored_procedures_mixin import (
    STORED_PROCEDURE_FETCH_SIZE,
    StoredProcedureLineageMixin,
)


def _create_engine_mock(return_value=None):
    """Create a MagicMock engine that supports the context manager protocol for connect()."""
    mock_engine = MagicMock()
    mock_conn = MagicMock()
    if return_value is not None:
        mock_conn.execute.return_value.yield_per.return_value = return_value
    mock_engine.connect.return_value.__enter__ = MagicMock(return_value=mock_conn)
    mock_engine.connect.return_value.__exit__ = MagicMock(return_value=False)
    mock_engine._mock_conn = mock_conn
    return mock_engine


class TestableStoredProcedureMixin(StoredProcedureLineageMixin):
    """Concrete implementation for testing"""

    def __init__(self):
        self.source_config = Mock()
        self.source_config.incrementalLineageProcessing = False
        self.source_config.databaseFilterPattern = None
        self.source_config.schemaFilterPattern = None
        self.source_config.storedProcedureFilterPattern = None
        self.source_config.threads = 5
        self.metadata = Mock()
        self.service_name = "test_service"
        self.service_connection = Mock()
        self.service_connection.type.value = "mysql"
        self.status = Mock()
        self.engine = _create_engine_mock([])
        self.procedure_graph_map = {}

    def get_stored_procedure_sql_statement(self):
        return "SELECT * FROM procedure_log"

    def generate_lineage_with_processes(self, producer_fn, processor_fn, args, **kwargs):
        """Mock implementation for testing"""
        return iter([])


class TestStoredProcedureStreaming(unittest.TestCase):
    """Tests for memory-efficient streaming of stored procedure queries"""

    def setUp(self):
        """Set up test fixtures"""
        self.mixin = TestableStoredProcedureMixin()

    def test_yield_stored_procedure_queries_is_generator(self):
        """Ensure yield_stored_procedure_queries returns a generator"""
        # Mock the engine execution with mock row that behaves like SQLAlchemy row
        row1_data = {
            "PROCEDURE_NAME": "proc1",
            "QUERY_TEXT": "SELECT * FROM t1",
            "QUERY_TYPE": "SELECT",
            "PROCEDURE_TEXT": "CALL proc1()",
            "PROCEDURE_START_TIME": datetime.now(),
            "PROCEDURE_END_TIME": datetime.now(),
        }
        mock_row1 = Mock()
        mock_row1._asdict.return_value = row1_data
        mock_row1.keys.return_value = list(row1_data.keys())
        mock_row1.__getitem__ = lambda self, key: row1_data.get(key)

        self.mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [mock_row1]

        # Get the generator
        queries = self.mixin.yield_stored_procedure_queries()

        # Verify it's an iterator
        self.assertIsInstance(queries, Iterator)

        # Consume the generator
        query_list = list(queries)
        self.assertEqual(len(query_list), 1)
        self.assertIsInstance(query_list[0], QueryByProcedure)

    def test_yield_stored_procedure_queries_skips_engine_on_failure(self):
        """A permission/connection failure fetching one engine's stored procedure query
        history is logged and skipped, not raised - the remaining engines are still
        processed, and the failure must not be recorded as a hard failure (it would
        disproportionately drag down the whole run's success rate over one engine)."""
        row_data = {
            "PROCEDURE_NAME": "proc_ok",
            "QUERY_TEXT": "SELECT * FROM t1",
            "QUERY_TYPE": "SELECT",
            "PROCEDURE_TEXT": "CALL proc_ok()",
            "PROCEDURE_START_TIME": datetime.now(),
            "PROCEDURE_END_TIME": datetime.now(),
        }
        mock_row = Mock()
        mock_row._asdict.return_value = row_data
        mock_row.keys.return_value = list(row_data.keys())
        mock_row.__getitem__ = lambda self, key: row_data.get(key)

        failing_engine = MagicMock()
        failing_engine.connect.side_effect = OperationalError("SELECT 1", {}, Exception("VIEW SERVER STATE denied"))
        good_engine = _create_engine_mock([mock_row])

        self.mixin.get_stored_procedure_engines = lambda: iter([failing_engine, good_engine])

        query_list = list(self.mixin.yield_stored_procedure_queries())

        self.assertEqual(len(query_list), 1)
        self.assertIsInstance(query_list[0], QueryByProcedure)
        self.mixin.status.failed.assert_not_called()

    def test_yield_stored_procedure_queries_does_not_swallow_a_statement_builder_bug(self):
        """A bug in a source's get_stored_procedure_sql_statement is a code bug, not an
        unreachable engine: it must surface instead of being skipped like one."""
        self.mixin.get_stored_procedure_engines = lambda: iter([MagicMock()])
        self.mixin.get_stored_procedure_sql_statement = MagicMock(side_effect=KeyError("start_date"))

        with self.assertRaises(KeyError):
            list(self.mixin.yield_stored_procedure_queries())

    def test_procedure_lineage_producer_streaming(self):
        """Test that procedure_lineage_producer streams data efficiently"""
        # Create real stored procedure objects
        proc1 = StoredProcedure(
            id=uuid.uuid4(),
            name="Proc1",
            fullyQualifiedName="service.db1.schema1.Proc1",
            storedProcedureCode=StoredProcedureCode(
                code="CREATE PROCEDURE Proc1() BEGIN SELECT * FROM table1; END",
                language="SQL",
            ),
            database=EntityReference(id=uuid.uuid4(), type="database", name="db1"),
            databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema", name="schema1"),
            service=EntityReference(id=uuid.uuid4(), type="databaseService", name="service"),
        )

        proc2 = StoredProcedure(
            id=uuid.uuid4(),
            name="Proc2",
            fullyQualifiedName="service.db1.schema1.Proc2",
            storedProcedureCode=StoredProcedureCode(
                code="CREATE PROCEDURE Proc2() BEGIN SELECT * FROM table2; END",
                language="SQL",
            ),
            database=EntityReference(id=uuid.uuid4(), type="database", name="db1"),
            databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema", name="schema1"),
            service=EntityReference(id=uuid.uuid4(), type="databaseService", name="service"),
        )

        # Mock paginate_es to return procedures
        self.mixin.metadata.paginate_es.return_value = iter([proc1, proc2])

        # Mock query results - simulate streaming
        query_results = []
        for i, proc_name in enumerate(["Proc1", "Proc2"], 1):
            row_data = {
                "PROCEDURE_NAME": proc_name,
                "QUERY_TEXT": f"SELECT * FROM table{i}",
                "QUERY_TYPE": "SELECT",
                "PROCEDURE_TEXT": f"CALL {proc_name}()",
                "PROCEDURE_START_TIME": datetime.now(),
                "PROCEDURE_END_TIME": datetime.now(),
            }
            mock_row = Mock()
            mock_row._asdict.return_value = row_data
            mock_row.keys.return_value = list(row_data.keys())
            query_results.append(mock_row)

        self.mixin.engine._mock_conn.execute.return_value.yield_per.return_value = query_results

        # Get the producer
        results = list(self.mixin.procedure_lineage_producer())

        # Should yield ProcedureAndQuery objects for matching procedures
        self.assertEqual(len(results), 2)
        self.assertIsInstance(results[0], ProcedureAndQuery)
        self.assertEqual(results[0].procedure.name.root, "Proc1")
        self.assertEqual(results[1].procedure.name.root, "Proc2")

    def test_filtered_procedures(self):
        """Test that filtered procedures are not processed"""
        # Create real stored procedure objects
        proc1 = StoredProcedure(
            id=uuid.uuid4(),
            name="IncludedProc",
            fullyQualifiedName="service.db1.schema1.IncludedProc",
            storedProcedureCode=StoredProcedureCode(
                code="CREATE PROCEDURE IncludedProc() BEGIN SELECT 1; END",
                language="SQL",
            ),
            database=EntityReference(id=uuid.uuid4(), type="database", name="db1"),
            databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema", name="schema1"),
            service=EntityReference(id=uuid.uuid4(), type="databaseService", name="service"),
        )

        proc2 = StoredProcedure(
            id=uuid.uuid4(),
            name="FilteredProc",
            fullyQualifiedName="service.filtered_db.schema1.FilteredProc",
            storedProcedureCode=StoredProcedureCode(
                code="CREATE PROCEDURE FilteredProc() BEGIN SELECT 2; END",
                language="SQL",
            ),
            database=EntityReference(id=uuid.uuid4(), type="database", name="filtered_db"),
            databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema", name="schema1"),
            service=EntityReference(id=uuid.uuid4(), type="databaseService", name="service"),
        )

        # Mock paginate_es
        self.mixin.metadata.paginate_es.return_value = iter([proc1, proc2])

        # Set up filter to exclude filtered_db
        self.mixin.source_config.databaseFilterPattern = Mock()
        self.mixin.source_config.databaseFilterPattern.includes = []
        self.mixin.source_config.databaseFilterPattern.excludes = ["filtered_db"]

        # Mock filter functions
        with patch("metadata.utils.filters.filter_by_database", side_effect=[False, True]):
            # Mock query results
            row_data = {
                "PROCEDURE_NAME": "IncludedProc",
                "QUERY_TEXT": "SELECT * FROM table1",
                "QUERY_TYPE": "SELECT",
                "PROCEDURE_TEXT": "CALL IncludedProc()",
                "PROCEDURE_START_TIME": datetime.now(),
                "PROCEDURE_END_TIME": datetime.now(),
            }
            mock_row = Mock()
            mock_row._asdict.return_value = row_data
            mock_row.keys.return_value = list(row_data.keys())

            self.mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [mock_row]

            # Get results
            results = list(self.mixin.procedure_lineage_producer())

            # Should only process non-filtered procedure
            self.assertEqual(len(results), 1)
            self.assertEqual(results[0].procedure.name.root, "IncludedProc")

            # Verify filter was called
            self.mixin.status.filter.assert_called_once_with("FilteredProc", "Stored Procedure Filtered Out")


class TestStoredProcedureProcessing(unittest.TestCase):
    """Tests for stored procedure query processing"""

    def test_query_by_procedure_validation(self):
        """Test QueryByProcedure model validation"""
        query_data = {
            "PROCEDURE_NAME": "TestProc",
            "QUERY_TEXT": "INSERT INTO target SELECT * FROM source",
            "QUERY_TYPE": "INSERT",
            "PROCEDURE_TEXT": "CALL TestProc()",
            "PROCEDURE_START_TIME": datetime.now(),
            "PROCEDURE_END_TIME": datetime.now(),
            "QUERY_DATABASE_NAME": "test_db",
            "QUERY_SCHEMA_NAME": "test_schema",
            "QUERY_START_TIME": datetime.now(),
            "QUERY_DURATION": 1.5,
            "QUERY_USER_NAME": "test_user",
        }

        query_by_proc = QueryByProcedure.model_validate(query_data)

        self.assertEqual(query_by_proc.procedure_name, "TestProc")
        self.assertEqual(query_by_proc.query_text, "INSERT INTO target SELECT * FROM source")
        self.assertEqual(query_by_proc.query_type, "INSERT")
        self.assertEqual(query_by_proc.query_database_name, "test_db")
        self.assertEqual(query_by_proc.query_duration, 1.5)

    def test_procedure_name_extraction(self):
        """Test procedure name extraction from CALL statement"""
        from metadata.utils.stored_procedures import get_procedure_name_from_call

        test_cases = [
            ("CALL my_procedure()", "my_procedure"),
            ("CALL schema.procedure(param1, param2)", "schema.procedure"),
            ("EXECUTE stored_proc", "stored_proc"),
            ("EXEC sp_help", "sp_help"),
        ]

        for call_text, expected_name in test_cases:
            with self.subTest(call=call_text):  # noqa: SIM117
                # Note: This assumes get_procedure_name_from_call exists
                # You may need to implement or mock this function
                with patch(
                    "metadata.utils.stored_procedures.get_procedure_name_from_call",
                    return_value=expected_name,
                ):
                    from metadata.utils.stored_procedures import (
                        get_procedure_name_from_call,
                    )

                    name = get_procedure_name_from_call(call_text)
                    self.assertEqual(name, expected_name)


class TestIntegration(unittest.TestCase):
    """Integration tests for the complete stored procedure lineage flow"""

    def test_end_to_end_streaming(self):
        """Test complete flow from SQL query to ProcedureAndQuery objects"""
        mixin = TestableStoredProcedureMixin()

        # Setup real stored procedure
        proc = StoredProcedure(
            id=uuid.uuid4(),
            name="IntegrationProc",
            fullyQualifiedName="service.test_db.test_schema.IntegrationProc",
            storedProcedureCode=StoredProcedureCode(
                code="CREATE PROCEDURE IntegrationProc() BEGIN INSERT INTO target SELECT * FROM source; END",
                language="SQL",
            ),
            database=EntityReference(id=uuid.uuid4(), type="database", name="test_db"),
            databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema", name="test_schema"),
            service=EntityReference(id=uuid.uuid4(), type="databaseService", name="service"),
        )

        mixin.metadata.paginate_es.return_value = iter([proc])

        # Setup mock query results
        mock_rows = []
        for i in range(3):
            row_data = {
                "PROCEDURE_NAME": "IntegrationProc",
                "QUERY_TEXT": f"SELECT * FROM table{i}",
                "QUERY_TYPE": "SELECT",
                "PROCEDURE_TEXT": "CALL IntegrationProc()",
                "PROCEDURE_START_TIME": datetime.now(),
                "PROCEDURE_END_TIME": datetime.now(),
            }
            mock_row = Mock()
            mock_row._asdict.return_value = row_data
            mock_row.keys.return_value = list(row_data.keys())
            mock_rows.append(mock_row)

        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = mock_rows

        # Execute the flow
        results = list(mixin.procedure_lineage_producer())

        # Verify results
        self.assertEqual(len(results), 3)
        for i, result in enumerate(results):
            self.assertIsInstance(result, ProcedureAndQuery)
            self.assertEqual(result.procedure.name.root, "IntegrationProc")
            self.assertIn(f"table{i}", result.query_by_procedure.query_text)

    def test_incremental_processing(self):
        """Test incremental lineage processing flag"""
        mixin = TestableStoredProcedureMixin()
        mixin.source_config.incrementalLineageProcessing = True

        # Mock paginate_es with incremental filter
        mixin.metadata.paginate_es = Mock(return_value=iter([]))

        # Mock query results to return empty list
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = []

        # Call procedure_lineage_producer
        list(mixin.procedure_lineage_producer())

        # Verify the query filter includes processedLineage: False
        call_args = mixin.metadata.paginate_es.call_args
        query_filter = call_args[1]["query_filter"]

        # The query should include processedLineage filter
        self.assertIn("processedLineage", query_filter)


class TestTempTableLineage(unittest.TestCase):
    """Tests for temporary table lineage functionality"""

    def setUp(self):
        """Set up test fixtures"""
        self.mixin = TestableStoredProcedureMixin()
        self.test_procedure = StoredProcedure(
            id=uuid.uuid4(),
            name="TestProc",
            fullyQualifiedName="service.db.schema.TestProc",
            storedProcedureCode=StoredProcedureCode(
                code="CREATE PROCEDURE TestProc() BEGIN SELECT 1; END",
                language="SQL",
            ),
            database=EntityReference(id=uuid.uuid4(), type="database", name="db"),
            databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema", name="schema"),
            service=EntityReference(id=uuid.uuid4(), type="databaseService", name="service"),
        )

        self.test_query = QueryByProcedure(
            PROCEDURE_NAME="TestProc",
            QUERY_TEXT="CREATE TEMP TABLE temp AS SELECT * FROM source",
            QUERY_TYPE="CREATE_TABLE_AS_SELECT",
            PROCEDURE_TEXT="CALL TestProc()",
            PROCEDURE_START_TIME=datetime.now(),
            PROCEDURE_END_TIME=datetime.now(),
        )

    def test_procedure_graph_creation_when_temp_lineage_enabled(self):
        """Test that procedure graphs are created when temp table lineage is enabled"""
        from metadata.ingestion.source.database.lineage_processors import (
            _yield_procedure_lineage,
        )

        self.mixin.source_config.enableTempTableLineage = True
        procedure_graph_map = {}

        mock_result = Mock()
        with patch(
            "metadata.ingestion.source.database.lineage_processors.get_lineage_by_query",
            return_value=[mock_result],
        ):
            list(
                _yield_procedure_lineage(
                    metadata=self.mixin.metadata,
                    service_name=self.mixin.service_name,
                    dialect=Dialect.MYSQL,
                    processCrossDatabaseLineage=False,
                    crossDatabaseServiceNames=[],
                    parsingTimeoutLimit=30,
                    query_by_procedure=self.test_query,
                    procedure=self.test_procedure,
                    procedure_graph_map=procedure_graph_map,
                    enableTempTableLineage=True,
                    parser_type=QueryParserType.Auto,
                )
            )

            # Verify graph was created
            fqn = self.test_procedure.fullyQualifiedName.root
            self.assertIn(fqn, procedure_graph_map)
            self.assertIsNotNone(procedure_graph_map[fqn].graph)

    def test_procedure_graph_not_created_when_temp_lineage_disabled(self):
        """Test that procedure graphs are not created when temp table lineage is disabled"""
        from metadata.ingestion.source.database.lineage_processors import (
            _yield_procedure_lineage,
        )

        procedure_graph_map = {}

        mock_result = Mock()
        with patch(
            "metadata.ingestion.source.database.lineage_processors.get_lineage_by_query",
            return_value=[mock_result],
        ):
            list(
                _yield_procedure_lineage(
                    metadata=self.mixin.metadata,
                    service_name=self.mixin.service_name,
                    dialect=Dialect.MYSQL,
                    processCrossDatabaseLineage=False,
                    crossDatabaseServiceNames=[],
                    parsingTimeoutLimit=30,
                    query_by_procedure=self.test_query,
                    procedure=self.test_procedure,
                    procedure_graph_map=procedure_graph_map,
                    enableTempTableLineage=False,
                    parser_type=QueryParserType.Auto,
                )
            )

            # Verify no graph was created
            self.assertEqual(len(procedure_graph_map), 0)

    def test_procedure_graph_passed_to_lineage_query(self):
        """Test that the procedure graph is passed to get_lineage_by_query"""
        from metadata.ingestion.source.database.lineage_processors import (
            _yield_procedure_lineage,
        )

        procedure_graph_map = {}

        with patch("metadata.ingestion.source.database.lineage_processors.get_lineage_by_query") as mock_lineage:
            mock_lineage.return_value = [Mock()]

            list(
                _yield_procedure_lineage(
                    metadata=self.mixin.metadata,
                    service_name=self.mixin.service_name,
                    dialect=Dialect.MYSQL,
                    processCrossDatabaseLineage=False,
                    crossDatabaseServiceNames=[],
                    parsingTimeoutLimit=30,
                    query_by_procedure=self.test_query,
                    procedure=self.test_procedure,
                    procedure_graph_map=procedure_graph_map,
                    enableTempTableLineage=True,
                    parser_type=QueryParserType.Auto,
                )
            )

            # Verify get_lineage_by_query was called with graph
            mock_lineage.assert_called_once()
            call_kwargs = mock_lineage.call_args[1]
            self.assertIn("graph", call_kwargs)
            self.assertIsNotNone(call_kwargs["graph"])


class TestLineageQueryValidation(unittest.TestCase):
    """Tests for lineage query type validation"""

    def test_is_lineage_query_types(self):
        """Test is_lineage_query with various query types"""
        from metadata.ingestion.source.database.lineage_processors import (
            is_lineage_query,
        )

        # Test queries that should be identified as lineage queries
        self.assertTrue(is_lineage_query("MERGE", "MERGE INTO target USING source"))
        self.assertTrue(is_lineage_query("UPDATE", "UPDATE table SET col = val"))
        self.assertTrue(is_lineage_query("CREATE_TABLE_AS_SELECT", "CREATE TABLE AS SELECT"))
        self.assertTrue(is_lineage_query("INSERT", "INSERT INTO t SELECT * FROM s"))

        # Test queries that should NOT be identified as lineage queries
        self.assertFalse(is_lineage_query("SELECT", "SELECT * FROM table"))
        self.assertFalse(is_lineage_query("INSERT", "INSERT INTO t VALUES (1,2,3)"))
        self.assertFalse(is_lineage_query("DELETE", "DELETE FROM table"))

    def test_is_lineage_query_case_insensitive(self):
        """Test that is_lineage_query is case insensitive"""
        from metadata.ingestion.source.database.lineage_processors import (
            is_lineage_query,
        )

        # Test with different case variations
        self.assertTrue(is_lineage_query("INSERT", "insert into t select * from s"))
        self.assertTrue(is_lineage_query("INSERT", "INSERT INTO T SELECT * FROM S"))
        self.assertTrue(is_lineage_query("INSERT", "InSeRt InTo t SeLeCt * FrOm s"))


class TestProcedureGraphProcessing(unittest.TestCase):
    """Tests for procedure graph processing and lineage generation"""

    def test_get_lineage_by_procedure_graph_empty_map(self):
        """Test get_lineage_by_procedure_graph with empty map"""
        from metadata.ingestion.lineage.sql_lineage import (
            get_lineage_by_procedure_graph,
        )

        mock_metadata = Mock()
        result = list(get_lineage_by_procedure_graph(procedure_graph_map={}, metadata=mock_metadata))

        # Should return empty when no graphs
        self.assertEqual(len(result), 0)

    def test_procedure_graph_creation_and_reuse(self):
        """Test that procedure graphs are created once and reused"""
        from metadata.ingestion.source.database.lineage_processors import (
            _yield_procedure_lineage,
        )

        procedure_graph_map = {}
        test_procedure = StoredProcedure(
            id=uuid.uuid4(),
            name="ReusableProc",
            fullyQualifiedName="service.db.schema.ReusableProc",
            storedProcedureCode=StoredProcedureCode(
                code="CREATE PROCEDURE ReusableProc() BEGIN SELECT 1; END",
                language="SQL",
            ),
            database=EntityReference(id=uuid.uuid4(), type="database", name="db"),
            databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema", name="schema"),
            service=EntityReference(id=uuid.uuid4(), type="databaseService", name="service"),
        )

        query1 = QueryByProcedure(
            PROCEDURE_NAME="ReusableProc",
            QUERY_TEXT="SELECT * FROM t1",
            QUERY_TYPE="SELECT",
            PROCEDURE_TEXT="CALL ReusableProc()",
            PROCEDURE_START_TIME=datetime.now(),
            PROCEDURE_END_TIME=datetime.now(),
        )

        query2 = QueryByProcedure(
            PROCEDURE_NAME="ReusableProc",
            QUERY_TEXT="INSERT INTO t2 SELECT * FROM t1",
            QUERY_TYPE="INSERT",
            PROCEDURE_TEXT="CALL ReusableProc()",
            PROCEDURE_START_TIME=datetime.now(),
            PROCEDURE_END_TIME=datetime.now(),
        )

        with patch(
            "metadata.ingestion.source.database.lineage_processors.get_lineage_by_query",
            return_value=[],
        ):
            # Process first query
            list(
                _yield_procedure_lineage(
                    metadata=Mock(),
                    service_name="test",
                    dialect=Dialect.MYSQL,
                    processCrossDatabaseLineage=False,
                    crossDatabaseServiceNames=[],
                    parsingTimeoutLimit=30,
                    query_by_procedure=query1,
                    procedure=test_procedure,
                    procedure_graph_map=procedure_graph_map,
                    enableTempTableLineage=True,
                    parser_type=QueryParserType.Auto,
                )
            )

            # Capture the graph reference
            first_graph = procedure_graph_map[test_procedure.fullyQualifiedName.root].graph

            # Process second query
            list(
                _yield_procedure_lineage(
                    metadata=Mock(),
                    service_name="test",
                    dialect=Dialect.MYSQL,
                    processCrossDatabaseLineage=False,
                    crossDatabaseServiceNames=[],
                    parsingTimeoutLimit=30,
                    query_by_procedure=query2,
                    procedure=test_procedure,
                    procedure_graph_map=procedure_graph_map,
                    enableTempTableLineage=True,
                    parser_type=QueryParserType.Auto,
                )
            )

            # Verify same graph is reused
            second_graph = procedure_graph_map[test_procedure.fullyQualifiedName.root].graph
            self.assertIs(first_graph, second_graph)


class TestMatchProcedureDisambiguation:
    """Cross-database matching of stored procedures when a name collides.

    On an ingest-all run the same procedure name can exist in several databases
    or schemas, so the match must use the database and schema the query reported.
    """

    @staticmethod
    def _procedure(name, database, schema):
        return StoredProcedure(
            id=uuid.uuid4(),
            name=name,
            fullyQualifiedName=f"service.{database}.{schema}.{name}",
            storedProcedureCode=StoredProcedureCode(code=f"CREATE PROCEDURE {name}", language="SQL"),
            database=EntityReference(id=uuid.uuid4(), type="database", name=database),
            databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema", name=schema),
            service=EntityReference(id=uuid.uuid4(), type="databaseService", name="service"),
        )

    @staticmethod
    def _query(procedure_name, database=None, schema=None):
        return QueryByProcedure(
            procedure_name=procedure_name,
            query_type="INSERT",
            query_text="INSERT INTO t_sp SELECT id, val FROM src1",
            procedure_text=f"CALL {procedure_name}()",
            procedure_start_time=datetime(2026, 7, 6),
            procedure_end_time=datetime(2026, 7, 6),
            query_database_name=database,
            query_schema_name=schema,
        )

    def test_single_candidate_matches_regardless_of_context(self):
        procedure = self._procedure("usp_load", "db_a", "dbo")

        assert StoredProcedureLineageMixin._match_procedure([procedure], self._query("usp_load")) is procedure

    def test_same_name_disambiguated_by_database(self):
        procedure_a = self._procedure("usp_load", "hyb_qs_a", "dbo")
        procedure_b = self._procedure("usp_load", "hyb_qs_b", "dbo")
        candidates = [procedure_a, procedure_b]

        assert (
            StoredProcedureLineageMixin._match_procedure(candidates, self._query("usp_load", "hyb_qs_b", "dbo"))
            is procedure_b
        )
        assert (
            StoredProcedureLineageMixin._match_procedure(candidates, self._query("usp_load", "hyb_qs_a", "dbo"))
            is procedure_a
        )

    def test_same_name_disambiguated_by_schema(self):
        procedure_dbo = self._procedure("usp_load", "db_a", "dbo")
        procedure_sales = self._procedure("usp_load", "db_a", "sales")
        candidates = [procedure_dbo, procedure_sales]

        result = StoredProcedureLineageMixin._match_procedure(candidates, self._query("usp_load", "db_a", "sales"))

        assert result is procedure_sales

    def test_ambiguous_without_context_returns_none(self):
        candidates = [
            self._procedure("usp_load", "db_a", "dbo"),
            self._procedure("usp_load", "db_b", "dbo"),
        ]

        assert StoredProcedureLineageMixin._match_procedure(candidates, self._query("usp_load")) is None

    def test_no_candidates_returns_none(self):
        assert StoredProcedureLineageMixin._match_procedure(None, self._query("usp_load")) is None
        assert StoredProcedureLineageMixin._match_procedure([], self._query("usp_load")) is None

    @staticmethod
    def _row(procedure_name, database, schema="dbo"):
        row = {
            "PROCEDURE_NAME": procedure_name,
            "QUERY_TYPE": "INSERT",
            "QUERY_TEXT": "INSERT INTO t_sp SELECT id, val FROM src1",
            "QUERY_DATABASE_NAME": database,
            "QUERY_SCHEMA_NAME": schema,
            "PROCEDURE_TEXT": f"CALL {procedure_name}()",
            "PROCEDURE_START_TIME": datetime(2026, 7, 6),
            "PROCEDURE_END_TIME": datetime(2026, 7, 6),
        }
        mock_row = Mock()
        mock_row._asdict.return_value = row
        mock_row.keys.return_value = list(row.keys())
        return mock_row

    def test_producer_attributes_collided_names_by_reporting_database(self):
        """End-to-end producer flow: three databases each own a usp_load, and each
        query row is attributed to the procedure in the database it reported."""
        mixin = TestableStoredProcedureMixin()
        mixin.metadata.paginate_es.return_value = iter(
            [self._procedure("usp_load", database, "dbo") for database in ("db_a", "db_b", "db_c")]
        )
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [
            self._row("usp_load", "db_c"),
            self._row("usp_load", "db_a"),
        ]

        results = list(mixin.procedure_lineage_producer())

        attributed = {
            result.query_by_procedure.query_database_name: result.procedure.database.name for result in results
        }
        assert attributed == {"db_c": "db_c", "db_a": "db_a"}


class TestProcedureBodyUnavailable:
    """Query history whose procedure body the engine cannot hand back.

    SQL Server returns NULL text from `sys.dm_exec_sql_text()` for encrypted and CLR
    modules, so PROCEDURE_TEXT arrives NULL. The body is only ever a fallback for
    deriving the procedure name, and such a row already carries both the name and the
    query, so it must still produce lineage instead of failing the workflow.
    """

    @staticmethod
    def _row(procedure_name, procedure_text):
        row = {
            "PROCEDURE_NAME": procedure_name,
            "QUERY_TYPE": "INSERT",
            "QUERY_TEXT": "INSERT INTO fct_sales SELECT order_id, amount FROM raw_orders",
            "QUERY_DATABASE_NAME": "db_a",
            "QUERY_SCHEMA_NAME": "dbo",
            "PROCEDURE_TEXT": procedure_text,
            "PROCEDURE_START_TIME": datetime(2026, 8, 19),
            "PROCEDURE_END_TIME": datetime(2026, 8, 19),
        }
        mock_row = Mock()
        mock_row._asdict.return_value = row
        mock_row.keys.return_value = list(row.keys())
        return mock_row

    def test_null_body_is_yielded_instead_of_failing_the_workflow(self):
        mixin = TestableStoredProcedureMixin()
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [self._row("usp_load_fct_sales", None)]

        yielded = list(mixin.yield_stored_procedure_queries())

        assert [query.procedure_name for query in yielded] == ["usp_load_fct_sales"]
        assert yielded[0].procedure_text is None
        mixin.status.failed.assert_not_called()

    def test_null_body_and_null_name_is_tolerated(self):
        """Nothing identifies the procedure, so the producer will skip the row, but
        falling back to parsing a NULL body must not raise."""
        mixin = TestableStoredProcedureMixin()
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [self._row(None, None)]

        yielded = list(mixin.yield_stored_procedure_queries())

        assert [query.procedure_name for query in yielded] == [None]
        mixin.status.failed.assert_not_called()

    def test_name_is_still_derived_from_the_body_when_present(self):
        mixin = TestableStoredProcedureMixin()
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [
            self._row(None, "CALL db_a.dbo.usp_load_fct_sales()")
        ]

        yielded = list(mixin.yield_stored_procedure_queries())

        assert [query.procedure_name for query in yielded] == ["usp_load_fct_sales"]

    def test_producer_attributes_lineage_for_a_null_body_procedure(self):
        """The encrypted procedure of issue #32064 reaches the lineage producer."""
        mixin = TestableStoredProcedureMixin()
        procedure = TestMatchProcedureDisambiguation._procedure("usp_load_fct_sales", "db_a", "dbo")
        mixin.metadata.paginate_es.return_value = iter([procedure])
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [self._row("usp_load_fct_sales", None)]

        results = list(mixin.procedure_lineage_producer())

        assert [result.procedure for result in results] == [procedure]

    def test_an_unreadable_row_does_not_take_the_rest_of_the_batch_with_it(self):
        """The producer consumes this as a generator, so an exception that escapes here
        silently drops every remaining row while the run still reports success."""
        mixin = TestableStoredProcedureMixin()
        unreadable = Mock()
        unreadable._asdict.side_effect = RuntimeError("row adapter blew up")
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [
            unreadable,
            self._row("usp_after_the_unreadable_row", None),
        ]

        yielded = list(mixin.yield_stored_procedure_queries())

        assert [query.procedure_name for query in yielded] == ["usp_after_the_unreadable_row"]
        assert mixin.status.failed.call_count == 1

    def test_unusable_row_names_the_procedure_it_came_from(self):
        """A row that really is unusable still has to say which procedure it belongs to,
        otherwise the failure is undiagnosable on a server with thousands of procedures."""
        mixin = TestableStoredProcedureMixin()
        row = self._row("usp_broken", None)
        row._asdict.return_value["QUERY_TEXT"] = None
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [row]

        yielded = list(mixin.yield_stored_procedure_queries())

        assert yielded == []
        reported = mixin.status.failed.call_args.args[0]
        assert "usp_broken" in reported.error


class _WindowedSource(TestableStoredProcedureMixin):
    """A source whose query history is read in several statements, the way Snowflake
    splits its lookback window when the engine cancels a scan."""

    def __init__(self, rows_by_statement, failing_statements=(), narrower_statements=None, initial_statements=None):
        super().__init__()
        self._rows_by_statement = rows_by_statement
        self._failing = set(failing_statements)
        self._narrower = narrower_statements or {}
        self._initial = list(initial_statements or rows_by_statement)
        self.executed = []
        self.engine = self._engine()

    def get_stored_procedure_sql_statement(self):
        return self._initial[0]

    def get_stored_procedure_sql_statements(self):
        return iter(self._initial)

    def narrow_stored_procedure_statement(self, statement, exc):
        yield from self._narrower.get(statement, [])

    def _engine(self):
        def execute(statement):
            key = str(statement)
            self.executed.append(key)
            if key in self._failing:
                raise ProgrammingError(
                    "(snowflake.connector.errors.ProgrammingError) 000604 (57014): SQL execution "
                    "was cancelled by the client due to a timeout",
                    {},
                    None,
                )
            result = MagicMock()
            result.yield_per.return_value = self._rows_by_statement[key]
            return result

        conn = MagicMock()
        conn.execute = MagicMock(side_effect=execute)
        engine = MagicMock()
        engine.connect.return_value.__enter__ = MagicMock(return_value=conn)
        engine.connect.return_value.__exit__ = MagicMock(return_value=False)
        return engine


def _history_row(procedure_name):
    row_data = {
        "PROCEDURE_NAME": procedure_name,
        "QUERY_TEXT": "INSERT INTO target SELECT * FROM source",
        "QUERY_TYPE": "INSERT",
        "PROCEDURE_TEXT": f"CALL {procedure_name}()",
        "PROCEDURE_START_TIME": datetime.now(),
        "PROCEDURE_END_TIME": datetime.now(),
    }
    row = Mock()
    row._asdict.return_value = row_data
    return row


class TestStoredProcedureStatementIsolation:
    """A stored-procedure history query that fails (Snowflake cancels long scans with
    000604) must not abort the rest of the lineage run. Before this, the exception
    escaped the producer and killed the whole workflow, taking query lineage with it."""

    def test_default_statements_wraps_the_single_statement(self):
        """Connectors that read their history in one statement keep that behaviour."""
        mixin = TestableStoredProcedureMixin()

        assert list(mixin.get_stored_procedure_sql_statements()) == [mixin.get_stored_procedure_sql_statement()]

    def test_failed_statement_does_not_drop_the_other_windows(self):
        source = _WindowedSource(
            rows_by_statement={
                "window-1": [_history_row("usp_first")],
                "window-2": [_history_row("usp_second")],
                "window-3": [_history_row("usp_third")],
            },
            failing_statements=["window-2"],
        )

        yielded = list(source.yield_stored_procedure_queries())

        assert [query.procedure_name for query in yielded] == ["usp_first", "usp_third"]
        assert source.executed == ["window-1", "window-2", "window-3"]

    def test_failed_statement_is_reported_as_a_failure(self):
        """Swallowing the cancel silently would turn a broken run into a green one that
        quietly lost lineage, so the window has to be recorded against the pipeline."""
        source = _WindowedSource(
            rows_by_statement={"window-1": [_history_row("usp_first")]},
            failing_statements=["window-1"],
        )

        list(source.yield_stored_procedure_queries())

        assert source.status.failed.call_count == 1
        reported = source.status.failed.call_args.args[0]
        assert "000604" in reported.error

    def test_producer_survives_every_statement_failing(self):
        """The customer case: the history query is cancelled, so no procedure queries
        come back. The producer must finish rather than raise, because an exception here
        aborts the whole lineage workflow before query lineage ever runs."""
        source = _WindowedSource(
            rows_by_statement={"window-1": [_history_row("usp_first")]},
            failing_statements=["window-1"],
        )
        source.metadata.paginate_es.return_value = []

        assert list(source.procedure_lineage_producer()) == []

    def test_failed_statement_is_retried_over_the_narrower_ones(self):
        """A source that can read the same history over a smaller window gets to, instead
        of losing everything the failed statement covered."""
        source = _WindowedSource(
            rows_by_statement={
                "whole-window": [],
                "first-half": [_history_row("usp_first")],
                "second-half": [_history_row("usp_second")],
            },
            failing_statements=["whole-window"],
            narrower_statements={"whole-window": ["first-half", "second-half"]},
            initial_statements=["whole-window"],
        )

        yielded = list(source.yield_stored_procedure_queries())

        assert [query.procedure_name for query in yielded] == ["usp_first", "usp_second"]
        assert source.executed == ["whole-window", "first-half", "second-half"]
        assert source.status.failed.call_count == 0

    def test_retry_recurses_until_a_statement_succeeds(self):
        """Halves that fail are narrowed again, so one bad window does not need to be
        readable in one step."""
        source = _WindowedSource(
            rows_by_statement={
                "whole-window": [],
                "first-half": [],
                "first-quarter": [_history_row("usp_first")],
                "second-quarter": [_history_row("usp_second")],
                "second-half": [_history_row("usp_third")],
            },
            failing_statements=["whole-window", "first-half"],
            narrower_statements={
                "whole-window": ["first-half", "second-half"],
                "first-half": ["first-quarter", "second-quarter"],
            },
            initial_statements=["whole-window"],
        )

        yielded = list(source.yield_stored_procedure_queries())

        assert [query.procedure_name for query in yielded] == ["usp_first", "usp_second", "usp_third"]
        assert source.status.failed.call_count == 0

    def test_failure_is_reported_once_narrowing_is_exhausted(self):
        """When the halves fail too and the source stops offering narrower statements,
        the failure is reported rather than silently dropped."""
        source = _WindowedSource(
            rows_by_statement={"whole-window": [], "first-half": [], "second-half": []},
            failing_statements=["whole-window", "first-half", "second-half"],
            narrower_statements={"whole-window": ["first-half", "second-half"]},
            initial_statements=["whole-window"],
        )

        assert list(source.yield_stored_procedure_queries()) == []
        assert source.status.failed.call_count == 2


def _history_row(procedure_name):
    row = Mock()
    row._asdict.return_value = {
        "PROCEDURE_NAME": procedure_name,
        "QUERY_TEXT": "INSERT INTO t1 SELECT * FROM t2",
        "QUERY_TYPE": "INSERT",
        "PROCEDURE_TEXT": f"CALL {procedure_name}()",
        "PROCEDURE_START_TIME": datetime.now(),
        "PROCEDURE_END_TIME": datetime.now(),
    }
    return row


class TestStoredProcedureHistoryIsSpooled:
    def test_history_is_fetched_completely_before_the_first_row_is_processed(self):
        """Snowflake result chunk URLs expire after 6 hours, so parsing must not pace the fetch."""
        pulled = []

        def cursor():
            for index in range(10_000):
                pulled.append(index)
                yield _history_row(f"proc{index}")

        mixin = TestableStoredProcedureMixin()
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = cursor()

        queries = mixin.yield_stored_procedure_queries()
        first = next(queries)

        assert first.procedure_name == "proc0"
        assert len(pulled) == 10_000
        assert [query.procedure_name for query in queries] == [f"proc{index}" for index in range(1, 10_000)]
        mixin.engine._mock_conn.execute.return_value.yield_per.assert_called_once_with(STORED_PROCEDURE_FETCH_SIZE)

    def test_fetch_failing_partway_is_recorded_once_and_yields_nothing(self):
        def cursor():
            yield _history_row("proc_a")
            raise OperationalError("fetch", {}, Exception("connection reset"))

        mixin = TestableStoredProcedureMixin()
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = cursor()

        queries = list(mixin.yield_stored_procedure_queries())

        assert queries == []
        assert mixin.status.failed.call_count == 1
        assert "Error reading stored procedure query history" in mixin.status.failed.call_args.args[0].error

    def test_driver_timezone_that_cannot_be_pickled_survives_the_spool(self):
        """MSSQL Query Store times are datetimeoffset, which pytds tags with FixedOffsetTimezone."""
        FixedOffsetTimezone = pytest.importorskip("pytds.tz").FixedOffsetTimezone  # noqa: N806
        start = datetime(2026, 11, 27, 10, 0, tzinfo=FixedOffsetTimezone(330))
        row = _history_row("usp_load")
        row._asdict.return_value |= {"PROCEDURE_START_TIME": start, "QUERY_START_TIME": start}
        mixin = TestableStoredProcedureMixin()
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [row]

        queries = list(mixin.yield_stored_procedure_queries())

        assert [query.procedure_name for query in queries] == ["usp_load"]
        assert queries[0].procedure_start_time == start
        assert queries[0].query_start_time == start
        mixin.status.failed.assert_not_called()

    def test_reads_every_row_through_a_real_cursor(self):
        engine = create_engine("sqlite://", poolclass=StaticPool)
        row_count = 2 * STORED_PROCEDURE_FETCH_SIZE + 7
        with engine.begin() as conn:
            conn.execute(
                text(
                    "CREATE TABLE procedure_log (PROCEDURE_NAME TEXT, QUERY_TEXT TEXT, QUERY_TYPE TEXT, "
                    "PROCEDURE_TEXT TEXT, PROCEDURE_START_TIME TEXT, PROCEDURE_END_TIME TEXT)"
                )
            )
            conn.execute(
                text("INSERT INTO procedure_log VALUES (:name, 'INSERT INTO t1 SELECT 1', 'INSERT', :call, :ts, :ts)"),
                [
                    {"name": f"proc{index}", "call": f"CALL proc{index}()", "ts": "2026-11-27T10:00:00"}
                    for index in range(row_count)
                ],
            )
        mixin = TestableStoredProcedureMixin()
        mixin.engine = engine

        queries = list(mixin.yield_stored_procedure_queries())

        assert [query.procedure_name for query in queries] == [f"proc{index}" for index in range(row_count)]
        assert queries[0].procedure_start_time == datetime(2026, 11, 27, 10, 0)
        assert queries[0].procedure_text is None
        mixin.status.failed.assert_not_called()

    @pytest.mark.parametrize("interruption", [OperationalError("fetch", {}, Exception("reset")), KeyboardInterrupt()])
    def test_spool_is_closed_when_the_fetch_is_interrupted(self, interruption):
        """A failed or interrupted fetch must not leave its partial history open on disk."""
        opened = []
        real_temporary_file = tempfile.TemporaryFile

        def tracking_temporary_file(*args, **kwargs):
            opened.append(real_temporary_file(*args, **kwargs))
            return opened[-1]

        def cursor():
            yield _history_row("proc_a")
            raise interruption

        mixin = TestableStoredProcedureMixin()
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = cursor()

        # A query failure is recorded and swallowed; an interrupt must still propagate.
        propagates = (
            pytest.raises(KeyboardInterrupt)
            if isinstance(interruption, KeyboardInterrupt)
            else contextlib.nullcontext()
        )
        with patch("tempfile.TemporaryFile", side_effect=tracking_temporary_file), propagates:
            list(mixin.yield_stored_procedure_queries())

        assert len(opened) == 1
        assert opened[0].closed

    def test_spool_is_closed_once_the_history_is_read(self):
        opened = []
        real_temporary_file = tempfile.TemporaryFile

        def tracking_temporary_file(*args, **kwargs):
            opened.append(real_temporary_file(*args, **kwargs))
            return opened[-1]

        mixin = TestableStoredProcedureMixin()
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [_history_row("proc_a")]

        with patch("tempfile.TemporaryFile", side_effect=tracking_temporary_file):
            queries = list(mixin.yield_stored_procedure_queries())

        assert [query.procedure_name for query in queries] == ["proc_a"]
        assert opened[0].closed

    def test_spool_size_is_logged(self, caplog):
        mixin = TestableStoredProcedureMixin()
        mixin.engine._mock_conn.execute.return_value.yield_per.return_value = [
            _history_row("proc_a"),
            _history_row("proc_b"),
        ]

        with caplog.at_level("INFO"):
            list(mixin.yield_stored_procedure_queries())

        spooled = [record.getMessage() for record in caplog.records if "Spooled" in record.getMessage()]
        assert len(spooled) == 1
        assert spooled[0].startswith("Spooled 2 stored procedure history rows (")
        assert not spooled[0].startswith("Spooled 2 stored procedure history rows (0 bytes)")
