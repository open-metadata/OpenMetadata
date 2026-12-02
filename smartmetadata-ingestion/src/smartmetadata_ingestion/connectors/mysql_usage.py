# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""MySQL usage source: query history → raw TableQuery records."""

from __future__ import annotations

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors import mysql_common as mysql
from smartmetadata_ingestion.connectors.mysql_query_log import (
    mysql_connect_builder,
    mysql_engines,
    mysql_query_log_spec_for_connection,
)
from smartmetadata_ingestion.connectors.registry import register_source
from smartmetadata_ingestion.usage.query_log import (
    ConnectFactory,
    QueryLogSource,
    format_query_text,
)


@register_source("mysql-usage")
class MysqlUsageSource(QueryLogSource):
    def __init__(
        self,
        config: SourceConfig,
        *,
        connect: ConnectFactory | None = None,
    ) -> None:
        super().__init__(
            config,
            mysql_query_log_spec_for_connection(config.connection),
            mysql_connect_builder,
            mysql_engines,
            connect=connect,
        )

    def format_query(self, query: object) -> str:
        # Official MysqlUsageSource.format_query
        # (ingestion/src/metadata/ingestion/source/database/mysql/usage.py):
        #     return query.decode(errors="ignore").replace("\\n", "\n")
        # Official base UsageSource.format_query handles str the same way
        # as format_query_text. CSV rows and some drivers arrive as str.
        # memoryview is rejected like the shared QueryLogSource default
        # (PDR-4): Pydantic v2 rejects it for TableQuery.query, and
        # str() would turn it into "<memory at 0x...>"; the per-row
        # handler skips the row.
        if isinstance(query, memoryview):
            raise TypeError(
                "memoryview query text is not supported: official "
                "TableQuery.query is str and Pydantic v2 rejects "
                "memoryview (string_type); the caller skips this row"
            )
        if isinstance(query, (bytes, bytearray)):
            return query.decode(errors="ignore").replace("\\n", "\n")
        return format_query_text(str(query))

    def prepare(self) -> None:
        mysql.run_connection_test(self._config.connection or {})
