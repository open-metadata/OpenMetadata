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

from decimal import Decimal

from metadata.profiler.metrics.composed.non_parametric_skew import NonParametricSkew


def test_non_parametric_skew_preserves_small_decimal_difference():
    results = {
        "mean": Decimal("10000000000000001"),
        "median": Decimal("10000000000000000"),
        "stddev": Decimal("2"),
    }

    assert NonParametricSkew().fn(results) == 0.5
