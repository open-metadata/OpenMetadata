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
"""Persisted sample rows read from a real S3 object, the sample-row limit, and replacement."""

import pytest

from ..features.database.entities import entity_exists
from ..features.database.pipelines import AutoClassificationPipeline, MetadataPipeline
from ..features.database.samples import sample_query
from ..runtime import expect
from .baseline import CSV_TABLE, SALES, SALES_COLUMNS, sales_csv
from .checks import sample_row_count, samples_match

_ONLY_CSV = {"tableFilterPattern": {"includes": [r".*/sales/sales\.csv$"]}}
_SAMPLE_LIMIT = 3
_UPDATED_REGION = "central"


def _sampling(count):
    return AutoClassificationPipeline(storeSampleData=True, enableAutoClassification=False, sampleDataCount=count)


def _ingested(cli, datalake):
    cli.run(datalake.invocation(MetadataPipeline(), filters=_ONLY_CSV))
    return expect.poll(datalake.table_query(CSV_TABLE)).satisfies(entity_exists)


@pytest.mark.e2e_contract("sample.values.original")
def test_persisted_sample_values(cli, datalake):
    """v1 counted 50 sample rows; here every row's values are checked."""
    table = _ingested(cli, datalake)
    cli.run(datalake.invocation(_sampling(10), filters=_ONLY_CSV))
    expect.poll(sample_query(datalake.om, table)).satisfies(samples_match(SALES_COLUMNS, SALES))


@pytest.mark.e2e_contract("sample.limit")
def test_sample_is_bounded_by_sample_data_count(cli, datalake):
    """The configured limit cuts a five-row file short."""
    table = _ingested(cli, datalake)
    cli.run(datalake.invocation(_sampling(_SAMPLE_LIMIT), filters=_ONLY_CSV))
    expect.poll(sample_query(datalake.om, table)).satisfies(sample_row_count(_SAMPLE_LIMIT))


@pytest.mark.e2e_contract("sample.values.replacement")
def test_resampling_replaces_persisted_samples(cli, datalake):
    table = _ingested(cli, datalake)
    invocation = datalake.invocation(_sampling(10), filters=_ONLY_CSV)
    query = sample_query(datalake.om, table)
    cli.run(invocation)
    before = expect.poll(query).satisfies(samples_match(SALES_COLUMNS, SALES))
    updated = ((SALES[0][0], _UPDATED_REGION, *SALES[0][2:]), *SALES[1:])
    datalake.source.put(CSV_TABLE, sales_csv(updated))
    cli.run(invocation)
    after = expect.poll(query).satisfies(samples_match(SALES_COLUMNS, updated))
    assert after.id == before.id
