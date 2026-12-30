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
Helper module to handle data sampling for the profiler
"""

import re
from contextlib import closing
from typing import Any, cast

from sqlalchemy import Column, event, text
from sqlalchemy.engine import Engine
from sqlalchemy.schema import Table
from sqlalchemy.sql.selectable import TableSample

from metadata.ingestion.source.database.databricks.connection import (
    get_connection as databricks_get_connection,
)
from metadata.profiler.orm.types.custom_array import CustomArray
from metadata.sampler.sqlalchemy.sampler import SQASampler

UC_DEPENDENCY_DOES_NOT_EXIST = "UC_DEPENDENCY_DOES_NOT_EXIST"


class DatabricksSamplerInterface(SQASampler):
    @classmethod
    def is_skippable_sampling_error(cls, exc: Exception) -> bool:
        return UC_DEPENDENCY_DOES_NOT_EXIST in str(exc).upper()

    @classmethod
    def build_connection(cls, service_connection_config: Any) -> Engine:
        engine = databricks_get_connection(service_connection_config)
        catalog = service_connection_config.catalog
        if catalog:
            quoted_catalog = engine.dialect.identifier_preparer.quote(catalog)

            # Once per DBAPI connection rather than per session: pooled connections keep
            # their catalog, so a per-session USE CATALOG cost a round trip on every table.
            @event.listens_for(engine, "connect")
            def use_catalog(dbapi_connection, _connection_record):
                with closing(dbapi_connection.cursor()) as cursor:
                    cursor.execute(f"USE CATALOG {quoted_catalog}")

        return engine

    def _base_sample_query(
        self,
        selectable: Table | TableSample,
        column: Column | None,
        label: Any = None,
    ):
        """Keep nested field access valid across sampling CTEs."""
        # A quoted parent identifier can itself contain escaped backticks and dots.
        if column is not None and (parent_match := re.match(r"`((?:[^`]|``)*)`\.`", str(column.name))):
            parent_name = parent_match.group(1).replace("``", "`")
            column = cast("Column", selectable.c[parent_name.lower()])

        return super()._base_sample_query(selectable, column, label=label)

    def _handle_array_column(self, column: Column) -> bool:
        """Check if a column is an array type"""
        return isinstance(column.type, CustomArray)

    def _get_slice_expression(self, column: Column):
        """Generate SQL expression to slice array elements at query level

        Args:
            column_name: Name of the column
            max_elements: Maximum number of elements to extract

        Returns:
            SQL expression string for array slicing
        """
        max_elements = self._get_max_array_elements()
        return text(
            f"""
        CASE 
            WHEN `{column.name}` IS NULL THEN NULL
            ELSE slice(`{column.name}`, 1, {max_elements})
        END AS `{column._label}`
        """  # noqa: W291
        )
