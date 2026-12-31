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
from contextlib import nullcontext
from types import SimpleNamespace
from unittest.mock import MagicMock

import pandas as pd
import pytest
from databricks.sqlalchemy.base import DatabricksDialect
from pyathena.sqlalchemy.base import AthenaDialect
from snowflake.sqlalchemy.parser.custom_type_parser import parse_type
from snowflake.sqlalchemy.snowdialect import SnowflakeDialect
from sqlalchemy import Column as SAColumn
from sqlalchemy import Integer, MetaData, String, create_engine, select
from sqlalchemy import Table as SATable
from sqlalchemy.dialects import postgresql
from sqlalchemy.orm import Query, Session
from sqlalchemy_bigquery import BigQueryDialect

from metadata.data_quality.api.models import TestCaseResultResponse
from metadata.data_quality.builders.validator_builder import SourceType, ValidatorBuilder
from metadata.data_quality.interface.sqlalchemy.athena.test_suite_interface import AthenaTestSuiteInterface
from metadata.data_quality.interface.sqlalchemy.bigquery.test_suite_interface import BigQueryTestSuiteInterface
from metadata.data_quality.interface.sqlalchemy.databricks.test_suite_interface import DatabricksTestSuiteInterface
from metadata.data_quality.interface.sqlalchemy.snowflake.test_suite_interface import SnowflakeTestSuiteInterface
from metadata.data_quality.interface.sqlalchemy.unity_catalog.test_suite_interface import UnityCatalogTestSuiteInterface
from metadata.data_quality.processor.test_case_runner import TestCaseRunner
from metadata.data_quality.runner.core import DataTestsRunner
from metadata.data_quality.validations.column.pandas.columnRuleLibrarySqlExpressionValidator import (
    ColumnRuleLibrarySqlExpressionValidator as PandasRuleValidator,
)
from metadata.data_quality.validations.column.pandas.columnValuesToBeAtExpectedLocation import (
    ColumnValuesToBeAtExpectedLocationValidator as PandasLocationValidator,
)
from metadata.data_quality.validations.column.sqlalchemy.columnValuesToBeAtExpectedLocation import (
    ColumnValuesToBeAtExpectedLocationValidator,
)
from metadata.data_quality.validations.mixins.failed_row_sampler_mixin import SQARowSamplerMixin
from metadata.data_quality.validations.mixins.pandas_validator_mixin import PandasValidatorMixin
from metadata.data_quality.validations.mixins.sqa_validator_mixin import SQAValidatorMixin
from metadata.generated.schema.entity.data.table import (
    Column,
    ColumnName,
    DataType,
    PartitionIntervalTypes,
    PartitionProfilerConfig,
    Table,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType
from metadata.generated.schema.tests.basic import TestCaseStatus
from metadata.generated.schema.tests.testCase import TestCase, TestCaseParameterValue
from metadata.generated.schema.tests.testDefinition import EntityType, TestDefinition, TestPlatform
from metadata.generated.schema.type.basic import FullyQualifiedEntityName, ProfileSampleType
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.staticSamplingConfig import StaticSamplingConfig
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.orm.converter.base import flatten_om_columns, resolve_column_path
from metadata.profiler.processor.runner import PandasRunner, QueryRunner
from metadata.sampler.sqlalchemy.bigquery.sampler import BigQuerySampler
from metadata.sampler.sqlalchemy.databricks.sampler import DatabricksSamplerInterface
from metadata.sampler.sqlalchemy.sampler import ORIGINAL_COLUMN_NAME, SQASampler, match_physical_columns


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
    column, depth = resolve_column_path(catalog, '"address"."details"."select"')
    assert column is not None
    assert column.dataType == DataType.STRING
    assert depth == 2
    assert resolve_column_path(catalog, "address.missing") == (None, 0)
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
    leaf_definition = flatten_om_columns(catalog.columns[0].children, "address")[0]
    dataset, _ = instance._with_nested_column(source, leaf_definition)
    leaf = SQAValidatorMixin.get_column_from_list("address.details.select", dataset.c)
    sql = str(select(leaf).compile(dialect=dialect()))
    assert reference in sql
    assert "_om_nested_0" in sql
    assert ("sample." in sql or "`sample`." in sql) if sampled else "users" in sql
    assert catalog.columns[0].children[0].children[0].name.root == "select"


@pytest.mark.parametrize("sampled", [False, True])
def test_snowflake_projects_structured_path(sampled):
    structured = parse_type('OBJECT("Mixed.Case" OBJECT("select" INTEGER))')
    physical = SATable("users", MetaData(), SAColumn("Root", structured))
    source = select(physical).limit(10).cte("subset") if sampled else physical
    instance = SnowflakeTestSuiteInterface.__new__(SnowflakeTestSuiteInterface)
    leaf = Column(name='Root."Mixed.Case".select', dataType=DataType.INT)
    dataset, alias = instance._with_nested_column(source, leaf)
    sql = str(select(dataset.c[alias]).compile(dialect=SnowflakeDialect()))
    qualifier = "subset" if sampled else "users"
    assert f'{qualifier}."Root":"Mixed.Case"."select" AS {alias}' in sql
    assert isinstance(dataset.c[alias].type, Integer)
    assert dataset.c[alias].info["om_nested_path"] == leaf.name.root


def test_pandas_rejects_nested():
    runner = PandasRunner.from_dataframe(pd.DataFrame({"address": [{"city": "Paris"}]}))
    with pytest.raises(ValueError, match="Nested column tests not supported for pandas"):
        PandasValidatorMixin.get_column_from_list("address.city", runner)


@pytest.mark.parametrize("column_path", ["address.city", '"address.city"'])
def test_pandas_resolves_flat_column_with_literal_dot(column_path):
    runner = PandasRunner.from_dataframe(pd.DataFrame({"address.city": [42]}))
    column = PandasValidatorMixin.get_column_from_list(
        f"<#E::table::service.db.schema.users::columns::{column_path}>", runner
    )
    assert column.name == "address.city"
    assert column.type == DataType.INT


@pytest.mark.parametrize(
    "name,params,values,expected",
    [
        ("columnValuesToBeNotNull", {}, ["Paris", None], [[None]]),
        ("columnValuesToBeUnique", {}, ["Paris", "Rome", "Rome"], [["Rome"], ["Rome"]]),
        ("columnValuesToBeInSet", {"allowedValues": '["Paris"]', "matchEnum": "true"}, ["Paris", "Rome"], [["Rome"]]),
        ("columnValuesToBeNotInSet", {"forbiddenValues": '["Rome"]'}, ["Paris", "Rome"], [["Rome"]]),
        ("columnValuesToMatchRegex", {"regex": "^P"}, ["Paris", "Rome"], [["Rome"]]),
        ("columnValuesToNotMatchRegex", {"forbiddenRegex": "^R"}, ["Paris", "Rome"], [["Rome"]]),
        ("columnValueLengthsToBeBetween", {"minLength": "5", "maxLength": "6"}, ["Paris", "Rome"], [["Rome"]]),
        ("columnValuesToBeBetween", {"minValue": "1", "maxValue": "3"}, [0, 1, 3, 4], [[0], [4]]),
    ],
)
def test_pandas_samples_failed_rows_for_literal_dotted_label(name, params, values, expected):
    runner = PandasRunner.from_dataframe(pd.DataFrame({"address.city": values}))
    definition = TestDefinition(
        id=uuid.uuid4(),
        name=name,
        fullyQualifiedName=name,
        validatorClass=f"{name[0].upper()}{name[1:]}Validator",
        entityType=EntityType.COLUMN,
        testPlatforms=[TestPlatform.OpenMetadata],
    )
    case = TestCase(
        name=name,
        fullyQualifiedName=f"svc.db.schema.users.{name}",
        entityLink='<#E::table::svc.db.schema.users::columns::"address.city">',
        testDefinition=EntityReference(id=definition.id.root, type="testDefinition", fullyQualifiedName=name),
        testSuite=EntityReference(id=uuid.uuid4(), type="testSuite"),
        parameterValues=[{"name": key, "value": value} for key, value in params.items()],
        computePassedFailedRowCount=True,
    )
    validator = ValidatorBuilder(runner, case, definition, SourceType.PANDAS, "COLUMN").validator
    response = TestCaseResultResponse(testCase=case, testCaseResult=validator.run_validation())
    assert response.testCaseResult.testCaseStatus == TestCaseStatus.Failed
    validator.result_with_failed_samples(response)
    sample = response.failedRowsSample
    assert sample is not None
    assert sample.model_dump()["columns"] == ["address.city"]
    assert sample.rows == expected


def test_pandas_uses_catalog_boundaries_when_flat_label_collides(catalog):
    catalog.columns.append(Column(name="address.details.select", dataType=DataType.INT))
    runner = PandasRunner.from_dataframe(
        pd.DataFrame({"address": [{"details": {"select": "nested"}}], "address.details.select": [42]})
    )
    runner.table_entity = catalog
    link = "<#E::table::svc.db.schema.users::columns::{}>"
    with pytest.raises(ValueError, match="Nested column tests not supported for pandas"):
        PandasValidatorMixin.get_column_from_list(link.format("address.details.select"), runner)

    column = PandasValidatorMixin.get_column_from_list(link.format('"address.details.select"'), runner)
    assert column.name == "address.details.select"
    assert column.type == DataType.INT


@pytest.mark.parametrize(
    "path,flat_name,reference,sql_expression,dialect",
    [
        ("address.details.select", "address.details.select", "`address.details.select`", None, DatabricksDialect),
        ("address.details.select", None, "`address`.`details`.`select`", None, DatabricksDialect),
        (
            "address.details.select",
            None,
            "`address`.`details`.`select`, `address`.`details`.`select`",
            "SELECT `{{ column_name }}`, {{ column_name }} FROM {{ table_name }}",
            DatabricksDialect,
        ),
        (
            "address.details.select",
            None,
            '"address"."details"."select", "address"."details"."select"',
            'SELECT "{{ column_name }}", {{ column_name }} FROM {{ table_name }}',
            AthenaDialect,
        ),
        ("customerid", "CustomerId", "`CustomerId`", None, DatabricksDialect),
        ("a.b", "a.b", '"a.b"', 'SELECT "{{ column_name }}" FROM {{ table_name }}', postgresql.dialect),
        (
            "a.b",
            "a.b",
            '"a.b", "a.b"',
            'SELECT "{{ column_name }}", {{ column_name }} FROM {{ table_name }}',
            postgresql.dialect,
        ),
    ],
)
def test_rule_library_builder_renders_resolved_physical_column(
    catalog, path, flat_name, reference, sql_expression, dialect
):
    if flat_name is not None:
        catalog.columns = [Column(name=flat_name, dataType=DataType.INT)]
    physical = SATable("users", MetaData(), SAColumn(flat_name or "address", String))
    definition = TestDefinition(
        id=uuid.uuid4(),
        name="customRule",
        fullyQualifiedName="customRule",
        validatorClass="ColumnRuleLibrarySqlExpressionValidator",
        entityType=EntityType.COLUMN,
        testPlatforms=[TestPlatform.OpenMetadata],
        sqlExpression=sql_expression or "SELECT {{ column_name }} FROM {{ table_name }}",
    )
    test_case = TestCase(
        name="customRule",
        fullyQualifiedName="svc.db.schema.users.customRule",
        entityLink=f"<#E::table::svc.db.schema.users::columns::{path}>",
        testDefinition=EntityReference(id=definition.id.root, type="testDefinition", fullyQualifiedName="customRule"),
        testSuite=EntityReference(id=uuid.uuid4(), type="testSuite"),
    )
    metadata = MagicMock()
    metadata.get_by_name.return_value = definition
    session = MagicMock()
    session.connection.return_value.dialect = dialect()
    session.connection.return_value.get_execution_options.return_value = {}
    validator = _interface(catalog, physical, metadata, session)._get_validator_builder(test_case, "COLUMN").validator
    validator.runtime_params = SimpleNamespace(test_definition=definition)

    sql, _ = validator.compile_sql_expression(validator.get_column_name(), validator.get_table_name())

    assert sql == f"SELECT {reference} FROM users"


@pytest.mark.parametrize("column_path", ["address.city", '"address.city"'])
@pytest.mark.parametrize("expression", ["{{ column_name }} < 0", "`{{ column_name }}` < 0"])
def test_pandas_rule_library_queries_literal_dotted_label(catalog, column_path, expression, monkeypatch):
    catalog.columns = [Column(name="address.city", dataType=DataType.INT)]
    runner = PandasRunner.from_dataframe(pd.DataFrame({"address.city": [-1, 1]}))
    runner.table_entity = catalog
    definition = TestDefinition(
        id=uuid.uuid4(),
        name="customRule",
        fullyQualifiedName="customRule",
        entityType=EntityType.COLUMN,
        testPlatforms=[TestPlatform.OpenMetadata],
        sqlExpression=expression,
    )
    test_case = TestCase(
        name="customRule",
        fullyQualifiedName="svc.db.schema.users.customRule",
        entityLink=f"<#E::table::svc.db.schema.users::columns::{column_path}>",
        testDefinition=EntityReference(id=definition.id.root, type="testDefinition"),
        testSuite=EntityReference(id=uuid.uuid4(), type="testSuite"),
    )
    validator = PandasRuleValidator(runner, test_case, 0)
    runtime_params = SimpleNamespace(
        test_definition=definition,
        conn_config=SimpleNamespace(config=SimpleNamespace(type=DatabaseServiceType.Datalake)),
    )
    monkeypatch.setattr(validator, "get_runtime_parameters", lambda _: runtime_params)

    result = validator.run_validation()

    assert result.testCaseStatus == TestCaseStatus.Failed
    assert result.testResultValue[0].value == "1"


def test_quoted_path_resolves_projected_leaf(catalog):
    instance = DatabricksTestSuiteInterface.__new__(DatabricksTestSuiteInterface)
    instance.table_entity = catalog
    physical = SATable("users", MetaData(), SAColumn("address", String))
    leaf_definition = flatten_om_columns(catalog.columns[0].children, "address")[0]
    dataset, _ = instance._with_nested_column(physical, leaf_definition)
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
    leaf_definition = flatten_om_columns(catalog.columns[0].children, "address")[0]
    dataset, _ = instance._with_nested_column(physical, leaf_definition)
    runner = MagicMock()
    runner.dataset = dataset
    runner.raw_dataset = physical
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


@pytest.mark.parametrize(
    "path,expected,expected_type",
    [
        ("address.city", "city", DataType.STRING),
        ("ADDRESS.city", "city", DataType.STRING),
        ("address.City", "City", DataType.INT),
        ('"address.city"', None, DataType.INT),
    ],
)
def test_compatible_column_is_the_one_used_by_sql_validator(path, expected, expected_type):
    catalog = Table(
        id=uuid.uuid4(),
        name="users",
        serviceType=DatabaseServiceType.Databricks,
        columns=[
            Column(name="address.city", dataType=DataType.INT),
            Column(
                name="address",
                dataType=DataType.STRUCT,
                children=[
                    Column(name="stale", dataType=DataType.INT),
                    Column(name="City", dataType=DataType.INT),
                    Column(name="city", dataType=DataType.STRING),
                ],
            ),
        ],
    )
    physical = SATable(
        "users",
        MetaData(),
        SAColumn("address", String),
        SAColumn("address.city", Integer),
        SAColumn("stale_sibling", String),
        SAColumn("region", String),
    )
    definition = TestDefinition(
        id=uuid.uuid4(),
        name="columnValuesToBeNotNull",
        fullyQualifiedName="columnValuesToBeNotNull",
        validatorClass="ColumnValuesToBeNotNullValidator",
        entityType=EntityType.COLUMN,
        testPlatforms=[TestPlatform.OpenMetadata],
        supportedDataTypes=[expected_type],
    )
    metadata = MagicMock()
    metadata.get_by_id.return_value = metadata.get_by_name.return_value = definition
    test_case = MagicMock()
    test_case.dimensionColumns = ["region"]
    test_case.entityLink.root = f"<#E::table::svc.db.schema.users::columns::{path}>"
    test_case.testDefinition = EntityReference(
        id=definition.id.root, type="testDefinition", fullyQualifiedName=definition.fullyQualifiedName.root
    )
    processor = TestCaseRunner.__new__(TestCaseRunner)
    processor.metadata = metadata
    processor.status = MagicMock()
    assert processor.filter_incompatible_test_cases(catalog, [test_case]) == [test_case]

    interface = _interface(catalog, physical, metadata, MagicMock())
    validator = interface._get_validator_builder(test_case, "COLUMN").validator
    column = validator.get_column()
    sql = str(select(column).compile(dialect=DatabricksDialect()))
    assert "stale" not in sql
    if expected is None:
        assert column is physical.c["address.city"]
        assert validator.runner.dataset is physical
    else:
        assert validator.get_column("region").table is validator.runner.dataset
        assert column.info["om_nested_path"] == f"address.{expected}"
        assert f"`address`.`{expected}`" in sql
    assert interface.runner.dataset is physical


def _interface(catalog, physical, metadata, session):
    interface = DatabricksTestSuiteInterface.__new__(DatabricksTestSuiteInterface)
    interface.ometa_client = metadata
    interface.table_entity = catalog
    interface.source_type = SourceType.SQL
    interface.validator_builder_class = ValidatorBuilder
    interface.sampler = MagicMock(
        execution_source=None,
        _resolve_sample_config=None,
        partition_details=None,
        sample_query=None,
        applies_sampling=False,
    )
    interface.sampler.get_dataset.return_value = interface.sampler.raw_dataset = physical
    interface.session = session
    interface.table_partition_config = interface.table_sample_query = None
    interface._runner = interface._create_runner()
    return interface


def test_table_test_runs_with_a_stale_nested_leaf(catalog):
    catalog = catalog.model_copy(update={"fullyQualifiedName": FullyQualifiedEntityName("svc.db.schema.users")})
    catalog.serviceType = DatabaseServiceType.Databricks
    physical = SATable("users", MetaData(), SAColumn("address", String))
    definition = TestDefinition(
        id=uuid.uuid4(),
        name="tableRowCountToEqual",
        fullyQualifiedName="tableRowCountToEqual",
        validatorClass="TableRowCountToEqualValidator",
        entityType=EntityType.TABLE,
        testPlatforms=[TestPlatform.OpenMetadata],
    )
    test_case = TestCase(
        name="rowCount",
        fullyQualifiedName="svc.db.schema.users.rowCount",
        entityLink="<#E::table::svc.db.schema.users>",
        testDefinition=EntityReference(
            id=definition.id.root, type="testDefinition", fullyQualifiedName=definition.fullyQualifiedName.root
        ),
        testSuite=EntityReference(id=uuid.uuid4(), type="testSuite"),
        parameterValues=[TestCaseParameterValue(name="value", value="1")],
    )
    metadata = MagicMock()
    metadata.get_by_id.return_value = metadata.get_by_name.return_value = definition
    processor = TestCaseRunner.__new__(TestCaseRunner)
    processor.metadata = metadata
    processor.status = MagicMock()
    assert processor.filter_incompatible_test_cases(catalog, [test_case]) == [test_case]

    engine = create_engine("sqlite://")
    physical.metadata.create_all(engine)
    with Session(engine) as session:
        session.execute(physical.insert().values(address="no structured fields in this source"))
        interface = _interface(catalog, physical, metadata, session)
        interface.service_connection_config = None
        interface.sample_data_config = None
        result = processor._run_test_case(test_case, DataTestsRunner(interface))

    assert result.testCaseResult.testCaseStatus == TestCaseStatus.Success


def test_nested_metric_counts_each_sampled_row_once(catalog, monkeypatch):
    leaf_name = "address.details.select"
    physical = SATable("users", MetaData(), SAColumn(leaf_name, String), SAColumn("1region", String))
    definition = TestDefinition(
        id=uuid.uuid4(),
        name="columnValuesToBeNotNull",
        fullyQualifiedName="columnValuesToBeNotNull",
        validatorClass="ColumnValuesToBeNotNullValidator",
        entityType=EntityType.COLUMN,
        testPlatforms=[TestPlatform.OpenMetadata],
    )
    test_case = TestCase(
        name="notNull",
        dimensionColumns=["1region"],
        fullyQualifiedName="svc.db.schema.users.notNull",
        entityLink=f"<#E::table::svc.db.schema.users::columns::{leaf_name}>",
        testDefinition=EntityReference(
            id=definition.id.root, type="testDefinition", fullyQualifiedName=definition.name.root
        ),
        testSuite=EntityReference(id=uuid.uuid4(), type="testSuite"),
    )
    metadata = MagicMock()
    metadata.get_by_name.return_value = definition
    engine = create_engine("sqlite://")
    physical.metadata.create_all(engine)
    with Session(engine) as session:
        session.execute(physical.insert(), [{leaf_name: None, "1region": "EU"}, {leaf_name: "value", "1region": "EU"}])
        sample = select(physical.c[leaf_name], physical.c["1region"].label("_1region")).cte("sample")
        sample.c._1region.info[ORIGINAL_COLUMN_NAME] = "1region"
        interface = _interface(catalog, sample, metadata, session)
        # SQLite has no STRUCT syntax. Read the stored leaf through a quoted identifier.
        monkeypatch.setattr(interface, "_nested_column", lambda leaf: SAColumn(leaf.name.root, String, quote=True))
        validator = interface._get_validator_builder(test_case, "COLUMN").validator

        assert validator._run_results(Metrics.nullCount, validator.get_column()) == 1
        assert validator.fetch_failed_rows_sample().rows == [[None, "EU"]]
        results = validator._run_dimensional_validation()
        assert len(results) == 1
        assert results[0].failedRows == 1
        assert results[0].dimensionValues[0].name == "1region"
        assert validator._run_results(Metrics.nullCount, validator.get_column()) == 1


def test_pandas_location_reads_literal_dotted_reference():
    runner = PandasRunner.from_dataframe(pd.DataFrame({"address.city": ["Paris"], "lat": [49], "lon": [2]}))
    case = TestCase(
        name="location",
        entityLink='<#E::table::svc.db.schema.users::columns::"address.city">',
        testDefinition=EntityReference(id=uuid.uuid4(), type="testDefinition"),
        testSuite=EntityReference(id=uuid.uuid4(), type="testSuite"),
    )
    validator = PandasLocationValidator(runner, case, 0)
    reference = '"address.city"'
    row = next(validator._fetch_data([reference, "lat", "lon"]))
    assert (row[reference], row["lat"], row["lon"]) == ("Paris", 49, 2)


def test_nested_location_fetches_reference_and_coordinates(catalog, monkeypatch):
    catalog.columns[0].children = [Column(name="city", dataType=DataType.STRING)]
    physical = SATable(
        "users",
        MetaData(),
        SAColumn("address.city", String),
        SAColumn("lat", Integer),
        SAColumn("lon", Integer),
        SAColumn("region", String),
        SAColumn("unrelated", String),
    )
    case = TestCase(
        name="location",
        entityLink="<#E::table::svc.db.schema.users::columns::address.city>",
        testDefinition=EntityReference(
            id=uuid.uuid4(), type="testDefinition", fullyQualifiedName="columnValuesToBeAtExpectedLocation"
        ),
        testSuite=EntityReference(id=uuid.uuid4(), type="testSuite"),
        dimensionColumns=["region"],
        parameterValues=[
            {"name": "latitudeColumnName", "value": "lat"},
            {"name": "longitudeColumnName", "value": "lon"},
        ],
    )
    engine = create_engine("sqlite://")
    physical.metadata.create_all(engine)
    with Session(engine) as session:
        session.execute(physical.insert(), [{"address.city": "Paris", "lat": 49, "lon": 2, "region": "EU"}])
        interface = _interface(catalog, physical, MagicMock(), session)
        monkeypatch.setattr(interface, "_nested_column", lambda leaf: SAColumn(leaf.name.root, String, quote=True))
        runner = interface._runner_for_test(case, "COLUMN")
        validator = ColumnValuesToBeAtExpectedLocationValidator(runner, case, 0)
        assert "unrelated" not in runner.dataset.c
        assert list(validator._fetch_data(["region", "address.city", "lon", "lat"])) == [
            {"region": "EU", "address.city": "Paris", "lon": 2, "lat": 49}
        ]


def test_bigquery_inspection_uses_execution_project_and_nested_path(catalog, monkeypatch):
    physical = SATable("users", MetaData(), SAColumn("address", String), schema="sales")
    instance = BigQueryTestSuiteInterface.__new__(BigQueryTestSuiteInterface)
    leaf = flatten_om_columns(catalog.columns[0].children, "address")[0]
    dataset, alias = instance._with_nested_column(physical, leaf)
    bind = MagicMock(dialect=BigQueryDialect())
    bind.get_execution_options.return_value = {"schema_translate_map": {"sales": "target.sales"}}

    class Validator(SQARowSamplerMixin):
        def filter(self):
            return self.runner.dataset.c[alias].is_(None)

    with Session() as session:
        monkeypatch.setattr(session, "get_bind", lambda: bind)
        monkeypatch.setattr(
            session,
            "connection",
            MagicMock(side_effect=AssertionError("inspection compilation must not check out a connection")),
        )
        monkeypatch.setattr(Query, "all", lambda _: [("bad",)])
        validator = Validator()
        validator.runner = QueryRunner(session=session, dataset=dataset, raw_dataset=physical)
        assert validator._get_failed_rows_sample() == (["address"], [["bad"]])
        assert "`address`.`details`.`select`" in validator._inspection_query
        assert "target" in validator._inspection_query
        assert "__[SCHEMA_" not in validator._inspection_query


def test_bigquery_nested_partition_alias_collision(catalog):
    physical = SATable(
        "users",
        MetaData(),
        SAColumn("1address", String),
        SAColumn("_1address", String),
        SAColumn("1region", String),
        SAColumn("_1region", String),
        SAColumn("id", Integer),
    )
    sampler = BigQuerySampler.__new__(BigQuerySampler)
    sampler._table = SimpleNamespace(__table__=physical, __tablename__="users")
    sampler.partition_details = PartitionProfilerConfig(
        enablePartitioning=True,
        partitionColumnName="id",
        partitionIntervalType=PartitionIntervalTypes.COLUMN_VALUE,
        partitionValues=["1"],
    )
    sampled = sampler._partitioned_table()
    instance = BigQueryTestSuiteInterface.__new__(BigQueryTestSuiteInterface)
    leaf = flatten_om_columns(catalog.columns[0].children, "1address")[0]
    dataset, alias = instance._with_nested_column(sampled, leaf, ["1region"])
    dimension = SQAValidatorMixin.get_column_from_list("1region", dataset.c)
    assert SQAValidatorMixin.get_column_from_list("1region", sampled.c).name == "_1region_1"
    assert SQAValidatorMixin.get_column_from_list("_1region", sampled.c).name == "_1region"
    sql = str(select(dataset.c[alias], dimension).group_by(dimension).compile(dialect=BigQueryDialect()))
    assert dimension.name == "_1region_1"
    assert "`_1region_1`" in sql.rsplit("GROUP BY", maxsplit=1)[-1]
    assert "`_1address_1`.`details`.`select`" in sql
    assert dataset.c[alias].info["om_nested_path"] == "1address.details.select"


@pytest.mark.parametrize("real_random", [False, True])
def test_failed_row_sample_uses_physical_lineage(catalog, monkeypatch, real_random):
    physical = SATable("users", MetaData(), SAColumn("address", String), SAColumn("id", Integer))
    if real_random:
        physical.append_column(SAColumn("random", Integer))
    engine = create_engine("sqlite://")
    physical.metadata.create_all(engine)
    with Session(engine) as session:
        values = {"address": "bad", "id": 1}
        if real_random:
            values["random"] = 42
        session.execute(physical.insert(), values)
        sampler = DatabricksSamplerInterface.__new__(DatabricksSamplerInterface)
        sampler._table = SimpleNamespace(__table__=physical, __tablename__="users")
        sampler.partition_details = None
        sampler.sample_config = SimpleNamespace(randomizedSample=False)
        sampler.session_factory = lambda: nullcontext(session)
        sampled = sampler.get_sample_query(
            StaticSamplingConfig(profileSample=100, profileSampleType=ProfileSampleType.PERCENTAGE)
        )
        sample = select(sampled.c.address.label("renamed"), *list(sampled.c)[1:]).cte()
        instance = DatabricksTestSuiteInterface.__new__(DatabricksTestSuiteInterface)
        monkeypatch.setattr(instance, "_nested_column", lambda leaf: SAColumn("renamed", String))
        leaf = flatten_om_columns(catalog.columns[0].children, "address")[0]
        dataset, alias = instance._with_nested_column(sample, leaf)

        class Validator(SQARowSamplerMixin):
            def filter(self):
                return self.runner.dataset.c[alias] == "bad"

        validator = Validator()
        validator.runner = QueryRunner(session=session, dataset=dataset, raw_dataset=physical)
        columns, rows = validator._get_failed_rows_sample()
        assert validator.runner.dataset is dataset
        assert columns == list(values)
        assert rows == [list(values.values())]


def test_missing_dimension_does_not_match_synthetic_nested_alias(catalog):
    catalog.columns[0].children = [Column(name="city", dataType=DataType.STRING)]
    physical = SATable("users", MetaData(), SAColumn("address", String))
    definition = TestDefinition(
        id=uuid.uuid4(),
        name="columnValuesToBeNotNull",
        fullyQualifiedName="columnValuesToBeNotNull",
        validatorClass="ColumnValuesToBeNotNullValidator",
        entityType=EntityType.COLUMN,
        testPlatforms=[TestPlatform.OpenMetadata],
    )
    test_case = TestCase(
        name="notNull",
        dimensionColumns=["_om_nested_0"],
        fullyQualifiedName="svc.db.schema.users.notNull",
        entityLink="<#E::table::svc.db.schema.users::columns::address.city>",
        testDefinition=EntityReference(
            id=definition.id.root, type="testDefinition", fullyQualifiedName=definition.name.root
        ),
        testSuite=EntityReference(id=uuid.uuid4(), type="testSuite"),
    )
    metadata = MagicMock()
    metadata.get_by_name.return_value = definition
    interface = _interface(catalog, physical, metadata, MagicMock())
    validator = interface._get_validator_builder(test_case, "COLUMN").validator

    assert validator.get_column().name == "_om_nested_0"
    assert validator.get_column().info["om_nested_path"] == "address.city"
    assert validator.runner.dimension_names == {}
    with pytest.raises(ValueError, match="Cannot find column _om_nested_0"):
        validator.get_column("_om_nested_0")
    assert validator.are_dimension_columns_valid() is False


def test_real_source_column_named_om_nested_0_works_as_dimension(catalog, monkeypatch):
    catalog.columns[0].children = [Column(name="city", dataType=DataType.STRING)]
    physical = SATable("users", MetaData(), SAColumn("address.city", String), SAColumn("_om_nested_0", String))
    definition = TestDefinition(
        id=uuid.uuid4(),
        name="columnValuesToBeNotNull",
        fullyQualifiedName="columnValuesToBeNotNull",
        validatorClass="ColumnValuesToBeNotNullValidator",
        entityType=EntityType.COLUMN,
        testPlatforms=[TestPlatform.OpenMetadata],
    )
    test_case = TestCase(
        name="notNull",
        dimensionColumns=["_om_nested_0"],
        fullyQualifiedName="svc.db.schema.users.notNull",
        entityLink="<#E::table::svc.db.schema.users::columns::address.city>",
        testDefinition=EntityReference(
            id=definition.id.root, type="testDefinition", fullyQualifiedName=definition.name.root
        ),
        testSuite=EntityReference(id=uuid.uuid4(), type="testSuite"),
    )
    metadata = MagicMock()
    metadata.get_by_name.return_value = definition
    engine = create_engine("sqlite://")
    physical.metadata.create_all(engine)
    with Session(engine) as session:
        session.execute(
            physical.insert(),
            [{"address.city": None, "_om_nested_0": "EU"}, {"address.city": "Paris", "_om_nested_0": "US"}],
        )
        interface = _interface(catalog, physical, metadata, session)
        monkeypatch.setattr(interface, "_nested_column", lambda leaf: SAColumn(leaf.name.root, String, quote=True))
        validator = interface._get_validator_builder(test_case, "COLUMN").validator

        assert validator.get_column().name == "_om_nested_0_"
        assert validator.get_column("_om_nested_0").name == "_om_nested_0"
        assert "om_nested_path" not in validator.get_column("_om_nested_0").info
        assert validator.are_dimension_columns_valid() is True
        results = validator._run_dimensional_validation()
        assert {r.dimensionValues[0].value: r.failedRows for r in results} == {"EU": 1, "US": 0}
        assert all(r.dimensionValues[0].name == "_om_nested_0" for r in results)


def test_encoded_aliased_dimension_reports_decoded_catalog_name(catalog, monkeypatch):
    leaf_name = "address.details.select"
    physical = SATable("users", MetaData(), SAColumn(leaf_name, String), SAColumn("1region::eu", String))
    definition = TestDefinition(
        id=uuid.uuid4(),
        name="columnValuesToBeNotNull",
        fullyQualifiedName="columnValuesToBeNotNull",
        validatorClass="ColumnValuesToBeNotNullValidator",
        entityType=EntityType.COLUMN,
        testPlatforms=[TestPlatform.OpenMetadata],
    )
    test_case = TestCase(
        name="notNull",
        dimensionColumns=["1region__reserved__colon__eu"],
        fullyQualifiedName="svc.db.schema.users.notNull",
        entityLink=f"<#E::table::svc.db.schema.users::columns::{leaf_name}>",
        testDefinition=EntityReference(
            id=definition.id.root, type="testDefinition", fullyQualifiedName=definition.name.root
        ),
        testSuite=EntityReference(id=uuid.uuid4(), type="testSuite"),
    )
    metadata = MagicMock()
    metadata.get_by_name.return_value = definition
    engine = create_engine("sqlite://")
    physical.metadata.create_all(engine)
    with Session(engine) as session:
        session.execute(
            physical.insert(),
            [{leaf_name: None, "1region::eu": "north"}, {leaf_name: "Paris", "1region::eu": "north"}],
        )
        sample = select(physical.c[leaf_name], physical.c["1region::eu"].label("_1region_eu")).cte("sample")
        sample.c._1region_eu.info[ORIGINAL_COLUMN_NAME] = "1region::eu"
        interface = _interface(catalog, sample, metadata, session)
        monkeypatch.setattr(interface, "_nested_column", lambda leaf: SAColumn(leaf.name.root, String, quote=True))
        validator = interface._get_validator_builder(test_case, "COLUMN").validator

        assert validator.runner.dimension_names == {"_1region_eu": "1region::eu"}
        results = validator._run_dimensional_validation()
        assert len(results) == 1
        assert results[0].dimensionValues[0].name == "1region::eu"


def test_sqa_sampler_uses_linear_proxy_lookup_and_wraps_column_names():
    physical = SATable(
        "users",
        MetaData(),
        SAColumn("1region", String),
        SAColumn("random", Integer),
        *[SAColumn(f"c{i}", Integer) for i in range(20)],
    )
    engine = create_engine("sqlite://")
    physical.metadata.create_all(engine)
    with Session(engine) as session:
        row = {"1region": "EU", "random": 7, **{f"c{i}": i for i in range(20)}}
        session.execute(physical.insert(), [row])
        sampled = select(
            physical.c["1region"].label("_1region"),
            physical.c["random"],
            *[physical.c[f"c{i}"] for i in range(20)],
            select(physical.c["random"]).scalar_subquery().label("random_"),
        ).cte("sampled")
        sampled.c._1region.info[ORIGINAL_COLUMN_NAME] = "1region"

        matched = match_physical_columns(sampled.c, physical.c)
        assert [phys.name for _, phys in matched] == ["1region", "random", *(f"c{i}" for i in range(20))]

        sampler = SQASampler.__new__(SQASampler)
        sampler._table = physical
        sampler.sample_query = None
        sampler.partition_details = None
        sampler.sample_limit = 5
        sampler.sample_config = SimpleNamespace(maxArrayElements=10)
        sampler.session_factory = lambda: nullcontext(session)
        sampler.get_dataset = lambda column=None, **__: sampled

        table_data = sampler.fetch_sample_data([physical.c["1region"], physical.c["random"]])
        assert all(isinstance(col, ColumnName) for col in table_data.columns)
        assert [col.root for col in table_data.columns] == ["1region", "random"]
        assert table_data.rows == [["EU", 7]]
