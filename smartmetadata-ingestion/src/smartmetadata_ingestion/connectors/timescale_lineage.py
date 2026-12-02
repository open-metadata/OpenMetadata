# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Timescale lineage source: catalog-read view channel and the shared
query-log base."""

from __future__ import annotations

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors import timescale_common as timescale
from smartmetadata_ingestion.connectors.registry import register_source
from smartmetadata_ingestion.connectors.timescale_query_log import (
    TIMESCALE_QUERY_LOG_SPEC,
    timescale_connect_builder,
    timescale_engines,
)
from smartmetadata_ingestion.lineage.dialect import dialect_for_connection_type
from smartmetadata_ingestion.lineage.query_filters import lineage_spec_for
from smartmetadata_ingestion.lineage.source import LineageSource
from smartmetadata_ingestion.usage.query_log import ConnectFactory, QueryLogSource


@register_source("timescale-lineage")
class TimescaleLineageSource(LineageSource):
    def __init__(
        self,
        config: SourceConfig,
        *,
        query_log_connect: ConnectFactory | None = None,
    ) -> None:
        self._query_log_connect = query_log_connect
        super().__init__(
            config,
            engine_key="timescale",
            dialect=dialect_for_connection_type("timescale"),
            query_log_source_factory=self._build_query_log_source,
        )

    def prepare(self) -> None:
        timescale.run_connection_test(self._config.connection or {})
        if self._config.process_query_lineage:
            self._build_query_log_source().verify_statement_source_dbid()

    def _build_query_log_source(self) -> QueryLogSource:
        return QueryLogSource(
            self._config,
            lineage_spec_for(TIMESCALE_QUERY_LOG_SPEC),
            timescale_connect_builder,
            timescale_engines,
            connect=self._query_log_connect,
        )
