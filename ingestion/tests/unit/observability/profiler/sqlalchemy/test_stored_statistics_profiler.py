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

"""Tests for classifying metrics supported by stored statistics."""

import pytest

from metadata.profiler.interface.sqlalchemy.starrocks.profiler_interface import (
    StarRocksProfilerInterface,
)
from metadata.profiler.interface.sqlalchemy.trino.profiler_interface import (
    TrinoProfilerInterface,
)
from metadata.profiler.metrics.registry import Metrics


@pytest.mark.parametrize("interface_class", [StarRocksProfilerInterface, TrinoProfilerInterface])
@pytest.mark.parametrize(
    ("metric", "expected"),
    [
        (Metrics.rowCount.value, True),
        (Metrics.distinctCount.value, True),
        (Metrics.mean.value, False),
    ],
)
def test_is_statistic_metric(interface_class, metric, expected):
    profiler = interface_class.__new__(interface_class)

    assert profiler.is_statistic_metric(metric) is expected
