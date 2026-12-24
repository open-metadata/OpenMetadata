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
"""Persisted Exasol profiler metrics."""

import pytest

from metadata.generated.schema.configuration.profilerConfiguration import MetricType

from ..features.database.entities import entity_exists
from ..features.database.pipelines import MetadataPipeline, ProfilerPipeline
from ..features.database.profiles import column_has_metrics, table_has_row_count
from ..runtime import expect
from .baseline import NATIVE_ROWS, NATIVE_TABLE, NATIVE_VIEW

_PROFILED_TABLES = ("customers", "transactions", NATIVE_TABLE)
_ROW_SAMPLE = 3

_ALL_PROFILER_METRICS = [
    MetricType.rowCount,
    MetricType.columnCount,
    MetricType.columnNames,
    MetricType.valuesCount,
    MetricType.nullCount,
    MetricType.nullProportion,
    MetricType.distinctCount,
    MetricType.distinctProportion,
    MetricType.uniqueCount,
    MetricType.uniqueProportion,
    MetricType.duplicateCount,
    MetricType.min,
    MetricType.max,
    MetricType.mean,
    MetricType.sum,
    MetricType.stddev,
    MetricType.median,
    MetricType.firstQuartile,
    MetricType.thirdQuartile,
    MetricType.interQuartileRange,
    MetricType.nonParametricSkew,
    MetricType.histogram,
    MetricType.minLength,
    MetricType.maxLength,
]


def _filters(*names):
    return {"tableFilterPattern": {"includes": [f"^({'|'.join(names)})$"]}}


def _profiler(sample, sample_type, *, randomized, include_views=False):
    return ProfilerPipeline(
        includeViews=include_views,
        metrics=_ALL_PROFILER_METRICS,
        profileSampleConfig={
            "sampleConfigType": "STATIC",
            "config": {"profileSample": sample, "profileSampleType": sample_type},
        },
        randomizedSample=randomized,
        useStatistics=False,
    )


@pytest.mark.e2e_contract("profile.metrics")
def test_profiler_metrics(cli, exasol):
    """Every metric the profiler offers, checked against values computed from the seed rows."""
    filters = _filters(*_PROFILED_TABLES)
    cli.run(exasol.invocation(MetadataPipeline(), filters=filters))
    for name in _PROFILED_TABLES:
        expect.poll(exasol.table_query(name)).satisfies(entity_exists)
    cli.run(exasol.invocation(_profiler(100, "PERCENTAGE", randomized=False), filters=filters))
    for name, count in (("customers", 5), ("transactions", 5), (NATIVE_TABLE, len(NATIVE_ROWS))):
        expect.poll(exasol.profile_query(name)).satisfies(table_has_row_count(count))
    # credit_score is 600, 650, 680, 720, 750: quartiles are percentile_cont, stddev is the population's.
    expect.poll(exasol.profile_query("customers")).satisfies(
        column_has_metrics(
            "credit_score",
            valuesCount=5,
            nullCount=0,
            distinctCount=5,
            uniqueCount=5,
            min=600,
            max=750,
            mean=680,
            sum=3400,
            median=680,
            firstQuartile=650,
            thirdQuartile=720,
            stddev=pytest.approx(2760**0.5),
        )
    )
    expect.poll(exasol.profile_query("customers")).satisfies(
        column_has_metrics("first_name", valuesCount=5, nullCount=0, minLength=3, maxLength=7)
    )
    # A DECIMAL(10,2) sum keeps its cents: 125.50 + 49.99 + 250.00 + 19.99 + 125.50.
    expect.poll(exasol.profile_query("transactions")).satisfies(
        column_has_metrics("amount", valuesCount=5, distinctCount=4, sum=pytest.approx(570.98))
    )
    expect.poll(exasol.profile_query(NATIVE_TABLE)).satisfies(
        column_has_metrics("col_decimal", valuesCount=2, nullCount=0, min=-18.5, max=18.5, sum=0)
    )


@pytest.mark.e2e_contract("profile.views")
def test_profiler_profiles_views(cli, exasol):
    """v1 profiled the owned view, because its schema include also turned on includeViews."""
    filters = _filters(NATIVE_VIEW)
    cli.run(exasol.invocation(MetadataPipeline(), filters=filters))
    expect.poll(exasol.table_query(NATIVE_VIEW)).satisfies(entity_exists)
    cli.run(exasol.invocation(_profiler(100, "PERCENTAGE", randomized=False, include_views=True), filters=filters))
    expect.poll(exasol.profile_query(NATIVE_VIEW)).satisfies(table_has_row_count(len(NATIVE_ROWS)))
    expect.poll(exasol.profile_query(NATIVE_VIEW)).satisfies(
        column_has_metrics("col_decimal", valuesCount=2, nullCount=0, min=-18.5, max=18.5, sum=0)
    )


@pytest.mark.e2e_contract("profile.sample.rows")
def test_profiler_random_row_sample(cli, exasol):
    """A randomized ROWS sample profiles exactly that many of the five customers."""
    filters = _filters("customers")
    cli.run(exasol.invocation(MetadataPipeline(), filters=filters))
    expect.poll(exasol.table_query("customers")).satisfies(entity_exists)
    cli.run(exasol.invocation(_profiler(_ROW_SAMPLE, "ROWS", randomized=True), filters=filters))
    expect.poll(exasol.profile_query("customers")).satisfies(
        column_has_metrics("credit_score", valuesCount=_ROW_SAMPLE, nullCount=0)
    )
