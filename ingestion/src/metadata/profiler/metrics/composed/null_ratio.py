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

"""
Null Ratio Composed Metric definition
"""
# pylint: disable=duplicate-code

from typing import Any

from metadata.generated.schema.configuration.profilerConfiguration import MetricType
from metadata.profiler.metrics.core import ComposedMetric
from metadata.profiler.metrics.static.count import Count
from metadata.profiler.metrics.static.null_count import NullCount


class NullRatio(ComposedMetric):
    """
    Given the total count and null count,
    compute the null ratio
    """

    schema_metric_type = MetricType.nullProportion

    @classmethod
    def name(cls):
        return MetricType.nullProportion.value

    @classmethod
    def required_metrics(cls) -> tuple[str, ...]:
        return Count.name(), NullCount.name()

    @property
    def metric_type(self):
        """
        Override default metric_type definition as
        we now don't care about the column
        """
        return float

    def fn(self, res: dict[str, Any]) -> float | None:
        """
        Safely compute null ratio based on the profiler
        results of other Metrics
        """

        count = res.get(Count.name())
        null_count = res.get(NullCount.name())
        if count is None or null_count is None:
            return None
        total = count + null_count
        if total == 0:
            return None
        return null_count / total
