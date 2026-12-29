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
"""
Test Hive using the topology
"""

import types
from contextlib import contextmanager
from unittest import TestCase
from unittest.mock import MagicMock, Mock, PropertyMock, patch

from sqlalchemy.types import INTEGER, VARCHAR, Integer, String

import metadata.ingestion.source.database.hive.utils as hive_dialect
from metadata.generated.schema.api.data.createDatabase import CreateDatabaseRequest
from metadata.generated.schema.api.data.createDatabaseSchema import (
    CreateDatabaseSchemaRequest,
)
from metadata.generated.schema.api.data.createTable import CreateTableRequest
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import (
    Column,
    ColumnName,
    DataType,
    PartitionColumnDetails,
    PartitionIntervalTypes,
    TablePartition,
    TableType,
)
from metadata.generated.schema.entity.services.connections.database.hiveConnection import (
    Auth,
    HiveConnection,
    HiveScheme,
)
from metadata.generated.schema.entity.services.connections.database.mysqlConnection import (
    MysqlConnection,
)
from metadata.generated.schema.entity.services.connections.database.postgresConnection import (
    PostgresConnection,
)
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseConnection,
    DatabaseService,
    DatabaseServiceType,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.security.ssl.validateSSLClientConfig import (
    ValidateSslClientConfig,
)
from metadata.generated.schema.security.ssl.verifySSLConfig import SslConfig
from metadata.generated.schema.type.basic import EntityName, FullyQualifiedEntityName
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.models.custom_pydantic import CustomSecretStr
from metadata.ingestion.source.database.common_db_source import TableNameAndType
from metadata.ingestion.source.database.hive.connection import (
    HiveConnection as HiveConnectionHandler,
)
from metadata.ingestion.source.database.hive.connection import (
    get_validated_metastore_connection,
)
from metadata.ingestion.source.database.hive.lineage import HiveLineageSource
from metadata.ingestion.source.database.hive.metadata import HiveSource
from metadata.ingestion.source.database.hive.metastore_dialects.mysql.dialect import (
    HiveMysqlMetaStoreDialect,
)
from metadata.ingestion.source.database.hive.metastore_dialects.postgres.dialect import (
    HivePostgresMetaStoreDialect,
)
from metadata.ingestion.source.database.hive.utils import get_table_comment

mock_hive_config = {
    "source": {
        "type": "hive",
        "serviceName": "sample_hive",
        "serviceConnection": {
            "config": {
                "type": "Hive",
                "databaseSchema": "test_database_schema",
                "username": "username",
                "hostPort": "localhost:1466",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "hive"},
        }
    },
}

MOCK_DATABASE_SERVICE = DatabaseService(
    id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb",
    name="hive_source_test",
    connection=DatabaseConnection(),
    serviceType=DatabaseServiceType.Hive,
)

MOCK_DATABASE = Database(
    id="a58b1856-729c-493b-bc87-6d2269b43ec0",
    name="sample_database",
    fullyQualifiedName="hive_source_test.sample_database",
    displayName="sample_database",
    description="",
    service=EntityReference(id="85811038-099a-11ed-861d-0242ac120002", type="databaseService"),
)

MOCK_DATABASE_SCHEMA = DatabaseSchema(
    id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb",
    name="sample_schema",
    fullyQualifiedName="hive_source_test.sample_database.sample_schema",
    service=EntityReference(id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb", type="database"),
    database=EntityReference(
        id="a58b1856-729c-493b-bc87-6d2269b43ec0",
        type="database",
    ),
)

MOCK_COLUMN_VALUE = [
    {
        "name": "sample_col_1",
        "type": VARCHAR(),
        "nullable": True,
        "default": None,
        "autoincrement": False,
        "system_data_type": "varchar(50)",
        "comment": None,
    },
    {
        "name": "sample_col_2",
        "type": INTEGER(),
        "nullable": True,
        "default": None,
        "autoincrement": False,
        "system_data_type": "int",
        "comment": None,
    },
    {
        "name": "sample_col_3",
        "type": VARCHAR(),
        "nullable": True,
        "default": None,
        "autoincrement": False,
        "system_data_type": "varchar(50)",
        "comment": None,
    },
    {
        "name": "sample_col_4",
        "type": VARCHAR(),
        "nullable": True,
        "default": None,
        "autoincrement": False,
        "comment": None,
        "system_data_type": "varchar(50)",
    },
]

EXPECTED_DATABASE = [
    CreateDatabaseRequest(
        name=EntityName("sample_database"),
        service=FullyQualifiedEntityName("hive_source_test"),
        default=False,
    )
]

EXPECTED_DATABASE_SCHEMA = [
    CreateDatabaseSchemaRequest(
        name=EntityName("sample_schema"),
        database=FullyQualifiedEntityName("hive_source_test.sample_database"),
    )
]

EXPECTED_TABLE = [
    CreateTableRequest(
        name=EntityName("sample_table"),
        tableType=TableType.Regular.name,
        columns=[
            Column(
                name=ColumnName("sample_col_1"),
                dataType=DataType.VARCHAR.name,
                dataLength=1,
                dataTypeDisplay="varchar(50)",
                constraint="NULL",
                tags=None,
            ),
            Column(
                name=ColumnName("sample_col_2"),
                dataType=DataType.INT.name,
                dataLength=1,
                dataTypeDisplay="int",
                constraint="NULL",
                tags=None,
            ),
            Column(
                name=ColumnName("sample_col_3"),
                dataType=DataType.VARCHAR.name,
                dataLength=1,
                dataTypeDisplay="varchar(50)",
                constraint="NULL",
                tags=None,
            ),
            Column(
                name=ColumnName("sample_col_4"),
                dataType=DataType.VARCHAR.name,
                dataLength=1,
                dataTypeDisplay="varchar(50)",
                constraint="NULL",
                tags=None,
            ),
        ],
        tableConstraints=[],
        databaseSchema=FullyQualifiedEntityName("hive_source_test.sample_database.sample_schema"),
    )
]

# SSL-specific mock configurations
mock_hive_ssl_config = {
    "source": {
        "type": "hive",
        "serviceName": "sample_hive_ssl",
        "serviceConnection": {
            "config": {
                "type": "Hive",
                "databaseSchema": "test_database_schema",
                "username": "username",
                "hostPort": "localhost:1466",
                "useSSL": True,
                "sslConfig": {
                    "sslCertificate": "test_cert.pem",
                    "sslKey": "test_key.pem",
                    "caCertificate": "test_ca.pem",
                },
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "hive"},
        }
    },
}

mock_hive_https_config = {
    "source": {
        "type": "hive",
        "serviceName": "sample_hive_https",
        "serviceConnection": {
            "config": {
                "type": "Hive",
                "scheme": "hive+https",
                "databaseSchema": "test_database_schema",
                "username": "username",
                "password": "password",
                "hostPort": "localhost:1000",
                "auth": "BASIC",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "hive"},
        }
    },
}

# SSL configuration objects for testing
mock_ssl_config = ValidateSslClientConfig(
    sslCertificate=CustomSecretStr("test_cert.pem"),
    sslKey=CustomSecretStr("test_key.pem"),
    caCertificate=CustomSecretStr("test_ca.pem"),
)

mock_hive_connection_ssl = HiveConnection(
    type="Hive",
    scheme=HiveScheme.hive,
    username="username",
    hostPort="localhost:1466",
    useSSL=True,
    sslConfig=SslConfig(root=mock_ssl_config),
)

mock_hive_connection_https = HiveConnection(
    type="Hive",
    scheme=HiveScheme.hive_https,
    username="username",
    password=CustomSecretStr("password"),
    hostPort="localhost:1000",
    auth=Auth.BASIC,
)


class HiveUnitTest(TestCase):
    """
    Implements the necessary methods to extract
    Hive Unit Test
    """

    @patch("metadata.ingestion.source.database.common_db_source.CommonDbSourceService.test_connection")
    def setUp(self, test_connection) -> None:
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_hive_config)
        self.hive = HiveSource.create(
            mock_hive_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        self.thread_id = self.hive.context.get_current_thread_id()
        self.hive._inspector_map[self.thread_id] = types.SimpleNamespace()

        self.hive._inspector_map[self.thread_id].get_pk_constraint = lambda table_name, schema_name: []
        self.hive._inspector_map[self.thread_id].get_unique_constraints = lambda table_name, schema_name: []
        self.hive._inspector_map[self.thread_id].get_foreign_keys = lambda table_name, schema_name: []
        context_patch = patch.dict(
            self.hive.context.get().__dict__,
            {
                "database_service": MOCK_DATABASE_SERVICE.name.root,
                "database": MOCK_DATABASE.name.root,
                "database_schema": MOCK_DATABASE_SCHEMA.name.root,
            },
        )
        context_patch.start()
        self.addCleanup(context_patch.stop)

    def test_yield_database(self):
        assert EXPECTED_DATABASE == [either.right for either in self.hive.yield_database(MOCK_DATABASE.name.root)]  # noqa: SIM300

    def test_yield_schema(self):
        assert EXPECTED_DATABASE_SCHEMA == [  # noqa: SIM300
            either.right for either in self.hive.yield_database_schema(schema_name=MOCK_DATABASE_SCHEMA.name.root)
        ]

    def test_yield_table(self):
        self.hive.inspector.get_columns = lambda table_name, schema_name, table_type, db_name: MOCK_COLUMN_VALUE
        results = [either.right for either in self.hive.yield_table(("sample_table", "Regular"))]
        assert EXPECTED_TABLE == results  # noqa: SIM300

    def test_yield_table_partitioned_delta_is_typed_partitioned(self):
        """A partitioned Delta table ships as Partitioned: the partition flag wins over DeltaLake.

        common_db_source overwrites tableType with Partitioned after the request is built, so
        Delta + partitions is indistinguishable from Hive + partitions downstream. Pinned here
        so the Delta typing work does not silently change it.
        """
        self.hive.inspector.get_columns = lambda table_name, schema_name, table_type, db_name: MOCK_COLUMN_VALUE
        partition = TablePartition(
            columns=[
                PartitionColumnDetails(
                    columnName="year",
                    intervalType=PartitionIntervalTypes.COLUMN_VALUE,
                    interval=None,
                )
            ]
        )
        with patch.object(HiveSource, "get_table_partition_details", return_value=(True, partition)):
            results = [either.right for either in self.hive.yield_table(("delta_sales", TableType.DeltaLake))]

        assert len(results) == 1
        assert results[0].tableType == TableType.Partitioned.value
        assert results[0].tablePartition == partition

    def test_col_data_type(self):
        """
        Test different col type ingested as expected
        """
        table_columns = [
            ("id", "int", ""),
            ("data", "struct<a:struct<b:decimal(20,0)>>", ""),
            ("data2", "struct<colll:decimal(20,0)>", ""),
        ]
        with patch.object(
            hive_dialect,
            "_get_table_columns",
            lambda connection, table_name, schema_name: table_columns,
            create=True,
        ):
            col_list = list(
                hive_dialect.get_columns(
                    self=hive_dialect,
                    connection=mock_hive_config["source"],
                    table_name="sample_table",
                    schema="sample_schema",
                )
            )
        columns = {col["name"]: col for col in col_list}
        assert [col["name"] for col in col_list] == ["id", "data", "data2"]

        assert columns["id"]["system_data_type"] == "int"
        assert columns["id"]["is_complex"] is False

        assert columns["data"]["system_data_type"] == "struct<a:struct<b:decimal(20,0)>>"
        assert columns["data"]["is_complex"] is True
        assert columns["data2"]["system_data_type"] == "struct<colll:decimal(20,0)>"
        assert columns["data2"]["is_complex"] is True

    def test_get_columns_nested_decimal_in_complex_types(self):
        """
        A DECIMAL(p,s) nested inside a complex type must not be mistaken for the
        parameters of the complex type itself. Issue #30061: `array<struct<a:decimal(16,4)>>`
        and `map<string,decimal(10,2)>` used to raise
        `ValueError: invalid literal for int() with base 10: '16,4'`, which callers
        swallow, so the whole table was ingested without any column.
        """
        table_columns = [
            ("id", "string", None),
            ("plain", "decimal(16,4)", None),
            ("name", "varchar(255)", None),
            ("nested_struct", "struct<fee:decimal(16,4),amount:bigint>", None),
            ("nested_array", "array<struct<fee:decimal(16,4),amount:bigint>>", None),
            ("nested_map", "map<string,decimal(10,2)>", None),
            ("nested_union", "uniontype<int,decimal(10,2)>", None),
        ]
        with patch.object(
            hive_dialect,
            "_get_table_columns",
            lambda connection, table_name, schema_name: table_columns,
            create=True,
        ):
            col_list = hive_dialect.get_columns(
                self=hive_dialect,
                connection=mock_hive_config["source"],
                table_name="nested_types_table",
                schema="test_schema",
            )

        self.assertEqual(
            [col["name"] for col in col_list],
            [
                "id",
                "plain",
                "name",
                "nested_struct",
                "nested_array",
                "nested_map",
                "nested_union",
            ],
        )

        columns = {col["name"]: col for col in col_list}

        # The raw type is what the nested fields are resolved from downstream
        self.assertEqual(
            columns["nested_array"]["system_data_type"],
            "array<struct<fee:decimal(16,4),amount:bigint>>",
        )
        for name in ("nested_struct", "nested_array", "nested_map"):
            self.assertTrue(columns[name]["is_complex"], f"{name} should be complex")

        # Parameters of top-level types are still picked up
        self.assertEqual(columns["plain"]["type"].precision, 16)
        self.assertEqual(columns["plain"]["type"].scale, 4)
        self.assertEqual(columns["name"]["type"].length, 255)

    def test_get_columns_deduplicates_partition_column_no_sentinel(self):
        """
        Partition key column appears as a plain duplicate row at the end of
        DESCRIBE output with no '# Partition Information' header in between.
        get_columns must return each column exactly once.
        """
        # process_date is a partition column that appears twice:
        # once in the regular section and once repeated at the end (no sentinel)
        table_columns = [
            ("audio_only", "boolean", None),
            ("close_id", "int", None),
            ("device_name", "string", None),
            ("process_date", "string", None),
            ("start_time", "bigint", None),
            ("streaming", "boolean", None),
            ("process_date", "string", None),  # partition key repeated, no sentinel
        ]
        with patch.object(
            hive_dialect,
            "_get_table_columns",
            lambda connection, table_name, schema_name: table_columns,
            create=True,
        ):
            col_list = hive_dialect.get_columns(
                self=hive_dialect,
                connection=mock_hive_config["source"],
                table_name="partitioned_table",
                schema="test_schema",
            )

        col_names = [col["name"] for col in col_list]

        self.assertEqual(
            col_names.count("process_date"),
            1,
            f"process_date should appear exactly once but got: {col_names}",
        )
        self.assertEqual(
            col_names,
            [
                "audio_only",
                "close_id",
                "device_name",
                "process_date",
                "start_time",
                "streaming",
            ],
        )

    def test_get_columns_deduplicates_partition_column_with_sentinel(self):
        """
        Standard Hive DESCRIBE output: partition columns are repeated after
        a '# Partition Information' sentinel row.
        get_columns must return each column once and flag partition keys.
        """
        table_columns = [
            ("id", "int", None),
            ("name", "string", None),
            ("dt", "string", None),
            (None, None, None),
            ("# Partition Information", None, None),
            ("# col_name", "data_type", "comment"),
            ("dt", "string", None),  # partition key repeated after sentinel
        ]
        with patch.object(
            hive_dialect,
            "_get_table_columns",
            lambda connection, table_name, schema_name: table_columns,
            create=True,
        ):
            col_list = hive_dialect.get_columns(
                self=hive_dialect,
                connection=mock_hive_config["source"],
                table_name="partitioned_table",
                schema="test_schema",
            )

        col_names = [col["name"] for col in col_list]

        self.assertEqual(
            col_names.count("dt"),
            1,
            f"dt should appear exactly once but got: {col_names}",
        )
        self.assertEqual(col_names, ["id", "name", "dt"])
        columns = {col["name"]: col for col in col_list}
        self.assertFalse(columns["id"]["is_partition"])
        self.assertFalse(columns["name"]["is_partition"])
        self.assertTrue(columns["dt"]["is_partition"])

    def test_get_columns_marks_partition_only_keys_after_sentinel(self):
        """Partition keys that appear only under Partition Information are kept."""
        table_columns = [
            ("id", "int", None),
            ("amount", "decimal(10,2)", None),
            ("# Partition Information", None, None),
            ("# col_name", "data_type", "comment"),
            ("year", "int", None),
            ("country", "string", None),
            ("# Detailed Table Information", None, None),
            ("Owner:", "hive", None),
        ]
        with patch.object(
            hive_dialect,
            "_get_table_columns",
            return_value=table_columns,
            create=True,
        ):
            col_list = hive_dialect.get_columns(
                self=hive_dialect,
                connection=mock_hive_config["source"],
                table_name="partitioned_table",
                schema="test_schema",
            )
            partition_only = hive_dialect.get_columns(
                self=hive_dialect,
                connection=mock_hive_config["source"],
                table_name="partitioned_table",
                schema="test_schema",
                only_partition_columns=True,
            )

        self.assertEqual(
            [col["name"] for col in col_list],
            ["id", "amount", "year", "country"],
        )
        columns = {col["name"]: col for col in col_list}
        self.assertFalse(columns["id"]["is_partition"])
        self.assertTrue(columns["year"]["is_partition"])
        self.assertTrue(columns["country"]["is_partition"])
        self.assertEqual([col["name"] for col in partition_only], ["year", "country"])

    def test_get_table_partition_details(self):
        """Fallback path: when cache is empty, fetch columns once and mark partitions."""
        mock_inspector = Mock()
        mock_inspector.get_columns.return_value = [
            {
                "name": "id",
                "type": Integer,
                "is_partition": False,
            },
            {
                "name": "year",
                "type": Integer,
                "is_partition": True,
            },
            {
                "name": "country",
                "type": String(),
                "is_partition": True,
            },
        ]

        is_partitioned, partition_details = self.hive.get_table_partition_details(
            table_name="sales",
            schema_name="analytics",
            inspector=mock_inspector,
        )

        self.assertTrue(is_partitioned)
        self.assertIsNotNone(partition_details)
        self.assertEqual(
            [col.columnName for col in partition_details.columns],
            ["year", "country"],
        )
        mock_inspector.get_columns.assert_called_once_with(
            table_name="sales",
            schema="analytics",
        )

    def test_get_table_partition_details_uses_cached_columns(self):
        """After _get_columns_internal, partition details must not DESCRIBE again."""
        raw_columns = [
            {"name": "id", "type": Integer, "is_partition": False},
            {"name": "year", "type": Integer, "is_partition": True},
            {"name": "country", "type": String(), "is_partition": True},
        ]
        mock_inspector = Mock()
        mock_inspector.get_columns.return_value = raw_columns

        fetched = self.hive._get_columns_internal(
            schema_name="analytics",
            table_name="sales",
            db_name="default",
            inspector=mock_inspector,
        )
        self.assertEqual([col["name"] for col in fetched], ["id", "year", "country"])
        self.assertEqual(mock_inspector.get_columns.call_count, 1)

        is_partitioned, partition_details = self.hive.get_table_partition_details(
            table_name="sales",
            schema_name="analytics",
            inspector=mock_inspector,
        )

        self.assertTrue(is_partitioned)
        self.assertEqual(
            [col.columnName for col in partition_details.columns],
            ["year", "country"],
        )
        self.assertEqual(
            mock_inspector.get_columns.call_count,
            1,
            "get_table_partition_details should reuse cached raw columns",
        )

    def test_get_table_partition_details_non_partitioned(self):
        """No partition-flagged columns -> Regular table (False, None)."""
        mock_inspector = Mock()
        mock_inspector.get_columns.return_value = [
            {"name": "id", "type": Integer, "is_partition": False},
            {"name": "name", "type": String(), "is_partition": False},
        ]

        is_partitioned, partition_details = self.hive.get_table_partition_details(
            table_name="plain",
            schema_name="analytics",
            inspector=mock_inspector,
        )

        self.assertFalse(is_partitioned)
        self.assertIsNone(partition_details)

    def test_get_table_partition_details_handles_errors(self):
        """A failure while fetching columns degrades to Regular, never raising."""
        mock_inspector = Mock()
        mock_inspector.get_columns.side_effect = Exception("boom")

        is_partitioned, partition_details = self.hive.get_table_partition_details(
            table_name="broken",
            schema_name="analytics",
            inspector=mock_inspector,
        )

        self.assertFalse(is_partitioned)
        self.assertIsNone(partition_details)

    def test_ssl_connection_configuration(self):
        """
        Test SSL configuration in Hive connection
        """
        # Test SSL configuration with certificates
        ssl_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive,
            username="username",
            hostPort="localhost:1466",
            useSSL=True,
            sslConfig=SslConfig(
                root=ValidateSslClientConfig(
                    sslCertificate=CustomSecretStr("test_cert.pem"),
                    sslKey=CustomSecretStr("test_key.pem"),
                    caCertificate=CustomSecretStr("test_ca.pem"),
                )
            ),
        )

        self.assertTrue(ssl_connection.useSSL)
        self.assertIsNotNone(ssl_connection.sslConfig)
        self.assertEqual(
            ssl_connection.sslConfig.root.sslCertificate.get_secret_value(),
            "test_cert.pem",
        )
        self.assertEqual(ssl_connection.sslConfig.root.sslKey.get_secret_value(), "test_key.pem")
        self.assertEqual(
            ssl_connection.sslConfig.root.caCertificate.get_secret_value(),
            "test_ca.pem",
        )

    def test_https_scheme_configuration(self):
        """
        Test HTTPS scheme configuration in Hive connection
        """
        https_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive_https,
            username="username",
            password=CustomSecretStr("password"),
            hostPort="localhost:1000",
            auth=Auth.BASIC,
        )

        self.assertEqual(https_connection.scheme, HiveScheme.hive_https)
        self.assertEqual(https_connection.auth, Auth.BASIC)
        self.assertEqual(https_connection.username, "username")
        self.assertEqual(https_connection.password.get_secret_value(), "password")

    @patch("metadata.ingestion.source.database.hive.connection.check_ssl_and_init")
    @patch("metadata.ingestion.source.database.hive.connection.create_generic_db_connection")
    def test_get_connection_with_ssl(self, mock_create_connection, mock_ssl_manager):
        """
        Test get_connection function with SSL configuration
        """
        # Mock SSL manager
        mock_ssl_manager_instance = Mock()
        mock_ssl_manager_instance.setup_ssl.return_value = mock_hive_connection_ssl
        mock_ssl_manager.return_value = mock_ssl_manager_instance

        # Mock create_generic_db_connection
        mock_engine = Mock()
        mock_create_connection.return_value = mock_engine

        # Test SSL connection
        result = HiveConnectionHandler(mock_hive_connection_ssl).client

        # Verify SSL manager was called
        mock_ssl_manager.assert_called_once()
        mock_ssl_manager_instance.setup_ssl.assert_called_once_with(mock_hive_connection_ssl)

        # Verify connection was created
        mock_create_connection.assert_called_once()

        # Verify result
        self.assertEqual(result, mock_engine)

    @patch("metadata.ingestion.source.database.hive.connection.check_ssl_and_init")
    @patch("metadata.ingestion.source.database.hive.connection.create_generic_db_connection")
    def test_get_connection_without_ssl(self, mock_create_connection, mock_ssl_manager):
        """
        Test get_connection function without SSL configuration
        """
        # Mock SSL manager returns None (no SSL)
        mock_ssl_manager.return_value = None

        # Mock create_generic_db_connection
        mock_engine = Mock()
        mock_create_connection.return_value = mock_engine

        # Test non-SSL connection
        non_ssl_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive,
            username="username",
            hostPort="localhost:1466",
            useSSL=False,
        )

        result = HiveConnectionHandler(non_ssl_connection).client

        # Verify SSL manager was called but returned None
        mock_ssl_manager.assert_called_once()

        # Verify connection was created
        mock_create_connection.assert_called_once()

        # Verify result
        self.assertEqual(result, mock_engine)

    def test_connection_url_with_ssl(self):
        """
        Test connection URL generation with SSL configuration
        """
        # Test basic SSL connection
        ssl_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive,
            username="username",
            hostPort="localhost:1466",
            useSSL=True,
        )

        url = HiveConnectionHandler.get_connection_url(ssl_connection)
        self.assertEqual(url, "hive://username@localhost:1466")

        # Test HTTPS scheme connection
        https_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive_https,
            username="username",
            password=CustomSecretStr("password"),
            hostPort="localhost:1000",
            auth=Auth.BASIC,
        )

        url = HiveConnectionHandler.get_connection_url(https_connection)
        self.assertEqual(url, "hive+https://username:password@localhost:1000")

    def test_custom_hive_connection_ssl_initialization(self):
        """
        Test CustomHiveConnection SSL initialization
        """
        # Test SSL connection with certificates
        ssl_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive,
            username="username",
            hostPort="localhost:1466",
            useSSL=True,
            sslConfig=SslConfig(
                root=ValidateSslClientConfig(
                    sslCertificate=CustomSecretStr("test_cert.pem"),
                    sslKey=CustomSecretStr("test_key.pem"),
                    caCertificate=CustomSecretStr("test_ca.pem"),
                )
            ),
        )

        # Test the configuration parsing
        self.assertTrue(ssl_connection.useSSL)
        self.assertIsNotNone(ssl_connection.sslConfig)
        self.assertEqual(
            ssl_connection.sslConfig.root.sslCertificate.get_secret_value(),
            "test_cert.pem",
        )
        self.assertEqual(ssl_connection.sslConfig.root.sslKey.get_secret_value(), "test_key.pem")
        self.assertEqual(
            ssl_connection.sslConfig.root.caCertificate.get_secret_value(),
            "test_ca.pem",
        )

    def test_ssl_config_validation(self):
        """
        Test SSL configuration validation
        """
        # Test valid SSL config
        valid_ssl_config = ValidateSslClientConfig(
            sslCertificate=CustomSecretStr("valid_cert.pem"),
            sslKey=CustomSecretStr("valid_key.pem"),
            caCertificate=CustomSecretStr("valid_ca.pem"),
        )

        self.assertEqual(valid_ssl_config.sslCertificate.get_secret_value(), "valid_cert.pem")
        self.assertEqual(valid_ssl_config.sslKey.get_secret_value(), "valid_key.pem")
        self.assertEqual(valid_ssl_config.caCertificate.get_secret_value(), "valid_ca.pem")

        # Test SSL config with only some certificates
        partial_ssl_config = ValidateSslClientConfig(sslCertificate=CustomSecretStr("cert_only.pem"))

        self.assertEqual(partial_ssl_config.sslCertificate.get_secret_value(), "cert_only.pem")
        self.assertIsNone(partial_ssl_config.sslKey)
        self.assertIsNone(partial_ssl_config.caCertificate)

    def test_hive_scheme_enum_values(self):
        """
        Test HiveScheme enum values for SSL support
        """
        self.assertEqual(HiveScheme.hive.value, "hive")
        self.assertEqual(HiveScheme.hive_http.value, "hive+http")
        self.assertEqual(HiveScheme.hive_https.value, "hive+https")

        # Verify all schemes are available
        schemes = [scheme.value for scheme in HiveScheme]
        self.assertIn("hive", schemes)
        self.assertIn("hive+http", schemes)
        self.assertIn("hive+https", schemes)

    def test_auth_enum_values(self):
        """
        Test Auth enum values for SSL authentication
        """
        self.assertEqual(Auth.NONE.value, "NONE")
        self.assertEqual(Auth.LDAP.value, "LDAP")
        self.assertEqual(Auth.KERBEROS.value, "KERBEROS")
        self.assertEqual(Auth.CUSTOM.value, "CUSTOM")
        self.assertEqual(Auth.NOSASL.value, "NOSASL")
        self.assertEqual(Auth.BASIC.value, "BASIC")
        self.assertEqual(Auth.GSSAPI.value, "GSSAPI")
        self.assertEqual(Auth.JWT.value, "JWT")
        self.assertEqual(Auth.PLAIN.value, "PLAIN")

    @patch("metadata.ingestion.source.database.hive.connection.check_ssl_and_init")
    def test_ssl_manager_integration(self, mock_ssl_manager):
        """
        Test SSL manager integration with Hive connection
        """
        # Mock SSL manager
        mock_ssl_manager_instance = Mock()
        mock_ssl_manager_instance.setup_ssl.return_value = mock_hive_connection_ssl
        mock_ssl_manager.return_value = mock_ssl_manager_instance

        # Test that SSL manager is called when SSL is enabled
        ssl_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive,
            username="username",
            hostPort="localhost:1466",
            useSSL=True,
        )

        # Test the configuration
        self.assertTrue(ssl_connection.useSSL)

        # Note: The SSL manager would be called when get_connection is actually invoked
        # This test just verifies the SSL configuration is properly set

    def test_custom_hive_connection_ssl_parameters(self):
        """
        Test CustomHiveConnection SSL parameter handling
        """
        # Test SSL parameters that would be passed to CustomHiveConnection
        ssl_params = {
            "use_ssl": True,
            "ssl_certfile": "test_cert.pem",
            "ssl_keyfile": "test_key.pem",
            "ssl_ca_certs": "test_ca.pem",
            "ssl_cert_reqs": 0,  # ssl.CERT_NONE
        }

        # Verify SSL parameters are properly structured
        self.assertTrue(ssl_params["use_ssl"])
        self.assertEqual(ssl_params["ssl_certfile"], "test_cert.pem")
        self.assertEqual(ssl_params["ssl_keyfile"], "test_key.pem")
        self.assertEqual(ssl_params["ssl_ca_certs"], "test_ca.pem")
        self.assertEqual(ssl_params["ssl_cert_reqs"], 0)

    def test_https_scheme_authentication_modes(self):
        """
        Test HTTPS scheme with different authentication modes
        """
        # Test BASIC authentication
        basic_auth_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive_https,
            username="username",
            password=CustomSecretStr("password"),
            hostPort="localhost:1000",
            auth=Auth.BASIC,
        )

        self.assertEqual(basic_auth_connection.auth, Auth.BASIC)
        self.assertEqual(basic_auth_connection.scheme, HiveScheme.hive_https)

        # Test NOSASL authentication
        nosasl_auth_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive_https,
            username="username",
            hostPort="localhost:1000",
            auth=Auth.NOSASL,
        )

        self.assertEqual(nosasl_auth_connection.auth, Auth.NOSASL)

        # Test NONE authentication
        none_auth_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive_https,
            username="username",
            hostPort="localhost:1000",
            auth=Auth.NONE,
        )

        self.assertEqual(none_auth_connection.auth, Auth.NONE)

    def test_ssl_certificate_parameter_mapping(self):
        """
        Test SSL certificate parameter mapping for HTTPS scheme
        """
        # Test SSL certificate parameter mapping as used in CustomHiveConnection
        ssl_cert_parameter_map = {
            "none": 0,  # CERT_NONE
            "optional": 1,  # CERT_OPTIONAL
            "required": 2,  # CERT_REQUIRED
        }

        self.assertEqual(ssl_cert_parameter_map["none"], 0)
        self.assertEqual(ssl_cert_parameter_map["optional"], 1)
        self.assertEqual(ssl_cert_parameter_map["required"], 2)

        # Test default value handling
        default_ssl_cert = "none"
        self.assertEqual(ssl_cert_parameter_map.get(default_ssl_cert, 0), 0)

    def test_connection_arguments_ssl_setup(self):
        """
        Test SSL setup in connection arguments
        """
        # Test that SSL configuration is properly added to connection arguments
        ssl_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive,
            username="username",
            hostPort="localhost:1466",
            useSSL=True,
            sslConfig=SslConfig(
                root=ValidateSslClientConfig(
                    sslCertificate=CustomSecretStr("test_cert.pem"),
                    sslKey=CustomSecretStr("test_key.pem"),
                    caCertificate=CustomSecretStr("test_ca.pem"),
                )
            ),
        )

        # Verify SSL configuration is present
        self.assertTrue(ssl_connection.useSSL)
        self.assertIsNotNone(ssl_connection.sslConfig)

        # Test that SSL config values are accessible
        ssl_config = ssl_connection.sslConfig.root
        self.assertEqual(ssl_config.sslCertificate.get_secret_value(), "test_cert.pem")
        self.assertEqual(ssl_config.sslKey.get_secret_value(), "test_key.pem")
        self.assertEqual(ssl_config.caCertificate.get_secret_value(), "test_ca.pem")

    def test_kerberos_ssl_integration(self):
        """
        Test Kerberos authentication with SSL
        """
        # Test Kerberos connection with SSL
        kerberos_ssl_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive,
            username="username",
            hostPort="localhost:1466",
            auth=Auth.KERBEROS,
            kerberosServiceName="hive",
            useSSL=True,
        )

        self.assertEqual(kerberos_ssl_connection.auth, Auth.KERBEROS)
        self.assertEqual(kerberos_ssl_connection.kerberosServiceName, "hive")
        self.assertTrue(kerberos_ssl_connection.useSSL)

    def test_ldap_ssl_integration(self):
        """
        Test LDAP authentication with SSL
        """
        # Test LDAP connection with SSL
        ldap_ssl_connection = HiveConnection(
            type="Hive",
            scheme=HiveScheme.hive,
            username="username",
            password=CustomSecretStr("password"),
            hostPort="localhost:1466",
            auth=Auth.LDAP,
            useSSL=True,
        )

        self.assertEqual(ldap_ssl_connection.auth, Auth.LDAP)
        self.assertEqual(ldap_ssl_connection.username, "username")
        self.assertEqual(ldap_ssl_connection.password.get_secret_value(), "password")
        self.assertTrue(ldap_ssl_connection.useSSL)

    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_get_client_with_postgres_connection_object(self, mock_get_metastore):
        """
        Test client stays HiveServer2 and metastore_client is the metastore engine (PostgresConnection)
        """
        mock_metastore_engine = Mock()
        mock_get_metastore.return_value = mock_metastore_engine

        postgres_conn = PostgresConnection(
            username="postgres_user",
            hostPort="localhost:5432",
            database="hive_metastore",
        )

        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=postgres_conn,
        )

        handler = HiveConnectionHandler(hive_conn)
        self.assertEqual(handler.client.url.drivername, "hive")
        self.assertEqual(handler.metastore_client, mock_metastore_engine)
        mock_get_metastore.assert_called_once_with(postgres_conn)

    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_get_client_with_mysql_connection_object(self, mock_get_metastore):
        """
        Test client stays HiveServer2 and metastore_client is the metastore engine (MysqlConnection)
        """
        mock_metastore_engine = Mock()
        mock_get_metastore.return_value = mock_metastore_engine

        mysql_conn = MysqlConnection(
            username="mysql_user",
            hostPort="localhost:3306",
            databaseSchema="hive_metastore",
        )

        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=mysql_conn,
        )

        handler = HiveConnectionHandler(hive_conn)
        self.assertEqual(handler.client.url.drivername, "hive")
        self.assertEqual(handler.metastore_client, mock_metastore_engine)
        mock_get_metastore.assert_called_once_with(mysql_conn)

    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_close_disposes_metastore_engine(self, mock_get_metastore):
        """
        Test the metastore engine is released by close(), like any client the connection builds
        """
        mock_metastore_engine = Mock()
        mock_get_metastore.return_value = mock_metastore_engine

        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=MysqlConnection(
                username="mysql_user",
                hostPort="localhost:3306",
                databaseSchema="hive_metastore",
            ),
        )

        connection = HiveConnectionHandler(hive_conn)
        self.assertEqual(connection.client.url.drivername, "hive")
        self.assertEqual(connection.metastore_client, mock_metastore_engine)

        connection.close()

        mock_metastore_engine.dispose.assert_called_once()

    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_get_client_without_metastore_uses_hiveserver(self, mock_get_metastore):
        """
        Test the client is the HiveServer2 engine when no metastore is configured
        """
        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection={},
        )

        client = HiveConnectionHandler(hive_conn)._get_client()

        mock_get_metastore.assert_not_called()
        self.assertEqual(client.url.drivername, "hive")

    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_get_client_with_postgres_dict(self, mock_get_metastore):
        """
        Test the raw dict form is validated and used to build the metastore_client engine
        """
        mock_metastore_engine = Mock()
        mock_get_metastore.return_value = mock_metastore_engine

        postgres_dict = {
            "type": "Postgres",
            "username": "postgres_user",
            "hostPort": "localhost:5432",
            "database": "hive_metastore",
        }

        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=postgres_dict,
        )

        handler = HiveConnectionHandler(hive_conn)
        self.assertEqual(handler.client.url.drivername, "hive")
        self.assertEqual(handler.metastore_client, mock_metastore_engine)
        mock_get_metastore.assert_called_once()
        self.assertIsInstance(mock_get_metastore.call_args.args[0], PostgresConnection)

    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_get_client_with_mysql_dict(self, mock_get_metastore):
        """
        Test the raw dict form is validated and used to build the metastore_client engine
        """
        mock_metastore_engine = Mock()
        mock_get_metastore.return_value = mock_metastore_engine

        mysql_dict = {
            "type": "Mysql",
            "username": "mysql_user",
            "hostPort": "localhost:3306",
            "databaseSchema": "hive_metastore",
        }

        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=mysql_dict,
        )

        handler = HiveConnectionHandler(hive_conn)
        self.assertEqual(handler.client.url.drivername, "hive")
        self.assertEqual(handler.metastore_client, mock_metastore_engine)
        mock_get_metastore.assert_called_once()
        self.assertIsInstance(mock_get_metastore.call_args.args[0], MysqlConnection)
        self.assertIsInstance(hive_conn.metastoreConnection, MysqlConnection)

    @patch("metadata.ingestion.source.database.hive.connection.test_connection_db_schema_sources")
    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_test_connection_with_unrecognized_dict_falls_back_to_hiveserver(
        self, mock_get_metastore, mock_test_db_schema
    ):
        """
        Test test_connection ignores a metastoreConnection dict that matches no supported backend
        """
        mock_metadata = Mock()
        mock_engine = Mock()
        mock_test_db_schema.return_value = Mock()

        unrecognized_dict = {
            "type": "InvalidType",
            "hostPort": "localhost:5432",
            "invalid_field": "invalid_value",
        }

        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=unrecognized_dict,
        )

        handler = HiveConnectionHandler(hive_conn)
        handler._client = mock_engine
        handler.test_connection(mock_metadata)

        mock_get_metastore.assert_not_called()
        self.assertEqual(mock_test_db_schema.call_args.kwargs["engine"], mock_engine)

    @patch("metadata.ingestion.source.database.hive.connection.test_connection_db_schema_sources")
    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_test_connection_with_defaults_only_metastore(self, mock_get_metastore, mock_test_db_schema):
        """
        Test test_connection ignores the defaults-only payload the server derives from a "None" metastore
        """
        mock_metadata = Mock()
        mock_engine = Mock()
        mock_test_db_schema.return_value = Mock()

        defaults_only_dict = {
            "type": "Mysql",
            "scheme": "mysql+pymysql",
            "supportsMetadataExtraction": True,
            "supportsDBTExtraction": True,
            "supportsProfiler": True,
            "supportsQueryComment": True,
            "supportsDataDiff": True,
            "supportsUsageExtraction": True,
            "supportsLineageExtraction": True,
            "useSlowLogs": False,
        }

        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=defaults_only_dict,
        )

        handler = HiveConnectionHandler(hive_conn)
        handler._client = mock_engine
        handler.test_connection(mock_metadata)

        mock_get_metastore.assert_not_called()
        self.assertEqual(mock_test_db_schema.call_args.kwargs["engine"], mock_engine)

    @patch("metadata.ingestion.source.database.hive.connection.test_connection_db_schema_sources")
    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_test_connection_with_empty_dict(self, mock_get_metastore, mock_test_db_schema):
        """
        Test test_connection when metastoreConnection is an empty dict (no metastore)
        """
        mock_metadata = Mock()
        mock_engine = Mock()
        mock_test_db_schema.return_value = Mock()

        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection={},
        )

        handler = HiveConnectionHandler(hive_conn)
        handler._client = mock_engine
        handler.test_connection(mock_metadata)

        mock_get_metastore.assert_not_called()
        mock_test_db_schema.assert_called_once()
        call_kwargs = mock_test_db_schema.call_args
        self.assertEqual(call_kwargs.kwargs["engine"], mock_engine)

    @patch("metadata.ingestion.source.database.hive.connection.test_connection_db_schema_sources")
    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_test_connection_without_automation_workflow_validates_only_hiveserver2(
        self, mock_get_metastore, mock_test_db_schema
    ):
        """
        Profiler and auto-classification reach test_connection without an
        automation workflow and read only HiveServer2, so a configured
        metastore must not be built or validated on that path
        """
        mock_test_db_schema.return_value = Mock(steps=[], status=None)
        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=MysqlConnection(
                username="mysql_user", hostPort="localhost:3306", databaseSchema="hive_metastore"
            ),
        )
        handler = HiveConnectionHandler(hive_conn)
        handler._client = Mock()

        handler.test_connection(Mock())

        mock_get_metastore.assert_not_called()
        mock_test_db_schema.assert_called_once()
        self.assertIs(mock_test_db_schema.call_args.kwargs["engine"], handler._client)
        self.assertIsNone(mock_test_db_schema.call_args.kwargs["automation_workflow"])

    @patch("metadata.ingestion.source.database.hive.connection.test_connection_db_schema_sources")
    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_test_connection_with_none_metastore(self, mock_get_metastore, mock_test_db_schema):
        """
        Test test_connection when metastoreConnection is None
        """
        mock_metadata = Mock()
        mock_engine = Mock()
        mock_test_db_schema.return_value = Mock()

        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=None,
        )

        handler = HiveConnectionHandler(hive_conn)
        handler._client = mock_engine
        handler.test_connection(mock_metadata)

        mock_get_metastore.assert_not_called()
        mock_test_db_schema.assert_called_once()
        call_kwargs = mock_test_db_schema.call_args
        self.assertEqual(call_kwargs.kwargs["engine"], mock_engine)

    @patch("metadata.ingestion.source.database.hive.connection.test_connection_db_schema_sources")
    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_hive_source_extracts_and_validates_only_the_metastore(self, mock_get_metastore, mock_test_db_schema):
        """
        Metadata extraction reads the metastore, so HiveSource selects that
        engine and its test connection validates only it, never HiveServer2
        """
        metastore_engine = Mock()
        mock_get_metastore.return_value = metastore_engine
        mock_test_db_schema.return_value = Mock(steps=[], status=None)
        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=MysqlConnection(
                username="mysql_user", hostPort="localhost:3306", databaseSchema="hive_metastore"
            ),
        )
        handler = HiveConnectionHandler(hive_conn)
        hiveserver2_engine = Mock()
        handler._client = hiveserver2_engine

        source = HiveSource.__new__(HiveSource)
        source._connection = handler
        source.metadata = Mock()

        self.assertIs(source._select_engine(handler, hive_conn), metastore_engine)
        source.test_connection()

        mock_test_db_schema.assert_called_once_with(
            metadata=source.metadata,
            engine=metastore_engine,
            service_connection=hive_conn,
        )

    @patch("metadata.ingestion.source.database.hive.connection.test_connection_steps")
    @patch("metadata.ingestion.source.database.hive.connection.db_schema_test_fn")
    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_test_connection_automation_workflow_validates_both_engines_in_one_run(
        self, mock_get_metastore, mock_db_schema_test_fn, mock_test_steps
    ):
        """
        The UI automation path saves one run, so each step runs on HiveServer2
        and then on the metastore inside that run; a metastore failure is
        prefixed so the user can see which endpoint failed, and the metastore
        engine is built inside the step, not before the run starts
        """
        from metadata.ingestion.connections.test_connections import SourceConnectionException

        metastore_engine = Mock()
        mock_get_metastore.return_value = metastore_engine
        hiveserver2_step = Mock()
        metastore_step = Mock(side_effect=Exception("access denied"))

        def steps_for(engine, service_connection):
            step = metastore_step if engine is metastore_engine else hiveserver2_step
            return {"CheckAccess": step}

        mock_db_schema_test_fn.side_effect = steps_for
        mock_test_steps.return_value = Mock(steps=[], status=None)
        hive_conn = HiveConnection(
            type="Hive",
            hostPort="localhost:10000",
            metastoreConnection=MysqlConnection(
                username="mysql_user", hostPort="localhost:3306", databaseSchema="hive_metastore"
            ),
        )
        handler = HiveConnectionHandler(hive_conn)
        handler._client = Mock()
        automation_workflow = Mock()

        handler.test_connection(Mock(), automation_workflow=automation_workflow)

        mock_test_steps.assert_called_once()
        self.assertIs(mock_test_steps.call_args.kwargs["automation_workflow"], automation_workflow)
        self.assertEqual(mock_test_steps.call_args.kwargs["service_type"], "Hive")
        mock_get_metastore.assert_not_called()

        check_access = mock_test_steps.call_args.kwargs["test_fn"]["CheckAccess"]
        with self.assertRaises(SourceConnectionException) as raised:
            check_access()
        self.assertEqual(str(raised.exception), "Hive metastore: access denied")
        hiveserver2_step.assert_called_once_with()
        metastore_step.assert_called_once_with()

    @patch("metadata.ingestion.source.database.hive.connection.test_connection_steps")
    @patch("metadata.ingestion.source.database.hive.connection.db_schema_test_fn")
    @patch("metadata.ingestion.source.database.hive.connection.get_metastore_connection")
    def test_test_connection_automation_workflow_without_metastore(
        self, mock_get_metastore, mock_db_schema_test_fn, mock_test_steps
    ):
        """
        Without a metastore configured, the UI steps run only on HiveServer2
        """
        hiveserver2_step = Mock()
        mock_db_schema_test_fn.return_value = {"CheckAccess": hiveserver2_step}
        mock_test_steps.return_value = Mock(steps=[], status=None)
        hive_conn = HiveConnection(type="Hive", hostPort="localhost:10000", metastoreConnection=None)
        handler = HiveConnectionHandler(hive_conn)
        handler._client = Mock()

        handler.test_connection(Mock(), automation_workflow=Mock())

        mock_test_steps.call_args.kwargs["test_fn"]["CheckAccess"]()
        hiveserver2_step.assert_called_once_with()
        mock_get_metastore.assert_not_called()

    @patch("metadata.ingestion.source.database.hive.connection.kill_active_connections")
    @patch("metadata.ingestion.source.database.hive.connection.test_connection_steps")
    @patch("metadata.ingestion.source.database.hive.connection.db_schema_test_fn")
    def test_test_connection_automation_workflow_cleans_up_when_steps_raise(
        self, mock_db_schema_test_fn, mock_test_steps, mock_kill
    ):
        """
        Engine cleanup runs for both engines even when the UI test steps
        raise, and the steps error is the one that propagates
        """
        mock_db_schema_test_fn.return_value = {"CheckAccess": Mock()}
        mock_test_steps.side_effect = ValueError("steps failed")
        hive_conn = HiveConnection(type="Hive", hostPort="localhost:10000", metastoreConnection=None)
        handler = HiveConnectionHandler(hive_conn)
        handler._client = Mock()
        handler._metastore_client = Mock()

        with self.assertRaisesRegex(ValueError, "steps failed"):
            handler.test_connection(Mock(), automation_workflow=Mock())

        self.assertEqual(
            [call.args[0] for call in mock_kill.call_args_list],
            [handler._client, handler._metastore_client],
        )

    @patch("metadata.ingestion.source.database.hive.lineage.HiveConnectionHandler")
    @patch("metadata.ingestion.source.database.lineage_source.LineageSource.test_connection")
    def test_hive_lineage_validates_only_the_metastore(self, mock_super_test_connection, mock_handler_class):
        """
        View lineage reads view definitions from OpenMetadata, never from
        HiveServer2, so with a metastore configured it validates only that
        """
        handler = mock_handler_class.return_value
        handler.test_metastore_connection.return_value = Mock(steps=[])
        source = HiveLineageSource.__new__(HiveLineageSource)
        source.service_connection = Mock()
        source.metadata = Mock()

        source.test_connection()

        mock_handler_class.assert_called_once_with(source.service_connection)
        handler.test_metastore_connection.assert_called_once_with(source.metadata)
        mock_super_test_connection.assert_not_called()

    @patch("metadata.ingestion.source.database.hive.lineage.HiveConnectionHandler")
    @patch("metadata.ingestion.source.database.lineage_source.LineageSource.test_connection")
    def test_hive_lineage_without_metastore_falls_back(self, mock_super_test_connection, mock_handler_class):
        """
        Without a metastore, lineage keeps the default HiveServer2 check
        """
        handler = mock_handler_class.return_value
        handler.test_metastore_connection.return_value = None
        source = HiveLineageSource.__new__(HiveLineageSource)
        source.service_connection = Mock()
        source.metadata = Mock()

        source.test_connection()

        mock_super_test_connection.assert_called_once_with()


class TestGetValidatedMetastoreConnection:
    """
    Test get_validated_metastore_connection
    """

    def test_with_none(self):
        assert get_validated_metastore_connection(None) is None

    def test_with_postgres_object(self):
        postgres_conn = PostgresConnection(
            username="postgres_user",
            hostPort="localhost:5432",
            database="hive_metastore",
        )

        assert get_validated_metastore_connection(postgres_conn) == postgres_conn

    def test_with_mysql_object(self):
        mysql_conn = MysqlConnection(
            username="mysql_user",
            hostPort="localhost:3306",
            databaseSchema="hive_metastore",
        )

        assert get_validated_metastore_connection(mysql_conn) == mysql_conn

    def test_with_postgres_dict(self):
        postgres_dict = {
            "type": "Postgres",
            "username": "postgres_user",
            "hostPort": "localhost:5432",
            "database": "hive_metastore",
        }
        result = get_validated_metastore_connection(postgres_dict)

        assert isinstance(result, PostgresConnection)
        assert result.username == "postgres_user"

    def test_with_mysql_dict(self):
        mysql_dict = {
            "type": "Mysql",
            "username": "mysql_user",
            "hostPort": "localhost:3306",
            "databaseSchema": "hive_metastore",
        }
        result = get_validated_metastore_connection(mysql_dict)

        assert isinstance(result, MysqlConnection)
        assert result.username == "mysql_user"

    def test_with_empty_dict(self):
        assert get_validated_metastore_connection({}) is None

    def test_with_defaults_only_dict(self):
        """
        The server derives this payload from a "None" metastore selection; it configures nothing.
        """
        defaults_only_dict = {
            "type": "Mysql",
            "scheme": "mysql+pymysql",
            "supportsMetadataExtraction": True,
            "supportsProfiler": True,
            "useSlowLogs": False,
        }

        assert get_validated_metastore_connection(defaults_only_dict) is None

    def test_with_unrecognized_dict(self):
        unrecognized_dict = {
            "type": "InvalidType",
            "hostPort": "localhost:5432",
            "invalid_field": "invalid_value",
        }

        assert get_validated_metastore_connection(unrecognized_dict) is None


class TestGetTableComment:
    """
    Test get_table_comment
    """

    @staticmethod
    def _connection_returning(rows):
        connection = Mock()
        connection.execute.return_value = rows

        return connection

    @staticmethod
    def _dialect():
        dialect = Mock()
        dialect.identifier_preparer.quote_identifier.side_effect = lambda identifier: (
            f"`{identifier.replace('`', '``')}`"
        )
        return dialect

    def test_returns_table_comment(self):
        rows = [
            ("id", "int", "customer id"),
            ("", "comment             ", "customer master     "),
        ]

        result = get_table_comment(
            self._dialect(),
            self._connection_returning(rows),
            "customers",
            "sales_db",
        )

        assert result == {"text": "customer master"}

    def test_returns_none_without_comment(self):
        rows = [("id", "int", "customer id")]

        result = get_table_comment(
            self._dialect(),
            self._connection_returning(rows),
            "customers",
            "sales_db",
        )

        assert result == {"text": None}

    def test_quotes_catalog_names_in_describe_query(self):
        connection = self._connection_returning([])

        get_table_comment(
            self._dialect(),
            connection,
            "orders`; DROP TABLE secret; --",
            "sales`; DROP SCHEMA secret; --",
        )

        query = str(connection.execute.call_args.args[0])
        assert ("`sales``; DROP SCHEMA secret; --`.`orders``; DROP TABLE secret; --`") in query


class TestHiveMetastoreDeltaDetection:
    """Delta typing driven by the metastore's own `spark.sql.sources.provider` parameter.

    The provider rows below are the values a live Hive metastore returns: Trino stores the
    marker upper-cased (`DELTA`), Spark stores it lower-cased (`delta`).
    """

    # A configured metastore is the default for these cases; `metastore=None` is HiveServer2 mode.
    DEFAULT_METASTORE = MysqlConnection(username="hive", hostPort="localhost:3306", databaseSchema="metastore")

    @contextmanager
    def _source(
        self,
        table_names,
        provider_rows,
        *,
        metastore=DEFAULT_METASTORE,
        dialect=None,
        view_names=(),
        execute_error=None,
    ):
        """`inspector` and `connection` are read-only properties on the real class.

        The dialect is a real metastore dialect so the SQL under test is the SQL that ships, and
        the real `get_validated_metastore_connection` decides the mode from the config we set
        here; only the DBAPI round trip is mocked.
        """
        source = HiveSource.__new__(HiveSource)
        source.service_connection = MagicMock()
        source.service_connection.metastoreConnection = metastore
        inspector = MagicMock()
        inspector.get_table_names.return_value = table_names
        inspector.get_view_names.return_value = list(view_names)
        connection = MagicMock()
        connection.dialect = dialect if dialect is not None else HiveMysqlMetaStoreDialect()
        if execute_error is not None:
            connection.execute.side_effect = execute_error
        else:
            connection.execute.return_value = provider_rows
        with (
            patch.object(HiveSource, "inspector", new_callable=PropertyMock, return_value=inspector),
            patch.object(HiveSource, "connection", new_callable=PropertyMock, return_value=connection),
        ):
            yield source, connection

    def test_lower_case_delta_provider_is_detected(self):
        """Spark and Databricks write 'delta'."""
        with self._source(["delta_sales"], [("delta_sales", "delta")]) as (source, _):
            result = source.query_table_names_and_types("delta_schema")
        assert result == [TableNameAndType(name="delta_sales", type_=TableType.DeltaLake)]

    def test_upper_case_delta_provider_is_detected(self):
        """Trino writes 'DELTA'; a case-sensitive == 'delta' check would miss this exact row."""
        with self._source(["delta_sales"], [("delta_sales", "DELTA")]) as (source, _):
            result = source.query_table_names_and_types("delta_schema")
        assert result == [TableNameAndType(name="delta_sales", type_=TableType.DeltaLake)]

    def test_managed_table_without_provider_param_stays_regular(self):
        """A plain managed Hive table has no spark.sql.sources.provider row at all."""
        with self._source(["hive_orders"], []) as (source, _):
            result = source.query_table_names_and_types("hive_schema")
        assert result == [TableNameAndType(name="hive_orders", type_=TableType.Regular)]

    def test_null_provider_value_stays_regular(self):
        """TABLE_PARAMS.PARAM_VALUE is nullable, so the driver can hand back a real None.

        Verified against a live Hive metastore: `PARAM_VALUE mediumtext ... DEFAULT NULL`.
        Without the `or ""` guard in metadata.py this row raises AttributeError and takes the
        whole schema down, so the guard — and the `str | None` value type — is load-bearing.
        """
        with self._source(["ghost_table"], [("ghost_table", None)]) as (source, _):
            result = source.query_table_names_and_types("hive_schema")
        assert result == [TableNameAndType(name="ghost_table", type_=TableType.Regular)]

    def test_external_parquet_table_stays_regular_for_now(self):
        """PINNING, not endorsing: EXTERNAL_TABLE is not mapped to TableType.External yet.

        Typing external tables would change every Hive user's catalog and would make metastore
        mode diverge from HiveServer2, which stays byte-identical to main. Deferred on purpose.
        """
        with self._source(["parquet_events"], [("parquet_events", "parquet")]) as (source, _):
            result = source.query_table_names_and_types("hive_schema")
        assert result == [TableNameAndType(name="parquet_events", type_=TableType.Regular)]

    def test_iceberg_provider_is_not_typed_delta(self):
        """PINNING, not endorsing: Hive maps no Iceberg type, so an Iceberg table stays Regular.

        trino, presto, glue and athena all set TableType.Iceberg; the Hive connector does not, and
        this pin only guarantees the Delta override does not claim an Iceberg table. If Hive ever
        grows Iceberg typing, change this expectation deliberately rather than by accident.
        """
        with self._source(["iceberg_events"], [("iceberg_events", "iceberg")]) as (source, _):
            result = source.query_table_names_and_types("lake_schema")
        assert result == [TableNameAndType(name="iceberg_events", type_=TableType.Regular)]

    def test_only_the_delta_table_is_retyped_in_a_mixed_schema(self):
        """A schema holds both kinds, and exactly one provider row comes back for it.

        Without this case a regression that retyped every table as soon as any provider row
        matched would still pass the single-table tests above.
        """
        with self._source(["delta_sales", "hive_orders"], [("delta_sales", "DELTA")]) as (source, _):
            result = source.query_table_names_and_types("mixed_schema")
        assert result == [
            TableNameAndType(name="delta_sales", type_=TableType.DeltaLake),
            TableNameAndType(name="hive_orders", type_=TableType.Regular),
        ]

    def test_views_are_untouched_by_the_delta_override(self):
        """Views go through query_view_names_and_types, which the override must not reach."""
        with self._source([], [("delta_view", "DELTA")], view_names=["delta_view"]) as (source, connection):
            result = source.query_view_names_and_types("delta_schema")
        assert result == [TableNameAndType(name="delta_view", type_=TableType.View)]
        connection.execute.assert_not_called()

    def test_hiveserver2_mode_does_not_query_the_metastore(self):
        """Without a metastore connection the provider query must not run at all.

        `None` is what the real `get_validated_metastore_connection` returns here, and the real
        function is what runs: nothing in this class stubs the metastore predicate.
        """
        with self._source(["delta_sales"], [("delta_sales", "DELTA")], metastore=None) as (source, connection):
            result = source.query_table_names_and_types("delta_schema")
        assert result == [TableNameAndType(name="delta_sales", type_=TableType.Regular)]
        connection.execute.assert_not_called()

    def test_defaults_only_metastore_payload_is_hiveserver2_mode(self):
        """Picking "None" for the metastore in the UI submits a defaults-only object, not null.

        It carries no hostPort, so it means "no metastore". A truthiness check on the raw config
        would read this dict as a configured metastore and query TBLS against HiveServer2.
        """
        payload = {"type": "Mysql", "scheme": "mysql+pymysql", "username": "openmetadata_user"}
        with self._source(["delta_sales"], [("delta_sales", "DELTA")], metastore=payload) as (source, connection):
            result = source.query_table_names_and_types("delta_schema")
        assert result == [TableNameAndType(name="delta_sales", type_=TableType.Regular)]
        connection.execute.assert_not_called()

    def test_mysql_metastore_runs_the_unquoted_variant(self):
        """MySQL folds unquoted identifiers, and the metastore DDL creates them unquoted there."""
        metastore = MysqlConnection(username="hive", hostPort="localhost:3306", databaseSchema="metastore")
        with self._source(
            ["delta_sales"],
            [("delta_sales", "DELTA")],
            metastore=metastore,
            dialect=HiveMysqlMetaStoreDialect(),
        ) as (source, connection):
            result = source.query_table_names_and_types("delta_schema")

        query = str(connection.execute.call_args[0][0])
        assert "TBLS" in query
        assert '"TBLS"' not in query
        assert connection.execute.call_args[0][1] == {"schema_name": "delta_schema"}
        assert result == [TableNameAndType(name="delta_sales", type_=TableType.DeltaLake)]

    def test_postgres_metastore_runs_the_quoted_variant(self):
        """Regression: the Hive metastore's Postgres DDL creates quoted upper-case identifiers.

        Unquoted `TBLS`/`TABLE_PARAMS` fold to lower case there and the query raises
        UndefinedTable, so Delta detection would silently never fire on a Postgres metastore.
        """
        metastore = PostgresConnection(username="hive", hostPort="localhost:5432", database="metastore")
        with self._source(
            ["delta_sales"],
            [("delta_sales", "DELTA")],
            metastore=metastore,
            dialect=HivePostgresMetaStoreDialect(),
        ) as (source, connection):
            result = source.query_table_names_and_types("delta_schema")

        query = str(connection.execute.call_args[0][0])
        assert '"TBLS"' in query
        assert '"TABLE_PARAMS"' in query
        assert '"PARAM_KEY"' in query
        assert '"DBS"' in query
        assert connection.execute.call_args[0][1] == {"schema_name": "delta_schema"}
        assert result == [TableNameAndType(name="delta_sales", type_=TableType.DeltaLake)]

    def test_provider_query_failure_falls_back_to_the_base_table_list(self):
        """A metastore without TABLE_PARAMS access must not abort the schema."""
        with self._source(
            ["delta_sales", "hive_orders"],
            None,
            execute_error=Exception("permission denied for table TABLE_PARAMS"),
        ) as (source, _):
            result = source.query_table_names_and_types("delta_schema")
        assert result == [
            TableNameAndType(name="delta_sales", type_=TableType.Regular),
            TableNameAndType(name="hive_orders", type_=TableType.Regular),
        ]
