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
Athena profiler interface with struct column support.

Athena (Presto SQL) accesses struct fields via dot notation:
    SELECT "my_struct"."my_field" FROM table
"""

from sqlalchemy import Column
from sqlalchemy.ext.compiler import compiles

from metadata.generated.schema.entity.data.table import Column as OMColumn
from metadata.generated.schema.entity.data.table import DataType
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseServiceType,
)
from metadata.profiler.interface.sqlalchemy.profiler_interface import (
    SQAProfilerInterface,
)
from metadata.profiler.orm.converter.base import build_column_info, build_orm_col
from metadata.profiler.orm.converter.converter_registry import converter_registry
from metadata.profiler.orm.registry import Dialects


class _AthenaStructColumn(Column):
    # Different paths can share the same flattened profile name.
    inherit_cache = False
    path: tuple[str, ...] = ()


@compiles(_AthenaStructColumn, Dialects.Athena)
def _compile_struct_column(column, compiler, **kwargs):
    rendered = compiler.visit_column(column, **kwargs)
    if not column.path:
        return rendered

    # Keep SQLAlchemy's table qualification and result mapping intact.
    quote = compiler.preparer.quote_identifier
    prefix = rendered.removesuffix(quote(column.name))
    return prefix + ".".join(quote(segment) for segment in column.path)


class AthenaProfilerInterface(SQAProfilerInterface):
    """Athena profiler interface with struct column flattening"""

    def _get_struct_columns(self, columns: list[OMColumn] | None, parent: tuple[str, ...]) -> list[Column]:
        """Keep identifier boundaries separate from the dotted OM profile name."""
        columns_list = []
        for col in columns or []:
            path = (*parent, col.name.root)
            if col.dataType != DataType.STRUCT:
                name = ".".join(path)
                service = DatabaseServiceType.Athena
                sqa_col = _AthenaStructColumn(
                    name=name,
                    key=name.lower(),
                    type_=converter_registry[service]().map_types(col, service),
                    info=build_column_info(col.dataType),
                    quote=True,
                )
                sqa_col.path = path
                self.table.__table__.append_column(sqa_col, replace_existing=True)
                columns_list.append(sqa_col)
            else:
                cols = self._get_struct_columns(col.children, path)
                columns_list.extend(cols)
        return columns_list

    def get_columns(self) -> list[Column]:
        """Get columns from table, flattening STRUCT columns into leaf fields."""
        columns = []
        for idx, column_obj in enumerate(self.table_entity.columns):
            if column_obj.dataType == DataType.STRUCT:
                columns.extend(self._get_struct_columns(column_obj.children, (column_obj.name.root,)))
            else:
                col = build_orm_col(idx, column_obj, DatabaseServiceType.Athena)
                self.table.__table__.append_column(col, replace_existing=True)
                columns.append(col)
        return columns
