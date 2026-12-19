#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Persisted Hive profiler metrics, including v1's TIME-UNIT partition scenario."""

import statistics

import pytest

from metadata.generated.schema.entity.data.table import (
    PartitionIntervalTypes,
    PartitionIntervalUnit,
    PartitionProfilerConfig,
    TableProfilerConfig,
)

from ..features.database.entities import entity_exists
from ..features.database.pipelines import MetadataPipeline, ProfilerPipeline
from ..features.database.profiles import column_has_metrics, table_has_row_count
from ..runtime import expect
from .baseline import (
    NATIVE_TABLE,
    NATIVE_VIEW,
    PARTITION_COLUMN,
    PARTITION_INTERVAL_YEARS,
    PARTITION_YEARS_INSIDE,
    native_rows,
)

_PROFILED_TABLES = ("customers", "transactions", NATIVE_TABLE)


def _only(*names):
    return {"tableFilterPattern": {"includes": [f"^({'|'.join(names)})$"]}}


@pytest.mark.e2e_contract("profile.metrics")
def test_profiler_metrics(cli, hive):
    filters = _only(*_PROFILED_TABLES)
    cli.run(hive.invocation(MetadataPipeline(), filters=filters))
    for name in _PROFILED_TABLES:
        expect.poll(hive.table_query(name)).satisfies(entity_exists)
    cli.run(hive.invocation(ProfilerPipeline(useStatistics=False), filters=filters))
    for name, count in (("customers", 5), ("transactions", 5), (NATIVE_TABLE, 6)):
        expect.poll(hive.profile_query(name)).satisfies(table_has_row_count(count))
    expect.poll(hive.profile_query("customers")).satisfies(
        column_has_metrics(
            "credit_score",
            valuesCount=5,
            nullCount=0,
            distinctCount=5,
            min=600,
            max=750,
            mean=680,
            sum=3400,
        )
    )
    # v1's person_id metrics over its six rows.
    expect.poll(hive.profile_query(NATIVE_TABLE)).satisfies(
        column_has_metrics("person_id", valuesCount=6, nullCount=0, distinctCount=6, min=1, max=6, sum=21)
    )


@pytest.mark.e2e_contract("profile.partition.time-unit")
def test_profiler_reads_only_the_time_unit_partition(cli, hive):
    """v1's 50-YEAR window covered every seeded row; here half of them fall outside a 30-YEAR one.

    The seeds are anchored to the run date, so the window keeps selecting the same
    rows however long this suite lives.
    """
    filters = _only(NATIVE_TABLE)
    cli.run(hive.invocation(MetadataPipeline(), filters=filters))
    expect.poll(hive.table_query(NATIVE_TABLE)).satisfies(entity_exists)
    hive.om.create_or_update_table_profiler_config(
        hive.table_fqn(NATIVE_TABLE),
        TableProfilerConfig(
            partitioning=PartitionProfilerConfig(
                enablePartitioning=True,
                partitionColumnName=PARTITION_COLUMN,
                partitionIntervalType=PartitionIntervalTypes.TIME_UNIT,
                partitionInterval=PARTITION_INTERVAL_YEARS,
                partitionIntervalUnit=PartitionIntervalUnit.YEAR,
            )
        ),
    )
    cli.run(hive.invocation(ProfilerPipeline(useStatistics=False), filters=filters))
    inside = len(PARTITION_YEARS_INSIDE)
    # The inside birthdates are seeded first, so the window holds person_id 1..inside.
    profiled_ids = range(1, inside + 1)

    def check(profiled):
        # Hive table metrics read DESCRIBE FORMATTED statistics, which describe the whole
        # table whatever the partition config says, so the window shows in the column
        # metrics only, as it does for MSSQL and Snowflake.
        table_has_row_count(len(native_rows(hive.source.seeded_on)))(profiled)
        column_has_metrics(
            "person_id",
            valuesCount=inside,
            nullCount=0,
            distinctCount=inside,
            min=1,
            max=inside,
            sum=sum(profiled_ids),
            mean=sum(profiled_ids) / inside,
            median=statistics.median(profiled_ids),
        )(profiled)

    expect.poll(hive.profile_query(NATIVE_TABLE)).satisfies(check)


@pytest.mark.e2e_contract("profile.views")
def test_profiler_includes_views(cli, hive):
    """v1 profiled views too; `includeViews` is off by default, so this run turns it on."""
    filters = _only(NATIVE_VIEW)
    cli.run(hive.invocation(MetadataPipeline(), filters=filters))
    expect.poll(hive.table_query(NATIVE_VIEW)).satisfies(entity_exists)
    cli.run(hive.invocation(ProfilerPipeline(useStatistics=False, includeViews=True), filters=filters))
    rows = len(native_rows(hive.source.seeded_on))

    def check(profiled):
        table_has_row_count(rows)(profiled)
        column_has_metrics("person_id", valuesCount=rows, nullCount=0, min=1, max=rows)(profiled)

    expect.poll(hive.profile_query(NATIVE_VIEW)).satisfies(check)
