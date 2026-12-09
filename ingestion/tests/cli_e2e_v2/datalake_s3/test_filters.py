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
"""Table filters against the owned prefix's tables, which OpenMetadata names by their whole object key."""

import pytest

from ..features.database.pipelines import MetadataPipeline
from ..runtime import expect
from .baseline import CSV_TABLE, JSON_TABLE, JSONL_TABLE, TABLES, TSV_TABLE
from .checks import catalog_has_tables

_SALES = r".*/sales/.*"
_EVENTS = r".*/events/.*"


@pytest.mark.parametrize(
    ("pattern", "kept"),
    [
        pytest.param(
            {"includes": [_SALES]},
            (CSV_TABLE, TSV_TABLE),
            id="include-one",
            marks=pytest.mark.e2e_contract("filter.table.include-one"),
        ),
        pytest.param(
            {"excludes": [r".*\.parquet$"]},
            (CSV_TABLE, TSV_TABLE, JSON_TABLE, JSONL_TABLE),
            id="exclude-one",
            marks=pytest.mark.e2e_contract("filter.table.exclude-one"),
        ),
        pytest.param(
            {"includes": [_SALES, _EVENTS], "excludes": [r".*\.tsv$"]},
            (CSV_TABLE, JSON_TABLE, JSONL_TABLE),
            id="mix",
            marks=pytest.mark.e2e_contract("filter.table.mix"),
        ),
        pytest.param(
            {"includes": [_SALES], "excludes": [_SALES]},
            (),
            id="exclude-wins",
            marks=pytest.mark.e2e_contract("filter.table.exclude-wins"),
        ),
    ],
)
def test_table_filter(pattern, kept, cli, datalake):
    """v1 only counted filtered tables; here the surviving tables are named."""
    cli.run(datalake.invocation(MetadataPipeline(), filters={"tableFilterPattern": pattern}))
    expect.poll(datalake.catalog_query()).satisfies(catalog_has_tables(datalake, {key: TABLES[key] for key in kept}))
