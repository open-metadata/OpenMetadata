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

from unittest.mock import Mock

import pytest
from sqlalchemy import DECIMAL, FLOAT, Column, Integer, MetaData, Table, false, func

from metadata.profiler.interface.sqlalchemy.trino.profiler_interface import TrinoProfilerInterface
from metadata.profiler.metrics.registry import Metrics
from metadata.utils.sqa_utils import get_query_filter_for_runner


@pytest.mark.parametrize(("column_type", "filters_nan"), [(FLOAT(), True), (DECIMAL(), True), (Integer(), False)])
def test_window_metrics_filter_nan(column_type, filters_nan):
    column = Table("samples", MetaData(), Column("reading", column_type)).c.reading
    profiler = TrinoProfilerInterface.__new__(TrinoProfilerInterface)
    runner = Mock()
    runner.select_first_from_sample.return_value = None

    profiler._compute_window_metrics([Metrics.median.value], runner, column=column)

    predicate = get_query_filter_for_runner(runner.select_first_from_sample.call_args.kwargs)
    if filters_nan:
        assert predicate is not None
        assert predicate.compare(func.is_nan(column) == false())
    else:
        assert predicate is None
