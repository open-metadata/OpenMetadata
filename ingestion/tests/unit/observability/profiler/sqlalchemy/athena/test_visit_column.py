from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest
import sqlalchemy as sa
from pyathena.sqlalchemy.base import AthenaDialect
from pyathena.sqlalchemy.compiler import AthenaStatementCompiler

from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.profiler.interface.sqlalchemy.athena.profiler_interface import (
    AthenaProfilerInterface,
    _visit_column_with_struct_quoting,
)


@pytest.fixture
def compiler():
    mock = MagicMock()
    mock.preparer.quote_identifier.side_effect = lambda s: f'"{s}"'
    return mock


class TestVisitColumnWithStructQuoting:
    @patch("sqlalchemy.sql.compiler.SQLCompiler.visit_column")
    def test_visit_column_no_nesting(self, mock_visit_column, compiler):
        column = MagicMock()
        column.name = "customer_id"

        mock_visit_column.return_value = "customers_with_address.customer_id"
        assert _visit_column_with_struct_quoting(compiler, column) == "customers_with_address.customer_id"

        mock_visit_column.return_value = "customer_id"
        assert _visit_column_with_struct_quoting(compiler, column) == "customer_id"

    @patch("sqlalchemy.sql.compiler.SQLCompiler.visit_column")
    def test_visit_column_nesting(self, mock_visit_column, compiler):
        column = MagicMock()
        column.name = "address.street"

        mock_visit_column.return_value = 'customers_with_address."address.street"'
        assert _visit_column_with_struct_quoting(compiler, column) == 'customers_with_address."address"."street"'

        column.name = "address.geo.lat"
        mock_visit_column.return_value = 'customers_with_address."address.geo.lat"'
        assert _visit_column_with_struct_quoting(compiler, column) == 'customers_with_address."address"."geo"."lat"'

        column.name = "address.city"
        mock_visit_column.return_value = '"address.city"'
        assert _visit_column_with_struct_quoting(compiler, column) == '"address"."city"'


def test_flattened_struct_columns_compile_with_quoted_segments(monkeypatch):
    monkeypatch.setattr(AthenaStatementCompiler, "visit_column", _visit_column_with_struct_quoting)
    interface = AthenaProfilerInterface.__new__(AthenaProfilerInterface)
    interface._table = SimpleNamespace(__table__=sa.Table("customers", sa.MetaData()))
    interface.table_entity = Table.model_construct(
        columns=[
            Column(name="customer_id", dataType=DataType.INT),
            Column(
                name="address",
                dataType=DataType.STRUCT,
                children=[
                    Column(name="select", dataType=DataType.STRING),
                    Column(
                        name="geo",
                        dataType=DataType.STRUCT,
                        children=[Column(name="from", dataType=DataType.STRING)],
                    ),
                ],
            ),
        ]
    )

    original_table = interface.table_entity.model_copy(deep=True)
    for _ in range(2):
        columns = interface.get_columns()

        assert [col.name for col in columns] == ["customer_id", "address.select", "address.geo.from"]
        assert [str(col.compile(dialect=AthenaDialect())) for col in columns] == [
            "customers.customer_id",
            'customers."address"."select"',
            'customers."address"."geo"."from"',
        ]

    assert interface.table_entity.columns == original_table.columns
