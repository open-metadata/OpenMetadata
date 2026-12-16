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
"""Foreign key reflection must preserve SQL identifier boundaries."""

from types import SimpleNamespace
from unittest.mock import Mock

import pytest
from sqlalchemy.dialects.postgresql.base import PGDialect

from metadata.ingestion.source.database.common_db_source import CommonDbSourceService
from metadata.ingestion.source.database.postgres.utils import get_foreign_keys


@pytest.mark.parametrize(
    ("target", "catalog_schema", "expected_schema", "expected_table"),
    [
        ('"public.pessoa_fisica"', "public", "public", "public.pessoa_fisica"),
        ('"sales.eu".customers', "sales.eu", "sales.eu", "customers"),
        ('"sales.eu"."customer.accounts"', "sales.eu", "sales.eu", "customer.accounts"),
        ('other."customer""accounts"', "other", "other", 'customer"accounts'),
        ("other.customers", "other", "other", "customers"),
        ("customers", "public", "public", "customers"),
    ],
)
def test_foreign_key_target_preserves_identifier_boundaries(target, catalog_schema, expected_schema, expected_table):
    dialect = PGDialect()
    connection = Mock()
    connection.execute.return_value.fetchall.return_value = [
        (
            "orders_customer_fk",
            f"FOREIGN KEY (customer_id) REFERENCES {target}(id) ON DELETE CASCADE",
            catalog_schema,
            "catalog",
        )
    ]
    dialect.get_table_oid = Mock(return_value=42)

    [key] = get_foreign_keys(dialect, connection, "orders", schema="public")

    assert key["referred_schema"] == expected_schema
    assert key["referred_table"] == expected_table
    assert key["referred_columns"] == ["id"]
    assert key["constrained_columns"] == ["customer_id"]
    assert key["options"] == {"ondelete": "CASCADE"}
    assert key["referred_database"] == "catalog"


def test_foreign_key_lookup_quotes_dotted_table_and_schema_names():
    source = Mock()
    source.context.get.return_value = SimpleNamespace(database_service="svc", database="catalog")
    source.metadata.get_by_name.return_value = None
    source.metadata.list_all_entities.return_value = []

    CommonDbSourceService._prepare_foreign_constraints(
        source,
        False,
        {"referred_schema": "sales.eu", "referred_table": "customer.accounts", "referred_columns": ["id"]},
        "orders",
        "public",
        "catalog",
        [],
        add_to_global=False,
    )

    assert source.metadata.get_by_name.call_args.kwargs["fqn"] == 'svc.catalog."sales.eu"."customer.accounts"'
    assert source.metadata.list_all_entities.call_args.kwargs["params"] == {"databaseSchema": 'svc.catalog."sales.eu"'}
