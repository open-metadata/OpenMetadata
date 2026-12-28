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
"""Foreign key reflection must split the referred table on unquoted dots only."""

from types import SimpleNamespace
from unittest.mock import MagicMock

import pytest
from sqlalchemy.dialects.postgresql.base import PGDialect

from metadata.ingestion.source.database.postgres.utils import get_foreign_keys


def _reflect(condef: str, schema: str | None = "public", target_schema: str = "public") -> dict:
    dialect = PGDialect()
    fake_self = SimpleNamespace(
        identifier_preparer=dialect.identifier_preparer,
        default_schema_name="public",
        get_table_oid=lambda *_args, **_kwargs: 1,
    )
    connection = MagicMock()
    connection.execute.return_value.fetchall.return_value = [("fk_child_parent", condef, target_schema, "db")]
    (fkey,) = get_foreign_keys(fake_self, connection, "child", schema=schema)
    return fkey


@pytest.mark.parametrize(
    ("condef", "referred_schema", "referred_table"),
    [
        ("FOREIGN KEY (parent_id) REFERENCES parent(id)", "public", "parent"),
        ("FOREIGN KEY (parent_id) REFERENCES sales.parent(id)", "sales", "parent"),
        ('FOREIGN KEY (parent_id) REFERENCES "Sales"."Parent"(id)', "Sales", "Parent"),
        ('FOREIGN KEY (parent_id) REFERENCES "public.pessoa_fisica"(id)', "public", "public.pessoa_fisica"),
        ('FOREIGN KEY (parent_id) REFERENCES "my.schema"."my.table"(id)', "my.schema", "my.table"),
        ('FOREIGN KEY (parent_id) REFERENCES sales."a""b.c"(id)', "sales", 'a"b.c'),
    ],
)
def test_referred_table_with_dots_inside_quotes(condef, referred_schema, referred_table):
    fkey = _reflect(condef, target_schema=referred_schema)

    assert fkey["referred_schema"] == referred_schema
    assert fkey["referred_table"] == referred_table
    assert fkey["referred_columns"] == ["id"]
    assert fkey["constrained_columns"] == ["parent_id"]


@pytest.mark.parametrize(("schema", "expected"), [("other", "public"), (None, None)])
def test_target_schema_omitted_from_constraint_definition(schema, expected):
    fkey = _reflect("FOREIGN KEY (parent_id) REFERENCES parent(id)", schema=schema)

    assert fkey["referred_schema"] == expected


def test_options_after_quoted_dotted_table_are_kept():
    fkey = _reflect('FOREIGN KEY (a, b) REFERENCES "public.parent"(x, y) ON DELETE CASCADE DEFERRABLE')

    assert fkey["referred_table"] == "public.parent"
    assert fkey["referred_columns"] == ["x", "y"]
    assert fkey["constrained_columns"] == ["a", "b"]
    assert fkey["options"] == {"ondelete": "CASCADE", "deferrable": True}
