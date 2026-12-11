#  Copyright 2025 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  ***/***/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Nested DQ paths retain types and compile against physical and sampled datasets."""

import uuid
from unittest.mock import MagicMock

import pandas as pd
import pytest
from databricks.sqlalchemy.base import DatabricksDialect
from pyathena.sqlalchemy.base import AthenaDialect
from sqlalchemy import Column as SAColumn
from sqlalchemy import MetaData, String, select
from sqlalchemy import Table as SATable
from sqlalchemy_bigquery import BigQueryDialect

from metadata.data_quality.interface.sqlalchemy.athena.test_suite_interface import AthenaTestSuiteInterface
from metadata.data_quality.interface.sqlalchemy.bigquery.test_suite_interface import BigQueryTestSuiteInterface
from metadata.data_quality.interface.sqlalchemy.databricks.test_suite_interface import DatabricksTestSuiteInterface
from metadata.data_quality.interface.sqlalchemy.unity_catalog.test_suite_interface import UnityCatalogTestSuiteInterface
from metadata.data_quality.validations.mixins.failed_row_sampler_mixin import SQARowSamplerMixin
from metadata.data_quality.validations.mixins.pandas_validator_mixin import PandasValidatorMixin
from metadata.data_quality.validations.mixins.sqa_validator_mixin import SQAValidatorMixin
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.profiler.orm.converter.base import find_om_column, flatten_om_columns
from metadata.profiler.processor.runner import PandasRunner


@pytest.fixture
def catalog():
    return Table(
        id=uuid.uuid4(),
        name="users",
        columns=[
            Column(
                name="address",
                dataType=DataType.STRUCT,
                children=[
                    Column(
                        name="details",
                        dataType=DataType.STRUCT,
                        children=[Column(name="select", dataType=DataType.STRING)],
                    )
                ],
            )
        ],
    )


def test_helpers_do_not_mutate_catalog(catalog):
    before = catalog.model_dump()
    leaves = flatten_om_columns(catalog.columns[0].children, "address")
    assert leaves[0].name.root == "address.details.select"
    assert find_om_column(catalog, '"address"."details"."select"').dataType == DataType.STRING
    assert find_om_column(catalog, "address.missing") is None
    assert catalog.model_dump() == before


@pytest.mark.parametrize(
    "interface,dialect,reference",
    [
        (BigQueryTestSuiteInterface, BigQueryDialect, "`address`.`details`.`select`"),
        (DatabricksTestSuiteInterface, DatabricksDialect, "`address`.`details`.`select`"),
        (UnityCatalogTestSuiteInterface, DatabricksDialect, "`address`.`details`.`select`"),
        (AthenaTestSuiteInterface, AthenaDialect, '"address"."details"."select"'),
    ],
)
@pytest.mark.parametrize("sampled", [False, True])
def test_nested_statement_compilation(catalog, interface, dialect, reference, sampled):
    physical = SATable("users", MetaData(), SAColumn("address", String))
    source = select(physical).limit(10).cte("sample") if sampled else physical
    instance = interface.__new__(interface)
    instance.table_entity = catalog
    dataset = instance._with_nested_columns(source)
    leaf = SQAValidatorMixin.get_column_from_list("address.details.select", dataset.c)
    sql = str(select(leaf).compile(dialect=dialect()))
    assert reference in sql
    assert "_om_nested_0" in sql
    assert ("sample." in sql or "`sample`." in sql) if sampled else "users" in sql
    assert catalog.columns[0].children[0].children[0].name.root == "select"


def test_pandas_rejects_nested_but_preserves_literal_dots():
    runner = PandasRunner.from_dataframe(pd.DataFrame({"address": [{"city": "Paris"}]}))
    with pytest.raises(ValueError, match="Nested column tests not supported for pandas"):
        PandasValidatorMixin.get_column_from_list("address.city", runner)
    runner = PandasRunner.from_dataframe(pd.DataFrame({"address.city": ["Paris"]}))
    assert PandasValidatorMixin.get_column_from_list("address.city", runner).name == "address.city"


def test_quoted_path_resolves_projected_leaf(catalog):
    instance = DatabricksTestSuiteInterface.__new__(DatabricksTestSuiteInterface)
    instance.table_entity = catalog
    physical = SATable("users", MetaData(), SAColumn("address", String))
    dataset = instance._with_nested_columns(physical)
    leaf = SQAValidatorMixin.get_column_from_list('"address"."details"."select"', dataset.c)
    assert leaf.info["om_nested_path"] == "address.details.select"


def test_flatten_skips_array_children():
    array = Column(name="items", dataType=DataType.ARRAY, children=[Column(name="price", dataType=DataType.INT)])
    leaves = flatten_om_columns([array], "order")
    assert [leaf.name.root for leaf in leaves] == ["order.items"]


def test_failed_row_sample_excludes_projected_leaf(catalog):
    instance = BigQueryTestSuiteInterface.__new__(BigQueryTestSuiteInterface)
    instance.table_entity = catalog
    physical = SATable("users", MetaData(), SAColumn("address", String), SAColumn("id", String))
    dataset = instance._with_nested_columns(physical)
    runner = MagicMock()
    runner.dataset = dataset
    query = runner._select_from_sample.return_value
    query.limit.return_value.all.return_value = [("value", "1")]

    class Validator(SQARowSamplerMixin):
        def filter(self):
            return {"filters": [], "or_filter": False}

    validator = Validator()
    validator.runner = runner
    columns, rows = validator._get_failed_rows_sample()
    assert columns == ["address", "id"]
    assert rows == [["value", "1"]]
    assert [col.name for col in runner._select_from_sample.call_args.args] == columns
