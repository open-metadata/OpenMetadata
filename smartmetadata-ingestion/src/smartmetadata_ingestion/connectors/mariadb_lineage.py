# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""MariaDB lineage source: catalog-read view channel.

MariaDB's connection model declares only
``supportsViewLineageExtraction``, so the query channel warns and
skips; there is no query-log spec for this engine."""

from __future__ import annotations

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors import mariadb_common as mariadb
from smartmetadata_ingestion.connectors.registry import register_source
from smartmetadata_ingestion.lineage.dialect import dialect_for_connection_type
from smartmetadata_ingestion.lineage.source import LineageSource


@register_source("mariadb-lineage")
class MariaDBLineageSource(LineageSource):
    def __init__(self, config: SourceConfig) -> None:
        super().__init__(
            config,
            engine_key="mariadb",
            dialect=dialect_for_connection_type("mariadb"),
        )

    def prepare(self) -> None:
        mariadb.run_connection_test(self._config.connection or {})
