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
"""Profiler metrics computed from a real S3 object."""

import pytest

from ..features.database.entities import entity_exists
from ..features.database.pipelines import MetadataPipeline, ProfilerPipeline
from ..features.database.profiles import column_has_metrics, table_has_row_count
from ..runtime import expect
from .baseline import CSV_TABLE, SALES

_ONLY_CSV = {"tableFilterPattern": {"includes": [r".*/sales/sales\.csv$"]}}


@pytest.mark.e2e_contract("profile.metrics")
def test_profile_metrics_match_the_file(cli, datalake):
    """v1 counted profiled tables; here row count and column metrics are checked against the file."""
    cli.run(datalake.invocation(MetadataPipeline(), filters=_ONLY_CSV))
    expect.poll(datalake.table_query(CSV_TABLE)).satisfies(entity_exists)
    cli.run(datalake.invocation(ProfilerPipeline(), filters=_ONLY_CSV))
    amounts = [row[2] for row in SALES]

    def check(table):
        table_has_row_count(len(SALES))(table)
        column_has_metrics("id", min=1, max=len(SALES), nullCount=0)(table)
        column_has_metrics("amount", min=min(amounts), max=max(amounts), nullCount=0)(table)
        column_has_metrics("region", distinctCount=len({row[1] for row in SALES}), nullCount=0)(table)

    expect.poll(datalake.profile_query(CSV_TABLE)).satisfies(check)
