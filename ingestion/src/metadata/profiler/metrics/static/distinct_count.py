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
Distinct Count Metric definition
"""
# pylint: disable=duplicate-code

import json
from typing import TYPE_CHECKING, Optional

from sqlalchemy import column, distinct, func

if TYPE_CHECKING:
    from metadata.profiler.processor.runner import PandasRunner

from metadata.generated.schema.configuration.profilerConfiguration import MetricType
from metadata.profiler.metrics.core import StaticMetric, _label
from metadata.profiler.orm.functions.count import CountFn
from metadata.utils.logger import profiler_logger

logger = profiler_logger()


class DistinctCount(StaticMetric):
    """
    DISTINCT_COUNT Metric

    Given a column, count the number of distinct values
    """

    schema_metric_type = MetricType.distinctCount

    @classmethod
    def name(cls):
        return MetricType.distinctCount.value

    @property
    def metric_type(self):
        return int

    @_label
    def fn(self):
        """
        Distinct Count metric for Sqlalchemy connectors
        """
        return func.count(distinct(CountFn(column(self.col.name, self.col.type))))

    def df_fn(self, dfs: Optional["PandasRunner"] = None):
        """
        Distinct Count metric for Datalake
        """
        if dfs is None or self.col is None:
            return None
        try:
            distinct_values = set()
            for df in dfs:
                for value in df[self.col.name].dropna().to_list():
                    try:
                        distinct_values.add(value)
                    except TypeError:
                        # Keep serialized containers distinct from scalar strings.
                        distinct_values.add((type(value), json.dumps(value)))
            return len(distinct_values)
        except Exception as err:
            logger.debug(
                f"Don't know how to process type {self.col.type} when computing Distinct Count.\n Error: {err}"
            )
            return 0
