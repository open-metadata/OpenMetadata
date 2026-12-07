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
Unit tests for Object store source
"""

import datetime
import io
import json
import uuid
from copy import deepcopy
from unittest import TestCase
from unittest.mock import patch

import pandas as pd
from botocore.exceptions import ClientError
from botocore.response import StreamingBody

from metadata.generated.schema.entity.data.container import (
    ContainerDataModel,
    FileFormat,
)
from metadata.generated.schema.entity.data.table import Column, ColumnName, DataType
from metadata.generated.schema.entity.services.connections.database.datalake.s3Config import (
    S3Config,
)
from metadata.generated.schema.metadataIngestion.storage.containerMetadataConfig import (
    MetadataEntry,
    PartitionColumn,
    StorageContainerConfig,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.basic import SourceUrl
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.source.storage.s3.metadata import (
    S3BucketResponse,
    S3ContainerDetails,
    S3Source,
)
from metadata.ingestion.source.storage.storage_service import (
    OPENMETADATA_TEMPLATE_FILE_NAME,
)
from metadata.readers.file.base import FileMissingException, ReadException
from metadata.readers.file.config_source_factory import get_reader

MOCK_OBJECT_STORE_CONFIG = {
    "source": {
        "type": "s3",
        "serviceName": "s3_test",
        "serviceConnection": {"config": {"type": "S3", "awsConfig": {"awsRegion": "us-east-1"}}},
        "sourceConfig": {
            "config": {
                "type": "StorageMetadata",
                "containerFilterPattern": {"includes": ["^test_*"]},
                "storageMetadataConfigSource": {
                    "securityConfig": {"awsRegion": "us-east-1"},
                    "prefixConfig": {
                        "containerName": "test_bucket",
                        "objectPrefix": "manifest",
                    },
                },
            }
        },
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "token"},
        }
    },
}
MOCK_S3_BUCKETS_RESPONSE = {
    "Buckets": [
        {
            "Name": "test_transactions",
            "CreationDate": datetime.datetime(2000, 1, 1),
            "BucketArn": "arn:aws:s3:::test_transactions",
            "BucketRegion": "us-east-1",
        },
        {
            "Name": "test_sales",
            "CreationDate": datetime.datetime(2000, 2, 2),
            "BucketArn": "arn:aws:s3:::test_sales",
            "BucketRegion": "us-east-1",
        },
        {
            "Name": "events",
            "CreationDate": datetime.datetime(2000, 3, 3),
            "BucketArn": "arn:aws:s3:::events",
            "BucketRegion": "us-east-1",
        },
    ]
}
MOCK_S3_METADATA_FILE_RESPONSE = {
    "entries": [
        {
            "dataPath": "transactions",
            "structureFormat": "csv",
            "isPartitioned": False,
        }
    ]
}
EXPECTED_S3_BUCKETS: list[S3BucketResponse] = [
    S3BucketResponse(
        Name="test_transactions",
        CreationDate=datetime.datetime(2000, 1, 1),
        BucketArn="arn:aws:s3:::test_transactions",
    ),
    S3BucketResponse(
        Name="test_sales",
        CreationDate=datetime.datetime(2000, 2, 2),
        BucketArn="arn:aws:s3:::test_sales",
    ),
]
MOCK_S3_OBJECT_FILE_PATHS = {
    "Contents": [
        {"Key": "transactions/", "Size": 0},
        {"Key": "transactions/transactions_1.csv", "Size": 69},
        {"Key": "transactions/transactions_2.csv", "Size": 55},
    ]
}
MOCK_S3_OBJECT_FILE_PATHS_WITH_SUCCESS = {
    "Contents": [
        {"Key": "transactions/", "Size": 0},
        {"Key": "transactions/transactions_1.csv", "Size": 69},
        {"Key": "transactions/transactions_2.csv", "Size": 55},
        {"Key": "transactions/_SUCCESS", "Size": 0},
    ]
}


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


class StorageUnitTest(TestCase):
    """
    Validate how we work with object store metadata
    """

    @patch(
        "metadata.ingestion.source.storage.storage_service.StorageServiceSource.get_manifest_file",
        return_value=None,
    )
    @patch("metadata.ingestion.source.storage.storage_service.StorageServiceSource.test_connection")
    def setUp(self, test_connection, _get_manifest_file) -> None:
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(MOCK_OBJECT_STORE_CONFIG)

        # This already validates that the source can be initialized
        self.object_store_source = S3Source.create(
            MOCK_OBJECT_STORE_CONFIG["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        self.s3_reader = get_reader(config_source=S3Config(), client=self.object_store_source.s3_client)

    def test_create_from_invalid_source(self):
        """
        An invalid config raises an error
        """
        not_object_store_source = {
            "type": "s3",
            "serviceName": "mysql_local",
            "serviceConnection": {
                "config": {
                    "type": "Mysql",
                    "username": "openmetadata_user",
                    "authType": {"password": "openmetadata_password"},
                    "hostPort": "localhost:3306",
                    "databaseSchema": "openmetadata_db",
                }
            },
            "sourceConfig": {
                "config": {
                    "type": "StorageMetadata",
                    "storageMetadataConfigSource": {
                        "securityConfig": {"awsRegion": "us-east-1"},
                        "prefixConfig": {
                            "containerName": "test_bucket",
                            "objectPrefix": "manifest",
                        },
                    },
                }
            },
        }
        self.assertRaises(
            InvalidSourceException,
            S3Source.create,
            not_object_store_source,
            self.config.workflowConfig.openMetadataServerConfig,
        )

    def test_s3_buckets_fetching(self):
        self.object_store_source.s3_client.list_buckets = lambda: MOCK_S3_BUCKETS_RESPONSE
        self.assertListEqual(self.object_store_source.fetch_buckets(), EXPECTED_S3_BUCKETS)

    def test_load_metadata_file_s3(self):
        metadata_entry: list[MetadataEntry] = self.return_metadata_entry()

        self.assertEqual(1, len(metadata_entry))
        self.assertEqual(
            MetadataEntry(
                dataPath="transactions",
                structureFormat="csv",
                isPartitioned=False,
            ),
            metadata_entry[0],
        )

    def test_no_metadata_file_returned_when_file_not_present(self):
        missing_file = ClientError(
            {"Error": {"Code": "NoSuchKey", "Message": "metadata file not found"}},
            "GetObject",
        )

        with (
            patch.object(self.s3_reader.client, "get_object", side_effect=missing_file) as get_object,
            self.assertRaises(ReadException) as raised,
        ):
            self.s3_reader.read(
                path=OPENMETADATA_TEMPLATE_FILE_NAME,
                bucket_name="test",
                verbose=False,
            )

        self.assertIn(f"Error fetching file [{OPENMETADATA_TEMPLATE_FILE_NAME}] from S3", str(raised.exception))
        self.assertIsInstance(raised.exception, FileMissingException)
        self.assertIn("NoSuchKey", str(raised.exception))
        get_object.assert_called_once_with(Bucket="test", Key=OPENMETADATA_TEMPLATE_FILE_NAME)

    def test_denied_read_is_not_a_missing_file(self):
        denied = ClientError({"Error": {"Code": "AccessDenied", "Message": "denied"}}, "GetObject")

        with (
            patch.object(self.s3_reader.client, "get_object", side_effect=denied),
            self.assertRaises(ReadException) as raised,
        ):
            self.s3_reader.read(path=OPENMETADATA_TEMPLATE_FILE_NAME, bucket_name="test", verbose=False)

        self.assertNotIsInstance(raised.exception, FileMissingException)

    def test_generate_unstructured_container(self):
        bucket_response = S3BucketResponse(Name="test_bucket", CreationDate=datetime.datetime(2000, 1, 1))
        self.object_store_source._fetch_metric = lambda bucket_name, metric: 100.0
        self.object_store_source.context.get().objectstore_service = "s3_test"
        self.assertEqual(
            S3ContainerDetails(
                name=bucket_response.name,
                prefix="/",
                container_fqn="s3_test.test_bucket",
                number_of_objects=100,
                size=100,
                file_formats=[],
                data_model=None,
                creation_date=bucket_response.creation_date.isoformat(),
                sourceUrl=SourceUrl(
                    "https://s3.console.aws.amazon.com/s3/buckets/test_bucket?region=us-east-1&tab=objects"
                ),
                fullPath="s3://test_bucket",
            ),
            self.object_store_source._generate_unstructured_container(bucket_response=bucket_response),
        )

    def test_generate_structured_container(self):
        self.object_store_source._get_sample_file_path = lambda bucket_name, metadata_entry: "transactions/file_1.csv"
        self.object_store_source._fetch_metric = lambda bucket_name, metric: 100.0
        columns: list[Column] = [
            Column(
                name=ColumnName("transaction_id"),
                dataType=DataType.INT,
                dataTypeDisplay="INT",
                displayName="transaction_id",
            ),
            Column(
                name=ColumnName("transaction_value"),
                dataType=DataType.INT,
                dataTypeDisplay="INT",
                displayName="transaction_value",
            ),
        ]
        self.object_store_source.extract_column_definitions = (
            lambda bucket_name, sample_key, config_source, client, metadata_entry, session=None, limits=None, report=None: (
                columns
            )
        )

        entity_ref = EntityReference(id=uuid.uuid4(), type="container")

        self.assertEqual(
            S3ContainerDetails(
                name="transactions",
                prefix="/transactions",
                file_formats=[FileFormat.csv],
                data_model=ContainerDataModel(isPartitioned=False, columns=columns),
                creation_date=datetime.datetime(2000, 1, 1).isoformat(),
                parent=entity_ref,
                sourceUrl=SourceUrl(
                    "https://s3.console.aws.amazon.com/s3/buckets/test_bucket?region=us-east-1&prefix=transactions/&showversions=false"
                ),
                fullPath="s3://test_bucket/transactions",
            ),
            self.object_store_source._generate_container_details(
                S3BucketResponse(Name="test_bucket", CreationDate=datetime.datetime(2000, 1, 1)),
                MetadataEntry(
                    dataPath="transactions",
                    structureFormat="csv",
                    isPartitioned=False,
                ),
                parent=entity_ref,
            ),
        )

    #  Most of the parsing support are covered in test_datalake unit tests related to the Data lake implementation
    def test_extract_column_definitions(self):
        with patch(
            "metadata.ingestion.source.storage.storage_service.fetch_dataframe_first_chunk",
            return_value=(
                iter(
                    [
                        pd.DataFrame.from_dict(
                            [
                                {"transaction_id": 1, "transaction_value": 100},
                                {"transaction_id": 2, "transaction_value": 200},
                                {"transaction_id": 3, "transaction_value": 300},
                            ]
                        )
                    ]
                ),
                None,
            ),
        ):
            Column.__eq__ = custom_column_compare
            self.assertListEqual(
                [
                    Column(
                        name=ColumnName("transaction_id"),
                        dataType=DataType.INT,
                        dataTypeDisplay="INT",
                        displayName="transaction_id",
                    ),
                    Column(
                        name=ColumnName("transaction_value"),
                        dataType=DataType.INT,
                        dataTypeDisplay="INT",
                        displayName="transaction_value",
                    ),
                ],
                self.object_store_source.extract_column_definitions(
                    bucket_name="test_bucket",
                    sample_key="test.json",
                    config_source=None,
                    client=None,
                    metadata_entry=self.return_metadata_entry()[0],
                ),
            )

    def test_extract_column_definitions_propagates_session(self):
        sentinel_session = object()
        with patch(
            "metadata.ingestion.source.storage.storage_service.fetch_dataframe_first_chunk",
            return_value=(None, None),
        ) as mock_fetch:
            self.object_store_source.extract_column_definitions(
                bucket_name="test_bucket",
                sample_key="test.json",
                config_source=None,
                client=None,
                metadata_entry=self.return_metadata_entry()[0],
                session=sentinel_session,
            )
            self.assertIs(mock_fetch.call_args.kwargs["session"], sentinel_session)

    def test_get_columns_threads_session_through(self):
        sentinel_session = object()
        with patch.object(self.object_store_source, "extract_column_definitions", return_value=[]) as mock_extract:
            self.object_store_source._get_columns(
                container_name="test_bucket",
                sample_key="test.json",
                metadata_entry=self.return_metadata_entry()[0],
                config_source=None,
                client=None,
                session=sentinel_session,
            )
            self.assertIs(mock_extract.call_args.args[-1], sentinel_session)

    def test_get_sample_file_prefix_for_structured_and_partitioned_metadata(self):
        input_metadata = MetadataEntry(
            dataPath="transactions",
            structureFormat="parquet",
            isPartitioned=True,
            partitionColumns=[PartitionColumn(name="date", dataType=DataType.DATE)],
        )
        self.assertEqual(
            "transactions/",
            self.object_store_source._get_sample_file_prefix(metadata_entry=input_metadata),
        )

    def test_get_sample_file_prefix_for_unstructured_metadata(self):
        input_metadata = MetadataEntry(dataPath="transactions")
        self.assertIsNone(self.object_store_source._get_sample_file_prefix(metadata_entry=input_metadata))

    def test_get_sample_file_prefix_for_structured_and_not_partitioned_metadata(self):
        input_metadata = MetadataEntry(
            dataPath="transactions",
            structureFormat="csv",
            isPartitioned=False,
        )
        self.assertEqual(
            "transactions/",
            self.object_store_source._get_sample_file_prefix(metadata_entry=input_metadata),
        )

    def test_get_sample_file_path_returns_none_when_prefix_has_no_files(self):
        self.object_store_source._get_sample_file_prefix = lambda metadata_entry: "/transactions"
        with patch.object(self.object_store_source.s3_client, "list_objects_v2", return_value={}) as list_objects:
            result = self.object_store_source._get_sample_file_path(
                bucket_name="test_bucket",
                metadata_entry=MetadataEntry(
                    dataPath="invalid_path",
                    structureFormat="csv",
                    isPartitioned=False,
                ),
            )

        self.assertIsNone(result)
        list_objects.assert_called_once_with(
            Bucket="test_bucket",
            Prefix="/transactions",
        )

    def test_get_sample_file_path_randomly(self):
        self.object_store_source._get_sample_file_prefix = lambda metadata_entry: "/transactions"
        prefix_exits = lambda bucket_name, prefix: True  # noqa: E731, F841
        self.object_store_source.s3_client.list_objects_v2 = lambda Bucket, Prefix: MOCK_S3_OBJECT_FILE_PATHS  # noqa: N803

        candidate = self.object_store_source._get_sample_file_path(
            bucket_name="test_bucket",
            metadata_entry=MetadataEntry(
                dataPath="/transactions",
                structureFormat="csv",
                isPartitioned=False,
            ),
        )
        self.assertTrue(
            candidate
            in [
                "transactions/transactions_1.csv",
                "transactions/transactions_2.csv",
                "transactions/",
            ]
        )

    def test_get_sample_file_path_filters_success_files(self):
        """Test that _SUCCESS files are filtered out when selecting sample files"""
        self.object_store_source._get_sample_file_prefix = lambda metadata_entry: "/transactions"
        self.object_store_source.s3_client.list_objects_v2 = lambda Bucket, Prefix: (  # noqa: N803
            MOCK_S3_OBJECT_FILE_PATHS_WITH_SUCCESS
        )

        candidate = self.object_store_source._get_sample_file_path(
            bucket_name="test_bucket",
            metadata_entry=MetadataEntry(
                dataPath="/transactions",
                structureFormat="csv",
                isPartitioned=False,
            ),
        )
        # _SUCCESS file should not be in the candidates
        self.assertIsNotNone(candidate)
        self.assertNotIn("_SUCCESS", candidate)
        self.assertTrue(
            candidate
            in [
                "transactions/transactions_1.csv",
                "transactions/transactions_2.csv",
                "transactions/",
            ]
        )

    @staticmethod
    def _compute_mocked_metadata_file_response():
        body_encoded = json.dumps(MOCK_S3_METADATA_FILE_RESPONSE).encode()
        body = StreamingBody(io.BytesIO(body_encoded), len(body_encoded))
        return {"Body": body}

    def return_metadata_entry(self):
        self.object_store_source.s3_client.get_object = lambda Bucket, Key: (  # noqa: N803
            self._compute_mocked_metadata_file_response()
        )
        metadata_config_response = self.s3_reader.read(
            path=OPENMETADATA_TEMPLATE_FILE_NAME,
            bucket_name="test",
            verbose=False,
        )
        content = json.loads(metadata_config_response)
        container_config = StorageContainerConfig.model_validate(content)
        return container_config.entries


class TestStorageSchemaInferenceLimits:
    """Issue #29832: the storage pipeline bounds the children inferred from a container's sample
    file before the container data model is built, and adds one status warning for the file.
    """

    RECORDS = (
        {"id": 1, "payload": {"c": {"x": 1}, "a": {"x": 1}, "d": {"x": 1}, "b": {"x": 1}}},
        {"id": 2, "payload": {"e": {"x": 2}}},
    )

    @staticmethod
    def _source(**limits) -> S3Source:
        config = deepcopy(MOCK_OBJECT_STORE_CONFIG)
        config["source"]["sourceConfig"]["config"].update(limits)
        with (
            patch(
                "metadata.ingestion.source.storage.storage_service.StorageServiceSource.get_manifest_file",
                return_value=None,
            ),
            patch("metadata.ingestion.source.storage.storage_service.StorageServiceSource.test_connection"),
        ):
            return S3Source.create(
                config["source"],
                OpenMetadataWorkflowConfig.model_validate(config).workflowConfig.openMetadataServerConfig,
            )

    def _payload(self, source: S3Source) -> Column:
        with patch(
            "metadata.ingestion.source.storage.storage_service.fetch_dataframe_first_chunk",
            return_value=(iter([pd.DataFrame.from_records(self.RECORDS)]), None),
        ):
            columns = source._get_columns(
                container_name="test_bucket",
                sample_key="events/part-0.json",
                metadata_entry=MetadataEntry(dataPath="events", structureFormat="json"),
                config_source=None,
                client=None,
            )
        return {col.name.root: col for col in columns}["payload"]

    def test_configured_limits_bound_the_container_columns(self):
        source = self._source(maxSchemaInferenceDepth=1, maxChildrenPerColumn=2)

        payload = self._payload(source)

        assert [(child.name.root, child.dataType, child.children) for child in payload.children] == [
            ("a", DataType.JSON, []),
            ("b", DataType.JSON, []),
        ]
        assert source.status.warnings == [
            {
                "test_bucket/events/part-0.json": "Schema inference limits dropped nested columns. "
                "maxSchemaInferenceDepth=1 cut the children of 2 column(s): payload.a, payload.b. "
                "maxChildrenPerColumn=2 cut the children of 1 column(s): payload."
            }
        ]

    def test_unset_limits_keep_every_inferred_child(self):
        source = self._source()

        payload = self._payload(source)

        assert [child.name.root for child in payload.children] == ["c", "a", "d", "b", "e"]
        assert source.status.warnings == []
