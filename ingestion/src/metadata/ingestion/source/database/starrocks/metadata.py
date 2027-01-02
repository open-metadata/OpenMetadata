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
"""StarRocks source module"""

import re
import traceback
from collections.abc import Iterable
from contextlib import nullcontext
from typing import cast

from sqlalchemy import sql
from sqlalchemy.engine import Engine
from sqlalchemy.engine.reflection import Inspector
from sqlalchemy.sql import sqltypes

from metadata.generated.schema.entity.data.table import (
    Column,
    ConstraintType,
    PartitionColumnDetails,
    PartitionIntervalTypes,
    TableConstraint,
    TablePartition,
    TableType,
)
from metadata.generated.schema.entity.services.connections.database.starrocksConnection import (
    StarRocksConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.column_helpers import (
    column_from_parsed,
    parse_complex_column_type,
)
from metadata.ingestion.source.database.common_db_source import (
    CommonDbSourceService,
    TableNameAndType,
)
from metadata.ingestion.source.database.starrocks.queries import (
    STARROCKS_GET_SCHEMA_COLUMN_INFO,
    STARROCKS_GET_TABLE_NAMES,
    STARROCKS_PARTITION_DETAILS,
    STARROCKS_SHOW_FULL_COLUMNS,
    STARROCKS_TABLE_COMMENTS,
)
from metadata.ingestion.source.database.starrocks.utils import external_catalog
from metadata.utils.logger import ingestion_logger

RELKIND_MAP = {
    "TABLE": TableType.Regular,
    "MVIEW": TableType.MaterializedView,
    "VIEW": TableType.View,
    "MYSQL": TableType.External,
    "ELASTICSEARCH": TableType.External,
    "HIVE": TableType.External,
    "JDBC": TableType.External,
    "ICEBERG": TableType.Iceberg,
    "DELTALAKE": TableType.DeltaLake,
    "HUDI": TableType.External,
}

# StarRocks system schemas to exclude by default
STARROCKS_SYSTEM_SCHEMAS = {"information_schema", "_statistics_", "sys"}

logger = ingestion_logger()


def extract_number(data):
    result = re.findall(r"\((.*?)\)", data)
    if result:
        return [i.strip() for i in result[0].split(",")]
    return []


def extract_child(data):
    result = re.findall(r"(?<=<).+(?=>)", data)
    return result[0] if result else ""


def _parse_type(_type):
    """Return the uppercase type name to ensure it matches the type_mapping keys"""
    parse_type = _type.split("(")[0].split("<")[0]
    if parse_type[-2:].lower() in ["v2", "v3"]:
        return parse_type[:-2].upper()
    return parse_type.upper()


# Handle ARRAY missing parameters and NullType invocation issues
def _get_sqlalchemy_type(type_str):
    """Return the corresponding sqlalchemy.sql.sqltypes instance based on the type string"""
    base_type = _parse_type(type_str)
    params = extract_number(type_str)

    # Map StarRocks types to sqlalchemy.sql.sqltypes attributes (using classes instead of instances)
    type_mapping = {
        "VARCHAR": sqltypes.VARCHAR,
        "CHAR": sqltypes.CHAR,
        "TINYINT": sqltypes.SMALLINT,
        "SMALLINT": sqltypes.SMALLINT,
        "INT": sqltypes.INT,
        "INTEGER": sqltypes.INTEGER,
        "BIGINT": sqltypes.BIGINT,
        "LARGEINT": sqltypes.BIGINT,
        "FLOAT": sqltypes.FLOAT,
        "DOUBLE": sqltypes.FLOAT,
        "DECIMAL": sqltypes.DECIMAL,
        "DATE": sqltypes.DATE,
        "DATETIME": sqltypes.DATETIME,
        "TIMESTAMP": sqltypes.TIMESTAMP,
        "BOOLEAN": sqltypes.BOOLEAN,
        "ARRAY": sqltypes.ARRAY,
        "MAP": sqltypes.TEXT,
        "STRUCT": sqltypes.TEXT,
        "JSON": sqltypes.JSON,
        "STRING": sqltypes.TEXT,
        "BINARY": sqltypes.BINARY,
        "VARBINARY": sqltypes.VARBINARY,
        "TEXT": sqltypes.TEXT,
        # StarRocks specialised analytics types — no SQL equivalent; store as TEXT
        "BITMAP": sqltypes.TEXT,
        "HLL": sqltypes.TEXT,
        "PERCENTILE": sqltypes.TEXT,
        "UNKNOWN": sqltypes.NullType,
    }

    # Get the corresponding sqltypes class (use NullType as default)
    sql_type_cls = type_mapping.get(base_type, sqltypes.NullType)

    # Handle types with parameters
    try:
        # For ARRAY type, force passing item_type (use String as default if no element type)
        if base_type == "ARRAY":
            child_type = extract_child(type_str) or "string"
            child_sql_type = _get_sqlalchemy_type(child_type)
            return sql_type_cls(item_type=child_sql_type)

        # Length-based types (VARCHAR/CHAR, etc.)
        elif base_type in ["VARCHAR", "CHAR", "VARBINARY", "BINARY"] and params:  # noqa: RET505
            return sql_type_cls(length=int(params[0]))

        # DECIMAL type (precision + scale)
        elif base_type == "DECIMAL" and len(params) >= 2:
            return sql_type_cls(precision=int(params[0]), scale=int(params[1]))

    except (ValueError, TypeError) as exc:
        logger.warning(f"Failed to parse type parameters ({type_str}): {str(exc)}, using default type")  # noqa: RUF010

    # Return type instance (NullType has no parameters, call directly)
    return sql_type_cls()


def _get_column(ordinal, field, _type, null, default, comment):
    _type = _type.lower()
    system_data_type = _parse_type(_type)

    # Use the fixed type generation function
    data_type = _get_sqlalchemy_type(_type)

    # Supplement type attributes (compatible with original logic, ensure parameters are integers)
    if system_data_type in ["VARCHAR", "CHAR"]:
        num_list = extract_number(_type)
        data_type.length = int(num_list[0]) if num_list and num_list[0].isdigit() else 1
    if system_data_type == "DECIMAL":
        num_list = extract_number(_type)
        if len(num_list) == 2:
            data_type.precision = int(num_list[0]) if num_list[0].isdigit() else None
            data_type.scale = int(num_list[1]) if num_list[1].isdigit() else None

    arr_data_type = None
    children = None
    if system_data_type == "ARRAY":
        element_type = extract_child(_type) or "string"
        arr_data_type = _parse_type(element_type)
        if arr_data_type == "STRUCT":
            element_parsed = parse_complex_column_type(element_type)
            children = element_parsed.get("children") if element_parsed else None
    elif system_data_type == "STRUCT":
        struct_parsed = parse_complex_column_type(_type)
        children = struct_parsed.get("children") if struct_parsed else None

    return {
        "name": field,
        "default": default,
        "nullable": True if null == "YES" else None,
        "type": _type,
        "data_type": data_type,  # sqlalchemy.sql.sqltypes instance
        "display_type": _type.lower(),
        "system_data_type": system_data_type,
        "comment": comment,
        "ordinalPosition": ordinal,
        "arr_data_type": arr_data_type,
        "children": children,
    }


class StarRocksSource(CommonDbSourceService):
    """
    Implements the necessary methods to extract
    Database metadata from StarRocks Source
    """

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        """Create a StarRocksSource instance (factory method)"""
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        if not config.serviceConnection:
            raise InvalidSourceException("Missing service connection configuration")

        service_connection = cast(StarRocksConnection, config.serviceConnection.root.config)  # noqa: TC006
        if not isinstance(service_connection, StarRocksConnection):
            raise InvalidSourceException(
                f"Expected connection type to be StarRocksConnection, actual type: {type(service_connection)}"
            )

        return cls(config, metadata)

    def get_database_names(self) -> Iterable[str]:
        catalog = external_catalog(self.service_connection.catalog)
        if catalog and not self.service_connection.databaseName:
            yield catalog
        else:
            yield from super().get_database_names()

    def get_raw_database_schema_names(self) -> Iterable[str]:
        """
        Get schema names from StarRocks, excluding system schemas.
        """
        if self.service_connection.__dict__.get("databaseSchema"):
            yield self.service_connection.databaseSchema
        else:
            for schema_name in self.inspector.get_schema_names():
                if schema_name.lower() not in STARROCKS_SYSTEM_SCHEMAS:
                    yield schema_name

    def query_table_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        tables = []
        result = self.connection.execute(sql.text(STARROCKS_GET_TABLE_NAMES), {"schema": schema_name}) or []

        for name, engine in result:
            table_type = RELKIND_MAP.get(engine, TableType.Regular)
            if engine != "VIEW":
                tables.append(TableNameAndType(name=name, type_=table_type))

        return tables

    def query_view_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        tables = []
        # Execute query to get results
        result = self.connection.execute(sql.text(STARROCKS_GET_TABLE_NAMES), {"schema": schema_name}) or []

        for name, engine in result:  # name and engine are valid within the loop
            # Calculate table_type
            table_type = RELKIND_MAP.get(engine, TableType.External)
            # Add to result list if it's a VIEW
            if engine == "VIEW":
                tables.append(TableNameAndType(name=name, type_=table_type))

        return tables

    @staticmethod
    def get_table_description(schema_name: str, table_name: str, inspector: Inspector) -> str | None:
        """Read the table comment from INFORMATION_SCHEMA.TABLES.

        The connector connects with the MySQL dialect (mysql+pymysql), whose
        SHOW CREATE TABLE parser misses StarRocks' table COMMENT, which StarRocks
        writes on its own line. INFORMATION_SCHEMA returns the comment as stored.
        """
        try:
            bind = inspector.bind
            with bind.connect() if isinstance(bind, Engine) else nullcontext(bind) as connection:
                row = connection.execute(
                    sql.text(STARROCKS_TABLE_COMMENTS),
                    {"schema": schema_name, "table_name": table_name},
                ).first()
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Table description error for table [{schema_name}.{table_name}]: {exc}")
            return None
        return row[0] if row and row[0] else None

    def _quote(self, identifier: str) -> str:
        return self.engine.dialect.identifier_preparer.quote_identifier(identifier)

    def _get_columns(self, table_name: str, schema: str):
        """Get column information of the specified table"""
        table_columns = []
        if not self.engine:
            logger.error("SQLAlchemy engine not initialized, cannot query column information")
            return table_columns

        with self.engine.connect() as conn:
            try:
                # Use format with positional parameters (matching {0} in the template)
                query_str = STARROCKS_SHOW_FULL_COLUMNS.format(self._quote(schema), self._quote(table_name))
                query = sql.text(query_str)
                result = conn.execute(query)

                # Parse by column name (avoid compatibility issues with fixed-position unpacking)
                col_names = result.keys()
                row_dicts = [dict(zip(col_names, row)) for row in result]  # noqa: B905

                for ordinal, row in enumerate(row_dicts):
                    field_name = row.get("Field")
                    field_type = row.get("Type", "")
                    is_null = row.get("Null", "NO")
                    default_val = row.get("Default")
                    comment = row.get("Comment", "")

                    if not field_name:
                        logger.warning(f"Skipping empty column name (table: {schema}.{table_name})")
                        continue

                    # Generate column information dictionary
                    table_columns.append(
                        _get_column(
                            ordinal=ordinal,
                            field=field_name,
                            _type=field_type,
                            null=is_null,
                            default=default_val,
                            comment=comment,
                        )
                    )

            except Exception as exc:
                logger.error(
                    f"Failed to get column information (table: {schema}.{table_name}): {str(exc)}",  # noqa: RUF010
                    exc_info=True,
                )

        return table_columns

    def _get_primary_key_columns(self, schema_name: str, table_name: str) -> list[str]:
        """Return the primary key columns of the table from ``information_schema.columns``.

        StarRocks' ``SHOW FULL COLUMNS`` reports ``Key`` as ``"YES"``/``"NO"`` for key
        participation, never ``"PRI"``, so primary key columns cannot be detected from it.
        The ``information_schema.columns`` view follows MySQL semantics: ``COLUMN_KEY`` is
        ``"PRI"`` for primary key columns.
        """
        if not self.engine:
            logger.debug("SQLAlchemy engine not initialized, cannot query primary key columns")
            return []

        try:
            with self.engine.connect() as conn:
                result = conn.execute(
                    sql.text(STARROCKS_GET_SCHEMA_COLUMN_INFO),
                    {"schema": schema_name, "table_name": table_name},
                )
                return [row.COLUMN_NAME for row in result if row.COLUMN_KEY == "PRI"]
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning("Could not read primary key columns for table [%s.%s]: %s", schema_name, table_name, exc)
            return []

    def get_columns_and_constraints(
        self,
        schema_name: str,
        table_name: str,
        db_name: str,
        inspector: Inspector,
        table_type: str = None,  # noqa: RUF013
    ) -> tuple[list[Column] | None, list[TableConstraint] | None, list[dict] | None]:
        """Get column information and constraints (compatible with OpenMetadata schema)"""
        table_columns = []
        table_constraints = []

        # Get column information and primary keys
        columns = self._get_columns(table_name, schema_name)
        primary_columns = self._get_primary_key_columns(schema_name, table_name)

        if len(primary_columns) > 1:
            table_constraints.append(
                TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=primary_columns)
            )
        # A single key column is marked PRIMARY_KEY; the columns of a composite key keep NULL / NOT NULL
        column_primary_key = primary_columns if len(primary_columns) == 1 else []

        for column in columns:
            try:
                # Handle nested columns (e.g., STRUCT type)
                child_columns = None
                if column.get("children"):
                    child_columns = [
                        column_from_parsed(ordinal, child) for ordinal, child in enumerate(column["children"])
                    ]

                # Get column constraints (primary key/non-null, etc.)
                col_constraint = self._get_column_constraints(column, column_primary_key, [])
                # Check column length
                col_data_length = self._check_col_length(column["system_data_type"], column["data_type"])
                if col_data_length is None:
                    col_data_length = 1  # Default length (avoid null values)

                # Handle warning for unknown types
                if not column["system_data_type"]:
                    logger.warning(
                        f"Table {schema_name}.{table_name} has a column with unknown type: {column['name']} (original type: {column['type']})"
                    )

                # Build OpenMetadata Column instance
                om_column = Column(
                    name=column["name"] or "unknown_column",
                    description=column.get("comment"),
                    dataType=column["system_data_type"],
                    dataTypeDisplay=column.get("type"),
                    dataLength=col_data_length,
                    constraint=col_constraint,
                    children=child_columns,
                    arrayDataType=column["arr_data_type"],
                    ordinalPosition=column.get("ordinalPosition"),
                )
                # Supplement precision and scale for DECIMAL type
                if column["system_data_type"] == "DECIMAL":
                    om_column.precision = (
                        int(column["data_type"].precision)
                        if (column["data_type"].precision and str(column["data_type"].precision).isdigit())
                        else None
                    )
                    om_column.scale = (
                        int(column["data_type"].scale)
                        if (column["data_type"].scale and str(column["data_type"].scale).isdigit())
                        else None
                    )

                # Add column tags (e.g., sensitive data tags)
                om_column.tags = self.get_column_tag_labels(table_name=table_name, column=column)
                table_columns.append(om_column)

            except Exception as exc:
                logger.debug(f"Detailed stack trace for failed column processing: {traceback.format_exc()}")
                logger.warning(
                    f"Failed to process column [{column.get('name')}] in table {schema_name}.{table_name}: {str(exc)}"  # noqa: RUF010
                )
                continue

        return table_columns, table_constraints, []

    def get_table_partition_details(
        self,
        table_name: str,
        schema_name: str,
        inspector: Inspector,
    ) -> tuple[bool, TablePartition | None]:
        """Get partition information of the table"""
        if not self.engine:
            logger.debug("SQLAlchemy engine not initialized, cannot query partition information")
            return False, None

        with self.engine.connect() as conn:
            try:
                query_str = STARROCKS_PARTITION_DETAILS.format(self._quote(schema_name), self._quote(table_name))
                query = sql.text(query_str)
                result_row = conn.execute(query).first()

                if not result_row:
                    return False, None

                partition_key = getattr(result_row, "PartitionKey", None)
                if not partition_key or not partition_key.strip():
                    return False, None

                partition_keys = [key.strip() for key in partition_key.split(",")]
                partition_details = TablePartition(
                    columns=[
                        PartitionColumnDetails(
                            columnName=key,
                            intervalType=PartitionIntervalTypes.TIME_UNIT,
                        )
                        for key in partition_keys
                    ]
                )
                logger.debug(f"Partition keys of table {schema_name}.{table_name}: {partition_keys}")
                return True, partition_details  # noqa: TRY300

            except Exception as exc:
                logger.debug(f"Could not get partition information for {schema_name}.{table_name}: {exc}")

        return False, None

    def _check_col_length(self, system_data_type: str, data_type: sqltypes.TypeEngine) -> int | None:
        """Check column length (compatible with sqlalchemy.sql.sqltypes types)"""
        if not isinstance(data_type, sqltypes.TypeEngine):
            logger.warning(f"Not a SQLAlchemy TypeEngine instance, cannot get length: {type(data_type)}")
            return None

        # Return length only for types with length attribute
        if isinstance(
            data_type,
            (sqltypes.VARCHAR, sqltypes.CHAR, sqltypes.VARBINARY, sqltypes.BINARY),
        ):
            return data_type.length if data_type.length is not None else None
        return None

    def close(self):
        """Close the SQLAlchemy engine (release resources)"""
        if self.engine:
            self.engine.dispose()
            logger.debug("StarRocks SQLAlchemy engine closed successfully")
        super().close()
