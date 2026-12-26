from unittest.mock import Mock, patch
from uuid import uuid4

import pytest
from sqlalchemy import Column as SAColumn
from sqlalchemy import MetaData, String, column, create_engine, select
from sqlalchemy.dialects import mssql, postgresql
from sqlalchemy.engine import make_url
from sqlalchemy.orm import DeclarativeBase

from metadata.data_quality.validations.runtime_param_setter.base_diff_params_setter import (
    BaseTableParameter,
)
from metadata.data_quality.validations.runtime_param_setter.table_diff_params_setter import (
    TableDiffParamsSetter,
)
from metadata.generated.schema.entity.data.table import (
    Column,
    ColumnName,
    DataType,
    PartitionIntervalTypes,
    PartitionProfilerConfig,
    Table,
)
from metadata.generated.schema.entity.services.connections.database.common.basicAuth import (
    BasicAuth,
)
from metadata.generated.schema.entity.services.connections.database.mysqlConnection import (
    MysqlConnection,
)
from metadata.generated.schema.entity.services.connections.database.postgresConnection import (
    PostgresConnection,
)
from metadata.generated.schema.entity.services.connections.database.snowflakeConnection import (
    SnowflakeConnection,
)
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseConnection,
    DatabaseService,
    DatabaseServiceType,
)
from metadata.generated.schema.tests.testCase import TestCase, TestCaseParameterValue
from metadata.generated.schema.type.basic import EntityLink
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.connections.session import create_and_bind_session
from metadata.sampler.sqlalchemy.sampler import SQASampler

MOCK_TABLE = Table(
    id=uuid4(),
    name="user",
    databaseSchema=EntityReference(id=uuid4(), type="databaseSchema", name="name"),
    columns=[
        Column(
            name=ColumnName("id"),
            dataType=DataType.INT,
        ),
    ],
)
SERVICE_CONNECTION_CONFIG = MysqlConnection(
    username="test",
    authType=BasicAuth(
        password="test",
    ),
    hostPort="localhost:5432",
    databaseSchema="schema",
)


@pytest.mark.parametrize(
    "input,expected",
    [
        (
            DatabaseService(
                id="85811038-099a-11ed-861d-0242ac120002",
                name="postgres",
                connection=DatabaseConnection(
                    config=PostgresConnection(
                        username="test",
                        authType=BasicAuth(
                            password="test",
                        ),
                        hostPort="localhost:5432",
                        database="dvdrental",
                    )
                ),
                serviceType=DatabaseServiceType.Postgres,
            ),
            "postgresql://test:test@localhost:5432/database",
        ),
        (
            DatabaseService(
                id="85811038-099a-11ed-861d-0242ac120002",
                name="mysql",
                connection=DatabaseConnection(config=SERVICE_CONNECTION_CONFIG),
                serviceType=DatabaseServiceType.Mysql,
            ),
            "mysql://test:test@localhost:5432/schema",
        ),
        (
            DatabaseService(
                id="85811038-099a-11ed-861d-0242ac120002",
                name="snowflake",
                connection=DatabaseConnection(
                    config=SnowflakeConnection(
                        username="test",
                        password="test",
                        account="sf-account",
                        database="dvdrental",
                        warehouse="SF_DH",
                    )
                ),
                serviceType=DatabaseServiceType.Postgres,
            ),
            "snowflake://test:test@sf-account/database/schema?account=sf-account&warehouse=SF_DH",
        ),
        pytest.param(
            DatabaseService(
                id="85811038-099a-11ed-861d-0242ac120002",
                name="postgres_special_chars",
                connection=DatabaseConnection(
                    config=PostgresConnection(
                        username="test",
                        authType=BasicAuth(
                            password="pass]word[test",
                        ),
                        hostPort="localhost:5432",
                        database="dvdrental",
                    )
                ),
                serviceType=DatabaseServiceType.Postgres,
            ),
            "postgresql://test:pass%5Dword%5Btest@localhost:5432/database",
            id="postgres_special_chars_in_password",
        ),
        pytest.param(
            DatabaseService(
                id="85811038-099a-11ed-861d-0242ac120002",
                name="mysql_special_chars",
                connection=DatabaseConnection(
                    config=MysqlConnection(
                        username="test",
                        authType=BasicAuth(
                            password="p@ss]w#rd!",
                        ),
                        hostPort="localhost:3306",
                        databaseSchema="schema",
                    )
                ),
                serviceType=DatabaseServiceType.Mysql,
            ),
            "mysql://test:p%40ss%5Dw%23rd%21@localhost:3306/schema",
            id="mysql_special_chars_in_password",
        ),
    ],
)
def test_get_data_diff_url(input, expected):
    assert expected == BaseTableParameter().get_data_diff_url(input, "service.database.schema.table")


@pytest.mark.parametrize(
    "input,expected",
    [
        (
            PartitionProfilerConfig(
                enablePartitioning=False,
            ),
            "",
        ),
        (
            PartitionProfilerConfig(
                enablePartitioning=True,
                partitionIntervalType=PartitionIntervalTypes.COLUMN_VALUE,
                partitionColumnName="my_column",
                partitionValues=["foo", "bar"],
            ),
            "(my_column IN ('foo', 'bar'))",
        ),
    ],
)
def test_partitioned_where_clause(input, expected):
    engine = create_engine("sqlite://")
    session = create_and_bind_session(engine)
    metadata_obj = MetaData()

    class Base(DeclarativeBase):
        metadata = metadata_obj

    class MyTable(Base):
        __tablename__ = "customer"
        id = SAColumn(String(30), primary_key=True)
        my_column = SAColumn(String(30))

    metadata_obj.create_all(engine)

    with (
        patch.object(SQASampler, "get_client", return_value=session),
        patch.object(SQASampler, "build_table_orm", return_value=MyTable),
    ):
        mock_sampler = SQASampler(
            service_connection_config=SERVICE_CONNECTION_CONFIG,
            ometa_client=Mock(),
            entity=Mock(),
        )
        mock_sampler.partition_details = input
        setter = TableDiffParamsSetter(None, None, MOCK_TABLE, mock_sampler)
        test_case = TestCase(
            name="test",
            testDefinition=EntityReference(id=uuid4(), type="testDefinition"),
            testSuite=EntityReference(id=uuid4(), type="testSuite"),
            entityLink=EntityLink(root="<#E::table::POSTGRES_SERVICE.dvdrental.public.customer>"),
            parameterValues=[
                TestCaseParameterValue(
                    name="run",
                    value="y",
                )
            ],
        )
        assert setter.build_where_clause(test_case) == expected


def test_shared_partition_where_clause_for_mssql_and_postgresql():
    region = column("RegionCode", String())
    query = select(region).where(region.in_(["foo", "bar"]))
    sampler = Mock()
    sampler.connection.dialect = mssql.dialect()
    sampler.partition_details = PartitionProfilerConfig(
        enablePartitioning=True,
        partitionIntervalType=PartitionIntervalTypes.COLUMN_VALUE,
        partitionColumnName="RegionCode",
        partitionValues=["foo", "bar"],
    )
    sampler.get_partitioned_query.return_value = query
    setter = TableDiffParamsSetter(None, None, MOCK_TABLE, sampler)

    where_clause = setter.build_where_clause(TestCase.model_construct(parameterValues=[]))

    target_predicate = query.whereclause.compile(dialect=postgresql.dialect(), compile_kwargs={"literal_binds": True})
    assert where_clause == f"({target_predicate})"


@pytest.mark.parametrize(
    "same_engine,expected",
    [
        (True, "(`event_date` IN ('2024-01-01'))"),
        (False, "(event_date IN ('2024-01-01'))"),
    ],
)
def test_partitioned_where_clause_uses_the_sampler_dialect(same_engine, expected):
    """BigQuery reads a double-quoted name as a string, so a BigQuery-only diff backtick-quotes the partition column.

    data_diff runs the clause on both tables, so a diff against another engine keeps the dialect-neutral form.
    """
    engine = create_engine("sqlite://")
    session = create_and_bind_session(engine)
    metadata_obj = MetaData()

    class Base(DeclarativeBase):
        metadata = metadata_obj

    class MyTable(Base):
        __tablename__ = "events"
        id = SAColumn(String(30), primary_key=True)
        event_date = SAColumn(String(30))

    with (
        patch.object(SQASampler, "get_client", return_value=session),
        patch.object(SQASampler, "build_table_orm", return_value=MyTable),
    ):
        sampler = SQASampler(
            service_connection_config=SERVICE_CONNECTION_CONFIG,
            ometa_client=Mock(),
            entity=Mock(),
        )
        sampler.connection = Mock(dialect=make_url("bigquery://").get_dialect()())
        sampler.partition_details = PartitionProfilerConfig(
            enablePartitioning=True,
            partitionIntervalType=PartitionIntervalTypes.COLUMN_VALUE,
            partitionColumnName="event_date",
            partitionValues=["2024-01-01"],
        )
        setter = TableDiffParamsSetter(None, None, MOCK_TABLE, sampler)
        test_case = TestCase(
            name="test",
            testDefinition=EntityReference(id=uuid4(), type="testDefinition"),
            testSuite=EntityReference(id=uuid4(), type="testSuite"),
            entityLink=EntityLink(root="<#E::table::BIGQUERY_SERVICE.project.dataset.events>"),
            parameterValues=[],
        )
        assert setter.build_where_clause(test_case, same_engine=same_engine) == expected
