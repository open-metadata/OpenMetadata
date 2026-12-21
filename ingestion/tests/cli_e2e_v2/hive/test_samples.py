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
"""Persisted Hive native samples, the sample-row limit, and replacement after a mutation."""

import pytest

from ..features.database.entities import entity_exists
from ..features.database.pipelines import AutoClassificationPipeline, MetadataPipeline
from ..features.database.samples import sample_query
from ..runtime import expect
from .baseline import NATIVE_TABLE, NATIVE_UPDATED_NAME
from .checks import native_sample_rows, native_samples_match, sample_row_count

_SAMPLE_LIMIT = 3


def _only(*names):
    return {"tableFilterPattern": {"includes": [f"^({'|'.join(names)})$"]}}


def _sampling(count):
    return AutoClassificationPipeline(storeSampleData=True, enableAutoClassification=False, sampleDataCount=count)


@pytest.mark.parametrize(
    "first_name",
    [
        pytest.param(None, id="original", marks=pytest.mark.e2e_contract("sample.values.original")),
        pytest.param(NATIVE_UPDATED_NAME, id="updated", marks=pytest.mark.e2e_contract("sample.values.updated")),
    ],
)
def test_persisted_native_sample_values(first_name, cli, hive):
    """v1 counted 6 sample rows; here every row's values are checked, before and after an update."""
    filters = _only(NATIVE_TABLE)
    cli.run(hive.invocation(MetadataPipeline(), filters=filters))
    table = expect.poll(hive.table_query(NATIVE_TABLE)).satisfies(entity_exists)
    if first_name is not None:
        hive.source.set_value(NATIVE_TABLE, 1, "full_name", first_name)
    cli.run(hive.invocation(_sampling(10), filters=filters))
    expect.poll(sample_query(hive.om, table)).satisfies(
        native_samples_match(hive.source.seeded_on, first_name=first_name)
    )


@pytest.mark.e2e_contract("sample.limit")
def test_sample_is_bounded_by_sample_data_count(cli, hive):
    """The configured limit cuts a five-row table short."""
    filters = _only("customers")
    cli.run(hive.invocation(MetadataPipeline(), filters=filters))
    table = expect.poll(hive.table_query("customers")).satisfies(entity_exists)
    cli.run(hive.invocation(_sampling(_SAMPLE_LIMIT), filters=filters))
    expect.poll(sample_query(hive.om, table)).satisfies(sample_row_count(_SAMPLE_LIMIT))


@pytest.mark.e2e_contract("sample.values.replacement")
def test_reingest_replaces_persisted_samples(cli, hive):
    filters = _only(NATIVE_TABLE)
    cli.run(hive.invocation(MetadataPipeline(), filters=filters))
    table = expect.poll(hive.table_query(NATIVE_TABLE)).satisfies(entity_exists)
    invocation = hive.invocation(_sampling(10), filters=filters)
    query = sample_query(hive.om, table)
    cli.run(invocation)
    before = expect.poll(query).satisfies(native_samples_match(hive.source.seeded_on))
    hive.source.set_value(NATIVE_TABLE, 1, "full_name", NATIVE_UPDATED_NAME)
    cli.run(invocation)
    after = expect.poll(query).satisfies(native_samples_match(hive.source.seeded_on, first_name=NATIVE_UPDATED_NAME))
    assert native_sample_rows(after)[0]["full_name"] != native_sample_rows(before)[0]["full_name"]
    assert after.id == before.id
