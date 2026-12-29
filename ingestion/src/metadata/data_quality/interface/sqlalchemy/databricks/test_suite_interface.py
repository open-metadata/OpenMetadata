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
Interfaces with database for all database engine
supporting sqlalchemy abstraction layer
"""

from sqlalchemy import Column as SAColumn

from metadata.data_quality.interface.sqlalchemy.sqa_test_suite_interface import (
    SQATestSuiteInterface,
)
from metadata.generated.schema.entity.data.table import Column
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType
from metadata.profiler.orm.converter.base import build_orm_col
from metadata.utils.fqn import split_raw_name, unquote_name


class DatabricksTestSuiteInterface(SQATestSuiteInterface):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)

    def create_session(self):
        super().create_session()
        self.set_catalog(self.session)

    supports_nested_columns = True

    def _nested_column(self, column: Column) -> SAColumn:
        quote = "`"
        name = ".".join(
            quote + unquote_name(part).replace(quote, quote * 2) + quote for part in split_raw_name(column.name.root)
        )
        column = column.model_copy(update={"name": type(column.name)(root=name)})
        return build_orm_col(1, column, DatabaseServiceType.Databricks, _quote=False)
