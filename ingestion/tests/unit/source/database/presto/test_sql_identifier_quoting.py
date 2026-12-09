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
Schema and table names are enumerated from Presto, so anyone with CREATE rights
there chooses them. SHOW CREATE TABLE used to inline them bare, so a name with a
`"`, `.` or `-` either failed or rewrote the statement. Each part is now quoted by
the dialect's own preparer, which doubles an embedded `"`.
"""

from pyhive.sqlalchemy_presto import PrestoDialect

from metadata.ingestion.source.database.presto.metadata import get_table_comment


class _FakeConnection:
    def __init__(self, emitted):
        self.emitted = emitted

    def execute(self, clause):
        self.emitted.append(str(clause))
        return iter(())


def test_show_create_table_quotes_schema_and_table():
    emitted = []

    get_table_comment(PrestoDialect(), _FakeConnection(emitted), "my-table", schema="sales")

    assert emitted == ['SHOW CREATE TABLE "sales"."my-table"']


def test_show_create_table_doubles_embedded_quotes():
    emitted = []

    get_table_comment(PrestoDialect(), _FakeConnection(emitted), 't" ; select 1 --', schema='s"b')

    assert emitted == ['SHOW CREATE TABLE "s""b"."t"" ; select 1 --"']


def test_show_create_table_without_schema():
    emitted = []

    get_table_comment(PrestoDialect(), _FakeConnection(emitted), "orders")

    assert emitted == ['SHOW CREATE TABLE "orders"']
