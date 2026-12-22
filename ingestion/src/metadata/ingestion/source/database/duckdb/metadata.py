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
DuckDB metadata source.

A DuckDB file is one OpenMetadata database, named after the file's catalog unless
``databaseName`` is set; its schemas and tables map one to one. Each catalog in
``attachedCatalogs`` is one more database, named after its alias. See
ADR:2026-11-23-duckdb-ingests-one-file-as-one-database-and-reads-query-history-only-from-its-query-log-table
and ADR:2026-12-22-duckdb-ingests-each-attached-catalog-as-a-database-named-after-its-alias.
"""

from collections.abc import Iterable
from typing import Any

from sqlalchemy.engine.reflection import Inspector

from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.table import Column, TableConstraint, TableType
from metadata.generated.schema.entity.services.connections.database.duckDBConnection import (
    DuckDBConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.common_db_source import CommonDbSourceService
from metadata.ingestion.source.database.duckdb.connection import (
    get_column_rows,
    get_database_name,
    get_database_names,
)
from metadata.ingestion.source.database.duckdb.types import (
    FieldNames,
    parse_duckdb_type,
    struct_field_names,
)
from metadata.utils import fqn
from metadata.utils.filters import filter_by_database


class DuckDBSource(CommonDbSourceService):
    @classmethod
    def create(
        cls,
        config_dict: dict,
        metadata: OpenMetadata,
        pipeline_name: str | None = None,
    ):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        service_connection = config.serviceConnection
        connection = service_connection.root.config if service_connection else None
        if not isinstance(connection, DuckDBConnection):
            raise InvalidSourceException(f"Expected DuckDBConnection, but got {connection}")
        return cls(config, metadata)

    def get_database_names(self) -> Iterable[str]:
        if not self.service_connection.attachedCatalogs:
            yield get_database_name(self.engine, self.service_connection)
            return
        for database_name in get_database_names(self.engine, self.service_connection):
            database_fqn = fqn.build(
                self.metadata,
                entity_type=Database,
                service_name=self.context.get().database_service,  # pyright: ignore[reportAttributeAccessIssue]
                database_name=database_name,
            )
            filtered_name = database_fqn if database_fqn and self.source_config.useFqnForFiltering else database_name
            if filter_by_database(self.source_config.databaseFilterPattern, filtered_name):
                self.status.filter(database_fqn or database_name, "Database Filtered Out")
                continue
            self.set_inspector(database_name=database_name)
            yield database_name

    def get_columns_and_constraints(  # pyright: ignore[reportIncompatibleMethodOverride]
        self,
        schema_name: str,
        table_name: str,
        db_name: str,
        inspector: Inspector,
        table_type: TableType | None = None,
    ) -> tuple[list[Column] | None, list[TableConstraint] | None, list[dict] | None]:
        columns, table_constraints, foreign_columns = super().get_columns_and_constraints(
            schema_name,
            table_name,
            db_name,
            inspector,
            table_type,  # pyright: ignore[reportArgumentType]
        )
        # A foreign key whose table is not on the server yet is resolved after the last database,
        # when the context names that one. DuckDB keeps a foreign key inside one database.
        for foreign_column in foreign_columns or []:
            foreign_column["referred_database"] = db_name
        return columns, table_constraints, foreign_columns

    def _get_columns_internal(  # pyright: ignore[reportIncompatibleMethodOverride]
        self,
        schema_name: str,
        table_name: str,
        db_name: str,
        inspector: Inspector,
        table_type: TableType | None = None,
    ) -> list[dict[str, Any]]:
        """Columns with DuckDB types translated for ``ColumnTypeParser``.

        The raw DuckDB type is kept as ``system_data_type`` so the catalog shows the
        type as DuckDB spells it; nested types carry the Hive-style form instead,
        which the shared parser expands into child columns.
        """
        columns = []
        for row in get_column_rows(self.connection, schema_name, table_name):
            column_type = parse_duckdb_type(row.data_type)
            columns.append(
                {
                    "name": row.column_name,
                    "type": column_type.om_type,
                    "nullable": row.is_nullable,
                    "default": row.column_default,
                    "comment": row.comment,
                    "ordinal_position": row.ordinal_position,
                    "system_data_type": column_type.complex_type or row.data_type,
                    "is_complex": column_type.complex_type is not None,
                    "field_names": struct_field_names(row.data_type) if column_type.complex_type else None,
                }
            )
        return columns

    def _process_complex_col_type(self, parsed_string: dict, column: dict) -> Column:
        _restore_field_names(parsed_string.get("children"), column.get("field_names"))
        return super()._process_complex_col_type(parsed_string=parsed_string, column=column)


def _restore_field_names(children: list[dict] | None, names: FieldNames | None) -> None:
    """Put back the field names ``ColumnTypeParser`` lowercased and stripped of spaces."""
    if not children or not names or len(children) != len(names):
        return
    for child, (name, nested_names) in zip(children, names, strict=True):
        child["name"] = name
        _restore_field_names(child.get("children"), nested_names)
