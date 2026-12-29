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

"""Tests for MariaDB TIME result conversion."""

from datetime import time, timedelta

import pytest
from sqlalchemy.dialects import mysql

from metadata.profiler.orm.types.custom_time import CustomTime


@pytest.mark.parametrize(
    ("value", "expected"),
    [
        (None, None),
        (0, time.min),
        (timedelta(days=1, microseconds=-1), time.max),
        (86400, timedelta(days=1)),
        (timedelta(hours=25), timedelta(hours=25)),
        (-1, timedelta(seconds=-1)),
        (timedelta(microseconds=-1), timedelta(microseconds=-1)),
    ],
)
def test_custom_time_preserves_durations_outside_clock_range(value, expected):
    process = CustomTime().result_processor(mysql.dialect(), None)

    assert process(value) == expected
