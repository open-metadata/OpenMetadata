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
"""Profiler models behave properly"""

from datetime import datetime, timedelta, timezone
from types import SimpleNamespace

import pytest

from metadata.profiler.constants import CREATE_DATETIME
from metadata.profiler.processor.core import Profiler
from metadata.profiler.processor.models import ProfilerDef


def test_valid_metrics():
    """
    Test that the metrics are valid
    """
    profiler_def = ProfilerDef(name="test", metrics=["valuesCount"])
    assert profiler_def.metrics == ["valuesCount"]

    with pytest.raises(ValueError):
        ProfilerDef(name="test", metrics=["potato"])


@pytest.mark.parametrize(
    ("source_tz", "utc_hour"),
    [(timezone(timedelta(hours=2)), 8), (None, 10)],
)
def test_get_profile_normalizes_creation_time_to_utc(base_table, local_tz, source_tz, utc_hour):
    local_tz("America/New_York")
    interface = SimpleNamespace(
        source_config=None,
        table_entity=base_table,
        sampler=SimpleNamespace(_sample_config=None),
        get_columns=list,
    )
    profiler = Profiler(profiler_interface=interface)
    profiler._table_results[CREATE_DATETIME] = datetime(2025, 1, 1, 10, tzinfo=source_tz)

    created = profiler.get_profile().tableProfile.createDateTime

    assert created == datetime(2025, 1, 1, utc_hour, tzinfo=timezone.utc)
    assert created.tzinfo == timezone.utc
