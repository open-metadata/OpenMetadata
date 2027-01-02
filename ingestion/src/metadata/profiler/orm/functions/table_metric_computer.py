#  pylint: disable=protected-access,attribute-defined-outside-init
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
Run profiler metrics on the table
"""

import traceback
from abc import ABC, abstractmethod
from collections import namedtuple
from collections.abc import Callable, Sequence
from datetime import datetime as _datetime
from typing import Any

from sqlalchemy import (
    BigInteger,
    Column,
    MetaData,
    Table,
    case,
    func,
    inspect,
    literal,
    select,
)
from sqlalchemy import text as sa_text
from sqlalchemy.exc import ProgrammingError
from sqlalchemy.sql.expression import ColumnElement, ColumnOperators, and_, cte
from sqlalchemy.types import String

from metadata.generated.schema.entity.data.table import Table as OMTable
from metadata.generated.schema.entity.data.table import TableType
from metadata.generated.schema.entity.services.connections.database.timescaleConnection import (
    TimescaleConnection as TimescaleConnectionConfig,
)
from metadata.ingestion.source.database.timescale.queries import (
    TIMESCALE_GET_APPROXIMATE_METRICS,
    TIMESCALE_IS_HYPERTABLE,
)
from metadata.profiler.constants import (
    COLUMN_COUNT,
    COLUMN_NAMES,
    CREATE_DATETIME,
    ROW_COUNT,
    SIZE_IN_BYTES,
)
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.metrics.static.column_names import serialize_column_names
from metadata.profiler.orm.registry import Dialects
from metadata.profiler.processor.runner import QueryRunner
from metadata.profiler.registry import MetricRegistry
from metadata.utils.constants import BYTES_PER_MB
from metadata.utils.dependency_injector.dependency_injector import (
    DependencyNotFoundError,
    Inject,
    inject,
)
from metadata.utils.logger import profiler_interface_registry_logger

logger = profiler_interface_registry_logger()


ERROR_MSG = "Schema/Table name not found in table args. Falling back to default computation"


def _qualified_identifier(*names: str) -> str:
    """Quote untrusted name parts for Hive or Databricks.

    Both delimit with backticks and unescape a doubled one; a backslash is a
    literal, so doubling the backtick is enough. Impala is different -- see
    ``_impala_qualified_identifier``.
    """
    return ".".join(f"`{name.replace('`', '``')}`" for name in names)


def _impala_qualified_identifier(*names: str) -> str:
    """Quote untrusted name parts for Impala.

    Impala's lexer (``QuotedIdentifier = `(\\.|[^`])*` ``) treats a backslash as
    an escape and cannot represent a literal backtick, so a name holding either
    cannot be safely quoted and is rejected rather than quoted.
    """
    for name in names:
        if "`" in name or "\\" in name:
            raise ValueError(f"Unsupported Impala identifier: {name!r}")
    return ".".join(f"`{name}`" for name in names)


class AbstractTableMetricComputer(ABC):
    """Base table computer"""

    def __init__(self, runner: QueryRunner, metrics: list[Metrics], conn_config, entity: OMTable):
        """Instantiate base table computer"""
        self._runner = runner
        self._metrics = metrics
        self._conn_config = conn_config
        self._database = self._runner._session.get_bind().url.database
        self._table = self._runner.dataset
        self._entity = entity

    @property
    def database(self):
        return self._database

    @property
    def table(self):
        return self._table

    @property
    def runner(self):
        return self._runner

    @property
    def metrics(self):
        return self._metrics

    @property
    def table_name(self):
        return self._table_name

    @property
    def schema_name(self):
        return self._schema_name

    @property
    def conn_config(self):
        return self._conn_config

    def _set_table_and_schema_name(self):
        """get table and schema name from table args"""
        try:
            schema = self.runner.schema_name
            self._table_name = self.runner.table_name
        except AttributeError:
            raise AttributeError(ERROR_MSG)  # noqa: B904
        if schema is None:
            raise ValueError(ERROR_MSG)
        self._schema_name = schema

    def _build_table(self, table, schema) -> Table:
        """build table object from table name and schema name

        Args:
            table_name (str): table name
            schema_name (str): schema name

        Returns:
            Table
        """
        if schema:
            return Table(table, MetaData(), schema=schema)
        return Table(table, MetaData())

    def _get_col_names_and_count(self) -> tuple[str, int]:
        """get column names and count from table

        Returns:
            Tuple[str, int]
        """
        col_names = literal(
            serialize_column_names(col.name for col in inspect(self.runner.raw_dataset).c), type_=String
        ).label(COLUMN_NAMES)
        col_count = literal(len(inspect(self.runner.raw_dataset).c)).label(COLUMN_COUNT)
        return col_names, col_count

    def _build_query(
        self,
        columns: Sequence[ColumnElement[Any]],
        table: Table,
        where_clause: Sequence[ColumnOperators] | None = None,
    ):
        query = select(*columns).select_from(table)
        if where_clause:
            query = query.where(*where_clause)

        return query

    @abstractmethod
    def compute(self):
        """Default compute behavior for table metrics"""
        raise NotImplementedError


class BaseTableMetricComputer(AbstractTableMetricComputer):
    """Base table computer"""

    def compute(self):
        """Default compute behavior for table metrics. This method will use the raw table
        to compute metrics and omit any sampling or partitioning logic."""
        return self.runner.select_first_from_table(*[metric().fn() for metric in self.metrics])


class SnowflakeTableMetricComputer(BaseTableMetricComputer):
    """Snowflake Table Metric Computer"""

    def compute(self):
        """Compute table metrics for snowflake"""
        columns = [
            Column("ROW_COUNT").label("rowCount"),
            Column("BYTES").label("sizeInBytes"),
            Column("CREATED").label("createDateTime"),
            *self._get_col_names_and_count(),
        ]
        where_clause = [
            Column("TABLE_CATALOG") == self.database,
            Column("TABLE_SCHEMA") == self.schema_name,
            Column("TABLE_NAME") == self.table_name,
        ]
        query = self._build_query(
            columns,
            self._build_table("TABLES", f"{self.database}.INFORMATION_SCHEMA"),
            where_clause,
        )

        rest = self._runner._session.execute(query).first()
        if not rest:
            return None
        if rest.rowCount is None:
            # if we don't have any row count, fallback to the base logic
            return super().compute()
        return rest


class OracleTableMetricComputer(BaseTableMetricComputer):
    """Oracle Table Metric Computer"""

    def compute(self):
        """Compute table metrics for oracle"""
        if self._entity.tableType == TableType.View:
            # Oracle views have no entry in DBA_TABLES.
            return super().compute()

        create_date = cte(
            self._build_query(
                [
                    Column("owner"),
                    Column("object_name").label("table_name"),
                    Column("created"),
                ],
                self._build_table("DBA_OBJECTS", None),
                [
                    func.lower(Column("owner")) == self.schema_name.lower(),
                    func.lower(Column("object_name")) == self.table_name.lower(),
                ],
            )
        )

        row_count = cte(
            self._build_query(
                [
                    Column("owner"),
                    Column("table_name"),
                    Column("NUM_ROWS"),
                ],
                self._build_table("DBA_TABLES", None),
                [
                    func.lower(Column("owner")) == self.schema_name.lower(),
                    func.lower(Column("table_name")) == self.table_name.lower(),
                ],
            )
        )

        columns = [
            Column("NUM_ROWS").label("rowCount"),
            Column("created").label("createDateTime"),
            *self._get_col_names_and_count(),
        ]
        query = self._build_query(columns, row_count).join(
            create_date,
            and_(
                row_count.c.table_name == create_date.c.table_name,
                row_count.c.owner == create_date.c.owner,
            ),
        )

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None:
            return super().compute()
        return res


class ClickHouseTableMetricComputer(BaseTableMetricComputer):
    """ClickHouse Table Metric Computer"""

    def compute(self):
        """compute table metrics for clickhouse"""
        columns = [
            Column("total_rows").label("rowCount"),
            Column("total_bytes").label("sizeInBytes"),
            *self._get_col_names_and_count(),
        ]

        where_clause = [
            Column("database") == self.schema_name,
            Column("name") == self.table_name,
        ]

        query = self._build_query(columns, self._build_table("tables", "system"), where_clause)

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            # if we don't have any row count, fallback to the base logic
            return super().compute()
        return res


class BigQueryTableMetricComputer(BaseTableMetricComputer):
    """BigQuery Table Metric Computer"""

    def _project_and_dataset(self) -> tuple[str, str]:
        database = self._entity.database
        if not database or not database.name:
            raise ValueError("BigQuery table metadata requires a project ID")
        return database.name, self.schema_name.removeprefix(f"{database.name}.")

    def compute(self):
        """compute table metrics for bigquery"""
        try:
            result = self.tables()
        except Exception as exc:
            logger.debug(f"Error retrieving table metadata from `__TABLES__`: {exc}")
            return self.table_storage()
        if result is not None:
            return result
        try:
            return self.table_storage()
        except Exception as exc:
            logger.debug("Error retrieving table metadata from `TABLE_STORAGE`: %s", exc)
            return None

    def table_storage(self):
        """Retrieve table metadata when `__TABLES__` is unavailable or has no match."""
        project_id, dataset_id = self._project_and_dataset()
        columns = [
            Column("total_rows").label("rowCount"),
            Column("total_logical_bytes").label("sizeInBytes"),
            Column("creation_time").label("createDateTime"),
            *self._get_col_names_and_count(),
        ]

        where_clause = [
            Column("project_id") == project_id,
            Column("table_schema") == dataset_id,
            Column("table_name") == self.table_name,
        ]

        query = self._build_query(
            columns,
            self._build_table(
                "TABLE_STORAGE",
                f"region-{self.conn_config.usageLocation}.INFORMATION_SCHEMA",
            ),
            where_clause,
        )

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            # if we don't have any row count, fallback to the base logic
            return super().compute()
        return res

    def tables(self):
        """retrieve table metadata from `__TABLES__`"""
        project_id, dataset_id = self._project_and_dataset()
        columns = [
            Column("row_count").label("rowCount"),
            Column("size_bytes").label("sizeInBytes"),
            func.TIMESTAMP_MILLIS(Column("creation_time")).label(CREATE_DATETIME),
            *self._get_col_names_and_count(),
        ]
        where_clause = [
            Column("project_id") == project_id,
            Column("dataset_id") == dataset_id,
            Column("table_id") == self.table_name,
        ]
        query = self._build_query(
            columns,
            self._build_table("__TABLES__", f"{project_id}.{dataset_id}"),
            where_clause,
        )
        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            # if we don't have any row count, fallback to the base logic
            return super().compute()
        return res


class MySQLTableMetricComputer(BaseTableMetricComputer):
    """MySQL Table Metric Computer"""

    @inject
    def compute(self, metrics: Inject[type[MetricRegistry]] = None):
        """compute table metrics for mysql"""

        if metrics is None:
            raise DependencyNotFoundError(
                "MetricRegistry dependency not found. Please ensure the MetricRegistry is properly registered."
            )

        columns = [
            Column("TABLE_ROWS").label(ROW_COUNT),
            (Column("data_length") + Column("index_length")).label(SIZE_IN_BYTES),
            Column("CREATE_TIME").label(CREATE_DATETIME),
            *self._get_col_names_and_count(),
        ]
        where_clause = [
            Column("TABLE_SCHEMA") == self.schema_name,
            Column("TABLE_NAME") == self.table_name,
        ]
        query = self._build_query(columns, self._build_table("tables", "information_schema"), where_clause)

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None or res.rowCount < 0 or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            # if we don't have any row count, fallback to the base logic
            return super().compute()
        return res


class PostgresTableMetricComputer(BaseTableMetricComputer):
    """PostgreSQL Table Metric Computer"""

    def compute(self):
        """compute table metrics for postgresql using pg_catalog"""
        nsp_subquery = (
            select(Column("oid"))
            .select_from(Table("pg_namespace", MetaData(), schema="pg_catalog"))
            .where(Column("nspname") == self.schema_name)
            .correlate(None)
            .scalar_subquery()
        )

        columns = [
            Column("reltuples").cast(BigInteger).label(ROW_COUNT),
            func.pg_total_relation_size(Column("oid")).label(SIZE_IN_BYTES),
            *self._get_col_names_and_count(),
        ]

        where_clause = [
            Column("relname") == self.table_name,
            Column("relnamespace") == nsp_subquery,
        ]

        query = self._build_query(
            columns,
            self._build_table("pg_class", "pg_catalog"),
            where_clause,
        )

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        # reltuples is -1 until the table is first analyzed, and always for a view on PostgreSQL 14+.
        if res.rowCount is None or res.rowCount < 0 or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            return super().compute()
        return res


class TimescaleTableMetricComputer(PostgresTableMetricComputer):
    """TimescaleDB Table Metric Computer

    Uses TimescaleDB-specific catalog views instead of expensive pg_catalog queries:
    - approximate_row_count() instead of pg_class.reltuples (faster for hypertables)
    - hypertable_size() instead of pg_total_relation_size() (chunk-aware, avoids
      iterating over all chunks individually)

    Falls back to the standard PostgreSQL logic for non-hypertables.
    """

    def _is_hypertable(self) -> bool:
        """Check if the current table is a TimescaleDB hypertable."""
        try:
            result = self.runner._session.execute(
                sa_text(TIMESCALE_IS_HYPERTABLE),
                {"schema": self.schema_name, "table": self.table_name},
            ).first()
            return result is not None  # noqa: TRY300
        except Exception:
            return False

    def compute(self):
        """Compute table metrics using TimescaleDB-specific functions for hypertables."""
        if not self._is_hypertable():
            return super().compute()
        try:
            # regclass parses the bound value as an identifier, so embedded quotes must be doubled.
            schema_name = str(self.schema_name).replace('"', '""')
            table_name = str(self.table_name).replace('"', '""')
            fqn = f'"{schema_name}"."{table_name}"'
            result = self.runner._session.execute(
                sa_text(TIMESCALE_GET_APPROXIMATE_METRICS),
                {"fqn": fqn},
            ).first()

            if result and result.row_count is not None:
                col_names_val = serialize_column_names(col.name for col in inspect(self.runner.raw_dataset).c)
                col_count_val = len(inspect(self.runner.raw_dataset).c)
                Row = namedtuple(
                    "Row",
                    [ROW_COUNT, SIZE_IN_BYTES, COLUMN_NAMES, COLUMN_COUNT],
                )
                return Row(
                    rowCount=int(result.row_count),
                    sizeInBytes=int(result.size_bytes) if result.size_bytes is not None else None,
                    columnNames=col_names_val,
                    columnCount=col_count_val,
                )
        except Exception:
            logger.debug(
                "TimescaleDB-specific metric query failed for %s.%s, falling back to PostgreSQL logic",
                self.schema_name,
                self.table_name,
            )

        return super().compute()


class RedshiftTableMetricComputer(BaseTableMetricComputer):
    """Redshift Table Metric Computer"""

    def compute(self):
        """compute table metrics for redshift"""
        columns = [
            Column("estimated_visible_rows").label(ROW_COUNT),
            (Column("size") * BYTES_PER_MB).label(
                SIZE_IN_BYTES
            ),  # Redshift svv_talbe_info.size returns MB. Converting to Bytes.
            Column("create_time").label(CREATE_DATETIME),
            *self._get_col_names_and_count(),
        ]

        where_clause = [
            Column("schema") == self.schema_name,
            Column("table") == self.table_name,
        ]

        query = self._build_query(columns, self._build_table("svv_table_info", "pg_catalog"), where_clause)
        res = self.runner._session.execute(query).first()
        if not res:
            return super().compute()
        if res.rowCount is None or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            # if we don't have any row count, fallback to the base logic
            return super().compute()
        return res


class MSSQLTableMetricComputer(BaseTableMetricComputer):
    """MSSQL Table Metric Computer"""

    def compute(self):
        """compute table metrics for MSSQL using sys DMVs"""
        if self._entity.tableType == TableType.View:
            # sys.tables and the partition DMVs hold no views, so a view is always counted directly.
            return super().compute()
        table_meta = cte(
            self._build_query(
                [
                    Column("object_id"),
                    Column("name").label("table_name"),
                    func.schema_name(Column("schema_id")).label("schema_name"),
                    Column("create_date"),
                ],
                self._build_table("tables", "sys"),
            )
        )

        row_count_cte = cte(
            self._build_query(
                [
                    Column("object_id"),
                    func.sum(Column("row_count")).cast(BigInteger).label("row_count"),
                ],
                self._build_table("dm_db_partition_stats", "sys"),
                [Column("index_id").in_([0, 1])],
            ).group_by(Column("object_id"))
        )

        size_cte = cte(
            self._build_query(
                [
                    Column("object_id"),
                    (func.sum(Column("reserved_page_count")) * 8192).label("size_bytes"),
                ],
                self._build_table("dm_db_partition_stats", "sys"),
            ).group_by(Column("object_id"))
        )

        columns = [
            row_count_cte.c.row_count.label(ROW_COUNT),
            size_cte.c.size_bytes.label(SIZE_IN_BYTES),
            table_meta.c.create_date.label(CREATE_DATETIME),
            *self._get_col_names_and_count(),
        ]

        query = (
            select(*columns)
            .select_from(table_meta)
            .join(
                row_count_cte,
                table_meta.c.object_id == row_count_cte.c.object_id,
            )
            .outerjoin(
                size_cte,
                table_meta.c.object_id == size_cte.c.object_id,
            )
            .where(
                table_meta.c.schema_name == self.schema_name,
                table_meta.c.table_name == self.table_name,
            )
        )

        # sys.dm_db_partition_stats provides row count and size for standard MSSQL.
        # Microsoft Fabric blocks this DMV (error 15871), so Fabric connectors use
        # sys.partitions instead. This try/except ensures compatibility if the DMV
        # is not available.
        try:
            res = self.runner._session.execute(query).first()
        except ProgrammingError as err:
            logger.debug(
                "sys.dm_db_partition_stats not available, falling back to sys.partitions: %s",
                err,
            )
            return self._compute_with_partitions(table_meta)

        if not res:
            return None
        if res.rowCount is None or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            return super().compute()
        return res

    def _compute_with_partitions(self, table_meta):
        """Fallback using sys.partitions for engines where dm_db_partition_stats is unavailable."""
        row_count_cte = cte(
            self._build_query(
                [
                    Column("object_id"),
                    func.sum(Column("rows")).cast(BigInteger).label("row_count"),
                ],
                self._build_table("partitions", "sys"),
                [Column("index_id").in_([0, 1])],
            ).group_by(Column("object_id"))
        )

        columns = [
            row_count_cte.c.row_count.label(ROW_COUNT),
            table_meta.c.create_date.label(CREATE_DATETIME),
            *self._get_col_names_and_count(),
        ]

        query = (
            select(*columns)
            .select_from(table_meta)
            .join(
                row_count_cte,
                table_meta.c.object_id == row_count_cte.c.object_id,
            )
            .where(
                table_meta.c.schema_name == self.schema_name,
                table_meta.c.table_name == self.table_name,
            )
        )

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            return super().compute()
        return res


class CockroachTableMetricComputer(BaseTableMetricComputer):
    """CockroachDB Table Metric Computer"""

    def compute(self):
        """Compute CockroachDB metrics from the table's latest statistics collection."""
        table_id = (
            select(Column("table_id"))
            .select_from(Table("tables", MetaData(), schema="crdb_internal"))
            .where(
                Column("name") == self.table_name,
                Column("schema_name") == self.schema_name,
                Column("database_name") == self.database,
            )
            .correlate(None)
            .scalar_subquery()
        )

        columns = [
            func.max(Column("rowCount")).cast(BigInteger).label(ROW_COUNT),
            func.sum(Column("avgSize")).label(SIZE_IN_BYTES),
            *self._get_col_names_and_count(),
        ]

        stats = self._build_table("table_statistics", "system")
        table_filter = Column("tableID") == table_id
        latest_collection = (
            select(func.max(Column("createdAt"))).select_from(stats).where(table_filter).scalar_subquery()
        )

        query = self._build_query(
            columns,
            stats,
            [table_filter, Column("createdAt") == latest_collection],
        )

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            return super().compute()
        return res


class DB2TableMetricComputer(BaseTableMetricComputer):
    """DB2 Table Metric Computer"""

    def compute(self):
        """Compute DB2 table metrics using the primary tablespace's page size."""
        tables = Table("TABLES", MetaData(), Column("TBSPACE"), Column("CREATE_TIME"), schema="SYSCAT")
        tablespaces = Table("TABLESPACES", MetaData(), Column("TBSPACE"), Column("PAGESIZE"), schema="SYSCAT")
        columns = [
            Column("CARD").cast(BigInteger).label(ROW_COUNT),
            (Column("FPAGES") * tablespaces.c.PAGESIZE).label(SIZE_IN_BYTES),
            tables.c.CREATE_TIME.label(CREATE_DATETIME),
            *self._get_col_names_and_count(),
        ]

        where_clause = [
            func.upper(Column("TABSCHEMA")) == self.schema_name.upper(),
            func.upper(Column("TABNAME")) == self.table_name.upper(),
        ]

        query = self._build_query(columns, tables, where_clause).outerjoin(
            tablespaces, tables.c.TBSPACE == tablespaces.c.TBSPACE
        )

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None or res.rowCount < 0 or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            return super().compute()
        return res


class VerticaTableMetricComputer(BaseTableMetricComputer):
    """Vertica Table Metric Computer"""

    def compute(self):
        """compute table metrics for Vertica using v_monitor.projection_storage"""
        projection_storage = Table(
            "projection_storage",
            MetaData(),
            Column("anchor_table_schema"),
            Column("anchor_table_name"),
            Column("projection_id"),
            Column("row_count"),
            Column("used_bytes"),
            schema="v_monitor",
        )
        catalog_projections = Table(
            "projections",
            MetaData(),
            Column("projection_id"),
            Column("is_segmented"),
            schema="v_catalog",
        )
        where_clause = [
            projection_storage.c.anchor_table_schema == self.schema_name,
            projection_storage.c.anchor_table_name == self.table_name,
        ]

        # Segmented projections split rows across nodes, whereas unsegmented projections
        # replicate all rows on every node; multiple projections can also store the same rows.
        row_count_expr = case(
            (catalog_projections.c.is_segmented.is_(False), func.max(projection_storage.c.row_count)),
            else_=func.sum(projection_storage.c.row_count),
        )
        projections = (
            self._build_query(
                [
                    row_count_expr.label("row_count"),
                    func.sum(projection_storage.c.used_bytes).label("used_bytes"),
                ],
                projection_storage,
                where_clause,
            )
            .outerjoin(
                catalog_projections,
                projection_storage.c.projection_id == catalog_projections.c.projection_id,
            )
            .group_by(projection_storage.c.projection_id, catalog_projections.c.is_segmented)
            .subquery()
        )
        columns = [
            func.max(projections.c.row_count).label(ROW_COUNT),
            func.sum(projections.c.used_bytes).label(SIZE_IN_BYTES),
            *self._get_col_names_and_count(),
        ]
        query = select(*columns)

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            return super().compute()
        return res


class SAPHanaTableMetricComputer(BaseTableMetricComputer):
    """SAP HANA Table Metric Computer"""

    def compute(self):
        """Compute table metrics from SYS.M_TABLES and CREATE_TIME from SYS.TABLES."""
        if not self.schema_name or not self.table_name:
            logger.warning(
                "Missing schema or table name for HANA table metric computation. "
                "Falling back to base computation with schema_name=%r, table_name=%r",
                self.schema_name,
                self.table_name,
            )
            return super().compute()
        dialect = self.runner.session.get_bind().dialect
        where_clause = [
            Column("SCHEMA_NAME") == dialect.denormalize_name(self.schema_name),
            Column("TABLE_NAME") == dialect.denormalize_name(self.table_name),
        ]

        m_tables_cte = cte(
            self._build_query(
                [
                    Column("SCHEMA_NAME"),
                    Column("TABLE_NAME"),
                    Column("RECORD_COUNT"),
                    Column("TABLE_SIZE"),
                ],
                self._build_table("M_TABLES", "SYS"),
                where_clause,
            )
        )

        tables_cte = cte(
            self._build_query(
                [
                    Column("SCHEMA_NAME"),
                    Column("TABLE_NAME"),
                    Column("CREATE_TIME"),
                ],
                self._build_table("TABLES", "SYS"),
                where_clause,
            )
        )

        columns = [
            Column("RECORD_COUNT").label(ROW_COUNT),
            Column("TABLE_SIZE").label(SIZE_IN_BYTES),
            Column("CREATE_TIME").label(CREATE_DATETIME),
            *self._get_col_names_and_count(),
        ]

        query = self._build_query(columns, m_tables_cte).join(
            tables_cte,
            and_(
                m_tables_cte.c.SCHEMA_NAME == tables_cte.c.SCHEMA_NAME,
                m_tables_cte.c.TABLE_NAME == tables_cte.c.TABLE_NAME,
            ),
            isouter=True,
        )

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None or (res.rowCount == 0 and self._entity.tableType == TableType.View):
            return super().compute()
        return res


class InformixTableMetricComputer(BaseTableMetricComputer):
    """Informix table metrics from systables.

    Reads nrows, npused * pagesize (size), and created date.
    owner is CHAR-padded — TRIM() is required for equality match.

    JayDeBeApi returns systables.created as a JPype Java string proxy,
    not a Python datetime. core.py calls .replace(tzinfo=...) on it,
    which fails on a string. Since SQLAlchemy Row is immutable, we
    convert to a namedtuple so the date can be patched before returning.
    """

    def _parse_created_datetime(self, value) -> _datetime | None:
        for fmt in ("%Y-%m-%d", "%Y-%m-%d %H:%M:%S", "%m/%d/%Y"):
            try:
                return _datetime.strptime(str(value), fmt)
            except (ValueError, TypeError):
                continue
        return None

    def _get_col_names_and_count(self):
        """Route literals through the Informix-specific metric compilers.

        Informix JDBC rejects untyped parameters in SELECT projections. Column
        names use a typed bind parameter and the numeric count is rendered inline.
        """
        from metadata.profiler.metrics.static.column_count import ColumnCountFn
        from metadata.profiler.metrics.static.column_names import ColunNameFn

        col_names = ColunNameFn(
            literal(serialize_column_names(col.name for col in inspect(self.runner.raw_dataset).c), type_=String)
        ).label(COLUMN_NAMES)
        col_count = ColumnCountFn(literal(len(inspect(self.runner.raw_dataset).c))).label(COLUMN_COUNT)
        return col_names, col_count

    def compute(self):
        columns = [
            Column("nrows").label(ROW_COUNT),
            (Column("npused") * Column("pagesize")).label(SIZE_IN_BYTES),
            Column("created").label(CREATE_DATETIME),
            *self._get_col_names_and_count(),
        ]
        where_clause = [
            Column("tabname") == self.table_name,
            func.trim(Column("owner")) == self.schema_name,
        ]
        query = self._build_query(
            columns,
            self._build_table("systables", None),
            where_clause,
        )
        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None or res.rowCount == 0:
            return super().compute()
        d = dict(res._asdict())
        created = d.get(CREATE_DATETIME)
        if created is not None and not isinstance(created, _datetime):
            d[CREATE_DATETIME] = self._parse_created_datetime(created)
        return namedtuple("Row", d.keys())(**d)


class ExasolTableMetricComputer(BaseTableMetricComputer):
    """Exasol Table Metric Computer"""

    def _compute_table_metrics(self):
        """Compute table metrics from Exasol catalog views."""
        dialect = self.runner.session.get_bind().dialect
        schema_name = dialect.denormalize_name(self.schema_name)
        table_name = dialect.denormalize_name(self.table_name)

        row_data = cte(
            self._build_query(
                [
                    Column("TABLE_SCHEMA"),
                    Column("TABLE_NAME"),
                    Column("TABLE_ROW_COUNT"),
                ],
                self._build_table("EXA_ALL_TABLES", "SYS"),
                [
                    Column("TABLE_SCHEMA") == schema_name,
                    Column("TABLE_NAME") == table_name,
                ],
            )
        )

        size_data = cte(
            self._build_query(
                [
                    Column("ROOT_NAME"),
                    Column("OBJECT_NAME"),
                    Column("RAW_OBJECT_SIZE"),
                ],
                self._build_table("EXA_ALL_OBJECT_SIZES", "SYS"),
                [
                    Column("ROOT_NAME") == schema_name,
                    Column("OBJECT_NAME") == table_name,
                ],
            )
        )

        columns = [
            row_data.c.TABLE_ROW_COUNT.label(ROW_COUNT),
            size_data.c.RAW_OBJECT_SIZE.label(SIZE_IN_BYTES),
            *self._get_col_names_and_count(),
        ]

        query = (
            select(*columns)
            .select_from(row_data)
            .outerjoin(
                size_data,
                and_(
                    row_data.c.TABLE_SCHEMA == size_data.c.ROOT_NAME,
                    row_data.c.TABLE_NAME == size_data.c.OBJECT_NAME,
                ),
            )
        )

        res = self.runner._session.execute(query).first()
        if not res:
            return None
        if res.rowCount is None:
            return super().compute()
        return res

    def _compute_view_metrics(self):
        """Compute view metrics using the generic fallback path."""
        return super().compute()

    def compute(self):
        """Compute table or view metrics for Exasol.

        Exasol exposes table row counts through SYS.EXA_ALL_TABLES, but views
        are cataloged separately and do not have a ROW_COUNT. Views therefore
        use the generic fallback path rather than the catalog-based query.
        """
        if self._entity.tableType in (TableType.View, TableType.MaterializedView):
            return self._compute_view_metrics()
        return self._compute_table_metrics()


class TeradataTableMetricComputer(BaseTableMetricComputer):
    """Teradata Table Metric Computer"""

    def compute(self):
        """Compute table metrics for Teradata.

        DBC.TableSizeV is a space view with no RowCount column (selecting one
        raises Teradata error 5628). The approximate row count comes from the
        table's most recently collected statistics in DBC.TableStatsV; tables
        without any collected statistics fall back to COUNT(*).
        """
        Result = namedtuple("Result", [ROW_COUNT, SIZE_IN_BYTES, COLUMN_COUNT, COLUMN_NAMES])
        stats_table = self._build_table("TableStatsV", "DBC")
        filters = [
            # Deliberately no IndexNumber filter: statistics not collected
            # on an index carry a NULL IndexNumber, so restricting to
            # index/table-level entries would push tables whose only
            # collected stats are column stats into the COUNT(*) fallback.
            func.trim(Column("DatabaseName")) == self.schema_name,
            func.trim(Column("TableName")) == self.table_name,
        ]
        # TableStatsV keeps one entry per collected statistics definition, so
        # a definition collected once against a larger table and never
        # re-collected retains its stale count. Restricting to the latest
        # collection timestamp reads the freshest estimate; a plain MAX would
        # report the stale one. Older entries are excluded, and if no entry
        # carries a timestamp at all nothing matches and the COUNT(*)
        # fallback applies — correct, albeit slower.
        latest_ts_subquery = (
            select(func.max(Column("LastCollectTimeStamp"))).select_from(stats_table).where(*filters).scalar_subquery()
        )
        stats_query = self._build_query(
            [func.max(Column("RowCount")).cast(BigInteger).label(ROW_COUNT)],
            stats_table,
            [*filters, Column("LastCollectTimeStamp") == latest_ts_subquery],
        )
        stats_res = self.runner._session.execute(stats_query).first()
        if (
            not stats_res
            or stats_res.rowCount is None
            or (stats_res.rowCount == 0 and self._entity.tableType == TableType.View)
        ):
            # no collected statistics: fall back to COUNT(*)
            return super().compute()

        size_query = self._build_query(
            [func.sum(Column("CurrentPerm")).label(SIZE_IN_BYTES)],
            self._build_table("TableSizeV", "DBC"),
            [
                func.trim(Column("DatabaseName")) == self.schema_name,
                func.trim(Column("TableName")) == self.table_name,
            ],
        )
        size_res = self.runner._session.execute(size_query).first()
        size_in_bytes = size_res.sizeInBytes if size_res else None

        return Result(
            rowCount=stats_res.rowCount,
            sizeInBytes=size_in_bytes,
            columnNames=serialize_column_names(col.name for col in inspect(self.runner.raw_dataset).c),
            columnCount=len(inspect(self.runner.raw_dataset).c),
        )


class _StatsBasedTableMetricComputer(BaseTableMetricComputer):
    """Base class for metric computers that get row count from database stats commands
    (SHOW STATS, DESCRIBE FORMATTED, etc.) and fall back to COUNT(*)."""

    def _build_result(self, row_count: int):
        col_names = [col.name for col in inspect(self.runner.raw_dataset).c]
        Result = namedtuple("Result", [ROW_COUNT, COLUMN_COUNT, COLUMN_NAMES])
        return Result(
            rowCount=row_count,
            columnCount=len(col_names),
            columnNames=serialize_column_names(col_names),
        )


class TrinoTableMetricComputer(_StatsBasedTableMetricComputer):
    """Trino/Presto/Athena Table Metric Computer using SHOW STATS."""

    def compute(self):
        """Extract row_count from SHOW STATS FOR. The summary row
        (where column_name IS NULL) contains the table-level row_count."""
        # Schema and table names come from the source system, so they are untrusted.
        quote = self.runner._session.get_bind().dialect.identifier_preparer.quote_identifier
        query = sa_text(f"SHOW STATS FOR {quote(self.schema_name)}.{quote(self.table_name)}")
        rows = self.runner._session.execute(query)
        for row in rows:
            row_dict = row._asdict()
            if row_dict.get("column_name") is None:
                row_count = row_dict.get("row_count")
                if row_count is not None:
                    return self._build_result(int(row_count))
        return super().compute()


class HiveTableMetricComputer(_StatsBasedTableMetricComputer):
    """Hive Table Metric Computer using DESCRIBE FORMATTED."""

    def compute(self):
        """Parse numRows from DESCRIBE FORMATTED output.
        Hive returns 3-column rows: (col_name, data_type, comment).
        After ANALYZE, a row with data_type='numRows' contains the count in comment."""
        query = sa_text(f"DESCRIBE FORMATTED {_qualified_identifier(self.schema_name, self.table_name)}")
        rows = self.runner._session.execute(query).fetchall()
        for row in rows:
            try:
                key = (row[1] or "").strip()
                value = (row[2] or "").strip() if len(row) > 2 else ""
                if key == "numRows" and value.isdigit():
                    num_rows = int(value)
                    if num_rows >= 0:
                        return self._build_result(num_rows)
            except (IndexError, TypeError):
                continue
        return super().compute()


class ImpalaTableMetricComputer(_StatsBasedTableMetricComputer):
    """Impala Table Metric Computer using SHOW TABLE STATS."""

    def compute(self):
        """Sum #Rows across partitions from SHOW TABLE STATS."""
        query = sa_text(f"SHOW TABLE STATS {_impala_qualified_identifier(self.schema_name, self.table_name)}")
        rows = self.runner._session.execute(query).fetchall()
        total_rows = 0
        for row in rows:
            row_dict = row._asdict()
            # Impala can append a table-wide Total under a table-specific partition column.
            if row is rows[-1] and total_rows > 0 and "Total" in row_dict.values():
                break
            num_rows = row_dict.get("#Rows") or row_dict.get("#rows")
            if num_rows is not None and int(num_rows) >= 0:
                total_rows += int(num_rows)
        if total_rows > 0:
            return self._build_result(total_rows)
        return super().compute()


class DatabricksTableMetricComputer(_StatsBasedTableMetricComputer):
    """Databricks Table Metric Computer using DESCRIBE DETAIL."""

    def compute(self):
        """Extract numRecords from DESCRIBE DETAIL."""
        if self._entity.tableType in (TableType.View, TableType.MaterializedView):
            return super().compute()
        query = sa_text(f"DESCRIBE DETAIL {_qualified_identifier(self.schema_name, self.table_name)}")
        result = self.runner._session.execute(query).first()
        if result:
            row_dict = result._asdict()
            num_records = row_dict.get("numRecords")
            if num_records is not None:
                return self._build_result(int(num_records))
        return super().compute()


class TableMetricComputer:
    """Table Metric Construct"""

    def __init__(
        self,
        dialect: str,
        runner: QueryRunner,
        metrics: list[Metrics],
        conn_config,
        entity: OMTable,
    ):
        """Instantiate table metric computer with a dialect computer"""
        self._entity = entity
        self._dialect = dialect
        self._runner = runner
        self._metrics = metrics
        self._conn_config = conn_config

        effective_dialect = self._resolve_dialect(dialect, conn_config)
        self.table_metric_computer: AbstractTableMetricComputer = table_metric_computer_factory.construct(
            effective_dialect,
            runner=self._runner,
            metrics=self._metrics,
            conn_config=self._conn_config,
            entity=self._entity,
        )

    @staticmethod
    def _resolve_dialect(dialect: str, conn_config) -> str:
        """Resolve the effective dialect for the table metric computer.

        TimescaleDB uses the PostgreSQL SQLAlchemy dialect but requires its own
        metric computer. We detect this by checking the connection config type.
        """
        if dialect == Dialects.Postgres:  # noqa: SIM102
            if isinstance(conn_config, TimescaleConnectionConfig):
                return Dialects.Timescale
        return dialect

    def compute(self):
        """Compute table metrics"""
        return self.table_metric_computer.compute()


class TableMetricComputerFactory:
    """Factory returning the correct construct for the table metrics based on dialect"""

    def __init__(self):
        self._constructs = {}

    def register(self, dialect: str, construct: Callable):
        """Register a construct for a dialect"""
        self._constructs[dialect] = construct

    def construct(self, dialect, **kwargs):
        """Construct the query"""

        # check if we have registered a construct for the dialect
        construct = self._constructs.get(dialect)
        if not construct:
            construct = self._constructs["base"]
            return construct(**kwargs)

        try:
            construct_instance: AbstractTableMetricComputer = construct(**kwargs)
            construct_instance._set_table_and_schema_name()
            return construct_instance  # noqa: TRY300
        except Exception:
            # if an error occurs, fallback to the base construct
            logger.debug(traceback.format_exc())
            return self._constructs["base"](**kwargs)


table_metric_computer_factory = TableMetricComputerFactory()
table_metric_computer_factory.register("base", BaseTableMetricComputer)
table_metric_computer_factory.register(Dialects.Redshift, RedshiftTableMetricComputer)
table_metric_computer_factory.register(Dialects.MySQL, MySQLTableMetricComputer)
table_metric_computer_factory.register(Dialects.BigQuery, BigQueryTableMetricComputer)
table_metric_computer_factory.register(Dialects.ClickHouse, ClickHouseTableMetricComputer)
table_metric_computer_factory.register(Dialects.Oracle, OracleTableMetricComputer)
table_metric_computer_factory.register(Dialects.Snowflake, SnowflakeTableMetricComputer)
table_metric_computer_factory.register(Dialects.Postgres, PostgresTableMetricComputer)
table_metric_computer_factory.register(Dialects.MariaDB, MySQLTableMetricComputer)
table_metric_computer_factory.register(Dialects.SingleStore, MySQLTableMetricComputer)
table_metric_computer_factory.register(Dialects.StarRocks, MySQLTableMetricComputer)
table_metric_computer_factory.register(Dialects.Doris, MySQLTableMetricComputer)
table_metric_computer_factory.register(Dialects.MSSQL, MSSQLTableMetricComputer)
table_metric_computer_factory.register(Dialects.AzureSQL, MSSQLTableMetricComputer)
table_metric_computer_factory.register(Dialects.Cockroach, CockroachTableMetricComputer)
table_metric_computer_factory.register(Dialects.Db2, DB2TableMetricComputer)
table_metric_computer_factory.register(Dialects.Vertica, VerticaTableMetricComputer)
table_metric_computer_factory.register(Dialects.Hana, SAPHanaTableMetricComputer)
table_metric_computer_factory.register(Dialects.Informix, InformixTableMetricComputer)
table_metric_computer_factory.register(Dialects.Timescale, TimescaleTableMetricComputer)
table_metric_computer_factory.register(Dialects.Exasol, ExasolTableMetricComputer)
table_metric_computer_factory.register(Dialects.Teradata, TeradataTableMetricComputer)
table_metric_computer_factory.register(Dialects.Trino, TrinoTableMetricComputer)
table_metric_computer_factory.register(Dialects.Presto, TrinoTableMetricComputer)
table_metric_computer_factory.register(Dialects.Hive, HiveTableMetricComputer)
table_metric_computer_factory.register(Dialects.Impala, ImpalaTableMetricComputer)
table_metric_computer_factory.register(Dialects.Databricks, DatabricksTableMetricComputer)
