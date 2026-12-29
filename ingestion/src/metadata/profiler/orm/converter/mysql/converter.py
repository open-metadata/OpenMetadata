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

"""
Converter logic to transform an OpenMetadata Table Entity for MySQL
to an SQLAlchemy ORM class.
"""

from datetime import timedelta
from typing import Any

from sqlalchemy.dialects import mysql
from sqlalchemy.sql.sqltypes import TypeEngine

from metadata.generated.schema.entity.data.table import DataType
from metadata.profiler.orm.converter.common import CommonMapTypes


class MySQLTime(mysql.TIME):
    """MySQL TIME that also reads the seconds MIN/MAX return.

    MIN and MAX compile a TIME column to ``TIME_TO_SEC(col)`` on MySQL, but the
    expression keeps the column's type, so SQLAlchemy's MySQL TIME reader receives
    an int (a Decimal for fractional seconds) and fails on ``value.microseconds``,
    which loses every static metric of the column. Only timedeltas with zero days fit
    in ``datetime.time``. Negative durations normalize to negative days, so passing
    through nonzero days preserves both negative and multi-day durations.
    It subclasses ``mysql.TIME`` so the dialect keeps it as is and
    ``isinstance(..., TIME)`` checks still hold.
    """

    def result_processor(self, dialect, coltype):
        read_time = super().result_processor(dialect, coltype)

        def process(value: Any) -> Any:
            if isinstance(value, timedelta) and value.days == 0:
                return read_time(value)
            return value

        return process


class MySQLMapTypes(CommonMapTypes):
    """MySQL type mapper.

    YEAR and BIT have no entry in the common map, so they fell back to the
    undetermined type and their sample values were stored as
    ``OPENMETADATA_UNDETERMIND[...]``. The MySQL dialect types read them as the
    year and the bit value. The class-level copy keeps ``CommonMapTypes._TYPE_MAP``
    unchanged for every other dialect (see ``mariadb/converter.py``).
    """

    _TYPE_MAP_OVERRIDE = {  # noqa: RUF012
        DataType.TIME: MySQLTime,
        DataType.YEAR: mysql.YEAR,
        DataType.BIT: mysql.BIT,
    }
    _TYPE_MAP = {  # noqa: RUF012
        **CommonMapTypes._TYPE_MAP,
        **_TYPE_MAP_OVERRIDE,
    }

    @staticmethod
    def map_sqa_to_om_types() -> dict[TypeEngine, set[DataType]]:
        """returns an ORM type"""
        # Derived from the overrides so metric configuration by DataType still finds these columns.
        mapping: dict[Any, set[DataType]] = dict(CommonMapTypes.map_sqa_to_om_types())
        for om_type, sqa_type in MySQLMapTypes._TYPE_MAP_OVERRIDE.items():
            mapping[sqa_type] = mapping.get(sqa_type, set()) | {om_type}
        return mapping
