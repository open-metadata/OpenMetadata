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
"""Real S3 objects → CLI → persisted OpenMetadata tables."""

import pytest

from metadata.ingestion.ometa.utils import model_str

from ..features.database.entities import table_is_deleted
from ..features.database.pipelines import MetadataPipeline
from ..runtime import expect
from .baseline import (
    CSV_TABLE,
    SALES_WITH_CHANNEL,
    SALES_WITH_CHANNEL_COLUMNS,
    SALES_WITH_CHANNEL_TYPES,
    TABLES,
    TSV_TABLE,
    sales_csv,
)
from .checks import catalog_has_tables


@pytest.mark.e2e_contract("catalog.metadata")
def test_catalog(cli, datalake):
    """v1 counted 7 tables in a fixed bucket; here every owned file's table, format and columns are exact."""
    cli.run(datalake.invocation(MetadataPipeline()))
    expect.poll(datalake.catalog_query()).satisfies(catalog_has_tables(datalake, TABLES))


@pytest.mark.e2e_contract("deletion.tables")
def test_removed_file_marks_only_its_table_deleted(cli, datalake):
    invocation = datalake.invocation(MetadataPipeline(markDeletedTables=True))
    cli.run(invocation)
    removed = datalake.table_query(CSV_TABLE)
    retained = datalake.table_query(TSV_TABLE)
    before = expect.poll(removed).satisfies(table_is_deleted(deleted=False))
    sibling = expect.poll(retained).satisfies(table_is_deleted(deleted=False))
    datalake.source.delete(CSV_TABLE)
    cli.run(invocation)
    after = expect.poll(removed).satisfies(table_is_deleted(deleted=True))
    survivor = expect.poll(retained).satisfies(table_is_deleted(deleted=False))
    assert after.id == before.id
    assert survivor.id == sibling.id


@pytest.mark.e2e_contract("ingest.repeat")
def test_reingest_keeps_ids_and_picks_up_a_new_column(cli, datalake):
    cli.run(datalake.invocation(MetadataPipeline()))
    before = expect.poll(datalake.catalog_query()).satisfies(catalog_has_tables(datalake, TABLES))
    original_ids = {model_str(table.name): table.id for table in before.tables}
    datalake.source.put(CSV_TABLE, sales_csv(SALES_WITH_CHANNEL, SALES_WITH_CHANNEL_COLUMNS))
    cli.run(datalake.invocation(MetadataPipeline()))
    after = expect.poll(datalake.catalog_query()).satisfies(
        catalog_has_tables(datalake, {**TABLES, CSV_TABLE: SALES_WITH_CHANNEL_TYPES})
    )
    assert {model_str(table.name): table.id for table in after.tables} == original_ids
