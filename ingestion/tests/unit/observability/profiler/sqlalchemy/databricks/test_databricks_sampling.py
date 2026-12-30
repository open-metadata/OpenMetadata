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
"""Validate Databricks sampling SQL and physical VARIANT values."""

import json
from types import SimpleNamespace
from unittest.mock import MagicMock
from uuid import uuid4

import pytest
import sqlalchemy as sa
from databricks.sqlalchemy.base import DatabricksDialect
from sqlalchemy import quoted_name
from sqlalchemy.orm import scoped_session, sessionmaker

from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType
from metadata.profiler.orm.converter.base import build_orm_col
from metadata.profiler.orm.converter.common import CommonMapTypes
from metadata.profiler.orm.registry import NOT_COMPUTE
from metadata.sampler.models import SampleConfig
from metadata.sampler.sqlalchemy.databricks.sampler import (
    DatabricksSamplerInterface,
)
from metadata.sampler.sqlalchemy.unitycatalog.sampler import UnityCatalogSamplerInterface


@pytest.mark.parametrize(
    "parent_name,expected_selection,expected_metric",
    [
        (
            "address",
            "my_schema.my_table.address AS address",
            "count(`address`.`city`)",
        ),
        (
            "Address",
            "my_schema.my_table.`Address` AS `Address`",
            "count(`Address`.`city`)",
        ),
        (
            "a`b",
            "my_schema.my_table.`a``b` AS `a``b`",
            "count(`a``b`.`city`)",
        ),
        (
            "a`.`b",
            "my_schema.my_table.`a``.``b` AS `a``.``b`",
            "count(`a``.``b`.`city`)",
        ),
    ],
)
def test_nested_field_sampling_keeps_parent_struct_in_cte(
    parent_name: str,
    expected_selection: str,
    expected_metric: str,
) -> None:
    nested_name = quoted_name(f"`{parent_name.replace('`', '``')}`.`city`", False)
    table = sa.Table(
        "my_table",
        sa.MetaData(),
        sa.Column(parent_name, sa.JSON, key=parent_name.lower()),
        sa.Column(nested_name, sa.String, key=str(nested_name).lower()),
        schema="my_schema",
    )
    sampler = object.__new__(DatabricksSamplerInterface)
    sampler.session_factory = scoped_session(sessionmaker())
    sampler.partition_details = None
    sampler.connection = MagicMock()

    sampled = sampler._base_sample_query(
        table,
        table.c[str(nested_name).lower()],
        sa.literal(1).label("random"),
    ).cte("sample_rnd")
    query = sa.select(sa.func.count(sa.literal_column(str(nested_name)))).select_from(sampled)

    compiled = str(query.compile(dialect=DatabricksDialect()))

    assert f"SELECT {expected_selection}" in compiled
    assert f"AS {nested_name}" not in compiled
    assert expected_metric in compiled


_VARIANT_VALUES = ['{"kind":"created"}', '["one","two"]', "42", "null", None]
_VARIANT_ROWS = [(i, value, f"fixture-{i}@example.com") for i, value in enumerate(_VARIANT_VALUES)]


@pytest.mark.parametrize(
    "service_type,sampler_class,catalog_type",
    [
        (DatabaseServiceType.UnityCatalog, UnityCatalogSamplerInterface, DataType.JSON),
        (DatabaseServiceType.Databricks, DatabricksSamplerInterface, DataType.JSON),
        (DatabaseServiceType.Databricks, DatabricksSamplerInterface, DataType.NULL),
    ],
)
@pytest.mark.parametrize("sample_query", [None, "SELECT id, event_payload, contact FROM events"])
def test_variant_sampling_preserves_driver_cells(service_type, sampler_class, catalog_type, sample_query):
    cursor = MagicMock()
    cursor.description = [
        (name, code, None, None, None, None, True)
        for name, code in [("id", "int"), ("event_payload", "variant"), ("contact", "string")]
    ]
    cursor.fetchall.return_value = _VARIANT_ROWS
    cursor.fetchmany.side_effect = [_VARIANT_ROWS, []]
    dbapi_connection = MagicMock()
    dbapi_connection.cursor.return_value = cursor
    engine = sa.create_engine("databricks://", creator=lambda: dbapi_connection)
    metadata = MagicMock()
    metadata.get_by_id.return_value = SimpleNamespace(name=SimpleNamespace(root="fixture"))
    entity = Table(
        id=uuid4(),
        name="events",
        serviceType=service_type,
        database={"id": uuid4(), "type": "database"},
        databaseSchema={"id": uuid4(), "type": "databaseSchema"},
        columns=[
            Column(name="id", dataType=DataType.INT),
            Column(name="event_payload", dataType=catalog_type, dataTypeDisplay="variant"),
            Column(name="contact", dataType=DataType.STRING),
        ],
    )
    connection_config = SimpleNamespace(type=service_type)
    sampler = sampler_class(
        service_connection_config=connection_config,
        ometa_client=metadata,
        entity=entity,
        sample_config=SampleConfig(),
        connection=engine,
    )
    sampler.sample_query = sample_query
    try:
        sampled = sampler.fetch_sample_data()
        assert [column.root for column in sampled.columns] == ["id", "event_payload", "contact"]
        assert sampled.rows == [list(row) for row in _VARIANT_ROWS]
        assert json.loads(sampled.model_dump_json())["rows"] == [list(row) for row in _VARIANT_ROWS]
    finally:
        sampler.session_factory.remove()
        engine.dispose()


@pytest.mark.parametrize("service_type", [DatabaseServiceType.Databricks, DatabaseServiceType.UnityCatalog])
@pytest.mark.parametrize(
    "catalog_type,display",
    [
        (DataType.JSON, "  VaRiAnT  "),
        (DataType.NULL, "  VaRiAnT  "),
        (DataType.UNKNOWN, "  VaRiAnT  "),
        (DataType.VARIANT, "  VaRiAnT  "),
        (DataType.VARIANT, None),
    ],
)
def test_variant_mapping_keeps_public_json_type(service_type, catalog_type, display):
    from databricks.sqlalchemy import DatabricksVariant

    column = build_orm_col(0, Column(name="payload", dataType=catalog_type, dataTypeDisplay=display), service_type)
    assert type(column.type) is sa.JSON
    assert isinstance(column.type.dialect_impl(DatabricksDialect()), DatabricksVariant)
    assert DataType.JSON in CommonMapTypes.map_sqa_to_om_types()[type(column.type)]
    assert type(column.type).__name__ in NOT_COMPUTE


@pytest.mark.parametrize(
    "service_type", [DatabaseServiceType.Databricks, DatabaseServiceType.UnityCatalog, DatabaseServiceType.Postgres]
)
@pytest.mark.parametrize("display", [None, "json", "JSON", "array<variant>", "variant_extension"])
def test_other_json_mapping_stays_generic(service_type, display):
    column = build_orm_col(0, Column(name="payload", dataType=DataType.JSON, dataTypeDisplay=display), service_type)
    assert type(column.type) is sa.JSON
    assert type(column.type.dialect_impl(DatabricksDialect())) is sa.JSON


def test_variant_display_does_not_override_unrelated_catalog_type_or_service():
    for service_type, data_type in [
        (DatabaseServiceType.Databricks, DataType.STRING),
        (DatabaseServiceType.Postgres, DataType.JSON),
    ]:
        column = build_orm_col(0, Column(name="payload", dataType=data_type, dataTypeDisplay="variant"), service_type)
        assert not column.type._variant_mapping
