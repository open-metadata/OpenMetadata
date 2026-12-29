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

from trino.sqlalchemy.dialect import TrinoDialect
from trino.types import NamedRowTuple

from metadata.profiler.orm.types.trino import TrinoStruct


def test_convert_nested_unnamed_row_fields():
    inner = NamedRowTuple([7, "named", None], [None, "field1", None], ["bigint", "varchar", "bigint"])
    row = NamedRowTuple([{"items": [inner]}], [None], ["map"])

    assert TrinoStruct().process_result_value(row, TrinoDialect()) == {
        "field1": {"items": [{"field1_1": 7, "field1": "named", "field3": None}]}
    }
