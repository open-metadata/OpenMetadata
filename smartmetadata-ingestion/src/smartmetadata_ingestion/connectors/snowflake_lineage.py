# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Snowflake lineage source: catalog-read view channel, the
CALL-history provider, and the shared query-log base. Snowflake is
the first (and in this batch only) engine with a stored-procedure
provider."""

from __future__ import annotations

from collections.abc import Iterable

from smartmetadata_ingestion.client.rest import RestClient
from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors import snowflake_common as snowflake
from smartmetadata_ingestion.connectors.registry import register_source
from smartmetadata_ingestion.connectors.snowflake_query_log import (
    SNOWFLAKE_QUERY_LOG_SPEC,
    snowflake_connect_builder,
    snowflake_engines,
)
from smartmetadata_ingestion.errors import RestError
from smartmetadata_ingestion.lineage.dialect import dialect_for_connection_type
from smartmetadata_ingestion.lineage.procedure_lineage import (
    ProcedureProvider,
    SnowflakeProcedureProvider,
)
from smartmetadata_ingestion.lineage.query_filters import lineage_spec_for
from smartmetadata_ingestion.lineage.query_lineage import QueryLineageProcessor
from smartmetadata_ingestion.lineage.resolution import LineageBindingResolver
from smartmetadata_ingestion.lineage.snowflake_semantic_lineage import (
    SnowflakeSemanticViewLineage,
    bounded_resolver,
)
from smartmetadata_ingestion.lineage.source import LineageSource
from smartmetadata_ingestion.records import WorkflowRecord
from smartmetadata_ingestion.usage.query_log import ConnectFactory, QueryLogSource


@register_source("snowflake-lineage")
class SnowflakeLineageSource(LineageSource):
    def __init__(
        self,
        config: SourceConfig,
        *,
        query_log_connect: ConnectFactory | None = None,
        procedure_connect: ConnectFactory | None = None,
    ) -> None:
        self._query_log_connect = query_log_connect
        self._procedure_connect = procedure_connect
        super().__init__(
            config,
            engine_key="snowflake",
            dialect=dialect_for_connection_type("snowflake"),
            query_log_source_factory=self._build_query_log_source,
            procedure_provider_factory=self._build_procedure_provider,
        )

    def prepare(self) -> None:
        snowflake.run_connection_test(self._config.connection or {})

    def _produce_extra_channels(
        self,
        client: RestClient,
        resolver: LineageBindingResolver,
        processor: QueryLineageProcessor,
    ) -> Iterable[WorkflowRecord]:
        """Semantic view lineage, opt-in behind two switches (pin
        ``SnowflakeLineageSource._is_semantic_view_lineage_enabled``):
        view-lineage processing AND the ``includeSemanticViews``
        connection flag. On a non-Enterprise account the SEMANTIC_*
        catalog views do not exist, so with the flag off this channel
        issues no extra queries at all.
        """
        config = self._config
        if not config.process_view_lineage:
            return
        raw = config.connection or {}
        if not raw.get("includeSemanticViews"):
            return
        connect = self._query_log_connect or snowflake_connect_builder(raw)
        extractor = SnowflakeSemanticViewLineage(
            service_name=config.service_name,
            connect=connect,
            include_databases=config.include_databases,
            exclude_databases=config.exclude_databases,
            configured_database=raw.get("database"),
            resolve_table_by_fqn=bounded_resolver(
                lambda fqn: self._lookup_table(client, fqn)
            ),
            resolve_metric_by_name=bounded_resolver(
                lambda name: self._lookup_metric(client, name)
            ),
        )
        yield from extractor.iter_lineage()

    @staticmethod
    def _lookup_table(client: RestClient, fqn: str) -> dict | None:
        """The table entity for an FQN, or ``None`` on 404 (absence is
        data: a base table the catalog never ingested simply has no
        edge). Other REST errors propagate."""
        try:
            return client.get_table_by_name(fqn, fields="columns")
        except RestError as exc:
            if exc.status_code == 404:
                return None
            raise

    @staticmethod
    def _lookup_metric(client: RestClient, name: str) -> dict | None:
        """The metric entity for a name, or ``None`` on 404 (a metric
        the metadata pass never wrote has no edge)."""
        try:
            return client.get_metric_by_name(name)
        except RestError as exc:
            if exc.status_code == 404:
                return None
            raise

    def _build_query_log_source(self) -> QueryLogSource:
        return QueryLogSource(
            self._config,
            lineage_spec_for(SNOWFLAKE_QUERY_LOG_SPEC),
            snowflake_connect_builder,
            snowflake_engines,
            connect=self._query_log_connect,
            # L1: Lineage reads the whole window in one statement
            # with one resultLimit (official LineageSource); the
            # per-day batching is Usage-only.
            single_window=True,
        )

    def _build_procedure_provider(self) -> ProcedureProvider:
        raw = self._config.connection or {}
        return SnowflakeProcedureProvider(
            self._procedure_connect or snowflake.snowflake_connect(raw)
        )
