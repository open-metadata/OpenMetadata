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

from uuid import UUID

from sqlalchemy import literal
from sqlalchemy.dialects import sqlite

from metadata.profiler.orm.types.uuid import UUIDString


def test_native_uuid_result_compiles_as_string_literal():
    value = UUID("12345678-1234-5678-9abc-123456789abc")
    uuid_type = UUIDString()
    dialect = sqlite.dialect()
    result = uuid_type.process_result_value(value, dialect)

    compiled = literal(result, type_=uuid_type).compile(dialect=dialect, compile_kwargs={"literal_binds": True})

    assert str(compiled) == f"'{value}'"
