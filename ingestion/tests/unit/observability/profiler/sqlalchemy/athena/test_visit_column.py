from types import SimpleNamespace

import sqlalchemy as sa
from pyathena.sqlalchemy.base import AthenaDialect

from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.profiler.interface.sqlalchemy.athena.profiler_interface import AthenaProfilerInterface
from metadata.profiler.interface.sqlalchemy.profiler_interface import SQAProfilerInterface


def test_flattened_struct_columns_compile_with_quoted_segments():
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


def test_literal_dots_are_preserved_inside_athena_identifiers(monkeypatch):
    monkeypatch.setattr(SQAProfilerInterface, "__init__", lambda self, **kwargs: None)
    interface = AthenaProfilerInterface(service_connection_config=None)
    interface._table = SimpleNamespace(__table__=sa.Table("customers", sa.MetaData()))
    interface.table_entity = Table.model_construct(
        columns=[
            Column(name="a.b", dataType=DataType.STRING),
            Column(
                name="home.address",
                dataType=DataType.STRUCT,
                children=[Column(name="street.name", dataType=DataType.STRING)],
            ),
        ]
    )

    ordinary, nested = interface.get_columns()
    dialect = AthenaDialect()
    assert str(ordinary.compile(dialect=dialect)) == 'customers."a.b"'
    assert str(nested.compile(dialect=dialect)) == 'customers."home.address"."street.name"'
    assert (
        str(nested.compile(dialect=dialect, compile_kwargs={"include_table": False})) == '"home.address"."street.name"'
    )
    query = sa.select(ordinary, nested).compile(dialect=dialect)
    assert " ".join(str(query).split()) == (
        'SELECT customers."a.b", customers."home.address"."street.name" FROM customers'
    )
    assert str(sa.column("other.name").compile(dialect=dialect)) == '"other.name"'
