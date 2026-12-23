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

"""Regression tests for replaying binary predicates on PostgreSQL."""

from sqlalchemy import Integer, column, create_engine, select, table, text

from metadata.profiler.orm.types.custom_hex_byte_string import HexByteString
from metadata.utils.sqlalchemy_utils import compile_literal_sql


def test_inlined_binary_predicate_matches_bound_predicate(postgres_container):
    engine = create_engine(postgres_container.get_connection_url())
    try:
        with engine.begin() as conn:
            conn.execute(text("CREATE TEMP TABLE binary_literal_test (id INTEGER, payload BYTEA)"))
            conn.execute(
                text("INSERT INTO binary_literal_test VALUES (:id, :payload)"),
                [{"id": 1, "payload": b"test"}, {"id": 2, "payload": b"74657374"}],
            )
            rows = table("binary_literal_test", column("id", Integer), column("payload", HexByteString()))
            query = select(rows.c.id).where(rows.c.payload == b"test")
            inlined = compile_literal_sql(query, conn.dialect)

            assert conn.execute(query).scalars().all() == conn.execute(text(inlined)).scalars().all() == [1]
    finally:
        engine.dispose()
