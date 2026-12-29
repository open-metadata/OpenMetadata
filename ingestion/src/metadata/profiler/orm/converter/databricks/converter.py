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
"""Map Databricks physical VARIANT columns without changing ordinary JSON."""

from metadata.generated.schema.entity.data.table import Column, DataType
from metadata.profiler.orm.converter.common import CommonMapTypes
from metadata.profiler.orm.types.databricks import databricks_variant_type

_VARIANT_FALLBACK_TYPES = frozenset({DataType.JSON, DataType.NULL, DataType.UNKNOWN})


class DatabricksMapTypes(CommonMapTypes):
    """Support both current JSON metadata and legacy fallback VARIANT columns."""

    def return_custom_type(self, col: Column, _: object):
        if col.dataType == DataType.VARIANT or (
            col.dataType in _VARIANT_FALLBACK_TYPES and (col.dataTypeDisplay or "").strip().lower() == "variant"
        ):
            return databricks_variant_type()
        return super().return_custom_type(col, _)
