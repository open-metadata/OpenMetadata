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
Test we map correctly struct columns for BQ
"""

import sqlalchemy
from sqlalchemy_bigquery.base import BigQueryDialect

from metadata.generated.schema.entity.data.table import Column
from metadata.profiler.orm.converter.common import CommonMapTypes
from metadata.profiler.source.database.bigquery.type_mapper import bigquery_type_mapper


def test_map_struct():
    column = Column.model_validate(
        {
            "name": "col",
            "dataType": "STRUCT",
            "children": [
                {
                    "name": "col1",
                    "dataType": "STRING",
                    "children": [],
                },
                {
                    "name": "col2",
                    "dataType": "STRUCT",
                    "children": [
                        {
                            "name": "col3",
                            "dataType": "STRING",
                            "children": [],
                        },
                        {
                            "name": "col4",
                            "dataType": "STRUCT",
                            "children": [
                                {
                                    "name": "col5",
                                    "dataType": "ARRAY",
                                    "arrayDataType": "STRING",
                                    "children": [],
                                }
                            ],
                        },
                    ],
                },
            ],
        }
    )

    type_ = bigquery_type_mapper(CommonMapTypes()._TYPE_MAP, column)
    assert (
        type_.__repr__() == "STRUCT(col1=String(), col2=STRUCT(col3=String(), col4=STRUCT(col5=CustomArray(String()))))"
    )
    assert "ARRAY<STRING>" in type_.compile(dialect=BigQueryDialect())


def test_map_array_of_structs_preserves_item_fields():
    column = Column.model_validate(
        {
            "name": "order",
            "dataType": "STRUCT",
            "children": [
                {
                    "name": "items",
                    "dataType": "ARRAY",
                    "arrayDataType": "STRUCT",
                    "children": [{"name": "price", "dataType": "NUMERIC"}],
                }
            ],
        }
    )

    type_ = bigquery_type_mapper(CommonMapTypes()._TYPE_MAP, column)
    order = sqlalchemy.column("order", type_)
    assert isinstance(order["items"][0]["price"].type, sqlalchemy.Numeric)
