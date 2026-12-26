import json
import uuid
from unittest.mock import Mock, create_autospec

import pytest
from dirty_equals import HasAttributes, IsInstance, IsListOrTuple
from sqlalchemy import Column as SAColumn
from sqlalchemy import select, text
from sqlalchemy.engine import make_url

from metadata.data_quality.validations.models import (
    TableDiffRuntimeParameters,
    TableParameter,
)
from metadata.data_quality.validations.runtime_param_setter.table_diff_params_setter import (
    TableDiffParamsSetter,
    TableParameterSetter,
)
from metadata.generated.schema.entity.data.table import (
    Column,
    ColumnName,
    Constraint,
    DataType,
    PartitionIntervalTypes,
    PartitionProfilerConfig,
    Table,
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
from metadata.generated.schema.type.basic import FullyQualifiedEntityName
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.sampler.sampler_interface import SamplerInterface
from metadata.sampler.sqlalchemy.sampler import SQASampler


@pytest.fixture
def metadata(service1: DatabaseService, table1: Table, service2: DatabaseService, table2: Table) -> OpenMetadata:
    mock = create_autospec(OpenMetadata, spec_set=True, instance=True)

    objects_by_entity_and_id = {
        (DatabaseService, table1.service.id): service1,
        (DatabaseService, table2.service.id): service2,
    }

    objects_by_entity_and_name = {
        (Table, table2.fullyQualifiedName.root): table2,
    }

    def mock_get_by_id(entity, entity_id, **kwargs):
        return objects_by_entity_and_id.get((entity, entity_id), None)  # noqa: SIM910

    def mock_get_by_name(entity, fqn, **kwargs):
        return objects_by_entity_and_name.get((entity, fqn), None)  # noqa: SIM910

    mock.get_by_id.side_effect = mock_get_by_id
    mock.get_by_name.side_effect = mock_get_by_name

    return mock


@pytest.fixture
def service_connection_config() -> PostgresConnection:
    return PostgresConnection.model_construct()


@pytest.fixture
def sampler() -> SamplerInterface:
    mock = create_autospec(SamplerInterface, instance=True)
    mock.partition_details = None
    return mock


@pytest.fixture
def service1(service_connection_config: PostgresConnection) -> DatabaseService:
    return DatabaseService.model_construct(
        id=uuid.uuid4(),
        name="TestService1",
        fullyQualifiedName="TestService1",
        serviceType=DatabaseServiceType.Postgres,
        connection=DatabaseConnection(config=service_connection_config),
    )


@pytest.fixture
def service2() -> DatabaseService:
    return DatabaseService.model_construct(
        id=uuid.uuid4(),
        name="TestService2",
        fullyQualifiedName="TestService2",
        serviceType=DatabaseServiceType.Postgres,
        connection=DatabaseConnection(config=PostgresConnection.model_construct()),
    )


@pytest.fixture
def table1() -> Table:
    return Table.model_construct(
        id=uuid.uuid4(),
        name="table1",
        fullyQualifiedName=FullyQualifiedEntityName(root="TestService1.test_db.test_schema.table1"),
        service=EntityReference.model_construct(id=uuid.uuid4(), name="test_service1"),
        columns=[
            Column.model_construct(
                name=ColumnName(root="id"),
                dataType=DataType.STRING,
            ),
            Column.model_construct(
                name=ColumnName(root="name"),
                dataType=DataType.STRING,
            ),
        ],
    )


@pytest.fixture
def table2() -> Table:
    return Table.model_construct(
        id=uuid.uuid4(),
        name="table2",
        fullyQualifiedName=FullyQualifiedEntityName(root="TestService2.test_db.test_schema.table2"),
        service=EntityReference.model_construct(id=uuid.uuid4(), name="test_service2"),
        columns=[
            Column.model_construct(
                name=ColumnName(root="table_id"),
                dataType=DataType.STRING,
            ),
            Column.model_construct(
                name=ColumnName(root="name"),
                dataType=DataType.STRING,
            ),
        ],
    )


def fake_get_service_url(param_setter: TableParameterSetter, service: DatabaseService) -> str:
    return "postgresql+psycopg2://test:test@localhost/test"


@pytest.fixture
def setter(
    metadata: OpenMetadata,
    service_connection_config: DatabaseConnection,
    sampler: SamplerInterface,
    table1: Table,
) -> TableDiffParamsSetter:
    return TableDiffParamsSetter(
        ometa_client=metadata,
        service_connection_config=service_connection_config,
        sampler=sampler,
        table_entity=table1,
        service_url_getter=fake_get_service_url,
    )


@pytest.fixture
def parameter_values() -> list[TestCaseParameterValue]:
    return [TestCaseParameterValue(name="table2", value="TestService2.test_db.test_schema.table2")]


def test_setter_gets_default_key_columns(
    setter: TableDiffParamsSetter,
    parameter_values: list[TestCaseParameterValue],
) -> None:
    test_case = TestCase.model_construct(
        parameterValues=[
            *parameter_values,
            TestCaseParameterValue(name="keyColumns", value=json.dumps(["id"])),
        ],
    )

    assert setter.get_parameters(test_case) == IsInstance(TableDiffRuntimeParameters) & HasAttributes(
        keyColumns=["id"],
        extraColumns=IsListOrTuple("name", "table_id", check_order=False),
        table1=IsInstance(TableParameter)
        & HasAttributes(
            key_columns=["id"],
        ),
        table2=IsInstance(TableParameter)
        & HasAttributes(
            key_columns=["id"],
        ),
    )


def test_not_null_unique_column_is_a_default_table_diff_key(setter: TableDiffParamsSetter, table1: Table) -> None:
    """Re-ingested unique and required columns must remain usable as table diff keys."""
    table1.columns[0].constraint = Constraint.NOT_NULL_UNIQUE
    table1.columns[1].constraint = Constraint.NULL
    test_case = TestCase.model_construct(parameterValues=[])

    assert setter.get_key_columns(test_case) == {"id"}


def test_setter_gets_per_table_key_columns(
    setter: TableDiffParamsSetter,
    parameter_values: list[TestCaseParameterValue],
) -> None:
    test_case = TestCase.model_construct(
        parameterValues=[
            *parameter_values,
            TestCaseParameterValue(name="keyColumns", value=json.dumps(["id"])),
            TestCaseParameterValue(name="table2.keyColumns", value=json.dumps(["table_id"])),
        ]
    )

    assert setter.get_parameters(test_case) == IsInstance(TableDiffRuntimeParameters) & HasAttributes(
        keyColumns=["id"],
        extraColumns=IsListOrTuple("name", check_order=False),
        table1=IsInstance(TableParameter)
        & HasAttributes(
            key_columns=["id"],
        ),
        table2=IsInstance(TableParameter)
        & HasAttributes(
            key_columns=["table_id"],
        ),
    )


class TestForSnowflake:
    @pytest.fixture
    def service_connection_config(self) -> SnowflakeConnection:
        return SnowflakeConnection(
            account="account",
            username="username",
            warehouse="warehouse",
            privateKey="-----BEGIN ENCRYPTED PRIVATE KEY-----\\nMIIFNTBfBgkqhkiG9w0BBQ0wUjAxBgkqhkiG9w0BBQwwJAQQkygnWhWG1aAiElog\\n0itnbwICCAAwDAYIKoZIhvcNAgkFADAdBglghkgBZQMEASoEEHwOOuGPCXoQiqPd\\ntg/fkPAEggTQqUObUeUhiBSJNVZ2hF5O/oK2glaT7gAsXG6FB56GD09KjdNE+KTk\\nuEMmQgKN1oYdlY6NVJ7zDak6a/fn79jWHN0jTEODJKoo+2sD4QvJxFqqxp008mYS\\n9HTJhlwmfM4cqCLaIbAvDG74s8+48Hq5n71gA91RdPHxtE/La91hOCS+UVRjAuXZ\\nJ2bEYuoWrP6FSTysIDNFhI3SshzrP+SJ7rGY1ahkhHu5kfActy1ATr9288vWKiHv\\n564GOq85Vt8QGcq6dM3vClKEAhljS35TMs2LlM3cP+sFCO4PYRaOtrH7ENuusaOU\\nvfEpo41W53uVP6hGMU8LuWzdDjVZUqNJdcnlAIdUkI8XG70IlMyGAna7Y5UyB5Xn\\nXlivhvvJSHly9pj00QWI5uiSY08cDDqvLmyg5Vmqr2lINfn5kMjtoeVF4T9UoxXc\\nLrCLQmYqhUYtBBJh7i1IxepqI69KaotgZsDwV5oJz2+GofVo/O0kXq3/JWvlpQ8o\\nkisZiWSpld/NFeJdxCuE308zdLb5D5aeJbcyHM0ldZ2+zH6+ERCs134bkEJFeBmC\\nmNJ++DPfZJGe6AWqM9qrBr2UZyZhLg5VV2MzDB3YBkI+FxSVnRZNu9WWreLw9+k5\\n6LJ4Mnwrw+jGdPBXf5sqEoCmem85N1IKtJMXl5BNHE8V2MZm+xPLRypoFH2ipNEL\\nBu8XFaqxe+4cTA/eYoyf0DEzGYY/x1PMy5y3EYJu7xhkkCjzX09ZKkM3EdycCEvY\\nAdIKhXdKphe88WBzDtssjBtEJGjgZkX5JioW0VrMOlQBXA3xS/vdRemBXwTM2Fmy\\nuZajbWQq1yBtlpKtRFF9Yj2QJinumjoiRCWIcNcEN6/V+5IETClzBOYgwpZHwSIv\\nZGbIXPHrmbk2GIJXtRXjnXGVIrcgUOJfrZmpvpBhpcbAIoRUwCj7iSgBMOhKth8Y\\nk3uc8ZTXDdKAayxo1USG87tWojeyu0rRJxCiu4WuAQgHnUYRpViOrPGO7msKPPhd\\nZLO+x428W2myXHw/ZsLZoM2AyK4h6M0m647L9+lbrurGkTHwDs35RuNeflyTvGkF\\nOfTN9xYgeBXi99TdLmo0G1giKqKp6Gq1h+iTXbqbqJiqS1wzS5duvLA53uojkHIC\\n2/fCnANUhMKtGUCyHZ8Lr6FLYQiBDmCQwq1buEKHLgA7uap6WNVLnSAvRmPWGwn3\\nmZxuVBBX2uDBkZgBbVE19kSAWjFjfAGr6+LCZpHHcUWP+LiV/Qpbbrg2j3xcI7d8\\ncwjON0uR7DU10i3gWncsPUCACs44O86OHVJTFUqrZAMjnSdXuSmiIHzTaOY0QhYn\\n/K35NknBplnD3bw89by0vfFbGsvm19jTawzLVhmGBLnQAB780vODdKjMKgUfzW9t\\nsDO2+gdo7vO5Ep6xh+UVzakAY+JD6Z0qDnM8KNURo9iku06Ctroyf7drHq5rqb3A\\nSLsYtMImlPbHLGX62lNqs9016h6QoDCazxW1Ef/B5/gnLfCeiW4rTMemZ6Nlzu+8\\ntDMxQrRpo5tGdhZgfiEIfFUlZTMJWmjHzZw5z4LYvxCKBPabUSxPSeuTi8ll2ljF\\n8fGq0P3vYJbQ0SIw20Srmqdoj1g3HJP4D+a0iUlMpr7wdkP3sAgy7so=\\n-----END ENCRYPTED PRIVATE KEY-----",
            snowflakePrivatekeyPassphrase="passphrase",
        )

    @pytest.fixture
    def service1(self, service_connection_config: SnowflakeConnection) -> DatabaseService:
        return DatabaseService.model_construct(
            id=uuid.uuid4(),
            name="TestService1",
            fullyQualifiedName="TestService1",
            serviceType=DatabaseServiceType.Snowflake,
            connection=DatabaseConnection(config=service_connection_config),
        )

    @pytest.fixture
    def service2(self, service_connection_config: SnowflakeConnection) -> DatabaseService:
        return DatabaseService.model_construct(
            id=uuid.uuid4(),
            name="TestService2",
            fullyQualifiedName="TestService2",
            serviceType=DatabaseServiceType.Snowflake,
            connection=DatabaseConnection(config=service_connection_config),
        )

    @pytest.fixture
    def setter(
        self,
        metadata: OpenMetadata,
        service_connection_config: DatabaseConnection,
        sampler: SamplerInterface,
        table1: Table,
    ) -> TableDiffParamsSetter:
        return TableDiffParamsSetter(
            ometa_client=metadata,
            service_connection_config=service_connection_config,
            sampler=sampler,
            table_entity=table1,
        )

    def test_setter_gets_parameters_for_snowflake(
        self,
        setter: TableDiffParamsSetter,
        parameter_values: list[TestCaseParameterValue],
    ) -> None:
        test_case = TestCase.model_construct(
            parameterValues=[
                *parameter_values,
                TestCaseParameterValue(name="keyColumns", value=json.dumps(["id"])),
                TestCaseParameterValue(name="table2.keyColumns", value=json.dumps(["table_id"])),
            ],
        )

        assert setter.get_parameters(test_case) == IsInstance(TableDiffRuntimeParameters)


class TestResolvedConnection:
    """The workflow's resolved connection, from the YAML serviceConnections or the server, must build the diff URL.

    A non-bot token reads the stored connection with its secrets masked, and a service may store no connection.
    """

    @pytest.fixture
    def service_connection_config(self) -> SnowflakeConnection:
        return SnowflakeConnection(account="account", username="username", warehouse="warehouse", password="secret")

    @pytest.fixture
    def service1(self) -> DatabaseService:
        return DatabaseService.model_construct(
            id=uuid.uuid4(),
            name="TestService1",
            fullyQualifiedName="TestService1",
            serviceType=DatabaseServiceType.Snowflake,
            connection=DatabaseConnection(
                config=SnowflakeConnection(
                    account="account", username="username", warehouse="warehouse", password="*********"
                )
            ),
        )

    @pytest.fixture
    def service2(self, service_connection_config: SnowflakeConnection) -> DatabaseService:
        return DatabaseService.model_construct(
            id=uuid.uuid4(),
            name="TestService2",
            fullyQualifiedName="TestService2",
            serviceType=DatabaseServiceType.Snowflake,
            connection=DatabaseConnection(config=service_connection_config),
        )

    @pytest.fixture
    def setter(
        self,
        metadata: OpenMetadata,
        service_connection_config: SnowflakeConnection,
        sampler: SamplerInterface,
        table1: Table,
    ) -> TableDiffParamsSetter:
        return TableDiffParamsSetter(
            ometa_client=metadata,
            service_connection_config=service_connection_config,
            sampler=sampler,
            table_entity=table1,
        )

    def test_table1_url_uses_the_resolved_connection(
        self, setter: TableDiffParamsSetter, parameter_values: list[TestCaseParameterValue]
    ) -> None:
        test_case = TestCase.model_construct(
            parameterValues=[*parameter_values, TestCaseParameterValue(name="keyColumns", value=json.dumps(["name"]))],
        )
        service_url = setter.get_parameters(test_case).table1.serviceUrl
        assert ":secret@" in str(service_url)
        assert "*********" not in str(service_url)

    def test_table1_url_falls_back_to_the_stored_connection(
        self,
        metadata: OpenMetadata,
        sampler: SamplerInterface,
        table1: Table,
        parameter_values: list[TestCaseParameterValue],
    ) -> None:
        setter = TableDiffParamsSetter(
            ometa_client=metadata, service_connection_config=None, sampler=sampler, table_entity=table1
        )
        test_case = TestCase.model_construct(
            parameterValues=[*parameter_values, TestCaseParameterValue(name="keyColumns", value=json.dumps(["name"]))],
        )
        assert "%2A%2A%2A" in str(setter.get_parameters(test_case).table1.serviceUrl)

    def test_service_without_a_stored_connection_uses_the_resolved_one(
        self, setter: TableDiffParamsSetter, metadata: OpenMetadata, service1: DatabaseService, table1: Table, service2
    ) -> None:
        unstored = service1.model_copy(update={"connection": None})
        services = {table1.service.id: unstored, service2.id: service2}
        metadata.get_by_id.side_effect = lambda entity, entity_id, **kwargs: services.get(entity_id, service2)
        test_case = TestCase.model_construct(
            parameterValues=[
                TestCaseParameterValue(name="table2", value="TestService2.test_db.test_schema.table2"),
                TestCaseParameterValue(name="keyColumns", value=json.dumps(["name"])),
            ],
        )
        assert ":secret@" in str(setter.get_parameters(test_case).table1.serviceUrl)

    def test_same_service_diff_reads_key_pair_from_the_resolved_connection(
        self, metadata: OpenMetadata, sampler: SamplerInterface, table1: Table, table2: Table
    ) -> None:
        resolved = SnowflakeConnection(
            account="account",
            username="username",
            warehouse="warehouse",
            privateKey="resolved-key",
            snowflakePrivatekeyPassphrase="resolved-passphrase",
        )
        # Same service ID, but a reference projected with different optional fields.
        same_service_table2 = table2.model_copy(
            update={"service": table1.service.model_copy(update={"displayName": "Another projection"})}
        )
        metadata.get_by_name.side_effect = lambda entity, fqn, **kwargs: same_service_table2
        setter = TableDiffParamsSetter(
            ometa_client=metadata,
            service_connection_config=resolved,
            sampler=sampler,
            table_entity=table1,
            service_url_getter=lambda param_setter, service: "snowflake://username@account/test_db",
        )
        test_case = TestCase.model_construct(
            parameterValues=[
                TestCaseParameterValue(name="table2", value="TestService1.test_db.test_schema.table2"),
                TestCaseParameterValue(name="keyColumns", value=json.dumps(["name"])),
                TestCaseParameterValue(name="table2.keyColumns", value=json.dumps(["table_id"])),
            ],
        )
        params = setter.get_parameters(test_case)
        for table in (params.table1, params.table2):
            assert table.privateKey.get_secret_value() == "resolved-key"
            assert table.passPhrase.get_secret_value() == "resolved-passphrase"


class TestPartitionFilterDialect:
    """data_diff runs the partition filter on both tables, so only a diff within one engine gets its dialect."""

    @pytest.fixture
    def service_connection_config(self) -> MysqlConnection:
        return MysqlConnection.model_construct()

    @pytest.fixture
    def sampler(self) -> SamplerInterface:
        mock = create_autospec(SQASampler, instance=True)
        mock.partition_details = PartitionProfilerConfig(
            enablePartitioning=True,
            partitionIntervalType=PartitionIntervalTypes.COLUMN_VALUE,
            partitionColumnName="Event_Date",
            partitionValues=["2024-01-01"],
        )
        mock.get_partitioned_query.return_value = select(SAColumn("id")).where(
            SAColumn("Event_Date").in_(["2024-01-01"])
        )
        mock.connection = Mock(dialect=make_url("mysql+pymysql://").get_dialect()())
        return mock

    @pytest.fixture
    def service1(self, service_connection_config: MysqlConnection) -> DatabaseService:
        return DatabaseService.model_construct(
            id=uuid.uuid4(),
            name="TestService1",
            fullyQualifiedName="TestService1",
            serviceType=DatabaseServiceType.Mysql,
            connection=DatabaseConnection(config=service_connection_config),
        )

    @pytest.mark.parametrize(
        "service2_type,same_service,service2_url,value,expected",
        [
            (DatabaseServiceType.Mysql, False, None, "2024-01-01", "(`Event_Date` IN ('2024-01-01'))"),
            (DatabaseServiceType.Postgres, False, None, "2024-01-01", "(\"Event_Date\" IN ('2024-01-01'))"),
            (DatabaseServiceType.Mysql, True, "mysql://other/db", "2024-01-01", "(`Event_Date` IN ('2024-01-01'))"),
            (DatabaseServiceType.Mysql, True, "postgresql://other", "2024-01-01", "(\"Event_Date\" IN ('2024-01-01'))"),
            (DatabaseServiceType.Mysql, False, None, "100%", "(`Event_Date` IN ('100%'))"),
        ],
    )
    def test_partition_filter_uses_the_dialect_only_within_one_engine(
        self,
        setter: TableDiffParamsSetter,
        sampler: SamplerInterface,
        table1: Table,
        table2: Table,
        service2: DatabaseService,
        parameter_values: list[TestCaseParameterValue],
        service2_type: DatabaseServiceType,
        same_service: bool,
        service2_url: str | None,
        value: str,
        expected: str,
    ) -> None:
        service2.serviceType = service2_type
        if same_service:
            table2.service = table1.service
        sampler.get_partitioned_query.return_value = select(SAColumn("id")).where(SAColumn("Event_Date").in_([value]))
        overrides = [TestCaseParameterValue(name="service2Url", value=service2_url)] if service2_url else []
        test_case = TestCase.model_construct(
            parameterValues=[
                *parameter_values,
                *overrides,
                TestCaseParameterValue(name="keyColumns", value=json.dumps(["id"])),
            ],
        )

        assert setter.get_parameters(test_case).whereClause == expected

    @pytest.mark.parametrize(
        "url,predicate,expected",
        [
            (
                "bigquery://",
                SAColumn("a%b").in_(["1%", "x%%y"]) & text("2 % 2 = 0"),
                "`a%b` IN ('1%', 'x%%y') AND 2 % 2 = 0",
            ),
            ("bigquery://", SAColumn("a%%b").in_(["1"]), "`a%%b` IN ('1')"),
            (
                "mysql+pymysql://",
                SAColumn("a%b").in_(["1%", "x%%y"]) & text("2 % 2 = 0"),
                "`a%b` IN ('1%', 'x%%y') AND 2 % 2 = 0",
            ),
        ],
    )
    def test_partition_filter_keeps_the_percent_signs_of_values_names_and_text(
        self, setter: TableDiffParamsSetter, sampler: SamplerInterface, url: str, predicate, expected: str
    ) -> None:
        """Built with its driver, as create_engine does, the dialect escapes `%` in values, names and text alike."""
        dialect_cls = make_url(url).get_dialect()
        sampler.connection = Mock(dialect=dialect_cls(dbapi=dialect_cls.import_dbapi()))
        sampler.get_partitioned_query.return_value = select(SAColumn("id")).where(predicate)

        assert setter.compile_partition_filter() == expected
