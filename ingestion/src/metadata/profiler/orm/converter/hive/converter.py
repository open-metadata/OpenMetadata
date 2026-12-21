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
Converter logic to transform an OpenMetadata Table Entity for Hive
to an SQLAlchemy ORM class.
"""

import sqlalchemy

from metadata.generated.schema.entity.data.table import Column, DataType
from metadata.profiler.orm.converter.common import CommonMapTypes


class HiveMapTypes(CommonMapTypes):
    """Hive mapper, inherits from CommonMapTypes.

    ``CommonMapTypes.return_custom_type`` returns the bare ``DECIMAL`` class for
    ``DataType.DECIMAL`` columns, so SQLAlchemy instantiates it without the
    declared ``precision``/``scale`` (both default to ``None``). The Hive median
    compiler relies on the column's ``scale`` and ``precision`` to route
    scale-zero ``DECIMAL(p, 0)`` (with ``p <= 18``) to Hive's exact
    ``percentile`` UDAF and fractional ``DECIMAL`` to ``percentile_approx``;
    without those attributes every Hive ``DECIMAL`` column falls through to
    ``percentile_approx`` and the wrong pass/fail verdict can be returned near
    the configured bounds. Preserve the catalog's ``precision``/``scale`` here.
    """

    def return_custom_type(self, col: Column, table_service_type):
        if col.dataType == DataType.DECIMAL and (col.precision is not None or col.scale is not None):
            return sqlalchemy.DECIMAL(
                precision=col.precision,
                scale=col.scale,
            )
        return super().return_custom_type(col, table_service_type)
