# pylint: disable=line-too-long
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
Unit tests for datalake source
"""

import csv
import io
from copy import deepcopy
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import MagicMock, patch

import pandas as pd
import pytest

from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.table import Column, DataType, TableType
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseConnection,
    DatabaseService,
    DatabaseServiceType,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.source.database.datalake.metadata import DatalakeSource
from metadata.readers.dataframe.avro import AvroDataFrameReader
from metadata.readers.dataframe.json import JSONDataFrameReader
from metadata.readers.dataframe.reader_factory import SupportedTypes
from metadata.readers.file.base import ReadException
from metadata.utils.datalake.datalake_utils import (
    GenericDataFrameColumnParser,
    JsonDataFrameColumnParser,
)

mock_datalake_config = {
    "source": {
        "type": "datalake",
        "serviceName": "local_datalake",
        "serviceConnection": {
            "config": {
                "type": "Datalake",
                "configSource": {
                    "securityConfig": {
                        "awsAccessKeyId": "aws_access_key_id",
                        "awsSecretAccessKey": "aws_secret_access_key",
                        "awsRegion": "us-east-2",
                        "endPointURL": "https://endpoint.com/",
                    }
                },
                "bucketName": "my_bucket",
            }
        },
        "sourceConfig": {
            "config": {
                "type": "DatabaseMetadata",
                "schemaFilterPattern": {
                    "excludes": [
                        "^test.*",
                        ".*test$",
                    ]
                },
            }
        },
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "datalake"},
        }
    },
}

MOCK_S3_SCHEMA = {
    "Buckets": [
        {"Name": "test_datalake"},
        {"Name": "test_gcs"},
        {"Name": "s3_test"},
        {"Name": "my_bucket"},
    ]
}

MOCK_GCS_SCHEMA = [
    SimpleNamespace(name="test_datalake"),
    SimpleNamespace(name="test_gcs"),
    SimpleNamespace(name="s3_test"),
    SimpleNamespace(name="my_bucket"),
]

EXPECTED_SCHEMA = ["my_bucket"]
EXPECTED_GCS_SCHEMA = ["my_bucket"]


MOCK_DATABASE_SERVICE = DatabaseService(
    id="85811038-099a-11ed-861d-0242ac120002",
    name="local_datalake",
    connection=DatabaseConnection(),
    serviceType=DatabaseServiceType.Postgres,
)

MOCK_DATABASE = Database(
    id="2aaa012e-099a-11ed-861d-0242ac120002",
    name="118146679784",
    fullyQualifiedName="local_datalake.default",
    displayName="118146679784",
    description="",
    service=EntityReference(
        id="85811038-099a-11ed-861d-0242ac120002",
        type="databaseService",
    ),
)

EXAMPLE_JSON_TEST_1 = b"""
{"name":"John","age":16,"sex":"M"}
{"name":"Milan","age":19,"sex":"M"}
"""

EXAMPLE_JSON_TEST_2 = b"""
{"name":"John","age":16,"sex":"M"}
"""

EXAMPLE_JSON_TEST_3 = b"""
{
    "name":"John",
    "age":16,
    "sex":"M",
    "address":{
        "city":"Mumbai",
        "state":"Maharashtra",
        "country":"India",
        "coordinates":{
            "lat":123,
            "lon":123
        }
    }
}
"""

EXAMPLE_JSON_TEST_4 = b"""
[
    {"name":"John","age":16,"sex":"M","address":null},
    {
        "name":"John",
        "age":16,
        "sex":"M",
        "address":{
            "city":"Mumbai",
            "state":"Maharashtra",
            "country":"India",
            "coordinates":{
                "lat":123,
                "lon":123
            }
        }
    }
]
"""

EXAMPLE_JSON_COL_3 = [
    Column(
        name="name",
        dataType="STRING",
        dataTypeDisplay="STRING",
        displayName="name",
    ),
    Column(
        name="age",
        dataType="INT",
        dataTypeDisplay="INT",
        displayName="age",
    ),
    Column(
        name="sex",
        dataType="STRING",
        dataTypeDisplay="STRING",
        displayName="sex",
    ),
    Column(
        name="address",
        dataType="JSON",
        dataTypeDisplay="JSON",
        displayName="address",
        children=[
            Column(
                name="city",
                dataType="STRING",
                dataTypeDisplay="STRING",
                displayName="city",
            ),
            Column(
                name="state",
                dataType="STRING",
                dataTypeDisplay="STRING",
                displayName="state",
            ),
            Column(
                name="country",
                dataType="STRING",
                dataTypeDisplay="STRING",
                displayName="country",
            ),
            Column(
                name="coordinates",
                dataType="JSON",
                dataTypeDisplay="JSON",
                displayName="coordinates",
                children=[
                    Column(
                        name="lat",
                        dataType="INT",
                        dataTypeDisplay="INT",
                        displayName="lat",
                    ),
                    Column(
                        name="lon",
                        dataType="INT",
                        dataTypeDisplay="INT",
                        displayName="lon",
                    ),
                ],
            ),
        ],
    ),
]


EXAMPLE_JSON_COL_4 = deepcopy(EXAMPLE_JSON_COL_3)

EXAMPLE_JSON_TEST_5 = """
{
  "$schema": "http://json-schema.org/draft-07/schema#",
  "title": "Person",
  "type": "object",
  "properties": {
    "firstName": {
      "type": "string",
      "title": "First Name",
      "description": "The person's first name."
    },
    "lastName": {
      "title": "Last Name",
      "type": "string",
      "description": "The person's last name."
    },
    "age": {
      "type": "integer",
      "description": "Age in years.",
      "minimum": 0
    }
  },
  "required": ["firstName", "lastName"]
}
"""

EXAMPLE_JSON_COL_5 = [
    Column(
        name="Person",
        dataType="RECORD",
        children=[
            Column(
                name="firstName",
                dataType="STRING",
                description="The person's first name.",
                displayName="First Name",
            ),
            Column(
                name="lastName",
                dataType="STRING",
                description="The person's last name.",
                displayName="Last Name",
            ),
            Column(
                name="age",
                dataType="INT",
                description="Age in years.",
            ),
        ],
    )
]


EXAMPLE_JSON_COL_4[3].children[3].children = [
    Column(
        name="lat",
        dataType="INT",
        dataTypeDisplay="INT",
        displayName="lat",
    ),
    Column(
        name="lon",
        dataType="INT",
        dataTypeDisplay="INT",
        displayName="lon",
    ),
]

EXPECTED_AVRO_COL_1 = [
    Column(
        name="level",
        dataType="RECORD",
        children=[
            Column(name="uid", dataType="INT", dataTypeDisplay="int"),
            Column(name="somefield", dataType="STRING", dataTypeDisplay="string"),
            Column(
                name="options",
                dataType="ARRAY",
                dataTypeDisplay="ARRAY<record>",
                arrayDataType="RECORD",
                children=[
                    Column(
                        name="lvl2_record",
                        dataType="RECORD",
                        children=[
                            Column(
                                name="item1_lvl2",
                                dataType="STRING",
                                dataTypeDisplay="string",
                            ),
                            Column(
                                name="item2_lvl2",
                                dataType="ARRAY",
                                arrayDataType="RECORD",
                                dataTypeDisplay="ARRAY<record>",
                                children=[
                                    Column(
                                        name="lvl3_record",
                                        dataType="RECORD",
                                        children=[
                                            Column(
                                                name="item1_lvl3",
                                                dataType="STRING",
                                                dataTypeDisplay="string",
                                            ),
                                            Column(
                                                name="item2_lvl3",
                                                dataType="STRING",
                                                dataTypeDisplay="string",
                                            ),
                                        ],
                                    ),
                                ],
                            ),
                        ],
                    )
                ],
            ),
        ],
    )
]


EXPECTED_AVRO_COL_2 = [
    Column(
        name="twitter_schema",
        dataType="RECORD",
        children=[
            Column(
                name="username",
                dataType="STRING",
                description="Name of the user account on Twitter.com",
                dataTypeDisplay="string",
            ),
            Column(
                name="tweet",
                dataType="STRING",
                dataTypeDisplay="string",
                description="The content of the user's Twitter message",
            ),
            Column(
                name="timestamp",
                dataType="LONG",
                dataTypeDisplay="long",
                description="Unix epoch time in seconds",
            ),
        ],
    )
]

AVRO_SCHEMA_FILE = b"""{
    "namespace": "openmetadata.kafka",
    "name": "level",
    "type": "record",
    "fields": [
        {
            "name": "uid",
            "type": "int"
        },
        {
            "name": "somefield",
            "type": "string"
        },
        {
            "name": "options",
            "type": {
                "type": "array",
                "items": {
                    "type": "record",
                    "name": "lvl2_record",
                    "fields": [
                        {
                            "name": "item1_lvl2",
                            "type": "string"
                        },
                        {
                            "name": "item2_lvl2",
                            "type": {
                                "type": "array",
                                "items": {
                                    "type": "record",
                                    "name": "lvl3_record",
                                    "fields": [
                                        {
                                            "name": "item1_lvl3",
                                            "type": "string"
                                        },
                                        {
                                            "name": "item2_lvl3",
                                            "type": "string"
                                        }
                                    ]
                                }
                            }
                        }
                    ]
                }
            }
        }
    ]
}"""

AVRO_DATA_FILE = b'Obj\x01\x04\x16avro.schema\xe8\x05{"type":"record","name":"twitter_schema","namespace":"com.miguno.avro","fields":[{"name":"username","type":"string","doc":"Name of the user account on Twitter.com"},{"name":"tweet","type":"string","doc":"The content of the user\'s Twitter message"},{"name":"timestamp","type":"long","doc":"Unix epoch time in seconds"}],"doc:":"A basic schema for storing Twitter messages"}\x14avro.codec\x08null\x00g\xc75)s\xef\xdf\x94\xad\xd3\x00~\x9e\xeb\xff\xae\x04\xc8\x01\x0cmigunoFRock: Nerf paper, scissors is fine.\xb2\xb8\xee\x96\n\x14BlizzardCSFWorks as intended.  Terran is IMBA.\xe2\xf3\xee\x96\ng\xc75)s\xef\xdf\x94\xad\xd3\x00~\x9e\xeb\xff\xae'


def _get_str_value(data):
    if data:
        if isinstance(data, str):
            return data
        return data.value

    return None


def custom_column_compare(self, other):
    return (
        self.name == other.name
        and self.displayName == other.displayName
        and self.description == other.description
        and self.dataTypeDisplay == other.dataTypeDisplay
        and self.children == other.children
        and _get_str_value(self.arrayDataType) == _get_str_value(other.arrayDataType)
    )


class DatalakeUnitTest(TestCase):
    """
    Datalake Source Unit Tests
    """

    @patch("metadata.ingestion.source.database.datalake.metadata.DatalakeSource.test_connection")
    def setUp(self, test_connection) -> None:
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_datalake_config)
        self.datalake_source = DatalakeSource.create(
            mock_datalake_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        self.datalake_source.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        self.datalake_source.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root

    def test_s3_schema_filer(self):
        self.datalake_source.client._client.list_buckets = lambda: MOCK_S3_SCHEMA
        assert list(self.datalake_source.get_database_schema_names()) == EXPECTED_SCHEMA

    def test_get_database_schema_names_propagates_discovery_error(self):
        """A permission/discovery error must raise (so the topology producer
        wrapper records a clean StackTraceError) instead of yielding an
        Either(left=...) that downstream code mis-reads as a schema name and
        turns into a masked TypeError."""
        self.datalake_source.client = MagicMock()
        self.datalake_source.client.get_database_schema_names.side_effect = PermissionError(
            "This request is not authorized to perform this operation."
        )

        with pytest.raises(PermissionError):
            list(self.datalake_source.get_database_schema_names())

    def test_json_file_parse(self):
        import tempfile

        import pandas as pd

        from metadata.generated.schema.entity.services.connections.database.datalakeConnection import (
            LocalConfig,
        )

        sample_dict = {"name": "John", "age": 16, "sex": "M"}

        exp_df_list = pd.DataFrame.from_records(
            [
                {"name": "John", "age": 16, "sex": "M"},
                {"name": "Milan", "age": 19, "sex": "M"},
            ]
        )
        exp_df_obj = pd.DataFrame.from_records([sample_dict])

        with tempfile.NamedTemporaryFile(mode="wb", suffix=".json", delete=False) as tmp1:
            tmp1.write(EXAMPLE_JSON_TEST_1)
            tmp1_path = tmp1.name

        with tempfile.NamedTemporaryFile(mode="wb", suffix=".json", delete=False) as tmp2:
            tmp2.write(EXAMPLE_JSON_TEST_2)
            tmp2_path = tmp2.name

        try:
            config = LocalConfig()
            reader = JSONDataFrameReader(config, None)

            result1 = reader._read(key=tmp1_path, bucket_name="")
            actual_df_1 = list(result1.dataframes())[0]  # noqa: RUF015
            assert actual_df_1.compare(exp_df_list).empty

            result2 = reader._read(key=tmp2_path, bucket_name="")
            actual_df_2 = list(result2.dataframes())[0]  # noqa: RUF015
            assert actual_df_2.compare(exp_df_obj).empty
        finally:
            import os

            os.unlink(tmp1_path)  # noqa: PTH108
            os.unlink(tmp2_path)  # noqa: PTH108

        Column.__eq__ = custom_column_compare

        with tempfile.NamedTemporaryFile(mode="wb", suffix=".json", delete=False) as tmp3:
            tmp3.write(EXAMPLE_JSON_TEST_3)
            tmp3_path = tmp3.name

        try:
            result3 = reader._read(key=tmp3_path, bucket_name="")
            dataframes = list(result3.dataframes())
            if dataframes:
                actual_df_3 = dataframes[0]
                actual_cols_3 = GenericDataFrameColumnParser._get_columns(actual_df_3)
                assert actual_cols_3 == EXAMPLE_JSON_COL_3
        finally:
            import os

            os.unlink(tmp3_path)  # noqa: PTH108

        with tempfile.NamedTemporaryFile(mode="wb", suffix=".json", delete=False) as tmp4:
            tmp4.write(EXAMPLE_JSON_TEST_4)
            tmp4_path = tmp4.name

        try:
            result4 = reader._read(key=tmp4_path, bucket_name="")
            dataframes = list(result4.dataframes())
            if dataframes:
                actual_df_4 = dataframes[0]
                actual_cols_4 = GenericDataFrameColumnParser._get_columns(actual_df_4)
                assert actual_cols_4 == EXAMPLE_JSON_COL_4
        finally:
            import os

            os.unlink(tmp4_path)  # noqa: PTH108

        json_parser = JsonDataFrameColumnParser(pd.DataFrame(), raw_data=EXAMPLE_JSON_TEST_5)
        actual_cols_5 = json_parser.get_columns()
        assert actual_cols_5 == EXAMPLE_JSON_COL_5

    def test_avro_file_parse(self):
        import tempfile

        from metadata.generated.schema.entity.services.connections.database.datalakeConnection import (
            LocalConfig,
        )

        Column.__eq__ = custom_column_compare

        with tempfile.NamedTemporaryFile(mode="wb", suffix=".avro", delete=False) as tmp1:
            tmp1.write(AVRO_SCHEMA_FILE)
            tmp1_path = tmp1.name

        try:
            config = LocalConfig()
            reader = AvroDataFrameReader(config, None)

            result1 = reader._read(key=tmp1_path, bucket_name="")
            if result1.columns:
                assert EXPECTED_AVRO_COL_1 == result1.columns  # noqa: SIM300
        finally:
            import os

            os.unlink(tmp1_path)  # noqa: PTH108

        with tempfile.NamedTemporaryFile(mode="wb", suffix=".avro", delete=False) as tmp2:
            tmp2.write(AVRO_DATA_FILE)
            tmp2_path = tmp2.name

        try:
            result2 = reader._read(key=tmp2_path, bucket_name="")
            if result2.columns:
                assert EXPECTED_AVRO_COL_2 == result2.columns  # noqa: SIM300
        finally:
            import os

            os.unlink(tmp2_path)  # noqa: PTH108


mock_datalake_gcs_config = {
    "source": {
        "type": "datalake",
        "serviceName": "local_datalake",
        "serviceConnection": {
            "config": {
                "type": "Datalake",
                "configSource": {
                    "securityConfig": {
                        "gcpConfig": {
                            "type": "service_account",
                            "projectId": "project_id",
                            "privateKeyId": "private_key_id",
                            "privateKey": "private_key",
                            "clientEmail": "gcpuser@project_id.iam.gserviceaccount.com",
                            "clientId": "1234",
                            "authUri": "https://accounts.google.com/o/oauth2/auth",
                            "tokenUri": "https://oauth2.googleapis.com/token",
                            "authProviderX509CertUrl": "https://www.googleapis.com/oauth2/v1/certs",
                            "clientX509CertUrl": "https://www.googleapis.com/oauth2/v1/certs",
                        }
                    }
                },
                "bucketName": "my_bucket",
                "prefix": "prefix",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "loggerLevel": "DEBUG",
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "datalake"},
        },
    },
}

mock_multiple_project_id = deepcopy(mock_datalake_gcs_config)

mock_multiple_project_id["source"]["serviceConnection"]["config"]["configSource"]["securityConfig"]["gcpConfig"][
    "projectId"
] = ["project_id", "project_id2"]


class DatalakeGCSUnitTest(TestCase):
    """
    Datalake Source Unit Tests
    """

    @patch("metadata.ingestion.source.database.datalake.metadata.DatalakeSource.test_connection")
    @patch("metadata.utils.credentials.validate_private_key")
    @patch("google.cloud.storage.Client")
    def setUp(self, _, __, test_connection) -> None:
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_datalake_gcs_config)
        self.datalake_source = DatalakeSource.create(
            mock_datalake_gcs_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        self.datalake_source.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        self.datalake_source.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root

    @patch("metadata.ingestion.source.database.datalake.metadata.DatalakeSource.test_connection")
    @patch("google.cloud.storage.Client")
    @patch("metadata.utils.credentials.validate_private_key")
    def test_multiple_project_id_implementation(self, validate_private_key, storage_client, test_connection):
        print(mock_multiple_project_id)  # noqa: T201
        self.datalake_source_multiple_project_id = DatalakeSource.create(
            mock_multiple_project_id["source"],
            OpenMetadataWorkflowConfig.model_validate(mock_multiple_project_id).workflowConfig.openMetadataServerConfig,
        )

        source = self.datalake_source_multiple_project_id
        source.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        assert list(source.get_database_names()) == ["project_id", "project_id2"]

    def test_gcs_schema_filer(self):
        self.datalake_source.client._client.list_buckets = lambda: MOCK_GCS_SCHEMA
        assert list(self.datalake_source.get_database_schema_names()) == EXPECTED_GCS_SCHEMA


class DatalakeYieldTableNameTest(TestCase):
    """
    Tests for yield_table table name length handling.
    Mocks fetch_dataframe_first_chunk and DataFrameColumnParser so only the
    CreateTableRequest name/displayName logic is exercised.
    """

    @patch("metadata.ingestion.source.database.datalake.metadata.DatalakeSource.test_connection")
    def setUp(self, _test_connection):
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_datalake_config)
        self.source = DatalakeSource.create(
            mock_datalake_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        self.source.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        self.source.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        self.source.context.get().__dict__["database_schema"] = "my_bucket"

    def _yield_table_request(self, table_name):
        """
        Calls yield_table with mocked dataframe fetch.
        Returns the CreateTableRequest from the Either right, or None.
        """
        from unittest.mock import MagicMock, patch

        from metadata.generated.schema.entity.data.table import TableType

        mock_df = MagicMock()
        mock_column_parser = MagicMock()
        mock_column_parser.get_columns.return_value = [Column(name="id", dataType="INT", dataTypeDisplay="INT")]

        with (
            patch(
                "metadata.ingestion.source.database.datalake.metadata.fetch_dataframe_first_chunk",
                return_value=(iter([mock_df]), None),
            ),
            patch(
                "metadata.ingestion.source.database.datalake.metadata.DataFrameColumnParser.create",
                return_value=mock_column_parser,
            ),
            patch(
                "metadata.ingestion.source.database.datalake.metadata.fqn.build",
                return_value="local_datalake.default.my_bucket",
            ),
        ):
            results = list(self.source.yield_table((table_name, TableType.Regular, None, None, None)))

        rights = [r.right for r in results if r.right is not None]
        return rights[0] if rights else None

    def test_yield_table_name_within_limit(self):
        """name <= 256 chars: name unchanged, displayName is None."""
        table_name = "folder1/folder2/data.csv"

        request = self._yield_table_request(table_name)

        self.assertIsNotNone(request)
        self.assertEqual(request.name.root, table_name)
        self.assertIsNone(request.displayName)

    def test_yield_table_name_exceeds_limit(self):
        """name > 256 chars: name is MD5 hash (32 chars), displayName holds full original."""
        from hashlib import md5

        table_name = "folder/" * 40 + "data.csv"  # ~288 chars
        self.assertGreater(len(table_name), 256)
        expected_hash = md5(table_name.encode()).hexdigest()

        request = self._yield_table_request(table_name)

        self.assertIsNotNone(request)
        self.assertEqual(request.name.root, expected_hash)
        self.assertEqual(len(request.name.root), 32)
        self.assertEqual(request.displayName, table_name)


@pytest.fixture
def datalake_manifest_source():
    with patch("metadata.ingestion.source.database.datalake.metadata.DatalakeSource.test_connection"):
        config = OpenMetadataWorkflowConfig.model_validate(mock_datalake_config)
        source = DatalakeSource.create(
            mock_datalake_config["source"],
            config.workflowConfig.openMetadataServerConfig,
        )

    source.context.get().__dict__["database"] = MOCK_DATABASE.name.root
    source.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
    source.context.get().__dict__["database_schema"] = "my_bucket"
    source.client = MagicMock()
    source.client.get_table_names.return_value = [("semicolon.csv", 32)]
    source.reader = MagicMock()
    return source


def discover_table_and_schema_wrapper(source):
    discovered_table = next(source.get_tables_name_and_type())

    with patch(
        "metadata.ingestion.source.database.datalake.metadata.fetch_dataframe_first_chunk",
        return_value=(None, None),
    ) as fetch_dataframe:
        assert list(source.yield_table(discovered_table)) == []

    return discovered_table, fetch_dataframe.call_args.kwargs["file_fqn"]


@pytest.mark.parametrize("escapechar", [None, "!"])
def test_csv_dialect_reaches_schema_inference(datalake_manifest_source, escapechar):
    source = datalake_manifest_source
    source.service_connection.csvEscapeChar = escapechar or ""
    columns = ["path\\", "value!", "name"]
    stream = io.StringIO()
    csv.writer(stream, delimiter=";", escapechar=escapechar, quoting=csv.QUOTE_ALL).writerows(
        [columns, ["one", "two", "three"]]
    )
    data = stream.getvalue().encode()
    source.client.client.get_object.side_effect = lambda **_: {"Body": io.BytesIO(data)}

    with patch(
        "metadata.ingestion.source.database.datalake.metadata.fqn.build",
        return_value="local_datalake.default.my_bucket",
    ):
        result = next(source.yield_table(("dialect.csv", TableType.Regular, SupportedTypes.CSV, len(data), ";")))

    assert result.left is None
    assert [column.name.root for column in result.right.columns] == columns


def test_manifest_separator_reaches_schema_inference(datalake_manifest_source):
    datalake_manifest_source.reader.read.return_value = """
    {
      "entries": [
        {
          "dataPath": "semicolon.csv",
          "structureFormat": "csv",
          "separator": ";"
        }
      ]
    }
    """

    discovered_table, schema_wrapper = discover_table_and_schema_wrapper(datalake_manifest_source)

    assert discovered_table[-1] == ";"
    assert schema_wrapper.separator == ";"


@pytest.mark.parametrize(
    "manifest_response",
    [
        """
        {
          "entries": [
            {
              "dataPath": "another.csv",
              "structureFormat": "csv",
              "separator": ";"
            }
          ]
        }
        """,
        ReadException("openmetadata.json not found"),
    ],
)
def test_missing_manifest_separator_uses_default(datalake_manifest_source, manifest_response):
    if isinstance(manifest_response, ReadException):
        datalake_manifest_source.reader.read.side_effect = manifest_response
    else:
        datalake_manifest_source.reader.read.return_value = manifest_response

    discovered_table, schema_wrapper = discover_table_and_schema_wrapper(datalake_manifest_source)

    assert discovered_table[-1] is None
    assert schema_wrapper.separator is None


class TestYieldTableSchemaInferenceLimits:
    """Issue #29832: the Datalake pipeline bounds the children inferred for a JSON file before
    the CreateTableRequest is built, and adds one status warning for the file.
    """

    RECORDS = (
        {"id": 1, "payload": {"c": {"x": 1}, "a": {"x": 1}, "d": {"x": 1}, "b": {"x": 1}}},
        {"id": 2, "payload": {"e": {"x": 2}}},
    )

    @staticmethod
    def _source(**limits) -> DatalakeSource:
        config = deepcopy(mock_datalake_config)
        config["source"]["sourceConfig"]["config"].update(limits)
        with patch("metadata.ingestion.source.database.datalake.metadata.DatalakeSource.test_connection"):
            source = DatalakeSource.create(
                config["source"],
                OpenMetadataWorkflowConfig.model_validate(config).workflowConfig.openMetadataServerConfig,
            )
        source.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        source.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        source.context.get().__dict__["database_schema"] = "my_bucket"
        return source

    def _payload(self, source: DatalakeSource) -> Column:
        with (
            patch(
                "metadata.ingestion.source.database.datalake.metadata.fetch_dataframe_first_chunk",
                return_value=(iter([pd.DataFrame.from_records(self.RECORDS)]), None),
            ),
            patch(
                "metadata.ingestion.source.database.datalake.metadata.fqn.build",
                return_value="local_datalake.default.my_bucket",
            ),
        ):
            results = list(
                source.yield_table(("events/part-0.jsonl", TableType.Regular, SupportedTypes.JSONL, None, None))
            )
        request = results[0].right
        return {col.name.root: col for col in request.columns}["payload"]

    def test_configured_limits_bound_the_create_request(self):
        source = self._source(maxSchemaInferenceDepth=1, maxChildrenPerColumn=2)

        payload = self._payload(source)

        assert [(child.name.root, child.dataType, child.children) for child in payload.children] == [
            ("a", DataType.JSON, []),
            ("b", DataType.JSON, []),
        ]
        assert source.status.warnings == [
            {
                "my_bucket/events/part-0.jsonl": "Schema inference limits dropped nested columns. "
                "maxSchemaInferenceDepth=1 cut the children of 2 column(s): payload.a, payload.b. "
                "maxChildrenPerColumn=2 cut the children of 1 column(s): payload."
            }
        ]

    def test_unset_limits_keep_every_inferred_child(self):
        source = self._source()

        payload = self._payload(source)

        assert [child.name.root for child in payload.children] == ["c", "a", "d", "b", "e"]
        assert all(child.children[0].name.root == "x" for child in payload.children)
        assert source.status.warnings == []
