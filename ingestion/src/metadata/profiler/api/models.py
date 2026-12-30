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
Return types for Profiler workflow execution.

We need to define this class as we end up having
multiple profilers per table and columns.
"""

from pydantic import ConfigDict
from sqlalchemy import Column

from metadata.config.common import ConfigModel
from metadata.generated.schema.api.data.createTableProfile import (
    CreateTableProfileRequest,
)
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.tests.customMetric import CustomMetric
from metadata.ingestion.models.profile_data import SystemProfileScan
from metadata.profiler.metrics.core import Metric, MetricTypes
from metadata.profiler.processor.models import ProfilerDef
from metadata.sampler.models import DatabaseAndSchemaConfig, TableConfig
from metadata.utils.sqa_like_column import SQALikeColumn


def processor_config_payload(processor) -> dict:
    """Return a workflow processor's inner config, or an empty mapping when the
    processor block or its config is absent."""
    return (processor.model_dump().get("config") if processor else None) or {}


class ProfilerProcessorConfig(ConfigModel):
    """
    Defines how we read the processor information
    from the workflow JSON definition
    """

    profiler: ProfilerDef | None = None
    tableConfig: list[TableConfig] | None = None  # noqa: N815
    schemaConfig: list[DatabaseAndSchemaConfig] | None = []  # noqa: N815, RUF012
    databaseConfig: list[DatabaseAndSchemaConfig] | None = []  # noqa: N815, RUF012


class ProfilerResponse(ConfigModel):
    """
    ORM Profiler processor response.

    For a given table, return all profilers and
    the ran tests, if any.
    """

    table: Table
    profile: CreateTableProfileRequest | None
    system_profile_scan: SystemProfileScan | None = None

    def __str__(self):
        """Return the table name being processed"""
        return f"Table [{self.table.name.root}]"


class ThreadPoolMetrics(ConfigModel):
    """A container for all metrics to be computed on the same thread."""

    model_config = ConfigDict(arbitrary_types_allowed=True)

    metrics: list[type[Metric] | CustomMetric] | type[Metric]
    metric_type: MetricTypes
    column: Column | SQALikeColumn | None = None
    table: Table | type
