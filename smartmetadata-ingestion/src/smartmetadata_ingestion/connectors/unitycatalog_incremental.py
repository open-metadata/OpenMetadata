# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Incremental table detection for Unity Catalog.

Behavior spec, clean-room from official (pin a3012259ca)
``ingestion/src/metadata/ingestion/source/database/unitycatalog/
incremental_table_processor.py`` + ``unitycatalog/queries.py``:

- Changed tables come from ``{catalog}.information_schema.tables``
  (``last_altered`` at or after the watermark, in milliseconds).
- Deleted tables come from the ``system.access.audit``
  ``deleteTable`` events for the same catalog and window.
- Both queries degrade gracefully: a failure on either leaves that
  map empty and logs a warning so the rest of the ingestion can
  proceed (e.g. when the ``system.access`` schema is not enabled).
- The catalog name is interpolated into SQL, so it is validated
  against an allowlist first; an unexpected name skips incremental
  detection rather than risking an injected query.
"""

from __future__ import annotations

import logging
import re
import traceback
from collections.abc import Callable, Iterable
from typing import Any

logger = logging.getLogger(__name__)

VALID_CATALOG_NAME = re.compile(r"^[A-Za-z0-9_]+$")

UNITY_CATALOG_GET_CHANGED_TABLES = """
SELECT
    table_schema,
    table_name
FROM `{catalog}`.information_schema.tables
WHERE last_altered >= timestamp_millis({start_timestamp})
"""

UNITY_CATALOG_GET_DELETED_TABLES = """
SELECT DISTINCT request_params.full_name_arg AS table_full_name
FROM system.access.audit
WHERE service_name = 'unityCatalog'
    AND action_name = 'deleteTable'
    AND event_date >= date(timestamp_millis({start_timestamp}))
    AND event_time >= timestamp_millis({start_timestamp})
    AND substring_index(request_params.full_name_arg, '.', 1) = '{catalog}'
"""

SchemaToTables = dict[str, set[str]]


class UnityCatalogIncrementalTableProcessor:
    """Changed/deleted table maps for one Unity Catalog catalog."""

    def __init__(
        self,
        query_changed: Callable[[str, int], Iterable[tuple[Any, ...]]],
        query_deleted: Callable[[str, int], Iterable[tuple[Any, ...]]],
    ) -> None:
        self._query_changed = query_changed
        self._query_deleted = query_deleted
        self._changed_map: SchemaToTables = {}
        self._deleted_map: SchemaToTables = {}

    def set_table_map(self, catalog: str, start_timestamp: int) -> None:
        """Populate the changed and deleted table maps for one catalog."""
        self._changed_map = {}
        self._deleted_map = {}
        if not VALID_CATALOG_NAME.match(catalog):
            logger.warning(
                "Catalog name [%s] is not a simple identifier; skipping "
                "incremental change/delete detection for it.",
                catalog,
            )
            return
        self._changed_map = self._run(
            self._query_changed,
            catalog,
            start_timestamp,
            row_to_schema_table=lambda row: (row[0], row[1]),
            context="changed tables (information_schema)",
        )
        self._deleted_map = self._run(
            self._query_deleted,
            catalog,
            start_timestamp,
            row_to_schema_table=lambda row: self._split_full_name(row[0]),
            context="deleted tables (system.access.audit)",
        )

    def _run(
        self,
        query: Callable[[str, int], Iterable[tuple[Any, ...]]],
        catalog: str,
        start_timestamp: int,
        *,
        row_to_schema_table: Callable[
            [tuple[Any, ...]], tuple[str, str] | None
        ],
        context: str,
    ) -> SchemaToTables:
        """Run one detection query and bucket its rows by schema.

        On any failure warn and return an empty map so the ingestion
        can continue without that change/delete data.
        """
        table_map: SchemaToTables = {}
        try:
            for row in query(catalog, start_timestamp) or []:
                schema_table = row_to_schema_table(row)
                if schema_table:
                    schema, table = schema_table
                    table_map.setdefault(schema, set()).add(table)
        except Exception as exc:
            logger.warning(
                "Could not query %s for catalog [%s]; incremental detection "
                "for this source will be skipped: %s",
                context,
                catalog,
                exc,
            )
            logger.debug(traceback.format_exc())
        return table_map

    @staticmethod
    def _split_full_name(full_name: str | None) -> tuple[str, str] | None:
        """Split a ``catalog.schema.table`` name into (schema, table)."""
        if full_name and full_name.count(".") == 2:
            _, schema, table = full_name.split(".")
            return (schema, table)
        return None

    def get_changed(self, schema_name: str) -> set[str]:
        """Tables changed since the watermark for one schema."""
        return set(self._changed_map.get(schema_name, set()))

    def get_deleted(self, schema_name: str) -> set[str]:
        """Tables deleted since the watermark for one schema."""
        return set(self._deleted_map.get(schema_name, set()))
