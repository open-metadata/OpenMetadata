#  Copyright 2024 Collate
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
Unit tests for GCS Object store source
"""

import datetime
import json
import uuid
from collections import namedtuple
from unittest import TestCase
from unittest.mock import Mock, patch

import pandas as pd
from google.api_core.exceptions import Forbidden, NotFound

from metadata.generated.schema.entity.data.container import (
    ContainerDataModel,
    FileFormat,
)
from metadata.generated.schema.entity.data.table import Column, ColumnName, DataType
from metadata.generated.schema.entity.services.connections.database.datalake.gcsConfig import (
    GCSConfig,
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
from metadata.ingestion.source.storage.gcs.metadata import (
    GCSBucketResponse,
    GCSContainerDetails,
    GcsSource,
)
from metadata.ingestion.source.storage.storage_service import (
    OPENMETADATA_TEMPLATE_FILE_NAME,
)
from metadata.readers.file.base import FileMissingException, ReadException
from metadata.readers.file.config_source_factory import get_reader

MockBucketResponse = namedtuple("MockBucketResponse", ["name", "time_created"])
MockBlob = namedtuple("MockBlob", ["name", "size"])


class MockBlobListing(list):
    next_page_token = None


MOCK_OBJECT_STORE_CONFIG = {
    "source": {
        "type": "gcs",
        "serviceName": "gcs_test",
        "serviceConnection": {
            "config": {
                "type": "GCS",
                "credentials": {
                    "gcpConfig": {
                        "type": "service_account",
                        "projectId": "my-gcp-project",
                        "privateKeyId": "private_key_id",
                        # this is a valid key that was generated on a local machine and is not used for any real project
                        "privateKey": "-----BEGIN RSA PRIVATE KEY-----\nMIIEpQIBAAKCAQEAw3vHG9fDIkcYB0xi2Mv4fS2gUzKR9ZRrcVNeKkqGFTT71AVB\nOzgIqYVe8b2aWODuNye6sipcrqTqOt05Esj+sxhk5McM9bE2RlxXC5QH/Bp9zxMP\n/Yksv9Ov7fdDt/loUk7sTXvI+7LDJfmRYU6MtVjyyLs7KpQIB2xBWEToU1xZY+v0\ndRC1NA+YWc+FjXbAiFAf9d4gXkYO8VmU5meixVh4C8nsjokEXk0T/HEItpZCxadk\ndZ7LKUE/HDmWCO2oNG6sCf4ET2crjSdYIfXuREopX1aQwnk7KbI4/YIdlRz1I369\nAz3+Hxlf9lLJVH3+itN4GXrR9yWWKWKDnwDPbQIDAQABAoIBAQC3X5QuTR7SN8iV\niBUtc2D84+ECSmza5shG/UJW/6N5n0Mf53ICgBS4GNEwiYCRISa0/ILIgK6CcVb7\nsuvH8F3kWNzEMui4TO0x4YsR5GH9HkioCCS224frxkLBQnL20HIIy9ok8Rpe6Zjg\nNZUnp4yczPyqSeA9l7FUbTt69uDM2Cx61m8REOpFukpnYLyZGbmNPYmikEO+rq9r\nwNID5dkSeVuQYo4MQdRavOGFUWvUYXzkEQ0A6vPyraVBfolESX8WaLNVjic7nIa3\nujdSNojnJqGJ3gslntcmN1d4JOfydc4bja4/NdNlcOHpWDGLzY1QnaDe0Koxn8sx\nLT9MVD2NAoGBAPy7r726bKVGWcwqTzUuq1OWh5c9CAc4N2zWBBldSJyUdllUq52L\nWTyva6GRoRzCcYa/dKLLSM/k4eLf9tpxeIIfTOMsvzGtbAdm257ndMXNvfYpxCfU\nK/gUFfAUGHZ3MucTHRY6DTkJg763Sf6PubA2fqv3HhVZDK/1HGDtHlTPAoGBAMYC\npdV7O7lAyXS/d9X4PQZ4BM+P8MbXEdGBbPPlzJ2YIb53TEmYfSj3z41u9+BNnhGP\n4uzUyAR/E4sxrA2+Ll1lPSCn+KY14WWiVGfWmC5j1ftdpkbrXstLN8NpNYzrKZwx\njdR0ZkwvZ8B5+kJ1hK96giwWS+SJxJR3TohcQ18DAoGAJSfmv2r//BBqtURnHrd8\nwq43wvlbC8ytAVg5hA0d1r9Q4vM6w8+vz+cuWLOTTyobDKdrG1/tlXrd5r/sh9L0\n15SIdkGm3kPTxQbPNP5sQYRs8BrV1tEvoao6S3B45DnEBwrdVN42AXOvpcNGoqE4\nuHpahyeuiY7s+ZV8lZdmxSsCgYEAolr5bpmk1rjwdfGoaKEqKGuwRiBX5DHkQkxE\n8Zayt2VOBcX7nzyRI05NuEIMrLX3rZ61CktN1aH8fF02He6aRaoE/Qm9L0tujM8V\nNi8WiLMDeR/Ifs3u4/HAv1E8v1byv0dCa7klR8J257McJ/ID4X4pzcxaXgE4ViOd\nGOHNu9ECgYEApq1zkZthEQymTUxs+lSFcubQpaXyf5ZC61cJewpWkqGDtSC+8DxE\nF/jydybWuoNHXymnvY6QywxuIooivbuib6AlgpEJeybmnWlDOZklFOD0abNZ+aNO\ndUk7XVGffCakXQ0jp1kmZA4lGsYK1h5dEU5DgXqu4UYJ88Vttax2W+Y=\n-----END RSA PRIVATE KEY-----\n",
                        "clientEmail": "gcpuser@project_id.iam.gserviceaccount.com",
                        "clientId": "client_id",
                        "authUri": "https://accounts.google.com/o/oauth2/auth",
                        "tokenUri": "https://oauth2.googleapis.com/token",
                        "authProviderX509CertUrl": "https://www.googleapis.com/oauth2/v1/certs",
                        "clientX509CertUrl": "https://www.googleapis.com/oauth2/v1/certs",
                    }
                },
            }
        },
        "sourceConfig": {
            "config": {
                "type": "StorageMetadata",
                "containerFilterPattern": {"includes": ["^test_*"]},
                "storageMetadataConfigSource": {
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
MOCK_BUCKETS_RESPONSE = [
    MockBucketResponse(name="test_transactions", time_created=datetime.datetime(2000, 1, 1)),
    MockBucketResponse(name="test_sales", time_created=datetime.datetime(2000, 2, 2)),
    MockBucketResponse(name="events", time_created=datetime.datetime(2000, 3, 3)),
]

MOCK_METADATA_FILE_RESPONSE = {
    "entries": [
        {
            "dataPath": "transactions",
            "structureFormat": "csv",
            "isPartitioned": False,
        }
    ]
}
EXPECTED_BUCKETS: list[GCSBucketResponse] = [
    GCSBucketResponse(
        name="test_transactions",
        project_id="my-gcp-project",
        creation_date=datetime.datetime(2000, 1, 1),
    ),
    GCSBucketResponse(
        name="test_sales",
        project_id="my-gcp-project",
        creation_date=datetime.datetime(2000, 2, 2),
    ),
]
MOCK_OBJECT_FILE_PATHS = [
    MockBlob(name="transactions/transactions_1.csv", size=10),
    MockBlob(name="transactions/transactions_2.csv", size=10),
]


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
        self.object_store_source = GcsSource.create(
            MOCK_OBJECT_STORE_CONFIG["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        self.gcs_reader = get_reader(
            config_source=GCSConfig(),
            client=self.object_store_source.gcs_clients.storage_client.clients["my-gcp-project"],
        )

    def test_create_from_invalid_source(self):
        """
        An invalid config raises an error
        """
        not_object_store_source = {
            "type": "gcs",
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
            GcsSource.create,
            not_object_store_source,
            self.config.workflowConfig.openMetadataServerConfig,
        )

    def test_gcs_buckets_fetching(self):
        self.object_store_source.gcs_clients.storage_client.clients["my-gcp-project"].list_buckets = lambda: (
            MOCK_BUCKETS_RESPONSE
        )
        self.assertListEqual(self.object_store_source.fetch_buckets(), EXPECTED_BUCKETS)

    def test_load_metadata_file_gcs(self):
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
        blob = Mock()
        blob.download_as_string.side_effect = NotFound("metadata file not found")
        bucket = Mock()
        bucket.get_blob.return_value = blob

        with (
            patch.object(self.gcs_reader.client, "get_bucket", return_value=bucket) as get_bucket,
            self.assertRaises(ReadException) as raised,
        ):
            self.gcs_reader.read(
                path=OPENMETADATA_TEMPLATE_FILE_NAME,
                bucket_name="test",
                verbose=False,
            )

        self.assertIsInstance(raised.exception, FileMissingException)
        self.assertEqual(
            f"Error fetching file [{OPENMETADATA_TEMPLATE_FILE_NAME}] from GCS: 404 metadata file not found",
            str(raised.exception),
        )
        get_bucket.assert_called_once_with("test")
        bucket.get_blob.assert_called_once_with(OPENMETADATA_TEMPLATE_FILE_NAME)
        blob.download_as_string.assert_called_once_with()

    def test_absent_blob_is_a_missing_file(self):
        bucket = Mock()
        bucket.get_blob.return_value = None

        with (
            patch.object(self.gcs_reader.client, "get_bucket", return_value=bucket),
            self.assertRaises(FileMissingException),
        ):
            self.gcs_reader.read(path=OPENMETADATA_TEMPLATE_FILE_NAME, bucket_name="test", verbose=False)

    def test_forbidden_read_is_not_a_missing_file(self):
        with (
            patch.object(self.gcs_reader.client, "get_bucket", side_effect=Forbidden("no access")),
            self.assertRaises(ReadException) as raised,
        ):
            self.gcs_reader.read(path=OPENMETADATA_TEMPLATE_FILE_NAME, bucket_name="test", verbose=False)

        self.assertNotIsInstance(raised.exception, FileMissingException)

    def test_generate_unstructured_container(self):
        bucket_response = GCSBucketResponse(
            name="test_bucket",
            project_id="my-gcp-project",
            creation_date=datetime.datetime(2000, 1, 1),
        )
        self.object_store_source._fetch_metric = lambda bucket, metric: 100.0
        self.assertEqual(
            GCSContainerDetails(
                name=bucket_response.name,
                prefix="/",
                number_of_objects=100,
                size=100,
                file_formats=[],
                data_model=None,
                creation_date=bucket_response.creation_date.isoformat(),
                sourceUrl=SourceUrl(
                    "https://console.cloud.google.com/storage/browser/test_bucket?project=my-gcp-project"
                ),
                fullPath="gs://test_bucket",
            ),
            self.object_store_source._generate_unstructured_container(bucket_response=bucket_response),
        )

    def test_generate_structured_container(self):
        self.object_store_source._get_sample_file_paths = lambda bucket, metadata_entry: ["transactions/file_1.csv"]
        self.object_store_source._fetch_metric = lambda bucket, metric: 100.0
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
            GCSContainerDetails(
                name="transactions",
                prefix="/transactions",
                number_of_objects=None,
                size=None,
                file_formats=[FileFormat.csv],
                data_model=ContainerDataModel(isPartitioned=False, columns=columns),
                creation_date=datetime.datetime(2000, 1, 1).isoformat(),
                parent=entity_ref,
                sourceUrl=SourceUrl(
                    f"https://console.cloud.google.com/storage/browser/test_bucket/transactions?project=my-gcp-project"  # noqa: F541
                ),
                fullPath="gs://test_bucket/transactions",
            ),
            self.object_store_source._generate_container_details(
                GCSBucketResponse(
                    name="test_bucket",
                    project_id="my-gcp-project",
                    creation_date=datetime.datetime(2000, 1, 1),
                ),
                MetadataEntry(
                    dataPath="transactions",
                    structureFormat="csv",
                    isPartitioned=False,
                ),
                parent=entity_ref,
            ),
        )

        client = self.object_store_source.gcs_clients.storage_client.clients["my-gcp-project"]
        with patch.object(
            client,
            "list_blobs",
            return_value=[MockBlob(name="transactions/child/file.csv", size=10)],
        ):
            children = list(
                self.object_store_source._generate_structured_containers(
                    bucket_response=GCSBucketResponse(
                        name="test_bucket",
                        project_id="my-gcp-project",
                        creation_date=datetime.datetime(2000, 1, 1),
                    ),
                    entries=[MetadataEntry(dataPath="transactions", structureFormat="csv", depth=1)],
                    parent=entity_ref,
                )
            )

        assert len(children) == 1
        child = children[0]
        assert child.name == "transactions/child"
        assert child.number_of_objects is None
        assert child.size is None
        assert child.parent == entity_ref
        assert child.data_model.columns == columns

        self.object_store_source.context.get().objectstore_service = "test_service"
        request = next(self.object_store_source.yield_create_container_requests(child)).right
        assert request.numberOfObjects is None
        assert request.size is None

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
        client = self.object_store_source.gcs_clients.storage_client.clients["my-gcp-project"]

        with patch.object(client, "list_blobs", return_value=MockBlobListing()) as list_blobs:
            result = list(
                self.object_store_source._get_sample_file_paths(
                    bucket=GCSBucketResponse(
                        name="test_bucket",
                        project_id="my-gcp-project",
                        creation_date=datetime.datetime(2000, 1, 1),
                    ),
                    metadata_entry=MetadataEntry(
                        dataPath="invalid_path",
                        structureFormat="csv",
                        isPartitioned=False,
                    ),
                )
            )

        self.assertEqual(result, [])
        list_blobs.assert_called_once_with(
            "test_bucket",
            prefix="/transactions",
            max_results=1000,
            page_token=None,
        )

    def test_get_sample_file_path_randomly(self):
        self.object_store_source._get_sample_file_prefix = lambda metadata_entry: "/transactions"
        self.object_store_source.gcs_clients.storage_client.clients["my-gcp-project"].list_blobs = (
            lambda bucket, prefix, max_results, page_token: MockBlobListing(MOCK_OBJECT_FILE_PATHS)
        )

        candidate = self.object_store_source._get_sample_file_paths(
            bucket=GCSBucketResponse(
                name="test_bucket",
                project_id="my-gcp-project",
                creation_date=datetime.datetime(2000, 1, 1),
            ),
            metadata_entry=MetadataEntry(
                dataPath="/transactions",
                structureFormat="csv",
                isPartitioned=False,
            ),
        )
        self.assertEqual(
            sorted(candidate),
            ["transactions/transactions_1.csv", "transactions/transactions_2.csv"],
        )

    def _ingest_bucket(self, blob_names, default_manifest=None, bucket_manifest=None, read_error=None):
        """Run get_containers for one bucket whose only boundaries are mocked:
        the GCS client, the bucket manifest file read, metrics and the OM API.
        The fixture's containerFilterPattern (includes ``^test_*``) stays set: on GCS it
        selects buckets only, so it must not drop the manifest's child containers."""
        source = self.object_store_source
        source.source_config.defaultManifest = json.dumps(default_manifest) if default_manifest else None
        source.metadata = Mock()
        source.metadata.get_by_name.return_value = Mock(id=Mock(root=uuid.uuid4()))
        source.context.get().upsert("objectstore_service", "gcs_test")
        source.context.get().upsert("container", "lake")
        client = source.gcs_clients.storage_client.clients["my-gcp-project"]
        blobs = [MockBlob(name=name, size=10) for name in blob_names]
        bucket = GCSBucketResponse(name="lake", project_id="my-gcp-project", creation_date=None)
        read = (
            Mock(return_value=json.dumps(bucket_manifest))
            if bucket_manifest
            else Mock(side_effect=read_error or FileMissingException("no manifest"))
        )

        with (
            patch.object(source, "fetch_buckets", return_value=[bucket]),
            patch.object(source, "_fetch_metric", return_value=0),
            patch.object(source.gcs_readers["my-gcp-project"], "read", read),
            patch.object(
                client,
                "list_blobs",
                side_effect=lambda _bucket, prefix="", **_: MockBlobListing(
                    b for b in blobs if b.name.startswith(prefix)
                ),
            ),
            patch.object(
                source,
                "_get_columns_from_samples",
                return_value=[Column(name=ColumnName("id"), dataType=DataType.INT)],
            ),
        ):
            return {c.name: c for c in source.get_containers()}

    def test_get_containers_uses_default_manifest_when_bucket_has_no_file(self):
        containers = self._ingest_bucket(
            ["dim_branch/2026/dim_branch_20260206.json.gz", "old_export.json.gz"],
            default_manifest={
                "entries": [{"containerName": "lake", "dataPath": "dim_branch", "structureFormat": "json"}]
            },
        )

        self.assertListEqual(sorted(containers), ["dim_branch", "lake"])
        self.assertEqual(containers["dim_branch"].file_formats, [FileFormat.json])

    def test_get_containers_expands_glob_paths(self):
        containers = self._ingest_bucket(
            [
                "dim_branch/2026/dim_branch_20260206.json.gz",
                "dim_branch/2026/_SUCCESS",
                "dim_store/2026/dim_store_20260206.json.gz",
                "fact_sales/2026/fact_sales_20260206.json.gz",
            ],
            default_manifest={"entries": [{"containerName": "lake", "dataPath": "dim_*/*/*.json.gz"}]},
        )

        self.assertListEqual(sorted(containers), ["dim_branch/2026", "dim_store/2026", "lake"])

    def _ingest_year_foldered_bucket(self, **flags):
        return self._ingest_bucket(
            [
                "dim_branch/2026/dim_branch_20260206.json.gz",
                "dim_branch/2025/dim_branch_20251206.json.gz",
                "fact_sales/2026/01/15/fact_sales_20260115.json.gz",
                "dim_store/dim_store_20260206.json.gz",
            ],
            default_manifest={"entries": [{"containerName": "lake", "dataPath": "*/**/*.json.gz", **flags}]},
        )

    def test_get_containers_groups_year_folders_with_partition_folder_pattern(self):
        containers = self._ingest_year_foldered_bucket(partitionFolderPattern=r"(19|20)\d{2}")

        self.assertListEqual(sorted(containers), ["dim_branch", "dim_store", "fact_sales", "lake"])
        self.assertTrue(containers["dim_branch"].data_model.isPartitioned)
        self.assertTrue(containers["fact_sales"].data_model.isPartitioned)
        self.assertFalse(containers["dim_store"].data_model.isPartitioned)

    def test_auto_partition_detection_alone_keeps_year_folder_containers(self):
        # Pipelines shipped with autoPartitionDetection must keep their container FQNs
        containers = self._ingest_year_foldered_bucket(autoPartitionDetection=True)

        self.assertListEqual(
            sorted(containers), ["dim_branch/2025", "dim_branch/2026", "dim_store", "fact_sales/2026/01/15", "lake"]
        )

    def test_get_containers_prefers_bucket_manifest_over_default(self):
        containers = self._ingest_bucket(
            ["transactions/t.csv", "dim_branch/2026/d.json.gz"],
            default_manifest={
                "entries": [{"containerName": "lake", "dataPath": "dim_branch", "structureFormat": "json"}]
            },
            bucket_manifest=MOCK_METADATA_FILE_RESPONSE,
        )

        self.assertListEqual(sorted(containers), ["lake", "transactions"])

    def test_get_sample_file_path_skips_artifacts_empty_files_and_prefers_same_format_compressed_file(self):
        client = self.object_store_source.gcs_clients.storage_client.clients["my-gcp-project"]
        blobs = [
            MockBlob("dim/_SUCCESS", 0),
            MockBlob("dim/2026/a.csv.gz", 10),
            MockBlob("dim/2026/empty.json.gz", 0),
            MockBlob("dim/2026/d.json.gz", 10),
        ]

        with patch.object(client, "list_blobs", return_value=MockBlobListing(blobs)):
            result = list(
                self.object_store_source._get_sample_file_paths(
                    bucket=GCSBucketResponse(name="lake", project_id="my-gcp-project"),
                    metadata_entry=MetadataEntry(dataPath="dim", structureFormat="json"),
                )
            )

        self.assertEqual(result, ["dim/2026/d.json.gz"])

    def test_get_containers_without_any_manifest_yields_only_the_bucket(self):
        self.assertListEqual(list(self._ingest_bucket(["dim_branch/2026/d.json.gz"])), ["lake"])
        self.assertFalse(self.object_store_source._listing_incomplete)

    def test_unreadable_bucket_manifest_marks_listing_incomplete(self):
        containers = self._ingest_bucket(["dim_branch/2026/d.json.gz"], read_error=ReadException("403 Forbidden"))

        self.assertListEqual(list(containers), ["lake"])
        self.assertTrue(self.object_store_source._listing_incomplete)

    def test_invalid_bucket_manifest_marks_listing_incomplete(self):
        containers = self._ingest_bucket(
            ["dim_branch/2026/d.json.gz"], bucket_manifest={"entries": [{"structureFormat": "json"}]}
        )

        self.assertListEqual(list(containers), ["lake"])
        self.assertTrue(self.object_store_source._listing_incomplete)

    def test_failed_bucket_list_marks_listing_incomplete(self):
        client = self.object_store_source.gcs_clients.storage_client.clients["my-gcp-project"]
        self.object_store_source.service_connection.bucketNames = None

        with patch.object(client, "list_buckets", side_effect=Forbidden("no access")):
            buckets = self.object_store_source.fetch_buckets()

        self.assertListEqual(buckets, [])
        self.assertTrue(self.object_store_source._listing_incomplete)

    def test_deletion_off_does_not_warn_about_incomplete_listing(self):
        source = self.object_store_source
        source.source_config.markDeletedContainers = False
        source._listing_incomplete = True

        with patch("metadata.ingestion.source.storage.storage_service.logger") as logger:
            self.assertListEqual(list(source.mark_containers_as_deleted()), [])

        logger.warning.assert_not_called()

    def test_failed_sample_listing_marks_listing_incomplete(self):
        client = self.object_store_source.gcs_clients.storage_client.clients["my-gcp-project"]

        with patch.object(client, "list_blobs", side_effect=NotFound("sample listing failed")):
            result = list(
                self.object_store_source._get_sample_file_paths(
                    bucket=GCSBucketResponse(name="lake", project_id="my-gcp-project"),
                    metadata_entry=MetadataEntry(dataPath="dim_branch/2026", structureFormat="json"),
                )
            )

        self.assertEqual(result, [])
        self.assertTrue(self.object_store_source._listing_incomplete)

    def test_bucket_failing_mid_processing_marks_listing_incomplete(self):
        with patch.object(
            self.object_store_source, "_resolve_manifest_entries", side_effect=RuntimeError("403 Forbidden")
        ):
            containers = self._ingest_bucket(["dim_branch/2026/d.json.gz"])

        self.assertListEqual(list(containers), ["lake"])
        self.assertTrue(self.object_store_source._listing_incomplete)

    def test_failed_depth_listing_marks_listing_incomplete(self):
        client = self.object_store_source.gcs_clients.storage_client.clients["my-gcp-project"]

        with patch.object(client, "list_blobs", side_effect=NotFound("bucket listing failed")):
            containers = list(
                self.object_store_source._generate_structured_containers_by_depth(
                    bucket_response=GCSBucketResponse(name="lake", project_id="my-gcp-project"),
                    metadata_entry=MetadataEntry(dataPath="dim", structureFormat="json", depth=1),
                )
            )

        self.assertListEqual(containers, [])
        self.assertTrue(self.object_store_source._listing_incomplete)

    def test_failed_glob_listing_skips_container_deletion(self):
        source = self.object_store_source
        source.source_config.markDeletedContainers = True
        source._bucket_projects["lake"] = "my-gcp-project"
        client = source.gcs_clients.storage_client.clients["my-gcp-project"]

        def interrupted_listing(*_args, **_kwargs):
            yield MockBlob("dim_branch/2026/d.json.gz", 10)
            raise NotFound("bucket listing interrupted")

        with (
            patch.object(client, "list_blobs", side_effect=interrupted_listing),
            patch(
                "metadata.ingestion.source.storage.storage_service.delete_entity_from_source",
                return_value=iter([Mock()]),
            ) as delete,
        ):
            entries = source.expand_entries("lake", [MetadataEntry(dataPath="dim_*/*/*.json.gz")])
            deleted = list(source.mark_containers_as_deleted())

        self.assertListEqual(entries, [])
        self.assertListEqual(deleted, [])
        delete.assert_not_called()

    def return_metadata_entry(self):
        container_config = StorageContainerConfig.model_validate(MOCK_METADATA_FILE_RESPONSE)
        return container_config.entries


class TestFetchMetric(TestCase):
    """Unit tests for GcsSource._fetch_metric value-type dispatch."""

    def setUp(self):
        from metadata.ingestion.source.storage.gcs.metadata import GCSMetric

        self.GCSMetric = GCSMetric

        self.source = Mock(spec=GcsSource)
        self.source.gcs_clients = Mock()

        self.source._fetch_metric = GcsSource._fetch_metric.__get__(self.source, GcsSource)
        self.source._get_time_interval = Mock(return_value=Mock())

    def _make_timeseries(self, double_value=0.0, int64_value=0):
        point_value = Mock()
        point_value.double_value = double_value
        point_value.int64_value = int64_value
        point = Mock()
        point.value = point_value
        ts = Mock()
        ts.points = [point]
        return [ts]

    def test_bucket_size_bytes_uses_double_value(self):
        self.source.gcs_clients.metrics_client.list_time_series.return_value = self._make_timeseries(
            double_value=1234.5, int64_value=0
        )
        bucket = Mock()
        bucket.name = "my-bucket"
        bucket.project_id = "my-project"
        result = self.source._fetch_metric(bucket, self.GCSMetric.BUCKET_SIZE_BYTES)
        self.assertEqual(result, 1234.5)

    def test_number_of_objects_uses_int64_value(self):
        self.source.gcs_clients.metrics_client.list_time_series.return_value = self._make_timeseries(
            double_value=0.0, int64_value=42
        )
        bucket = Mock()
        bucket.name = "my-bucket"
        bucket.project_id = "my-project"
        result = self.source._fetch_metric(bucket, self.GCSMetric.NUMBER_OF_OBJECTS)
        self.assertEqual(result, 42)
