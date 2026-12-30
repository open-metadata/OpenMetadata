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
"""Persisted Redshift profiler metrics, DML system metrics and TIME-UNIT partition profiling."""

import time

import pytest

from metadata.generated.schema.configuration.profilerConfiguration import MetricType
from metadata.generated.schema.entity.data.table import (
    DmlOperationType,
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
    NATIVE_INTEGER_COLUMN,
    NATIVE_INTEGER_VALUE,
    NATIVE_TABLE,
    NATIVE_VIEW,
    PARTITION_COLUMN,
    PARTITION_INTERVAL_YEARS,
    PARTITION_YEARS_INSIDE,
    PARTITIONED_TABLE,
    PERSONS_ROW_COUNT,
    PROFILE_TABLE,
)
from .checks import system_profile_matches, system_profile_query

_PROFILED_TABLES = ("customers", "transactions", NATIVE_TABLE, PARTITIONED_TABLE)
# The connector groups a table's DML by the second it started in, so statements a
# second apart stay distinct system-profile entries.
_DML_SPACING_SECONDS = 1.5
# v1's persons.bigint_col: a plain BIGINT SUM of these overflows, so only the profiler's cast keeps it exact.
_INT64_MAX = 2**63 - 1
_NEAR_MAX_BIGINTS = (*[_INT64_MAX] * 5, 9000000000000000007)


def _only(*names):
    return {"tableFilterPattern": {"includes": [f"^({'|'.join(names)})$"]}}


@pytest.mark.e2e_contract("profile.metrics")
def test_profiler_metrics(cli, redshift):
    cli.run(redshift.invocation(MetadataPipeline()))
    for name in _PROFILED_TABLES:
        expect.poll(redshift.table_query(name)).satisfies(entity_exists)
    cli.run(redshift.invocation(ProfilerPipeline(useStatistics=False), filters=_only(*_PROFILED_TABLES)))
    for name, count in (
        ("customers", 5),
        ("transactions", 5),
        (NATIVE_TABLE, 1),
        (PARTITIONED_TABLE, PERSONS_ROW_COUNT),
    ):
        expect.poll(redshift.profile_query(name)).satisfies(table_has_row_count(count))
    expect.poll(redshift.profile_query("customers")).satisfies(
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


@pytest.mark.e2e_contract("profile.views")
def test_profiler_profiles_views(cli, redshift):
    """v1 profiled the owned view, because its schema include also turned on includeViews."""
    filters = _only(NATIVE_VIEW)
    cli.run(redshift.invocation(MetadataPipeline(), filters=filters))
    expect.poll(redshift.table_query(NATIVE_VIEW)).satisfies(entity_exists)
    cli.run(redshift.invocation(ProfilerPipeline(useStatistics=False, includeViews=True), filters=filters))
    expect.poll(redshift.profile_query(NATIVE_VIEW)).satisfies(table_has_row_count(1))
    expect.poll(redshift.profile_query(NATIVE_VIEW)).satisfies(
        column_has_metrics(
            NATIVE_INTEGER_COLUMN,
            valuesCount=1,
            nullCount=0,
            min=NATIVE_INTEGER_VALUE,
            max=NATIVE_INTEGER_VALUE,
            sum=NATIVE_INTEGER_VALUE,
        )
    )


@pytest.mark.e2e_contract("profile.sum.bigint-overflow")
def test_profiler_sums_bigints_past_int64(cli, redshift):
    """v1 seeded values near the BIGINT maximum; their sum and mean are exact only if the profiler widens first."""
    table = "bigint_values"
    owned = redshift.source.qualified
    redshift.source.run(f"CREATE TABLE {owned}.{table} (id INTEGER NOT NULL, bigint_col BIGINT)")
    rows = ", ".join(f"({index}, {value})" for index, value in enumerate(_NEAR_MAX_BIGINTS, start=1))
    redshift.source.run(f"INSERT INTO {owned}.{table} (id, bigint_col) VALUES {rows}")
    filters = _only(table)
    cli.run(redshift.invocation(MetadataPipeline(), filters=filters))
    expect.poll(redshift.table_query(table)).satisfies(entity_exists)
    cli.run(
        redshift.invocation(
            ProfilerPipeline(useStatistics=False, metrics=[MetricType.valuesCount, MetricType.sum, MetricType.mean]),
            filters=filters,
        )
    )
    total = sum(_NEAR_MAX_BIGINTS)
    # OM persists metrics as floats; the exact values are computed with Python integers.
    expect.poll(redshift.profile_query(table)).satisfies(
        column_has_metrics(
            "bigint_col",
            valuesCount=len(_NEAR_MAX_BIGINTS),
            sum=pytest.approx(total, rel=1e-15),
            mean=pytest.approx(total / len(_NEAR_MAX_BIGINTS), rel=1e-15),
        )
    )


@pytest.mark.e2e_contract("profile.system")
def test_system_profile_attributes_dml_to_its_table(cli, redshift, redshift_secondary_source):
    """v1 checked one INSERT of 6 rows; here every DML kind, against a same-named table in another schema.

    Each kind is one statement whose row count Redshift reports itself, so the expected
    profile is exact rather than a floor.
    """
    filters = _only(PROFILE_TABLE)
    cli.run(redshift.invocation(MetadataPipeline(), filters=filters))
    expect.poll(redshift.table_query(PROFILE_TABLE)).satisfies(entity_exists)

    owned, sibling = redshift.source, redshift_secondary_source
    results = []
    for source, statement in (
        (
            owned,
            f"INSERT INTO {owned.qualified}.{PROFILE_TABLE} (id, score) VALUES (1, 10), (2, 20), (3, 20), (4, NULL)",
        ),
        (owned, f"UPDATE {owned.qualified}.{PROFILE_TABLE} SET score = 30 WHERE id = 2"),
        (owned, f"DELETE FROM {owned.qualified}.{PROFILE_TABLE} WHERE id = 4"),
        (owned, f"UPDATE {owned.qualified}.customers SET credit_score = 700 WHERE id = 1"),
        (sibling, f"INSERT INTO {sibling.qualified}.{PROFILE_TABLE} (id, score) VALUES (1, 1), (2, 2)"),
        (sibling, f"DELETE FROM {sibling.qualified}.{PROFILE_TABLE} WHERE id = 1"),
    ):
        results.append(source.dml(statement))
        time.sleep(_DML_SPACING_SECONDS)
    assert [result.rows for result in results] == [4, 1, 1, 1, 2, 1]
    since_ms = int(time.time() * 1000) - 600_000
    owned.wait_for_dml(*results)

    cli.run(
        redshift.invocation(
            ProfilerPipeline(useStatistics=False, metrics=[MetricType.rowCount, MetricType.system]), filters=filters
        )
    )
    expect.poll(redshift.profile_query(PROFILE_TABLE)).satisfies(table_has_row_count(3))
    expect.poll(system_profile_query(redshift.om, redshift.table_fqn(PROFILE_TABLE), since_ms=since_ms)).satisfies(
        system_profile_matches(
            [
                (DmlOperationType.INSERT, 4),
                (DmlOperationType.UPDATE, 1),
                (DmlOperationType.DELETE, 1),
            ]
        )
    )


@pytest.mark.e2e_contract("profile.partition.time-unit")
def test_profiler_reads_only_the_time_unit_partition(cli, redshift):
    """v1 skipped this case; here half of the seeded rows fall outside the window.

    The seeds are anchored to the run date, so the window keeps selecting the same
    rows however long this suite lives.
    """
    filters = _only(PARTITIONED_TABLE)
    cli.run(redshift.invocation(MetadataPipeline(), filters=filters))
    expect.poll(redshift.table_query(PARTITIONED_TABLE)).satisfies(entity_exists)
    redshift.om.create_or_update_table_profiler_config(
        redshift.table_fqn(PARTITIONED_TABLE),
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
    cli.run(redshift.invocation(ProfilerPipeline(useStatistics=False), filters=filters))
    inside = len(PARTITION_YEARS_INSIDE)
    expect.poll(redshift.profile_query(PARTITIONED_TABLE)).satisfies(
        column_has_metrics("person_id", valuesCount=inside, nullCount=0, distinctCount=inside, min=1, max=inside)
    )
