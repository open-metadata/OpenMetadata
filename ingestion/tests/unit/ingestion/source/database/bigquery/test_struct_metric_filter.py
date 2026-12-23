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
"""Catalog binary rule precedence survives BigQuery STRUCT expansion."""

from uuid import uuid4

import pytest
import sqlalchemy as sa
from sqlalchemy.orm import registry
from sqlalchemy_bigquery import STRUCT
from sqlalchemy_bigquery.base import BigQueryDialect

from metadata.generated.schema.configuration.profilerConfiguration import ProfilerConfiguration
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType
from metadata.profiler.constants import PROFILER_DATA_TYPE_KEY
from metadata.profiler.interface.sqlalchemy.bigquery.profiler_interface import BigQueryProfilerInterface
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.orm.converter.base import build_orm_col
from metadata.profiler.processor.metric_filter import MetricFilter

DEFAULTS = {"nullCount", "distinctCount"}
SERVICE = DatabaseServiceType.BigQuery


def _struct(name, children):
    return Column(name=name, dataType=DataType.STRUCT, children=children)


@pytest.fixture
def profiler():
    entity = Table(
        id=uuid4(),
        name="payloads",
        serviceType=SERVICE,
        columns=[
            Column(name="top", dataType=DataType.BYTES),
            Column(name="binary", dataType=DataType.BINARY),
            Column(name="variable", dataType=DataType.VARBINARY),
            _struct(
                "customer",
                [
                    Column(name="payload", dataType=DataType.BYTES),
                    Column(name="label", dataType=DataType.STRING),
                    Column(name="small", dataType=DataType.SMALLINT),
                    _struct("details", [Column(name="payload", dataType=DataType.BYTES)]),
                ],
            ),
            _struct("other", [Column(name="payload", dataType=DataType.STRING)]),
            _struct(
                "record.with.dot",
                [
                    _struct("child.with.dot", [Column(name="leaf.with.dot", dataType=DataType.BYTES)]),
                ],
            ),
        ],
    )
    mapper_registry = registry()
    table = sa.Table(
        "payloads",
        mapper_registry.metadata,
        *(build_orm_col(index, column, SERVICE) for index, column in enumerate(entity.columns)),
    )
    mapped = type("Payloads", (), {})
    mapper_registry.map_imperatively(mapped, table)
    interface = object.__new__(BigQueryProfilerInterface)
    interface._table = mapped
    interface.table_entity = entity
    yield interface
    mapper_registry.dispose()


def _columns(profiler):
    return {column.name: column for column in profiler.get_columns()}


def _selected(column, rules):
    metrics = [Metrics.nullCount.value, Metrics.distinctCount.value]
    metric_filter = MetricFilter(
        metrics=metrics,
        global_profiler_config=ProfilerConfiguration(metricConfiguration=rules),
        metrics_registry=Metrics,
    )
    return {
        metric.name() for metric in metric_filter.filter_column_metrics_from_global_config(metrics, column, SERVICE)
    }


@pytest.mark.parametrize("alias", [DataType.BINARY, DataType.VARBINARY])
@pytest.mark.parametrize("reverse", [False, True])
@pytest.mark.parametrize(
    "exact,expected",
    [
        ({"metrics": ["nullCount"]}, {"nullCount"}),
        ({"disabled": True, "metrics": ["nullCount"]}, set()),
        ({}, DEFAULTS),
        ({"metrics": []}, DEFAULTS),
    ],
)
def test_struct_bytes_follow_exact_rules(profiler, alias, reverse, exact, expected):
    alias_rule = {"dataType": alias, "disabled": True}
    if exact.get("disabled"):
        alias_rule = {"dataType": alias, "metrics": ["nullCount"]}
    rules = [alias_rule, {"dataType": DataType.BYTES, **exact}]
    if reverse:
        rules.reverse()
    columns = _columns(profiler)
    for name in ("top", "customer.payload", "customer.details.payload"):
        assert _selected(columns[name], rules) == expected
    alias_name = "binary" if alias == DataType.BINARY else "variable"
    assert _selected(columns[alias_name], rules) == ({"nullCount"} if exact.get("disabled") else set())


def test_catalog_matching_uses_local_names_without_mutation(profiler):
    profiler.table_entity.columns.reverse()
    for column in profiler.table_entity.columns:
        if column.children:
            column.children.reverse()
    before = profiler.table_entity.model_dump()
    columns = _columns(profiler)
    rules = [
        {"dataType": DataType.BINARY, "disabled": True},
        {"dataType": DataType.BYTES, "metrics": ["nullCount"]},
        {"dataType": DataType.STRING, "metrics": ["distinctCount"]},
    ]
    for name in ("customer.payload", "customer.details.payload", "record.with.dot.child.with.dot.leaf.with.dot"):
        assert _selected(columns[name], rules) == {"nullCount"}
    for name in ("customer.label", "other.payload"):
        assert columns[name].info == {}
        assert _selected(columns[name], rules) == {"distinctCount"}
    assert profiler.table_entity.model_dump() == before


@pytest.mark.parametrize("reverse", [False, True])
def test_struct_scalar_alias_order_is_unchanged(profiler, reverse):
    rules = [
        {"dataType": DataType.TINYINT, "disabled": True},
        {"dataType": DataType.SMALLINT, "metrics": ["nullCount"]},
    ]
    if reverse:
        rules.reverse()
    column = _columns(profiler)["customer.small"]
    assert column.info == {}
    assert _selected(column, rules) == ({"nullCount"} if reverse else set())


@pytest.mark.parametrize("missing", ["root", "child", "descendant", "empty_roots"])
@pytest.mark.parametrize("reverse", [False, True])
def test_missing_catalog_metadata_keeps_alias_fallback(profiler, missing, reverse):
    customer = profiler.table_entity.columns[3]
    path = "customer.payload"
    if missing == "root":
        profiler.table_entity.columns.remove(customer)
    elif missing == "child":
        customer.children = [child for child in customer.children if child.name.root != "payload"]
    elif missing == "descendant":
        customer.children[-1].children = None
        path = "customer.details.payload"
    else:
        profiler.table_entity.columns = []
    rules = [
        {"dataType": DataType.BINARY, "disabled": True},
        {"dataType": DataType.BYTES, "metrics": ["nullCount"]},
    ]
    if reverse:
        rules.reverse()
    column = _columns(profiler)[path]
    assert column.info == {}
    assert _selected(column, rules) == ({"nullCount"} if reverse else set())


def test_struct_leaf_sql_representation_is_preserved(profiler):
    table = profiler.table.__table__
    reference_table = sa.Table("payloads", sa.MetaData())
    references = {}

    def collect(fields, parent):
        for name, type_ in fields:
            path = f"{parent}.{name}"
            if isinstance(type_, STRUCT):
                collect(type_._STRUCT_fields, path)
            else:
                references[path] = sa.Column(path, type_)
                reference_table.append_column(references[path])

    for column in table.c:
        if isinstance(column.type, STRUCT):
            collect(column.type._STRUCT_fields, column.name)
    columns = _columns(profiler)
    dialect = BigQueryDialect()
    for name, reference in references.items():
        column = columns[name]
        assert column.type is reference.type
        assert column.table is table
        assert str(sa.select(column).compile(dialect=dialect)) == str(sa.select(reference).compile(dialect=dialect))
    assert columns["top"] is table.c.top
    assert columns["customer.payload"].info == {PROFILER_DATA_TYPE_KEY: DataType.BYTES}
