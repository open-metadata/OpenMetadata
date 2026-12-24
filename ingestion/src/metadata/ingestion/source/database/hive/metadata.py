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
Hive source methods.
"""

import traceback
from collections.abc import Iterable
from typing import cast

from pydantic import BaseModel
from pyhive.sqlalchemy_hive import HiveDialect
from sqlalchemy import text
from sqlalchemy.engine import Engine
from sqlalchemy.engine.interfaces import ReflectedColumn
from sqlalchemy.engine.reflection import Inspector

from metadata.generated.schema.entity.data.table import (
    PartitionColumnDetails,
    PartitionIntervalTypes,
    TablePartition,
    TableType,
)
from metadata.generated.schema.entity.services.connections.database.hiveConnection import (
    HiveConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.connections.test_connections import raise_test_connection_exception
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.common_db_source import (
    CommonDbSourceService,
    TableNameAndType,
)
from metadata.ingestion.source.database.hive.connection import (
    HiveConnection as HiveConnectionHandler,
)
from metadata.ingestion.source.database.hive.connection import get_validated_metastore_connection
from metadata.ingestion.source.database.hive.metastore_dialects.mixin import (
    HiveMetaStoreDialectMixin,
)
from metadata.ingestion.source.database.hive.utils import (
    get_columns,
    get_table_comment,
    get_table_names,
    get_table_names_older_versions,
    get_view_definition,
    get_view_names,
    get_view_names_older_versions,
)
from metadata.utils.logger import ingestion_logger
from metadata.utils.lru_cache import LRUCache

logger = ingestion_logger()

HiveDialect.get_columns = get_columns
HiveDialect.get_table_comment = get_table_comment


HIVE_VERSION_WITH_VIEW_SUPPORT = "2.2.0"
# Compared lower-cased: Trino writes 'DELTA', Spark writes 'delta'.
DELTA_LAKE_PROVIDER = "delta"
_RAW_COLUMNS_CACHE_MAX = 512


class HiveSource(CommonDbSourceService):
    """
    Implements the necessary methods to extract
    Database metadata from Hive Source
    """

    service_connection: HiveConnection

    def _select_engine(self, connection: BaseConnection | None, service_connection: BaseModel) -> Engine:
        # Metadata extraction reads the catalog in bulk from the metastore
        # when configured; profiler/data quality keep the HiveServer2 client.
        metastore = connection.metastore_client if isinstance(connection, HiveConnectionHandler) else None
        return metastore if metastore is not None else super()._select_engine(connection, service_connection)

    def test_connection(self) -> None:
        # Metadata ingestion must not depend on HiveServer2 when a metastore
        # is configured: only the engine extraction reads from is validated.
        result = (
            self._connection.test_metastore_connection(self.metadata)
            if isinstance(self._connection, HiveConnectionHandler)
            else None
        )
        if result is not None:
            raise_test_connection_exception(result)
        else:
            super().test_connection()

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config = WorkflowSource.model_validate(config_dict)
        connection: HiveConnection = config.serviceConnection.root.config
        if not isinstance(connection, HiveConnection):
            raise InvalidSourceException(f"Expected HiveConnection, but got {connection}")
        return cls(config, metadata)

    def query_table_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        """Type Delta tables from the metastore's own `spark.sql.sources.provider` parameter.

        Only the metastore-database mode can answer this in one query per schema; over HiveServer2
        the same parameter costs a `SHOW TBLPROPERTIES` per table, so that mode keeps the default.
        """
        tables = super().query_table_names_and_types(schema_name)

        if not get_validated_metastore_connection(self.service_connection.metastoreConnection):
            return tables

        dialect = self.connection.dialect
        if not isinstance(dialect, HiveMetaStoreDialectMixin):
            return tables

        try:
            providers = dialect.get_table_providers(self.connection, schema_name)
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning("Skipping Delta detection for schema %s: %s", schema_name, exc)
            return tables

        return [
            TableNameAndType(name=table.name, type_=TableType.DeltaLake)
            if (providers.get(table.name) or "").lower() == DELTA_LAKE_PROVIDER
            else table
            for table in tables
        ]

    def _columns_cache(self) -> "LRUCache[list[ReflectedColumn]]":
        # Bounded + thread-safe (table processing is multi-threaded). Lazily
        # created so callers work even without prepare() (e.g. unit tests).
        if getattr(self, "_raw_hive_columns", None) is None:
            self._raw_hive_columns: LRUCache[list[ReflectedColumn]] = LRUCache(_RAW_COLUMNS_CACHE_MAX)
        return self._raw_hive_columns

    def _get_columns_internal(
        self,
        schema_name: str,
        table_name: str,
        db_name: str,
        inspector: Inspector,
        table_type: TableType | None = None,
    ) -> list[ReflectedColumn]:
        """
        Cache raw dialect column dicts (including ``is_partition``) so
        ``get_table_partition_details`` can reuse them without a second DESCRIBE.
        """
        cache = self._columns_cache()
        key = f"{schema_name}.{table_name}"
        try:
            # Read in one locked operation: a check-then-get would let a concurrent
            # eviction drop the key in between and raise on the read.
            return cache.get(key)
        except KeyError:
            pass
        columns = cast(
            "list[ReflectedColumn]",
            inspector.get_columns(table_name, schema_name, table_type=table_type, db_name=db_name),
        )
        cache.put(key, columns)
        return columns

    def _parse_version(self, version: str) -> tuple:
        if "-" in version:
            version = version.replace("-", ".")
        return tuple(map(int, (version.split(".")[:3])))

    def prepare(self):
        """
        Based on the version of hive update the get_table_names method
        Fetching views in hive server with query "SHOW VIEWS" was possible
        only after hive 2.2.0 version
        """
        # _select_engine picked the metastore engine when one is configured.
        # Dialect patching only applies to the HiveServer2 engine.
        if not get_validated_metastore_connection(self.service_connection.metastoreConnection):
            with self.engine.connect() as conn:
                result = conn.execute(text("SELECT VERSION()")).fetchone()._asdict()

            version = result.get("_c0", "").split()
            if version and self._parse_version(version[0]) >= self._parse_version(HIVE_VERSION_WITH_VIEW_SUPPORT):
                HiveDialect.get_table_names = get_table_names
                HiveDialect.get_view_names = get_view_names
                HiveDialect.get_view_definition = get_view_definition
            else:
                HiveDialect.get_table_names = get_table_names_older_versions
                HiveDialect.get_view_names = get_view_names_older_versions
        self._connection_map = {}  # Lazy init as well
        self._inspector_map = {}
        self._columns_cache()

    def get_schema_definition(  # pylint: disable=unused-argument
        self, table_type: str, table_name: str, schema_name: str, inspector: Inspector
    ) -> str | None:
        """
        Get the DDL statement or View Definition for a table
        """
        schema_definition = None
        try:
            if self.source_config.includeDDL or table_type in (
                TableType.View,
                TableType.MaterializedView,
            ):
                schema_definition = inspector.get_view_definition(table_name, schema_name)
            schema_definition = str(schema_definition).strip() if schema_definition is not None else None
            return schema_definition  # noqa: RET504, TRY300

        except NotImplementedError:
            logger.warning("Schema definition not implemented")

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed to fetch schema definition for {table_name}: {exc}")
        return None

    def get_table_partition_details(
        self, table_name: str, schema_name: str, inspector: Inspector
    ) -> tuple[bool, TablePartition | None]:
        """
        Return Hive partition keys from DESCRIBE's Partition Information section.

        Prefer raw column dicts cached by ``_get_columns_internal`` (already flagged
        with ``is_partition``) so yield_table does not DESCRIBE twice per table.
        """
        try:
            cache = self._columns_cache()
            key = f"{schema_name}.{table_name}"
            try:
                # Single locked read: a check-then-get would let a concurrent
                # eviction drop the key between the check and the read.
                columns = cache.get(key)
            except KeyError:
                columns = cast(
                    "list[ReflectedColumn]",
                    inspector.get_columns(table_name=table_name, schema=schema_name),
                )
                cache.put(key, columns)

            partition_columns = [col for col in columns if isinstance(col, dict) and col.get("is_partition")]
            if not partition_columns:
                return False, None
            partition_details = TablePartition(
                columns=[
                    PartitionColumnDetails(
                        columnName=col["name"],
                        intervalType=PartitionIntervalTypes.COLUMN_VALUE,
                        interval=None,
                    )
                    for col in partition_columns
                ]
            )
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning("Failed to fetch partition details for %s.%s: %s", schema_name, table_name, exc)
            return False, None
        else:
            return True, partition_details
