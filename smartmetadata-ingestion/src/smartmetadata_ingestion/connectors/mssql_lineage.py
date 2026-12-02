# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""MSSQL lineage source: catalog-read view channel and the shared
query-log base."""

from __future__ import annotations

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors import mssql_common as mssql
from smartmetadata_ingestion.connectors.mssql_query_log import (
    MSSQL_QUERY_LOG_SPEC,
    mssql_connect_builder,
    mssql_engines,
)
from smartmetadata_ingestion.connectors.registry import register_source
from smartmetadata_ingestion.lineage.dialect import dialect_for_connection_type
from smartmetadata_ingestion.lineage.query_filters import lineage_spec_for
from smartmetadata_ingestion.lineage.source import LineageSource
from smartmetadata_ingestion.usage.query_log import ConnectFactory, QueryLogSource


@register_source("mssql-lineage")
class MssqlLineageSource(LineageSource):
    def __init__(
        self,
        config: SourceConfig,
        *,
        query_log_connect: ConnectFactory | None = None,
    ) -> None:
        self._query_log_connect = query_log_connect
        super().__init__(
            config,
            engine_key="mssql",
            dialect=dialect_for_connection_type("mssql"),
            query_log_source_factory=self._build_query_log_source,
        )

    def prepare(self) -> None:
        mssql.run_connection_test(self._config.connection or {})

    def _build_query_log_source(self) -> QueryLogSource:
        return QueryLogSource(
            self._config,
            lineage_spec_for(MSSQL_QUERY_LOG_SPEC),
            mssql_connect_builder,
            mssql_engines,
            connect=self._query_log_connect,
            # L1: Lineage reads the whole window in one statement
            # with one resultLimit (official LineageSource); the
            # per-day batching is Usage-only.
            single_window=True,
        )
