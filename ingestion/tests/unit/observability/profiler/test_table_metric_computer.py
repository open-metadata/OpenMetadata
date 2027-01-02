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
Unit tests for new TableMetricComputer implementations and factory registrations.
Covers DB2, Vertica, SAP HANA (no testcontainer infrastructure) with mocked sessions,
and verifies all new dialect-to-class factory registrations.
"""

from unittest.mock import MagicMock, Mock, patch

import pytest
from sqlalchemy import Column, Integer, MetaData, String, Table, create_engine, event, text
from sqlalchemy.exc import OperationalError, ProgrammingError
from sqlalchemy.orm import DeclarativeBase, Session
from sqlalchemy.pool import StaticPool

from metadata.generated.schema.entity.data.table import TableType
from metadata.profiler.metrics.static.row_count import RowCount
from metadata.profiler.orm.functions.table_metric_computer import (
    BaseTableMetricComputer,
    CockroachTableMetricComputer,
    DatabricksTableMetricComputer,
    DB2TableMetricComputer,
    ExasolTableMetricComputer,
    HiveTableMetricComputer,
    ImpalaTableMetricComputer,
    MSSQLTableMetricComputer,
    MySQLTableMetricComputer,
    PostgresTableMetricComputer,
    SAPHanaTableMetricComputer,
    SnowflakeTableMetricComputer,
    TeradataTableMetricComputer,
    TimescaleTableMetricComputer,
    TrinoTableMetricComputer,
    VerticaTableMetricComputer,
    table_metric_computer_factory,
)
from metadata.profiler.orm.registry import Dialects
from metadata.profiler.processor.runner import QueryRunner


class Base(DeclarativeBase):
    pass


class MockModel(Base):
    __tablename__ = "test_table"
    __table_args__ = {"schema": "test_schema"}  # noqa: RUF012
    id = Column(Integer, primary_key=True)
    name = Column(String(256))


def _build_mock_session(db_name="test_db"):
    session = MagicMock()
    mock_bind = MagicMock()
    mock_bind.url.database = db_name
    session.get_bind.return_value = mock_bind
    return session


# Schema and table names are enumerated from the source system, so anyone with
# CREATE rights there controls them. All three engines below quote with backticks.
HOSTILE_SCHEMA = "sch`ema"
HOSTILE_TABLE = "ta`ble"


def _emitted(session) -> str:
    return str(session.execute.call_args[0][0])


def _build_computer(session, computer_class, table_type=TableType.Regular):
    runner = QueryRunner(
        session=session,
        dataset=MockModel,
        raw_dataset=MockModel,
    )
    entity = Mock()
    entity.tableType = table_type
    computer = computer_class(
        runner=runner,
        metrics=[],
        conn_config=None,
        entity=entity,
    )
    computer._set_table_and_schema_name()
    return computer


def test_missing_schema_falls_back_to_counting_custom_query_rows():
    orders = Table("orders", MetaData(), Column("id", Integer))
    engine = create_engine("sqlite:///:memory:")
    try:
        orders.create(engine)
        with Session(engine) as session:
            session.execute(orders.insert(), [{"id": 1}, {"id": 2}])
            runner = QueryRunner(session, orders, orders, profile_sample_query="SELECT id FROM orders WHERE id = 2")
            computer = table_metric_computer_factory.construct(
                Dialects.Snowflake, runner=runner, metrics=[RowCount], conn_config=None, entity=None
            )

            assert runner.schema_name is None
            assert computer.compute().rowCount == 1
    finally:
        engine.dispose()


def test_oracle_counts_view_rows_without_dba_tables_entry():
    with Session(create_engine("sqlite://")) as session:
        session.execute(text("ATTACH ':memory:' AS test_schema"))
        session.execute(
            text("CREATE VIEW test_schema.test_table AS SELECT 1 AS id, 'one' AS name UNION ALL SELECT 2, 'two'")
        )
        session.execute(text("CREATE TABLE DBA_OBJECTS (owner, object_name, created)"))
        session.execute(text("INSERT INTO DBA_OBJECTS VALUES ('TEST_SCHEMA', 'TEST_TABLE', NULL)"))
        session.execute(text("CREATE TABLE DBA_TABLES (owner, table_name, num_rows)"))
        computer = table_metric_computer_factory.construct(
            Dialects.Oracle,
            runner=QueryRunner(session=session, dataset=MockModel, raw_dataset=MockModel),
            metrics=[RowCount],
            conn_config=None,
            entity=Mock(tableType=TableType.View),
        )

        assert computer.compute().rowCount == 2


class TestFactoryRegistrations:
    def test_mysql_compatible_registrations(self):
        assert table_metric_computer_factory._constructs.get(Dialects.MariaDB) is MySQLTableMetricComputer
        assert table_metric_computer_factory._constructs.get(Dialects.SingleStore) is MySQLTableMetricComputer
        assert table_metric_computer_factory._constructs.get(Dialects.StarRocks) is MySQLTableMetricComputer
        assert table_metric_computer_factory._constructs.get(Dialects.Doris) is MySQLTableMetricComputer

    def test_mssql_registrations(self):
        assert table_metric_computer_factory._constructs.get(Dialects.MSSQL) is MSSQLTableMetricComputer
        assert table_metric_computer_factory._constructs.get(Dialects.AzureSQL) is MSSQLTableMetricComputer

    def test_cockroach_registration(self):
        assert table_metric_computer_factory._constructs.get(Dialects.Cockroach) is CockroachTableMetricComputer

    def test_db2_registration(self):
        assert table_metric_computer_factory._constructs.get(Dialects.Db2) is DB2TableMetricComputer

    def test_vertica_registration(self):
        assert table_metric_computer_factory._constructs.get(Dialects.Vertica) is VerticaTableMetricComputer

    def test_hana_registration(self):
        assert table_metric_computer_factory._constructs.get(Dialects.Hana) is SAPHanaTableMetricComputer


class TestDialectStringValidation:
    """Verify Dialects enum values match actual SQLAlchemy dialect names."""

    def test_exasol_dialect_matches_driver(self):
        from sqlalchemy_exasol.base import EXADialect

        assert Dialects.Exasol == EXADialect.name

    def test_teradata_dialect_matches_driver(self):
        from teradatasqlalchemy.dialect import TeradataDialect

        assert Dialects.Teradata == TeradataDialect.name


class TestCockroachTableMetricComputer:
    def test_compute_uses_latest_statistics_for_the_table(self):
        with Session(create_engine("sqlite:///:memory:")) as session:
            session.execute(text("ATTACH ':memory:' AS crdb_internal"))
            session.execute(text("ATTACH ':memory:' AS system"))
            session.execute(text("CREATE TABLE crdb_internal.tables (table_id, name, schema_name, database_name)"))
            session.execute(
                text("INSERT INTO crdb_internal.tables VALUES (1, 'test_table', 'test_schema', ':memory:')")
            )
            session.execute(text("CREATE TABLE system.table_statistics (tableID, createdAt, rowCount, avgSize)"))
            session.execute(
                text(
                    "INSERT INTO system.table_statistics VALUES "
                    "(1, '2025-01-01', 1000, 20), "
                    "(1, '2025-01-02', 10, 4), "
                    "(1, '2025-01-02', 10, 8), "
                    "(2, '2025-01-03', 500, 16)"
                )
            )

            result = _build_computer(session, CockroachTableMetricComputer).compute()

            assert result.rowCount == 10
            assert result.sizeInBytes == 12


class TestDB2TableMetricComputer:
    @pytest.mark.parametrize(("tablespace", "expected_bytes"), [("SMALL", 409_600), ("LARGE", 1_638_400), (None, None)])
    def test_compute_uses_tablespace_page_size(self, tablespace, expected_bytes):
        with Session(create_engine("sqlite://")) as session:
            session.execute(text("ATTACH ':memory:' AS SYSCAT"))
            session.execute(text("CREATE TABLE SYSCAT.TABLES (TABSCHEMA, TABNAME, TBSPACE, CARD, FPAGES, CREATE_TIME)"))
            session.execute(text("CREATE TABLE SYSCAT.TABLESPACES (TBSPACE, PAGESIZE)"))
            session.execute(text("INSERT INTO SYSCAT.TABLESPACES VALUES ('SMALL', 4096), ('LARGE', 16384)"))
            session.execute(
                text("INSERT INTO SYSCAT.TABLES VALUES ('TEST_SCHEMA', 'TEST_TABLE', :space, 1000, 100, NULL)"),
                {"space": tablespace},
            )

            result = _build_computer(session, DB2TableMetricComputer).compute()

            assert result.rowCount == 1000
            assert result.sizeInBytes == expected_bytes

    def test_compute_returns_none_when_no_result(self):
        session = _build_mock_session()
        session.execute.return_value.first.return_value = None
        computer = _build_computer(session, DB2TableMetricComputer)
        result = computer.compute()
        assert result is None

    def test_compute_fallback_on_none_row_count(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = None
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, DB2TableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
            assert result == "fallback"

    def test_compute_fallback_on_negative_row_count(self):
        """DB2 CARD = -1 means stats not collected"""
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = -1
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, DB2TableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
            assert result == "fallback"

    def test_compute_fallback_on_zero_row_count_for_view(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 0
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, DB2TableMetricComputer, table_type=TableType.View)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
            assert result == "fallback"

    def test_compute_returns_result_for_zero_row_count_regular_table(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 0
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, DB2TableMetricComputer, table_type=TableType.Regular)
        result = computer.compute()
        assert result is mock_result


class TestVerticaTableMetricComputer:
    @staticmethod
    def _create_vertica_tables(session):
        session.execute(text("ATTACH ':memory:' AS v_monitor"))
        session.execute(text("ATTACH ':memory:' AS v_catalog"))
        session.execute(
            text(
                "CREATE TABLE v_monitor.projection_storage "
                "(anchor_table_schema, anchor_table_name, projection_id, node_name, row_count, used_bytes)"
            )
        )
        session.execute(
            text(
                "CREATE TABLE v_catalog.projections "
                "(anchor_table_schema, anchor_table_name, projection_id, is_segmented)"
            )
        )

    def test_compute_counts_rows_once_but_includes_all_projection_bytes(self):
        with Session(create_engine("sqlite://")) as session:
            self._create_vertica_tables(session)
            session.execute(
                text(
                    "INSERT INTO v_monitor.projection_storage VALUES "
                    "('test_schema', 'test_table', 1, 'n1', 40, 400), "
                    "('test_schema', 'test_table', 1, 'n2', 60, 600), "
                    "('test_schema', 'test_table', 2, 'n1', 70, 350), "
                    "('test_schema', 'test_table', 2, 'n2', 30, 150)"
                )
            )
            session.execute(
                text(
                    "INSERT INTO v_catalog.projections VALUES "
                    "('test_schema', 'test_table', 1, TRUE), "
                    "('test_schema', 'test_table', 2, TRUE)"
                )
            )

            result = _build_computer(session, VerticaTableMetricComputer).compute()

            assert result.rowCount == 100
            assert result.sizeInBytes == 1500

    def test_compute_handles_unsegmented_replicated_projections(self):
        with Session(create_engine("sqlite://")) as session:
            self._create_vertica_tables(session)
            session.execute(
                text(
                    "INSERT INTO v_monitor.projection_storage VALUES "
                    "('test_schema', 'test_table', 1, 'n1', 40, 400), "
                    "('test_schema', 'test_table', 1, 'n2', 60, 600), "
                    "('test_schema', 'test_table', 2, 'n1', 100, 500), "
                    "('test_schema', 'test_table', 2, 'n2', 100, 500), "
                    "('test_schema', 'test_table', 2, 'n3', 100, 500)"
                )
            )
            session.execute(
                text(
                    "INSERT INTO v_catalog.projections VALUES "
                    "('test_schema', 'test_table', 1, TRUE), "
                    "('test_schema', 'test_table', 2, FALSE)"
                )
            )

            result = _build_computer(session, VerticaTableMetricComputer).compute()

            assert result.rowCount == 100
            assert result.sizeInBytes == 2500

    def test_compute_returns_none_when_no_result(self):
        session = _build_mock_session()
        session.execute.return_value.first.return_value = None
        computer = _build_computer(session, VerticaTableMetricComputer)
        result = computer.compute()
        assert result is None

    def test_compute_fallback_on_none_row_count(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = None
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, VerticaTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
            assert result == "fallback"

    def test_compute_fallback_on_zero_row_count_for_view(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 0
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, VerticaTableMetricComputer, table_type=TableType.View)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
            assert result == "fallback"

    def test_compute_returns_result_for_zero_row_count_regular_table(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 0
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, VerticaTableMetricComputer, table_type=TableType.Regular)
        result = computer.compute()
        assert result is mock_result


class TestSAPHanaTableMetricComputer:
    def test_compute_returns_result(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 2500
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, SAPHanaTableMetricComputer)
        result = computer.compute()
        assert result is mock_result
        assert result.rowCount == 2500

    def test_compute_queries_create_time_from_sys_tables_not_m_tables(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 100
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, SAPHanaTableMetricComputer)
        computer.compute()
        sql = str(session.execute.call_args[0][0].compile())
        assert '"SYS"."TABLES"' in sql or "SYS.TABLES" in sql, "CREATE_TIME must come from SYS.TABLES, not SYS.M_TABLES"
        assert "CREATE_TIME" in sql
        assert "M_TABLES" in sql

    def test_compute_returns_none_when_no_result(self):
        session = _build_mock_session()
        session.execute.return_value.first.return_value = None
        computer = _build_computer(session, SAPHanaTableMetricComputer)
        result = computer.compute()
        assert result is None

    def test_compute_fallback_on_none_row_count(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = None
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, SAPHanaTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
            assert result == "fallback"

    def test_compute_fallback_on_zero_row_count_for_view(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 0
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, SAPHanaTableMetricComputer, table_type=TableType.View)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
            assert result == "fallback"

    def test_compute_returns_result_for_zero_row_count_regular_table(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 0
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, SAPHanaTableMetricComputer, table_type=TableType.Regular)
        result = computer.compute()
        assert result is mock_result

    @pytest.mark.parametrize(
        "schema_name, table_name, expected",
        [
            ("retail", "Sales", (2, 20, "2025-01-02")),
            ("retail", "sales", (1, 10, "2025-01-01")),
            ("Retail", "Sales", (3, 30, "2025-01-03")),
        ],
    )
    def test_metrics_match_catalog_identifiers(self, schema_name, table_name, expected):
        with Session(create_engine("sqlite://")) as session:
            session.execute(text("ATTACH ':memory:' AS SYS"))
            session.execute(text("CREATE TABLE SYS.M_TABLES (SCHEMA_NAME, TABLE_NAME, RECORD_COUNT, TABLE_SIZE)"))
            session.execute(text("CREATE TABLE SYS.TABLES (SCHEMA_NAME, TABLE_NAME, CREATE_TIME)"))
            session.execute(
                text(
                    "INSERT INTO SYS.M_TABLES VALUES "
                    "('RETAIL', 'SALES', 1, 10), ('RETAIL', 'Sales', 2, 20), ('Retail', 'Sales', 3, 30)"
                )
            )
            session.execute(
                text(
                    "INSERT INTO SYS.TABLES VALUES "
                    "('RETAIL', 'SALES', '2025-01-01'), ('RETAIL', 'Sales', '2025-01-02'), "
                    "('Retail', 'Sales', '2025-01-03')"
                )
            )
            table = Table(table_name, MetaData(), Column("id", Integer), schema=schema_name)
            computer = table_metric_computer_factory.construct(
                Dialects.Hana, runner=QueryRunner(session, table, table), metrics=[], conn_config=None, entity=None
            )

            result = computer.compute()

            assert (result.rowCount, result.sizeInBytes, result.createDateTime) == expected

    def test_compute_returns_result_when_create_time_is_none(self):
        """LEFT JOIN means CREATE_TIME can be NULL (table in M_TABLES but not TABLES).
        Should still return result — not fall back to base compute."""
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 50
        mock_result.createDateTime = None
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, SAPHanaTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback") as base_compute:
            result = computer.compute()
            assert result is mock_result
            base_compute.assert_not_called()

    def test_compute_uses_two_ctes_with_left_join(self):
        """Query must have two CTEs (M_TABLES + TABLES) joined with LEFT OUTER JOIN."""
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 10
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, SAPHanaTableMetricComputer)
        computer.compute()
        sql = _emitted(session)
        sql_upper = sql.upper()
        normalized_sql = " ".join(sql_upper.split())
        sql_without_quotes = normalized_sql.replace('"', "")
        assert "WITH " in normalized_sql, f"Expected WITH clause in query, got: {sql}"
        assert sql_without_quotes.count(" AS (") >= 2, f"Expected two CTE definitions in query, got: {sql}"
        assert "FROM SYS.M_TABLES" in sql_without_quotes, f"Expected M_TABLES source in query, got: {sql}"
        assert "FROM SYS.TABLES" in sql_without_quotes, f"Expected TABLES source in query, got: {sql}"
        assert "LEFT OUTER JOIN" in normalized_sql or "LEFT JOIN" in normalized_sql, (
            f"TABLES CTE must be LEFT JOINed, got: {sql}"
        )

    def test_compute_includes_column_count_and_names(self):
        """Result query must include columnCount and columnNames labels."""
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 10
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, SAPHanaTableMetricComputer)
        computer.compute()
        sql = _emitted(session)
        assert "columnCount" in sql, f"Query must select columnCount, got: {sql}"
        assert "columnNames" in sql, f"Query must select columnNames, got: {sql}"


class TestExasolTableMetricComputer:
    def test_exasol_registration(self):
        assert table_metric_computer_factory._constructs.get(Dialects.Exasol) is ExasolTableMetricComputer

    @pytest.mark.parametrize(
        "schema_name, table_name, expected",
        [
            ("retail", "Sales", (2, 20)),
            ("retail", "sales", (1, 10)),
            ("Retail", "Sales", (3, 30)),
        ],
    )
    def test_metrics_match_catalog_identifiers(self, schema_name, table_name, expected):
        engine = create_engine("sqlite://")
        try:
            with Session(engine) as session:
                session.execute(text("ATTACH ':memory:' AS SYS"))
                session.execute(text("CREATE TABLE SYS.EXA_ALL_TABLES (TABLE_SCHEMA, TABLE_NAME, TABLE_ROW_COUNT)"))
                session.execute(text("CREATE TABLE SYS.EXA_ALL_OBJECT_SIZES (ROOT_NAME, OBJECT_NAME, RAW_OBJECT_SIZE)"))
                session.execute(
                    text(
                        "INSERT INTO SYS.EXA_ALL_TABLES VALUES "
                        "('RETAIL', 'SALES', 1), ('RETAIL', 'Sales', 2), ('Retail', 'Sales', 3)"
                    )
                )
                session.execute(
                    text(
                        "INSERT INTO SYS.EXA_ALL_OBJECT_SIZES VALUES "
                        "('RETAIL', 'SALES', 10), ('RETAIL', 'Sales', 20), ('Retail', 'Sales', 30)"
                    )
                )
                computer = _build_computer(session, ExasolTableMetricComputer)
                computer._schema_name = schema_name
                computer._table_name = table_name

                result = computer.compute()

                assert (result.rowCount, result.sizeInBytes) == expected
        finally:
            engine.dispose()

    def test_compute_uses_view_metrics_for_views(self):
        session = _build_mock_session()
        computer = _build_computer(session, ExasolTableMetricComputer, table_type=TableType.View)

        with patch.object(ExasolTableMetricComputer, "_compute_view_metrics", return_value="view-metrics") as mock_view:
            result = computer.compute()

        assert result == "view-metrics"
        mock_view.assert_called_once_with()

    def test_compute_uses_view_metrics_for_materialized_views(self):
        session = _build_mock_session()
        computer = _build_computer(session, ExasolTableMetricComputer, table_type=TableType.MaterializedView)

        with patch.object(ExasolTableMetricComputer, "_compute_view_metrics", return_value="view-metrics") as mock_view:
            result = computer.compute()

        assert result == "view-metrics"
        mock_view.assert_called_once_with()

    def test_compute_view_metrics_falls_back_to_base_compute(self):
        session = _build_mock_session()
        computer = _build_computer(session, ExasolTableMetricComputer, table_type=TableType.View)

        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback") as mock_base:
            result = computer._compute_view_metrics()

        assert result == "fallback"
        mock_base.assert_called_once_with()

    def test_compute_table_metrics_returns_none_when_no_result(self):
        session = _build_mock_session()
        session.execute.return_value.first.return_value = None
        computer = _build_computer(session, ExasolTableMetricComputer)

        result = computer._compute_table_metrics()

        assert result is None

    def test_compute_returns_result(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 3000
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, ExasolTableMetricComputer)
        result = computer.compute()
        assert result is mock_result
        assert result.rowCount == 3000

    def test_compute_returns_none_when_no_result(self):
        session = _build_mock_session()
        session.execute.return_value.first.return_value = None
        computer = _build_computer(session, ExasolTableMetricComputer)
        result = computer.compute()
        assert result is None

    def test_compute_fallback_on_none_row_count(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = None
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, ExasolTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
            assert result == "fallback"

    def test_compute_fallback_on_zero_row_count_for_view(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = 0
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, ExasolTableMetricComputer, table_type=TableType.View)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
            assert result == "fallback"

    def test_compute_table_metrics_falls_back_on_none_row_count(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result.rowCount = None
        session.execute.return_value.first.return_value = mock_result
        computer = _build_computer(session, ExasolTableMetricComputer)

        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback") as mock_base:
            result = computer._compute_table_metrics()

        assert result == "fallback"
        mock_base.assert_called_once_with()


@pytest.mark.parametrize("schema", ["sales", "my-project.sales"])
@pytest.mark.parametrize(("tables_state", "expected_rows"), [("match", 10), ("empty", 20), ("unavailable", 20)])
def test_bigquery_metrics_match_dataset_in_both_metadata_sources(schema, tables_state, expected_rows):
    orders = Table("orders", MetaData(), Column("id", Integer), schema=schema)
    entity = Mock()
    entity.database.name = "my-project"
    with Session(create_engine("sqlite://")) as session:
        session.connection().connection.create_function("TIMESTAMP_MILLIS", 1, lambda value: value)
        if tables_state != "unavailable":
            session.execute(text("ATTACH ':memory:' AS 'my-project.sales'"))
            session.execute(
                text(
                    'CREATE TABLE "my-project.sales".__TABLES__ '
                    "(project_id, dataset_id, table_id, row_count, size_bytes, creation_time)"
                )
            )
            if tables_state == "match":
                session.execute(
                    text(
                        'INSERT INTO "my-project.sales".__TABLES__ VALUES '
                        "('my-project', 'sales', 'orders', 10, 100, 0)"
                    )
                )
        session.execute(text("ATTACH ':memory:' AS 'region-us.INFORMATION_SCHEMA'"))
        session.execute(
            text(
                'CREATE VIEW "region-us.INFORMATION_SCHEMA".TABLE_STORAGE '
                "(project_id, table_schema, table_name, total_rows, total_logical_bytes, creation_time) AS VALUES "
                "('my-project', 'other', 'orders', 1, 10, 0), ('my-project', 'sales', 'orders', 20, 200, 0)"
            )
        )
        computer = table_metric_computer_factory.construct(
            Dialects.BigQuery,
            runner=QueryRunner(session, orders, orders),
            metrics=[],
            conn_config=Mock(usageLocation="us"),
            entity=entity,
        )

        result = computer.compute()

        assert result is not None
        assert result.rowCount == expected_rows


@pytest.mark.parametrize("schema", ["sales", "my-project.sales"])
def test_bigquery_metrics_return_none_when_tables_empty_and_table_storage_unavailable(schema):
    orders = Table("orders", MetaData(), Column("id", Integer), schema=schema)
    entity = Mock()
    entity.database.name = "my-project"
    with Session(create_engine("sqlite://")) as session:
        session.connection().connection.create_function("TIMESTAMP_MILLIS", 1, lambda value: value)
        session.execute(text("ATTACH ':memory:' AS 'my-project.sales'"))
        session.execute(
            text(
                'CREATE TABLE "my-project.sales".__TABLES__ '
                "(project_id, dataset_id, table_id, row_count, size_bytes, creation_time)"
            )
        )
        computer = table_metric_computer_factory.construct(
            Dialects.BigQuery,
            runner=QueryRunner(session, orders, orders),
            metrics=[],
            conn_config=Mock(usageLocation="us"),
            entity=entity,
        )

        assert computer.compute() is None


def test_bigquery_metrics_propagate_table_storage_error_when_tables_unavailable():
    orders = Table("orders", MetaData(), Column("id", Integer), schema="my-project.sales")
    entity = Mock()
    entity.database.name = "my-project"
    with Session(create_engine("sqlite://")) as session:
        session.connection().connection.create_function("TIMESTAMP_MILLIS", 1, lambda value: value)
        computer = table_metric_computer_factory.construct(
            Dialects.BigQuery,
            runner=QueryRunner(session, orders, orders),
            metrics=[],
            conn_config=Mock(usageLocation="us"),
            entity=entity,
        )

        with pytest.raises(OperationalError):
            computer.compute()


def test_snowflake_metrics_match_exact_catalog_schema_and_table():
    engine = create_engine("sqlite://")
    try:
        with Session(engine) as session:
            computer = _build_computer(session, SnowflakeTableMetricComputer)
            computer._database = "TestDB"
            session.execute(text("ATTACH ':memory:' AS 'TestDB.INFORMATION_SCHEMA'"))
            session.execute(
                text(
                    'CREATE TABLE "TestDB.INFORMATION_SCHEMA".TABLES '
                    "(TABLE_CATALOG, TABLE_SCHEMA, TABLE_NAME, ROW_COUNT, BYTES, CREATED)"
                )
            )
            session.execute(
                text(
                    'INSERT INTO "TestDB.INFORMATION_SCHEMA".TABLES VALUES '
                    "('TESTDB', 'test_schema', 'test_table', 1, 10, '2025-01-01'), "
                    "('TestDB', 'TEST_SCHEMA', 'test_table', 2, 20, '2025-01-02'), "
                    "('TestDB', 'test_schema', 'TEST_TABLE', 3, 30, '2025-01-03'), "
                    "('TestDB', 'test_schema', 'test_table', 4, 40, '2025-01-04')"
                )
            )

            result = computer.compute()

            assert (result.rowCount, result.sizeInBytes, result.createDateTime) == (4, 40, "2025-01-04")
    finally:
        engine.dispose()


class TestTeradataTableMetricComputer:
    """DBC.TableSizeV is a space view and has no RowCount column (selecting it
    fails with Teradata error 5628). Row counts come from DBC.TableStatsV,
    populated by COLLECT STATISTICS; tables without collected stats fall back
    to COUNT(*)."""

    @staticmethod
    def _exec_result(no_row=False, row_count=..., size_in_bytes=None):
        """Mock execute() result; `.first()` returns a row mock with the given attrs."""
        exec_result = MagicMock()
        if no_row:
            exec_result.first.return_value = None
        else:
            row = MagicMock()
            if row_count is not ...:
                row.rowCount = row_count
            if size_in_bytes is not None:
                row.sizeInBytes = size_in_bytes
            exec_result.first.return_value = row
        return exec_result

    def test_teradata_registration(self):
        assert table_metric_computer_factory._constructs.get(Dialects.Teradata) is TeradataTableMetricComputer

    @staticmethod
    def _sqls_by_table(session):
        """Rendered SQL for each executed query, matched to the system view
        it selects rather than to a call order."""
        sqls = {}
        for call in session.execute.call_args_list:
            sql = str(call[0][0])
            for table in ("TableStatsV", "TableSizeV"):
                if table in sql:
                    sqls[table] = sql
        return sqls

    def test_size_query_does_not_select_rowcount_from_table_size_v(self):
        """Regression #3032: `sum(RowCount)` against DBC.TableSizeV raises
        Teradata error 5628. The size query must only touch CurrentPerm."""
        session = _build_mock_session()
        session.execute.side_effect = [
            self._exec_result(row_count=7500, size_in_bytes=12345),
            self._exec_result(size_in_bytes=12345),
        ]
        computer = _build_computer(session, TeradataTableMetricComputer)
        computer.compute()
        size_query = self._sqls_by_table(session)["TableSizeV"]
        assert "TableSizeV" in size_query, f"Expected size query on DBC.TableSizeV, got: {size_query}"
        assert "RowCount" not in size_query, f"TableSizeV has no RowCount column, got: {size_query}"
        assert "CurrentPerm" in size_query, f"Size must come from CurrentPerm, got: {size_query}"

    def test_row_count_query_targets_table_stats_v(self):
        session = _build_mock_session()
        session.execute.side_effect = [
            self._exec_result(row_count=7500, size_in_bytes=12345),
            self._exec_result(size_in_bytes=12345),
        ]
        computer = _build_computer(session, TeradataTableMetricComputer)
        computer.compute()
        stats_query = self._sqls_by_table(session)["TableStatsV"]
        assert "TableStatsV" in stats_query, f"Expected row count query on DBC.TableStatsV, got: {stats_query}"

    def test_stats_query_filters_on_schema_and_table_name(self):
        """Without the WHERE filters, MAX(RowCount) would return an arbitrary
        table's count from the whole DBC statistics view."""
        session = _build_mock_session()
        session.execute.side_effect = [
            self._exec_result(row_count=7500, size_in_bytes=12345),
            self._exec_result(size_in_bytes=12345),
        ]
        computer = _build_computer(session, TeradataTableMetricComputer)
        computer.compute()
        stats_query = session.execute.call_args_list[0][0][0]
        sql = str(stats_query.compile())
        params = stats_query.compile().params
        assert 'trim("DatabaseName")' in sql, f"Stats query must filter on DatabaseName, got: {sql}"
        assert 'trim("TableName")' in sql, f"Stats query must filter on TableName, got: {sql}"
        assert "test_schema" in params.values(), f"Stats query must look up test_schema, got: {params}"
        assert "test_table" in params.values(), f"Stats query must look up test_table, got: {params}"

    def test_compute_returns_result_from_stats_and_size(self):
        session = _build_mock_session()
        session.execute.side_effect = [
            self._exec_result(row_count=7500.0, size_in_bytes=12345),
            self._exec_result(size_in_bytes=12345),
        ]
        computer = _build_computer(session, TeradataTableMetricComputer)
        result = computer.compute()
        assert result.rowCount == 7500
        assert result.sizeInBytes == 12345
        assert result.columnCount == 2
        assert "id" in result.columnNames.split(",")

    def test_compute_result_supports_asdict(self):
        """TableMetricComputer.compute_table_entity calls row._asdict()."""
        session = _build_mock_session()
        session.execute.side_effect = [
            self._exec_result(row_count=7500.0, size_in_bytes=12345),
            self._exec_result(size_in_bytes=12345),
        ]
        computer = _build_computer(session, TeradataTableMetricComputer)
        result = computer.compute()
        row = result._asdict()
        assert row["rowCount"] == 7500
        assert row["sizeInBytes"] == 12345

    def test_compute_falls_back_when_no_stats_collected(self):
        session = _build_mock_session()
        stats = MagicMock()
        stats.first.return_value = None
        session.execute.side_effect = [stats]
        computer = _build_computer(session, TeradataTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback") as mock_base:
            result = computer.compute()
        assert result == "fallback"
        mock_base.assert_called_once_with()

    def test_compute_falls_back_on_null_row_count_in_stats(self):
        session = _build_mock_session()
        session.execute.side_effect = [self._exec_result(row_count=None)]
        computer = _build_computer(session, TeradataTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
        assert result == "fallback"

    def test_compute_falls_back_on_zero_row_count_for_view(self):
        session = _build_mock_session()
        session.execute.side_effect = [self._exec_result(row_count=0)]
        computer = _build_computer(session, TeradataTableMetricComputer, table_type=TableType.View)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            result = computer.compute()
        assert result == "fallback"

    def test_compute_returns_result_for_zero_row_count_regular_table(self):
        session = _build_mock_session()
        session.execute.side_effect = [
            self._exec_result(row_count=0, size_in_bytes=0),
            self._exec_result(size_in_bytes=0),
        ]
        computer = _build_computer(session, TeradataTableMetricComputer)
        result = computer.compute()
        assert result.rowCount == 0

    def test_compute_returns_none_size_when_table_absent_from_size_view(self):
        """A stats row found but no TableSizeV entry (e.g. no PERM) still
        yields the row count with sizeInBytes None."""
        session = _build_mock_session()
        session.execute.side_effect = [self._exec_result(row_count=7500), self._exec_result(no_row=True)]
        computer = _build_computer(session, TeradataTableMetricComputer)
        result = computer.compute()
        assert result.rowCount == 7500
        assert result.sizeInBytes is None

    def test_stats_query_does_not_restrict_index_number(self):
        """Statistics not collected on an index carry a NULL IndexNumber.
        Restricting to index/table-level entries would drop tables whose only
        collected stats are column stats into the COUNT(*) fallback."""
        session = _build_mock_session()
        session.execute.side_effect = [
            self._exec_result(row_count=7500),
            self._exec_result(size_in_bytes=12345),
        ]
        computer = _build_computer(session, TeradataTableMetricComputer)
        computer.compute()
        stats_query = session.execute.call_args_list[0][0][0]
        sql = str(stats_query.compile())
        assert "IndexNumber" not in sql, f"Stats query must not filter on IndexNumber, got: {sql}"

    @pytest.fixture
    def teradata_sqlite_session(self):
        """A real ORM session over a single-connection in-memory SQLite
        engine with a DBC schema attaching TableStatsV/TableSizeV stand-ins,
        to exercise the actual stats/size SQL semantics end to end."""
        engine = create_engine("sqlite://", poolclass=StaticPool)
        # ATTACH cannot run inside a transaction, so the DBC stand-in is
        # created on a raw connection before the session opens its own.
        with engine.connect() as conn:
            conn.execute(text("ATTACH ':memory:' AS DBC"))
            conn.execute(
                text(
                    'CREATE TABLE DBC."TableStatsV" ("DatabaseName" VARCHAR(256),'
                    ' "TableName" VARCHAR(256), "IndexNumber" INTEGER,'
                    ' "LastCollectTimeStamp" VARCHAR(32), "RowCount" INTEGER)'
                )
            )
            conn.execute(
                text(
                    'CREATE TABLE DBC."TableSizeV" ("DatabaseName" VARCHAR(256),'
                    ' "TableName" VARCHAR(256), "CurrentPerm" BIGINT)'
                )
            )
            conn.commit()
        session = Session(engine)
        yield session
        session.close()
        engine.dispose()

    def test_column_only_statistics_avoid_count_star_fallback(self, teradata_sqlite_session):
        """A table whose only collected stats are column stats (NULL
        IndexNumber) must report the stored row count, not fall back to
        COUNT(*)."""
        teradata_sqlite_session.execute(
            text(
                'INSERT INTO DBC."TableStatsV" VALUES'
                " ('test_schema', 'test_table', NULL, '2026-01-20 10:00:00', 7500)"
            )
        )
        computer = _build_computer(teradata_sqlite_session, TeradataTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback") as mock_base:
            result = computer.compute()
        assert result.rowCount == 7500
        mock_base.assert_not_called()

    def test_index_and_column_statistics_return_max_row_count(self, teradata_sqlite_session):
        """Entries collected in the same, latest run tie on
        LastCollectTimeStamp; the largest count among them is reported.
        Column stats (NULL IndexNumber) coexist with index stats and must not
        be dropped."""
        teradata_sqlite_session.execute(
            text(
                'INSERT INTO DBC."TableStatsV" VALUES'
                " ('test_schema', 'test_table', 1, '2026-01-20 10:00:00', 10000),"
                " ('test_schema', 'test_table', NULL, '2026-01-20 10:00:00', 7500)"
            )
        )
        computer = _build_computer(teradata_sqlite_session, TeradataTableMetricComputer)
        result = computer.compute()
        assert result.rowCount == 10000

    def test_newer_statistics_take_precedence_over_larger_stale_count(self, teradata_sqlite_session):
        """A freshly collected entry reporting a shrunken table wins over a
        stale, larger entry that was collected once and never re-collected."""
        teradata_sqlite_session.execute(
            text(
                'INSERT INTO DBC."TableStatsV" VALUES'
                " ('test_schema', 'test_table', 1, '2026-01-01 08:00:00', 100000000),"
                " ('test_schema', 'test_table', NULL, '2026-01-20 10:00:00', 7500)"
            )
        )
        computer = _build_computer(teradata_sqlite_session, TeradataTableMetricComputer)
        result = computer.compute()
        assert result.rowCount == 7500

    def test_size_comes_from_table_size_v_current_perm(self, teradata_sqlite_session):
        teradata_sqlite_session.execute(
            text(
                'INSERT INTO DBC."TableStatsV" VALUES'
                " ('test_schema', 'test_table', NULL, '2026-01-20 10:00:00', 7500)"
            )
        )
        teradata_sqlite_session.execute(
            text("INSERT INTO DBC.\"TableSizeV\" VALUES ('test_schema', 'test_table', 12345)")
        )
        computer = _build_computer(teradata_sqlite_session, TeradataTableMetricComputer)
        result = computer.compute()
        assert result.sizeInBytes == 12345


class TestTrinoTableMetricComputer:
    def test_show_stats_returns_row_count(self):
        session = _build_mock_session()
        summary_row = MagicMock()
        summary_row._asdict.return_value = {"column_name": None, "row_count": 891.0}
        col_row = MagicMock()
        col_row._asdict.return_value = {"column_name": "id", "row_count": None}
        session.execute.return_value = [col_row, summary_row]

        computer = _build_computer(session, TrinoTableMetricComputer)
        result = computer.compute()
        assert result.rowCount == 891

    def test_show_stats_no_row_count_falls_back(self):
        session = _build_mock_session()
        summary_row = MagicMock()
        summary_row._asdict.return_value = {"column_name": None, "row_count": None}
        session.execute.return_value = [summary_row]
        session.execute.return_value = iter([summary_row])

        computer = _build_computer(session, TrinoTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value=MagicMock(rowCount=500)):
            result = computer.compute()
        assert result.rowCount == 500

    def test_show_stats_empty_result_falls_back(self):
        session = _build_mock_session()
        session.execute.return_value = iter([])

        computer = _build_computer(session, TrinoTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value=MagicMock(rowCount=100)):
            result = computer.compute()
        assert result.rowCount == 100

    def test_result_includes_column_metadata(self):
        session = _build_mock_session()
        summary_row = MagicMock()
        summary_row._asdict.return_value = {"column_name": None, "row_count": 50.0}
        session.execute.return_value = [summary_row]

        computer = _build_computer(session, TrinoTableMetricComputer)
        result = computer.compute()
        assert result.columnCount == 2
        assert "id" in result.columnNames
        assert "name" in result.columnNames

    def test_trino_presto_athena_registrations(self):
        assert table_metric_computer_factory._constructs[Dialects.Trino] is TrinoTableMetricComputer
        assert table_metric_computer_factory._constructs[Dialects.Presto] is TrinoTableMetricComputer


class TestHiveTableMetricComputer:
    def test_describe_formatted_extracts_numrows(self):
        session = _build_mock_session()
        rows = [
            ("", "Table Parameters:", None),
            ("", "numRows             ", "12345               "),
            ("", "rawDataSize         ", "999                 "),
        ]
        session.execute.return_value.fetchall.return_value = rows

        computer = _build_computer(session, HiveTableMetricComputer)
        result = computer.compute()
        assert result.rowCount == 12345

    def test_describe_formatted_no_match_falls_back(self):
        session = _build_mock_session()
        rows = [("col_name", "data_type", "comment")]
        session.execute.return_value.fetchall.return_value = rows

        computer = _build_computer(session, HiveTableMetricComputer)
        with patch.object(
            BaseTableMetricComputer,
            "compute",
            return_value=MagicMock(rowCount=200),
        ):
            result = computer.compute()
        assert result.rowCount == 200

    def test_describe_formatted_escapes_backticks(self):
        """Hive doubles a backtick inside a quoted identifier and unescapes it
        again -- `HiveLexer.g`: ('`' ( '``' | ~('`') )+ '`')."""
        session = _build_mock_session()
        session.execute.return_value.fetchall.return_value = [("", "numRows", "1")]

        computer = _build_computer(session, HiveTableMetricComputer)
        computer._schema_name = HOSTILE_SCHEMA
        computer._table_name = HOSTILE_TABLE
        computer.compute()

        assert _emitted(session) == "DESCRIBE FORMATTED `sch``ema`.`ta``ble`"

    def test_hive_registration(self):
        assert table_metric_computer_factory._constructs[Dialects.Hive] is HiveTableMetricComputer


class TestImpalaTableMetricComputer:
    def test_sums_rows_across_partitions(self):
        session = _build_mock_session()
        row1 = MagicMock()
        row1._asdict.return_value = {"#Rows": "3000"}
        row2 = MagicMock()
        row2._asdict.return_value = {"#Rows": "2000"}
        session.execute.return_value.fetchall.return_value = [row1, row2]

        computer = _build_computer(session, ImpalaTableMetricComputer)
        result = computer.compute()
        assert result.rowCount == 5000

    def test_partition_total_is_not_counted_twice(self):
        session = _build_mock_session()
        rows = []
        for region, count in [("east", 3), ("west", 7), ("Total", 10)]:
            row = Mock()
            row._asdict.return_value = {"region": region, "#Rows": count}
            rows.append(row)
        session.execute.return_value.fetchall.return_value = rows

        computer = _build_computer(session, ImpalaTableMetricComputer)
        assert computer.compute().rowCount == 10

    def test_handles_lowercase_rows_key(self):
        session = _build_mock_session()
        row = MagicMock()
        row._asdict.return_value = {"#rows": "800"}
        session.execute.return_value.fetchall.return_value = [row]

        computer = _build_computer(session, ImpalaTableMetricComputer)
        result = computer.compute()
        assert result.rowCount == 800

    def test_zero_rows_falls_back(self):
        session = _build_mock_session()
        row = MagicMock()
        row._asdict.return_value = {"#Rows": "0"}
        session.execute.return_value.fetchall.return_value = [row]

        computer = _build_computer(session, ImpalaTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value=MagicMock(rowCount=0)):
            result = computer.compute()
        assert result.rowCount == 0

    def test_empty_stats_falls_back(self):
        session = _build_mock_session()
        session.execute.return_value.fetchall.return_value = []

        computer = _build_computer(session, ImpalaTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value=MagicMock(rowCount=50)):
            result = computer.compute()
        assert result.rowCount == 50

    def test_show_table_stats_rejects_unquotable_name(self):
        """Impala's lexer (`sql-scanner.flex`: QuotedIdentifier =
        `(\\.|[^\\`])*`) treats a backslash as an escape and cannot represent a
        literal backtick, so a hostile name is rejected rather than quoted into
        SQL that could break out of the backticks."""
        session = _build_mock_session()

        computer = _build_computer(session, ImpalaTableMetricComputer)
        computer._schema_name = HOSTILE_SCHEMA
        computer._table_name = HOSTILE_TABLE
        with pytest.raises(ValueError):
            computer.compute()

        session.execute.assert_not_called()

    def test_impala_registration(self):
        assert table_metric_computer_factory._constructs[Dialects.Impala] is ImpalaTableMetricComputer


@pytest.mark.parametrize("table_type", [TableType.Regular, TableType.View], ids=["partitioned-table", "view"])
def test_impala4_counts_source_rows_without_table_stats(table_type):
    engine = create_engine("sqlite://", poolclass=StaticPool)
    try:
        with engine.begin() as connection:
            connection.execute(text("ATTACH ':memory:' AS test_schema"))
            if table_type == TableType.View:
                connection.execute(text("CREATE TABLE test_schema.source_rows (id INTEGER, name VARCHAR(256))"))
                connection.execute(text("CREATE VIEW test_schema.test_table AS SELECT * FROM test_schema.source_rows"))
                source = "source_rows"
            else:
                MockModel.__table__.create(connection)
                source = "test_table"
            connection.execute(
                text(f"INSERT INTO test_schema.{source} (id, name) VALUES (:id, :name)"),
                [{"id": index, "name": f"row-{index}"} for index in range(9)],
            )

        @event.listens_for(engine, "before_cursor_execute", retval=True)
        def impala_stats_boundary(connection, cursor, statement, parameters, context, executemany):
            # SQLite executes aggregates; this boundary models Impala-only SHOW behavior.
            if statement.startswith("SHOW TABLE STATS"):
                if table_type == TableType.View:
                    raise ProgrammingError(statement, parameters, Exception("SHOW TABLE STATS not supported for views"))
                return (
                    "SELECT 4 AS \"#Rows\", 'partition-1' AS partition_name "
                    "UNION ALL SELECT 4, 'partition-2' UNION ALL SELECT 1, 'partition-3' "
                    "UNION ALL SELECT 9, 'Total'",
                    (),
                )
            return statement, parameters

        with Session(engine) as session:
            runner = QueryRunner(session=session, dataset=MockModel, raw_dataset=MockModel)
            computer = table_metric_computer_factory.construct(
                Dialects.Impala4,
                runner=runner,
                metrics=[RowCount],
                conn_config=None,
                entity=Mock(tableType=table_type),
            )
            assert computer.compute().rowCount == 9
    finally:
        engine.dispose()


class TestDatabricksTableMetricComputer:
    def test_describe_detail_returns_num_records(self):
        session = _build_mock_session()
        mock_result = MagicMock()
        mock_result._asdict.return_value = {"numRecords": 42000}
        session.execute.return_value.first.return_value = mock_result

        computer = _build_computer(session, DatabricksTableMetricComputer)
        result = computer.compute()
        assert result.rowCount == 42000

    def test_describe_detail_none_falls_back(self):
        session = _build_mock_session()
        session.execute.return_value.first.return_value = None

        computer = _build_computer(session, DatabricksTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value=MagicMock(rowCount=5000)):
            result = computer.compute()
        assert result.rowCount == 5000

    def test_views_fall_back_without_describe_detail(self):
        for table_type in (TableType.View, TableType.MaterializedView):
            session = _build_mock_session()
            session.execute.side_effect = AssertionError("DESCRIBE DETAIL must not run for views")
            computer = _build_computer(
                session,
                DatabricksTableMetricComputer,
                table_type=table_type,
            )

            with patch.object(
                BaseTableMetricComputer,
                "compute",
                return_value=MagicMock(rowCount=5000),
            ):
                result = computer.compute()

            assert result is not None
            assert result.rowCount == 5000

    def test_describe_detail_escapes_backticks(self):
        """Databricks SQL: "Use ` to escape ` itself"."""
        session = _build_mock_session()
        result = MagicMock()
        result._asdict.return_value = {"numRecords": 1}
        session.execute.return_value.first.return_value = result

        computer = _build_computer(session, DatabricksTableMetricComputer)
        computer._schema_name = HOSTILE_SCHEMA
        computer._table_name = HOSTILE_TABLE
        computer.compute()

        assert _emitted(session) == "DESCRIBE DETAIL `sch``ema`.`ta``ble`"

    def test_databricks_registration(self):
        assert table_metric_computer_factory._constructs[Dialects.Databricks] is DatabricksTableMetricComputer


class TestMySQLTableMetricComputer:
    @staticmethod
    def _run_doris_metric_computer(table_rows, table_type=TableType.Regular, actual_rows=5, include_catalog_row=True):
        engine = create_engine("sqlite://", poolclass=StaticPool)
        try:
            with engine.begin() as connection:
                connection.execute(text("ATTACH ':memory:' AS information_schema"))
                connection.execute(text("ATTACH ':memory:' AS test_schema"))
                connection.execute(
                    text(
                        "CREATE TABLE information_schema.tables ("
                        "TABLE_SCHEMA VARCHAR(256), "
                        "TABLE_NAME VARCHAR(256), "
                        "TABLE_ROWS INTEGER, "
                        "data_length INTEGER, "
                        "index_length INTEGER, "
                        "CREATE_TIME VARCHAR(64))"
                    )
                )
                if include_catalog_row:
                    connection.execute(
                        text(
                            "INSERT INTO information_schema.tables "
                            "(TABLE_SCHEMA, TABLE_NAME, TABLE_ROWS, data_length, index_length, CREATE_TIME) "
                            "VALUES (:schema, :table, :rows, 100, 200, '2026-01-01 00:00:00')"
                        ),
                        {"schema": "test_schema", "table": "test_table", "rows": table_rows},
                    )
                if table_type == TableType.View:
                    connection.execute(text("CREATE TABLE test_schema.source_rows (id INTEGER, name VARCHAR(256))"))
                    connection.execute(
                        text("CREATE VIEW test_schema.test_table AS SELECT * FROM test_schema.source_rows")
                    )
                    source = "source_rows"
                else:
                    MockModel.__table__.create(connection)
                    source = "test_table"
                if actual_rows:
                    connection.execute(
                        text(f"INSERT INTO test_schema.{source} (id, name) VALUES (:id, :name)"),
                        [{"id": idx, "name": f"row-{idx}"} for idx in range(actual_rows)],
                    )

            with Session(engine) as session:
                runner = QueryRunner(session=session, dataset=MockModel, raw_dataset=MockModel)
                computer = table_metric_computer_factory.construct(
                    Dialects.Doris,
                    runner=runner,
                    metrics=[RowCount],
                    conn_config=None,
                    entity=Mock(tableType=table_type),
                )
                return computer.compute()
        finally:
            engine.dispose()

    @pytest.mark.parametrize(
        "table_type",
        [TableType.View, TableType.MaterializedView, TableType.Regular],
        ids=["view", "materialized-view", "regular-table"],
    )
    def test_negative_table_rows_falls_back_to_count(self, table_type):
        result = self._run_doris_metric_computer(table_rows=-1, table_type=table_type, actual_rows=5)
        assert result is not None
        assert result.rowCount == 5

    def test_zero_table_rows_on_view_falls_back_to_count(self):
        result = self._run_doris_metric_computer(table_rows=0, table_type=TableType.View, actual_rows=5)
        assert result is not None
        assert result.rowCount == 5

    def test_zero_table_rows_on_regular_table_keeps_catalog_value(self):
        result = self._run_doris_metric_computer(table_rows=0, table_type=TableType.Regular, actual_rows=5)
        assert result is not None
        assert result.rowCount == 0

    def test_positive_table_rows_on_regular_table_uses_catalog_value(self):
        result = self._run_doris_metric_computer(table_rows=42, table_type=TableType.Regular, actual_rows=5)
        assert result is not None
        assert result.rowCount == 42
        assert result.sizeInBytes == 300

    def test_none_table_rows_falls_back_to_count(self):
        result = self._run_doris_metric_computer(table_rows=None, table_type=TableType.Regular, actual_rows=5)
        assert result is not None
        assert result.rowCount == 5

    def test_missing_catalog_row_returns_none(self):
        result = self._run_doris_metric_computer(table_rows=None, include_catalog_row=False)
        assert result is None


class TestPostgresTableMetricComputer:
    @pytest.mark.parametrize("table_type", [TableType.Regular, TableType.View])
    def test_unanalyzed_reltuples_falls_back_to_counting(self, table_type):
        """pg_class.reltuples is -1 until a table is analyzed, and always for a view on PostgreSQL 14+."""
        session = _build_mock_session()
        session.execute.return_value.first.return_value = MagicMock(rowCount=-1)
        computer = _build_computer(session, PostgresTableMetricComputer, table_type=table_type)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            assert computer.compute() == "fallback"

    def test_analyzed_reltuples_is_returned(self):
        session = _build_mock_session()
        result = MagicMock(rowCount=5)
        session.execute.return_value.first.return_value = result
        computer = _build_computer(session, PostgresTableMetricComputer)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            assert computer.compute() is result


class TestTimescaleTableMetricComputer:
    @pytest.mark.parametrize("size_bytes", [0, None])
    def test_empty_hypertable_preserves_reported_size(self, size_bytes):
        session = _build_mock_session()
        session.execute.return_value.first.side_effect = [(1,), Mock(row_count=0, size_bytes=size_bytes)]
        computer = _build_computer(session, TimescaleTableMetricComputer)

        result = computer.compute()

        assert result.rowCount == 0
        assert result.sizeInBytes == size_bytes

    @pytest.mark.parametrize(
        "schema_name, table_name, expected_fqn",
        [
            ("public", "events", '"public"."events"'),
            ('sch"ema', "events", '"sch""ema"."events"'),
            ("public", 'ta"ble', '"public"."ta""ble"'),
            ('Mixed.Schema"Name', 'Table""%Name', '"Mixed.Schema""Name"."Table""""%Name"'),
        ],
    )
    def test_approximate_metrics_quote_regclass_identifier(self, schema_name: str, table_name: str, expected_fqn: str):
        session = _build_mock_session()
        session.execute.return_value.first.side_effect = [(1,), Mock(row_count=7, size_bytes=100)]
        computer = _build_computer(session, TimescaleTableMetricComputer)
        computer._schema_name = schema_name
        computer._table_name = table_name

        result = computer.compute()

        assert result is not None
        assert result.rowCount == 7
        assert result.sizeInBytes == 100
        assert session.execute.call_args.args[1] == {"fqn": expected_fqn}


class TestMSSQLTableMetricComputer:
    def test_view_is_counted_directly(self):
        """sys.tables holds no views, so the DMV query would find no row for one."""
        session = _build_mock_session()
        computer = _build_computer(session, MSSQLTableMetricComputer, table_type=TableType.View)
        with patch.object(BaseTableMetricComputer, "compute", return_value="fallback"):
            assert computer.compute() == "fallback"
        session.execute.assert_not_called()

    def test_table_reads_the_dmvs(self):
        session = _build_mock_session()
        result = MagicMock(rowCount=5)
        session.execute.return_value.first.return_value = result
        computer = _build_computer(session, MSSQLTableMetricComputer)
        assert computer.compute() is result
        assert "dm_db_partition_stats" in _emitted(session)
