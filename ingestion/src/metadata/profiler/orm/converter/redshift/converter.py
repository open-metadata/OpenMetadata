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
Converter logic to transform an OpenMetadata Table Entity for Redshift
to an SQLAlchemy ORM class.
"""

from typing import cast

from sqlalchemy.sql.sqltypes import TypeEngine

from metadata.generated.schema.entity.data.table import Column, DataType
from metadata.generated.schema.entity.services import databaseService
from metadata.profiler.constants import BINARY_DATA_TYPES
from metadata.profiler.orm.converter.common import CommonMapTypes
from metadata.profiler.orm.types.custom_hex_byte_string import HexTextByteString
from metadata.profiler.orm.types.redshift_super import RedshiftSuper

_BINARY_TYPES = frozenset({DataType.BINARY, DataType.VARBINARY})


class RedshiftMapTypes(CommonMapTypes):
    """Redshift mapper, inherits from CommonMapTypes"""

    def return_custom_type(self, col: Column, table_service_type):
        if table_service_type == databaseService.DatabaseServiceType.Redshift and col.dataType == DataType.GEOMETRY:
            # pylint: disable=import-outside-toplevel
            from sqlalchemy_redshift.dialect import GEOMETRY

            return GEOMETRY
        if table_service_type == databaseService.DatabaseServiceType.Redshift and col.dataType in _BINARY_TYPES:
            # VARBYTE values reach psycopg2 as hexadecimal text, not bytes.
            return HexTextByteString
        if table_service_type == databaseService.DatabaseServiceType.Redshift and col.dataType == DataType.SUPER:
            return RedshiftSuper
        return super().return_custom_type(col, table_service_type)

    @staticmethod
    def map_sqa_to_om_types() -> dict[TypeEngine, set[DataType]]:
        """returns an ORM type"""
        # pylint: disable=import-outside-toplevel
        from sqlalchemy_redshift.dialect import GEOMETRY

        return {
            **CommonMapTypes.map_sqa_to_om_types(),
            cast("TypeEngine", HexTextByteString): set(BINARY_DATA_TYPES),
            cast("TypeEngine", GEOMETRY): {DataType.GEOMETRY},
            cast("TypeEngine", RedshiftSuper): {DataType.SUPER},
        }
