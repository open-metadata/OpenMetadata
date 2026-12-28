from types import SimpleNamespace

import sqlalchemy as sa
from pyathena.sqlalchemy.base import AthenaDialect
from sqlalchemy.orm import Query, Session

from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.profiler.interface.sqlalchemy.athena.profiler_interface import AthenaProfilerInterface
from metadata.profiler.interface.sqlalchemy.profiler_interface import SQAProfilerInterface
from metadata.profiler.metrics.composed.iqr import InterQuartileRange
from metadata.profiler.metrics.hybrid.cardinality_distribution import CardinalityDistribution
from metadata.profiler.metrics.hybrid.histogram import Histogram
from metadata.profiler.metrics.static.count import Count
from metadata.profiler.metrics.static.distinct_count import DistinctCount
from metadata.profiler.metrics.static.max import Max
from metadata.profiler.metrics.static.min import Min
from metadata.profiler.metrics.static.unique_count import UniqueCount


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


class _CapturingQuery(Query):
    def first(self):
        self.session.captured_statements.append(self.statement)
        return None

    def all(self):
        self.session.captured_statements.append(self.statement)
        return []


class _AthenaSession(Session):
    def __init__(self):
        super().__init__(query_cls=_CapturingQuery)
        self.captured_statements = []

    def get_bind(self, *args, **kwargs):
        return SimpleNamespace(dialect=AthenaDialect())


def _compile_athena(statement) -> str:
    return " ".join(str(statement.compile(dialect=AthenaDialect())).split())


def _build_athena_table_and_columns():
    table = sa.Table("customers", sa.MetaData())
    interface = AthenaProfilerInterface.__new__(AthenaProfilerInterface)
    interface._table = SimpleNamespace(__table__=table)
    interface.table_entity = Table.model_construct(
        columns=[
            Column(name="a.b", dataType=DataType.STRING),
            Column(name="metric.score", dataType=DataType.INT),
            Column(
                name="home.address",
                dataType=DataType.STRUCT,
                children=[
                    Column(name="street.name", dataType=DataType.STRING),
                    Column(name="zip.code", dataType=DataType.INT),
                ],
            ),
        ]
    )
    cols = {col.name: col for col in interface.get_columns()}
    return table, cols


def test_unique_count_compiles_athena_struct_and_dotted_columns():
    table, cols = _build_athena_table_and_columns()
    session = _AthenaSession()

    struct_query = UniqueCount(cols["home.address.street.name"]).query(sample=table, session=session)
    struct_sql = _compile_athena(struct_query.statement)
    assert 'count(customers."home.address"."street.name")' in struct_sql
    assert 'GROUP BY customers."home.address"."street.name"' in struct_sql
    assert '"home.address.street.name"' not in struct_sql

    dotted_query = UniqueCount(cols["a.b"]).query(sample=table, session=session)
    dotted_sql = _compile_athena(dotted_query.statement)
    assert 'count(customers."a.b")' in dotted_sql
    assert 'GROUP BY customers."a.b"' in dotted_sql
    assert '"a"."b"' not in dotted_sql


def test_histogram_compiles_athena_struct_and_dotted_columns():
    table, cols = _build_athena_table_and_columns()
    metric_results = {
        Count.name(): 100,
        Min.name(): 1,
        Max.name(): 10,
        InterQuartileRange.name(): 3,
    }

    struct_session = _AthenaSession()
    Histogram(cols["home.address.zip.code"]).fn(sample=table, res=metric_results, session=struct_session)
    assert len(struct_session.captured_statements) == 1
    struct_sql = _compile_athena(struct_session.captured_statements[0])
    assert 'customers."home.address"."zip.code"' in struct_sql
    assert '"home.address.zip.code"' not in struct_sql
    assert "FROM customers" in struct_sql

    dotted_session = _AthenaSession()
    Histogram(cols["metric.score"]).fn(sample=table, res=metric_results, session=dotted_session)
    assert len(dotted_session.captured_statements) == 1
    dotted_sql = _compile_athena(dotted_session.captured_statements[0])
    assert 'customers."metric.score"' in dotted_sql
    assert '"metric"."score"' not in dotted_sql
    assert "FROM customers" in dotted_sql


def test_cardinality_distribution_compiles_athena_struct_and_dotted_columns():
    table, cols = _build_athena_table_and_columns()
    metric_results = {
        Count.name(): 100,
        DistinctCount.name(): 10,
    }

    struct_session = _AthenaSession()
    CardinalityDistribution(cols["home.address.street.name"]).fn(
        sample=table, res=metric_results, session=struct_session
    )
    assert len(struct_session.captured_statements) == 1
    struct_sql = _compile_athena(struct_session.captured_statements[0])
    assert 'customers."home.address"."street.name" AS category' in struct_sql
    assert 'count(customers."home.address"."street.name") AS category_count' in struct_sql
    assert 'ORDER BY COUNT(customers."home.address"."street.name") DESC' in struct_sql
    assert 'WHERE customers."home.address"."street.name" IS NOT NULL' in struct_sql
    assert 'GROUP BY customers."home.address"."street.name"' in struct_sql
    assert '"home.address.street.name"' not in struct_sql

    dotted_session = _AthenaSession()
    CardinalityDistribution(cols["a.b"]).fn(sample=table, res=metric_results, session=dotted_session)
    assert len(dotted_session.captured_statements) == 1
    dotted_sql = _compile_athena(dotted_session.captured_statements[0])
    assert 'customers."a.b" AS category' in dotted_sql
    assert 'count(customers."a.b") AS category_count' in dotted_sql
    assert 'ORDER BY COUNT(customers."a.b") DESC' in dotted_sql
    assert 'WHERE customers."a.b" IS NOT NULL' in dotted_sql
    assert 'GROUP BY customers."a.b"' in dotted_sql
    assert '"a"."b"' not in dotted_sql
