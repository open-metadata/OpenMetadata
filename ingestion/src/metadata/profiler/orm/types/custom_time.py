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

# pylint: disable=abstract-method

"""
Expand sqlalchemy types to map them to OpenMetadata DataType
"""

import datetime

from sqlalchemy.sql.sqltypes import TIME, TypeDecorator


class CustomTime(TypeDecorator):
    """Convert timedeltas or integer seconds within a clock day to datetime.time.

    Preserve negative and multi-day durations as timedeltas and SQL NULL as None.
    """

    __visit_name__ = "TIME"
    impl = TIME
    cache_ok = True

    def result_processor(self, dialect, coltype):
        time = datetime.time

        def process(value):
            if value is not None:
                if isinstance(value, int):
                    value = datetime.timedelta(seconds=value)
                if value.days != 0:
                    return value
                microseconds = value.microseconds
                seconds = value.seconds
                minutes = seconds // 60
                return time(
                    minutes // 60,
                    minutes % 60,
                    seconds - minutes * 60,
                    microsecond=microseconds,
                )
            return None

        return process
