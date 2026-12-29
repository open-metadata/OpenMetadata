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
Unit tests for S3Source individual methods — list_keys, _fetch_metric,
_get_full_path, _get_sample_file_paths, get_aws_bucket_region, etc.

These tests mock the S3Source instance to test methods in isolation
without needing a running OpenMetadata server.
"""

import datetime
from io import BytesIO
from types import SimpleNamespace
from unittest.mock import Mock, call, patch
from uuid import UUID

import pandas as pd
import pytest
from botocore.exceptions import ClientError

from metadata.generated.schema.entity.data.container import Container
from metadata.generated.schema.metadataIngestion.storage.containerMetadataConfig import (
    MetadataEntry,
)
from metadata.generated.schema.type.basic import FullyQualifiedEntityName
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.api.status import Status
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.source.storage.s3.metadata import (
    S3BucketResponse,
    S3ContainerDetails,
    S3Metric,
    S3Source,
)
from metadata.utils.path_pattern import MAX_SAMPLE_FILES
from metadata.utils.schema_inference import NO_LIMITS


def _make_s3_source():
    """Create a minimal mock S3Source with key methods bound."""
    source = Mock(spec=S3Source)
    source.s3_client = Mock()
    source.cloudwatch_client = Mock()
    source.service_connection = Mock()
    source.service_connection.awsConfig.awsRegion = "us-east-1"
    source.service_connection.awsConfig.endPointURL = None
    source.source_config = Mock()
    source.source_config.containerFilterPattern = None
    source.context.get.return_value.objectstore_service = "s3_service"
    source._listing_incomplete = False
    source._required_sample_fqns = set()
    source._protected_sample_fqns = set()

    # Bind real methods to the mock
    source.list_keys = S3Source.list_keys.__get__(source)
    source._fetch_metric = S3Source._fetch_metric.__get__(source)
    source._get_full_path = S3Source._get_full_path.__get__(source)
    source._clean_path = S3Source._clean_path.__get__(source)
    source._get_sample_file_paths = S3Source._get_sample_file_paths.__get__(source)
    source._get_sample_file_prefix = S3Source._get_sample_file_prefix
    # is_excluded_artifact is now a module-level function in
    # metadata.utils.storage_utils, called directly (not via self).
    # No instance binding needed.
    source.get_aws_bucket_region = S3Source.get_aws_bucket_region.__get__(source)
    source.fetch_buckets = S3Source.fetch_buckets.__get__(source)
    source._generate_unstructured_container = S3Source._generate_unstructured_container.__get__(source)
    source.is_valid_unstructured_file = S3Source.is_valid_unstructured_file.__get__(source)
    return source


class TestListKeys:
    """S3Source.list_keys — listing with cold storage filtering."""

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_returns_key_and_size(self, mock_list):
        source = _make_s3_source()
        mock_list.return_value = [
            {"Key": "data/file.parquet", "Size": 1000, "StorageClass": "STANDARD"},
        ]

        results = list(source.list_keys("bucket", "data/"))

        assert results == [("data/file.parquet", 1000)]

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_filters_directories(self, mock_list):
        source = _make_s3_source()
        mock_list.return_value = [
            {"Key": "data/", "Size": 0, "StorageClass": "STANDARD"},
            {"Key": "data/file.parquet", "Size": 500, "StorageClass": "STANDARD"},
        ]

        results = list(source.list_keys("bucket", "data/"))

        assert len(results) == 1
        assert results[0][0] == "data/file.parquet"

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_filters_glacier_objects(self, mock_list):
        source = _make_s3_source()
        mock_list.return_value = [
            {"Key": "data/hot.parquet", "Size": 100, "StorageClass": "STANDARD"},
            {"Key": "data/cold.parquet", "Size": 200, "StorageClass": "GLACIER"},
            {"Key": "data/deep.parquet", "Size": 300, "StorageClass": "DEEP_ARCHIVE"},
            {"Key": "data/ir.parquet", "Size": 400, "StorageClass": "GLACIER_IR"},
            {"Key": "data/ia.parquet", "Size": 500, "StorageClass": "STANDARD_IA"},
        ]

        results = list(source.list_keys("bucket", "data/"))

        keys = [k for k, _ in results]
        assert "data/hot.parquet" in keys
        assert "data/ia.parquet" in keys
        assert "data/cold.parquet" not in keys
        assert "data/deep.parquet" not in keys
        assert "data/ir.parquet" not in keys

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_empty_key_skipped(self, mock_list):
        source = _make_s3_source()
        mock_list.return_value = [
            {"Key": "", "Size": 0},
            {"Key": "data/file.csv", "Size": 100},
        ]

        results = list(source.list_keys("bucket", ""))

        assert len(results) == 1

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_missing_size_defaults_to_zero(self, mock_list):
        source = _make_s3_source()
        mock_list.return_value = [
            {"Key": "data/file.parquet"},
        ]

        results = list(source.list_keys("bucket", "data/"))

        assert results == [("data/file.parquet", 0)]

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_client_error_propagates(self, mock_list):
        """list_keys must let list_s3_objects errors propagate instead of
        degrading to an empty candidate list (misleading 'no files matched')."""
        mock_list.side_effect = ClientError(
            {"Error": {"Code": "AccessDenied", "Message": "AccessDenied"}}, "ListObjectsV2"
        )
        source = _make_s3_source()
        with pytest.raises(ClientError):
            list(source.list_keys("bucket", "data/"))

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_mid_pagination_error_propagates(self, mock_list):
        """A mid-pagination failure must not silently truncate the key list."""

        def _gen(_client, **_):
            yield {"Key": "data/a.parquet", "Size": 1}
            raise ClientError({"Error": {"Code": "Throttling", "Message": "Throttling"}}, "ListObjectsV2")

        mock_list.side_effect = _gen
        source = _make_s3_source()
        collected = []
        with pytest.raises(ClientError):
            for key, size in source.list_keys("bucket", "data/"):
                collected.append((key, size))
        assert collected == [("data/a.parquet", 1)]


class TestFetchMetric:
    """S3Source._fetch_metric — CloudWatch metric retrieval."""

    def test_returns_metric_value(self):
        source = _make_s3_source()
        source.cloudwatch_client.get_metric_data.return_value = {
            "MetricDataResults": [{"StatusCode": "Complete", "Values": [42000.0]}]
        }

        result = source._fetch_metric("test-bucket", S3Metric.NUMBER_OF_OBJECTS)

        assert result == 42000

    def test_returns_zero_on_empty_values(self):
        source = _make_s3_source()
        source.cloudwatch_client.get_metric_data.return_value = {
            "MetricDataResults": [{"StatusCode": "Complete", "Values": []}]
        }

        result = source._fetch_metric("test-bucket", S3Metric.BUCKET_SIZE_BYTES)

        assert result == 0

    def test_returns_zero_on_error(self):
        source = _make_s3_source()
        source.cloudwatch_client.get_metric_data.side_effect = Exception("Denied")

        result = source._fetch_metric("test-bucket", S3Metric.NUMBER_OF_OBJECTS)

        assert result == 0

    def test_returns_zero_on_incomplete_status(self):
        source = _make_s3_source()
        source.cloudwatch_client.get_metric_data.return_value = {
            "MetricDataResults": [{"StatusCode": "InternalError", "Values": [100.0]}]
        }

        result = source._fetch_metric("test-bucket", S3Metric.NUMBER_OF_OBJECTS)

        assert result == 0


class TestGetFullPath:
    """S3Source._get_full_path — S3 URI construction."""

    def test_bucket_only(self):
        source = _make_s3_source()
        assert source._get_full_path("my-bucket") == "s3://my-bucket"

    def test_bucket_with_prefix(self):
        source = _make_s3_source()
        assert source._get_full_path("my-bucket", "data/events") == "s3://my-bucket/data/events"

    def test_strips_slashes(self):
        source = _make_s3_source()
        assert source._get_full_path("/bucket/", "/prefix/") == "s3://bucket/prefix"

    def test_none_bucket_returns_none(self):
        source = _make_s3_source()
        assert source._get_full_path(None) is None


class TestGetSampleFilePath:
    """S3Source._get_sample_file_paths — random sample file selection."""

    def test_picks_from_candidates(self):
        source = _make_s3_source()
        source.s3_client.list_objects_v2.return_value = {
            "Contents": [
                {"Key": "data/file1.parquet"},
                {"Key": "data/file2.parquet"},
            ]
        }
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")

        result = list(source._get_sample_file_paths("bucket", entry))

        assert sorted(result) == ["data/file1.parquet", "data/file2.parquet"]

    def test_filters_directories(self):
        source = _make_s3_source()
        source.s3_client.list_objects_v2.return_value = {
            "Contents": [
                {"Key": "data/"},
                {"Key": "data/file.parquet"},
            ]
        }
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")

        result = list(source._get_sample_file_paths("bucket", entry))

        assert result == ["data/file.parquet"]

    def test_filters_delta_log(self):
        source = _make_s3_source()
        source.s3_client.list_objects_v2.return_value = {
            "Contents": [
                {"Key": "data/_delta_log/00001.json"},
                {"Key": "data/file.parquet"},
            ]
        }
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")

        result = list(source._get_sample_file_paths("bucket", entry))

        assert result == ["data/file.parquet"]

    def test_filters_success_files(self):
        source = _make_s3_source()
        source.s3_client.list_objects_v2.return_value = {
            "Contents": [
                {"Key": "data/_SUCCESS"},
                {"Key": "data/file.parquet"},
            ]
        }
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")

        result = list(source._get_sample_file_paths("bucket", entry))

        assert result == ["data/file.parquet"]

    def test_returns_none_when_no_candidates(self):
        source = _make_s3_source()
        source.s3_client.list_objects_v2.return_value = {"Contents": [{"Key": "data/"}]}
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")

        assert list(source._get_sample_file_paths("bucket", entry)) == []

    def test_returns_none_for_unstructured_entry(self):
        source = _make_s3_source()
        entry = MetadataEntry(dataPath="images")

        assert list(source._get_sample_file_paths("bucket", entry)) == []

    def test_returns_none_on_s3_error(self):
        source = _make_s3_source()
        source.s3_client.list_objects_v2.side_effect = Exception("Access Denied")
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")

        assert list(source._get_sample_file_paths("bucket", entry)) == []

    def test_skips_empty_files(self):
        source = _make_s3_source()
        source.s3_client.list_objects_v2.return_value = {
            "Contents": [
                {"Key": "data/empty.json.gz", "Size": 0},
                {"Key": "data/full.json.gz", "Size": 120},
            ]
        }
        entry = MetadataEntry(dataPath="data", structureFormat="json")

        assert list(source._get_sample_file_paths("bucket", entry)) == ["data/full.json.gz"]

    def test_caps_the_number_of_samples(self):
        source = _make_s3_source()
        keys = [f"data/file{i}.parquet" for i in range(10)]
        source.s3_client.list_objects_v2.return_value = {"Contents": [{"Key": key, "Size": 10} for key in keys]}
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")

        result = list(source._get_sample_file_paths("bucket", entry))

        assert len(result) == MAX_SAMPLE_FILES
        assert set(result) <= set(keys)

    @pytest.mark.parametrize(
        "first_size, expected",
        [(0, ["data/full.json.gz"]), (20, ["data/first.json", "data/full.json.gz"])],
    )
    def test_skips_unrelated_page_and_resumes_matching_exports(self, first_size, expected):
        source = _make_s3_source()
        entry = MetadataEntry(dataPath="data", structureFormat="json")
        source.s3_client.list_objects_v2.side_effect = [
            {
                "Contents": [{"Key": "data/first.json", "Size": first_size}],
                "IsTruncated": True,
                "NextContinuationToken": "two",
            },
            {"Contents": [{"Key": "data/events.log"}], "IsTruncated": True, "NextContinuationToken": "three"},
            {"Contents": [{"Key": "data/full.json.gz"}]},
        ]

        assert list(source._get_sample_file_paths("bucket", entry)) == expected

    @pytest.mark.parametrize("filename", ["part-00000", "export.data", "other.custom.gz", "events.ndjson"])
    def test_fallback_survives_zero_byte_match(self, filename):
        source = _make_s3_source()
        entry = MetadataEntry(dataPath="data", structureFormat="json")
        source.s3_client.list_objects_v2.return_value = {
            "Contents": [
                {"Key": "data/empty.json", "Size": 0},
                {"Key": "data/debug.log", "Size": 20},
                {"Key": "data/debug.LOG.GZ", "Size": 20},
                {"Key": "data/debug.LOG.zip", "Size": 20},
                {"Key": "data/debug.log.1.gz", "Size": 20},
                {"Key": "data/other.csv", "Size": 20},
                {"Key": f"data/{filename}", "Size": 75},
            ]
        }

        assert list(source._get_sample_file_paths("bucket", entry)) == [f"data/{filename}"]

    def test_truncated_page_without_token_protects_unseen_container(self):
        source = _make_s3_source()
        source.status = Status()
        source.s3_client.list_objects_v2.return_value = {"Contents": [], "IsTruncated": True}
        entry = MetadataEntry(dataPath="data", structureFormat="json")
        source.source_config.markDeletedContainers = True
        source.container_source_state = {"s3_service.bucket"}
        source.metadata = Mock()

        assert list(source._get_sample_file_paths("bucket", entry)) == []

        assert list(S3Source.mark_containers_as_deleted(source)) == []
        source.metadata.delete_stale_entities.assert_not_called()
        assert source.s3_client.list_objects_v2.call_count == 1

    def test_later_registration_cannot_mask_an_unresolved_capped_prefix(self):
        source = _make_s3_source()
        source.status = Status()
        source.source_config.markDeletedContainers = True
        source.container_source_state = {"s3_service.bucket"}
        source.metadata = Mock()
        source.s3_client.list_objects_v2.side_effect = [
            {
                "Contents": [{"Key": f"{prefix}/{i}/part.json.gz", "Size": 20}],
                "IsTruncated": True,
                "NextContinuationToken": f"{prefix}-{i}",
            }
            for prefix in ("first", "second")
            for i in range(3)
        ]
        for name in ("first", "second"):
            entry = MetadataEntry(dataPath=name, structureFormat="json")
            assert len(list(source._get_sample_file_paths("bucket", entry))) == 3
        source.container_source_state.add("s3_service.bucket.second")

        assert list(S3Source.mark_containers_as_deleted(source)) == []
        source.metadata.delete_stale_entities.assert_not_called()

    def test_ranked_fallback_shares_one_sample_budget(self):
        source = _make_s3_source()
        entry = MetadataEntry(dataPath="data", structureFormat="json")
        keys = ["data/empty.json", "data/empty.json.gz", "data/debug.log", *(f"data/part-{i}" for i in range(10))]
        source.s3_client.list_objects_v2.return_value = {"Contents": [{"Key": key, "Size": 20} for key in keys]}

        samples = list(source._get_sample_file_paths("bucket", entry))

        assert len(samples) == MAX_SAMPLE_FILES
        assert samples[:2] == ["data/empty.json", "data/empty.json.gz"]
        assert samples[-1].startswith("data/part-")


@pytest.fixture
def s3_json_source():
    """Use the real JSON reader, container registration and reconciliation with an in-memory transport."""
    source = S3Source.__new__(S3Source)
    source.s3_client = Mock()
    source.source_config = SimpleNamespace(markDeletedContainers=True)
    source.service_connection = SimpleNamespace(awsConfig=None, consoleEndpointURL="https://storage.example")
    source.context.get().objectstore_service = "synthetic"
    source.session = None
    source.inference_limits = NO_LIMITS
    source.status = Status()
    source._listing_incomplete = False
    source.metadata = Mock()
    source.metadata.es_search_from_fqn.return_value = []
    source.metadata.get_by_id.return_value = SimpleNamespace(
        fullyQualifiedName=SimpleNamespace(root="synthetic.bucket")
    )
    source.container_source_state.add("synthetic.bucket")
    return source


@pytest.mark.parametrize("scenario", ["same-page", "next-page", "healthy"])
def test_s3_custom_export_and_healthy_request_counts(s3_json_source, scenario):
    source = s3_json_source
    payload = b'{"order_id": 42, "amount": 12.50}\n'
    marker = {"Key": "orders/empty.json", "Size": 0}
    export = {"Key": "orders/export.data", "Size": len(payload)}
    expected_key = export["Key"]
    if scenario == "next-page":
        source.s3_client.list_objects_v2.side_effect = [
            {"Contents": [marker], "IsTruncated": True, "NextContinuationToken": "two"},
            {"Contents": [export]},
        ]
    elif scenario == "healthy":
        expected_key = "orders/real.json"
        source.s3_client.list_objects_v2.return_value = {
            "Contents": [export, {"Key": expected_key, "Size": len(payload)}],
            "IsTruncated": True,
            "NextContinuationToken": "unused",
        }
    else:
        source.s3_client.list_objects_v2.return_value = {"Contents": [marker, export]}
    source.s3_client.get_object.side_effect = lambda **_: {"Body": BytesIO(payload)}
    entry = MetadataEntry(dataPath="orders", structureFormat="json")
    (details,) = source._generate_structured_containers(
        S3BucketResponse(Name="bucket"), [entry], parent=EntityReference(id=UUID(int=1), type="container")
    )
    list(source.yield_create_container_requests(details))
    list(source.mark_containers_as_deleted())

    assert [column.name.root for column in details.data_model.columns] == ["order_id", "amount"]
    assert source.s3_client.list_objects_v2.call_count == (2 if scenario == "next-page" else 1)
    assert [request.kwargs["Key"] for request in source.s3_client.get_object.call_args_list] == [expected_key] * 2
    source.metadata.delete_stale_entities.assert_called_once()
    assert source.metadata.delete_stale_entities.call_args.kwargs["live_fqns"] == {
        "synthetic.bucket",
        "synthetic.bucket.orders",
    }


@pytest.mark.parametrize(
    "filename, payload, expected_reads",
    [("export.data", b"[]", 2), ("export.data", b"invalid", 2), ("export.csv", b'{"order_id": 42}\n', 0)],
    ids=["empty", "invalid", "filtered"],
)
def test_s3_unresolved_export_allows_unrelated_cleanup(s3_json_source, filename, payload, expected_reads):
    source = s3_json_source
    source.s3_client.list_objects_v2.return_value = {
        "Contents": [{"Key": "orders/empty.json", "Size": 0}, {"Key": f"orders/{filename}", "Size": len(payload)}]
    }
    source.s3_client.get_object.side_effect = lambda **_: {"Body": BytesIO(payload)}
    entry = MetadataEntry(dataPath="orders", structureFormat="json")
    source.container_source_state.add("synthetic.other")
    # An older server returns None, so the connector computes the stale candidates locally.
    source.metadata.delete_stale_entities.return_value = None
    source.metadata.list_all_entities.return_value = [
        Container.model_construct(fullyQualifiedName=FullyQualifiedEntityName(root=name))
        for name in ("synthetic.bucket", "synthetic.bucket.orders", "synthetic.other", "synthetic.other.orders")
    ]

    assert source._generate_container_details(S3BucketResponse(Name="bucket"), entry) is None
    results = list(source.mark_containers_as_deleted())

    assert all(not result.left for result in results)
    stale = [
        result.right.entity.fullyQualifiedName.root for result in results if isinstance(result.right, DeleteEntity)
    ]
    assert stale == ["synthetic.other.orders"]
    source.metadata.delete_stale_entities.assert_called_once()
    assert source.metadata.delete_stale_entities.call_args.kwargs["live_fqns"] == {
        "synthetic.bucket",
        "synthetic.bucket.orders",
        "synthetic.other",
    }
    assert source.container_source_state == {"synthetic.bucket", "synthetic.other"}
    assert source.s3_client.list_objects_v2.call_count == 1
    assert source.s3_client.get_object.call_count == expected_reads


def test_s3_complete_listing_cannot_satisfy_a_capped_prefix_registration(s3_json_source):
    source = s3_json_source
    entry = MetadataEntry(dataPath="orders", structureFormat="json")
    page = {"Contents": [{"Key": "orders/part.json", "Size": 2}]}
    source.s3_client.list_objects_v2.side_effect = [
        page,
        *[dict(page, IsTruncated=True, NextContinuationToken=str(i)) for i in range(3)],
    ]
    source.s3_client.get_object.side_effect = lambda **_: {"Body": BytesIO(b"[]")}

    for _ in range(2):
        assert source._generate_container_details(S3BucketResponse(Name="bucket"), entry) is None

    list(source.mark_containers_as_deleted())
    source.metadata.delete_stale_entities.assert_not_called()
    assert source.s3_client.list_objects_v2.call_count == 4


class TestGetColumnsFromSamples:
    """StorageServiceSource._get_columns_from_samples — reads the first sample that yields columns."""

    @staticmethod
    def _columns(sample_keys, readable_keys, source=None):
        source = source if source is not None else _make_s3_source()
        source.status = Status()
        source.inference_limits = NO_LIMITS
        source._get_columns_from_samples = S3Source._get_columns_from_samples.__get__(source)
        source.extract_column_definitions = S3Source.extract_column_definitions
        source._partition_columns_to_table_columns = S3Source._partition_columns_to_table_columns
        frame = pd.DataFrame.from_records([{"id": 1, "name": "a"}])

        def read_first_chunk(file_fqn, **_):
            if file_fqn.key.endswith(".corrupt.json"):
                raise ValueError("Expected object or value")
            return (iter([frame]), None) if file_fqn.key in readable_keys else (None, None)

        with patch(
            "metadata.utils.datalake.datalake_utils.fetch_dataframe_first_chunk",
            side_effect=read_first_chunk,
        ):
            columns = source._get_columns_from_samples(
                container_name="bucket",
                sample_keys=sample_keys,
                metadata_entry=MetadataEntry(dataPath="dim_branch", structureFormat="json"),
                config_source=None,
                client=None,
            )
        return columns, source.status

    def test_falls_back_to_next_sample_when_first_is_empty(self):
        columns, status = self._columns(["dim_branch/empty.json", "dim_branch/full.json"], {"dim_branch/full.json"})

        assert [column.name.root for column in columns] == ["id", "name"]
        assert status.warnings == []

    def test_reads_later_page_when_first_samples_decompress_to_empty(self):
        source = _make_s3_source()
        entry = MetadataEntry(dataPath="dim_branch", structureFormat="json")
        full = "dim_branch/year=2026/full.json.gz"
        source.s3_client.list_objects_v2.side_effect = [
            {
                "Contents": [{"Key": f"dim_branch/year=2021/empty-{i}.json.gz", "Size": 20} for i in range(1000)],
                "IsTruncated": True,
                "NextContinuationToken": "page-two",
            },
            {"Contents": [{"Key": full, "Size": 75}]},
        ]

        columns, status = self._columns(source._get_sample_file_paths("bucket", entry), {full}, source)

        assert [column.name.root for column in columns] == ["id", "name"]
        assert status.warnings == []
        assert source.s3_client.list_objects_v2.call_args_list == [
            call(Bucket="bucket", Prefix="dim_branch/"),
            call(Bucket="bucket", Prefix="dim_branch/", ContinuationToken="page-two"),
        ]

    def test_does_not_list_further_if_first_page_yields_columns(self):
        source = _make_s3_source()
        entry = MetadataEntry(dataPath="dim_branch", structureFormat="json")
        full = "dim_branch/full.json.gz"
        source.s3_client.list_objects_v2.return_value = {
            "Contents": [{"Key": full, "Size": 75}],
            "IsTruncated": True,
            "NextContinuationToken": "unneeded",
        }

        columns, status = self._columns(source._get_sample_file_paths("bucket", entry), {full}, source)

        assert [column.name.root for column in columns] == ["id", "name"]
        assert status.warnings == []
        source.s3_client.list_objects_v2.assert_called_once_with(Bucket="bucket", Prefix="dim_branch/")

    def test_bounded_listing_warns_if_all_samples_are_empty(self):
        source = _make_s3_source()
        entry = MetadataEntry(dataPath="dim_branch", structureFormat="json")
        source.s3_client.list_objects_v2.side_effect = [
            {
                "Contents": [{"Key": f"dim_branch/empty-{page}.json.gz", "Size": 20}],
                "IsTruncated": True,
                "NextContinuationToken": str(page),
            }
            for page in range(1, 5)
        ]

        columns, status = self._columns(source._get_sample_file_paths("bucket", entry), set(), source)

        assert columns == []
        assert list(status.warnings[0]) == ["bucket/dim_branch"]
        assert source.s3_client.list_objects_v2.call_count == 3
        source.source_config.markDeletedContainers = True
        source.container_source_state = {"s3_service.bucket", "s3_service.other.dim_branch"}
        source.metadata = Mock()
        assert list(S3Source.mark_containers_as_deleted(source)) == []
        source.metadata.delete_stale_entities.assert_not_called()

    def test_warns_when_no_sample_yields_columns(self):
        columns, status = self._columns(["dim_branch/a.json", "dim_branch/b.json"], set())

        assert columns == []
        assert list(status.warnings[0]) == ["bucket/dim_branch"]

    def test_falls_back_to_next_sample_when_first_raises(self):
        columns, status = self._columns(["dim_branch/a.corrupt.json", "dim_branch/full.json"], {"dim_branch/full.json"})

        assert [column.name.root for column in columns] == ["id", "name"]
        assert status.warnings == []

    def test_raises_when_every_sample_raises(self):
        with pytest.raises(ValueError, match="Expected object or value"):
            self._columns(["dim_branch/a.corrupt.json", "dim_branch/b.corrupt.json"], set())


class TestGetBucketRegion:
    """S3Source.get_aws_bucket_region — region lookup with fallback."""

    def test_returns_location_constraint(self):
        source = _make_s3_source()
        source.s3_client.get_bucket_location.return_value = {"LocationConstraint": "eu-west-1"}

        assert source.get_aws_bucket_region("bucket") == "eu-west-1"

    def test_null_location_constraint_is_us_east_1(self):
        source = _make_s3_source()
        source.service_connection.awsConfig.awsRegion = "eu-central-1"
        source.s3_client.get_bucket_location.return_value = {"LocationConstraint": None}

        assert source.get_aws_bucket_region("bucket") == "us-east-1"

    def test_falls_back_to_config_region_on_error(self):
        source = _make_s3_source()
        source.service_connection.awsConfig.awsRegion = "eu-central-1"
        source.s3_client.get_bucket_location.side_effect = Exception("Denied")

        assert source.get_aws_bucket_region("bucket") == "eu-central-1"


class TestFetchBuckets:
    """S3Source.fetch_buckets — bucket listing and filtering."""

    def test_returns_configured_bucket_names(self):
        source = _make_s3_source()
        source.service_connection.bucketNames = ["bucket-a", "bucket-b"]

        results = source.fetch_buckets()

        assert len(results) == 2
        assert results[0].name == "bucket-a"
        assert results[1].name == "bucket-b"

    def test_lists_all_buckets_when_none_configured(self):
        source = _make_s3_source()
        source.service_connection.bucketNames = None
        source.status = Mock()
        source.s3_client.list_buckets.return_value = {
            "Buckets": [
                {"Name": "test_bucket", "CreationDate": datetime.datetime(2024, 1, 1)},
                {"Name": "other_bucket", "CreationDate": datetime.datetime(2024, 2, 1)},
            ]
        }

        results = source.fetch_buckets()

        assert len(results) == 2

    def test_filters_buckets_by_pattern(self):
        source = _make_s3_source()
        source.service_connection.bucketNames = None
        source.status = Mock()
        source.source_config.containerFilterPattern = Mock()
        source.source_config.containerFilterPattern.includes = ["^test_.*"]
        source.source_config.containerFilterPattern.excludes = None

        source.s3_client.list_buckets.return_value = {
            "Buckets": [
                {"Name": "test_bucket", "CreationDate": datetime.datetime(2024, 1, 1)},
                {"Name": "prod_bucket", "CreationDate": datetime.datetime(2024, 2, 1)},
            ]
        }

        results = source.fetch_buckets()

        names = [r.name for r in results]
        assert "test_bucket" in names

    def test_returns_empty_on_error(self):
        source = _make_s3_source()
        source.service_connection.bucketNames = None
        source.s3_client.list_buckets.side_effect = Exception("Denied")

        results = source.fetch_buckets()

        assert results == []


class TestIsValidUnstructuredFile:
    """S3Source.is_valid_unstructured_file — extension matching."""

    def test_wildcard_matches_all(self):
        source = _make_s3_source()
        assert source.is_valid_unstructured_file(["*"], "file.anything")

    def test_extension_match(self):
        source = _make_s3_source()
        assert source.is_valid_unstructured_file(["png", "jpg"], "photo.png")

    def test_extension_no_match(self):
        source = _make_s3_source()
        assert not source.is_valid_unstructured_file(["png", "jpg"], "doc.pdf")

    def test_empty_extensions_no_match(self):
        source = _make_s3_source()
        assert not source.is_valid_unstructured_file([], "file.csv")


class TestGenerateUnstructuredContainer:
    """S3Source._generate_unstructured_container — bucket-level container."""

    def test_creates_bucket_container(self):
        source = _make_s3_source()
        source._fetch_metric = Mock(return_value=0)
        source._get_bucket_source_url = Mock(return_value=None)

        bucket = S3BucketResponse(
            Name="test-bucket",
            CreationDate=datetime.datetime(2024, 1, 15),
        )

        result = source._generate_unstructured_container(bucket)

        assert result.name == "test-bucket"
        assert result.prefix == "/"
        assert result.data_model is None
        assert result.file_formats == []
        assert result.fullPath == "s3://test-bucket"
        assert result.creation_date == "2024-01-15T00:00:00"
        assert result.container_fqn == "s3_service.test-bucket"

    def test_bucket_without_creation_date(self):
        source = _make_s3_source()
        source._fetch_metric = Mock(return_value=0)
        source._get_bucket_source_url = Mock(return_value=None)

        bucket = S3BucketResponse(Name="bucket")

        result = source._generate_unstructured_container(bucket)

        assert result.creation_date is None


class TestGetBucketNameAndKey:
    """S3Source._get_bucket_name_and_key — path parsing."""

    def _bind(self):
        source = _make_s3_source()
        source._get_bucket_name_and_key = S3Source._get_bucket_name_and_key.__get__(source)
        return source

    def test_full_path(self):
        source = self._bind()
        bucket, key = source._get_bucket_name_and_key("s3://my-bucket/path/to/file.csv")
        assert bucket == "my-bucket"
        assert key == "path/to/file.csv"

    def test_none_path(self):
        source = self._bind()
        bucket, key = source._get_bucket_name_and_key(None)
        assert bucket is None
        assert key is None

    def test_empty_path(self):
        source = self._bind()
        bucket, key = source._get_bucket_name_and_key("")
        assert bucket is None
        assert key is None

    def test_root_level_file(self):
        source = self._bind()
        bucket, key = source._get_bucket_name_and_key("s3://my-bucket/file.csv")
        assert bucket == "my-bucket"
        assert key == "file.csv"

    def test_bucket_only(self):
        source = self._bind()
        bucket, key = source._get_bucket_name_and_key("s3://my-bucket")
        assert bucket is None
        assert key is None


class TestGetSize:
    """S3Source.get_size — file size via HEAD."""

    def test_returns_content_length(self):
        source = _make_s3_source()
        source.get_size = S3Source.get_size.__get__(source)
        source.s3_client.head_object.return_value = {"ContentLength": 12345}

        assert source.get_size("bucket", "key.parquet") == 12345

    def test_returns_none_on_error(self):
        source = _make_s3_source()
        source.get_size = S3Source.get_size.__get__(source)
        source.s3_client.head_object.side_effect = Exception("AccessDenied")

        assert source.get_size("bucket", "key.parquet") is None


class TestGenerateContainerDetails:
    """S3Source._generate_container_details — structured container from metadata entry."""

    def _bind(self):
        # Use a plain Mock (not spec=S3Source) so we can override methods freely
        source = Mock()
        source.service_connection = Mock()
        source.service_connection.awsConfig = Mock()
        source.s3_client = Mock()
        source.status = Mock()
        source._generate_container_details = S3Source._generate_container_details.__get__(source)
        source._get_sample_file_prefix = S3Source._get_sample_file_prefix
        source._get_sample_file_paths = Mock()
        source._get_columns_from_samples = Mock()
        source._get_object_source_url = Mock(return_value=None)
        source._get_full_path = S3Source._get_full_path.__get__(source)
        source._clean_path = S3Source._clean_path.__get__(source)
        return source

    def test_returns_none_for_unstructured_entry(self):
        source = self._bind()
        entry = MetadataEntry(dataPath="images")
        bucket = S3BucketResponse(Name="bucket")

        assert source._generate_container_details(bucket, entry) is None

    def test_returns_none_when_no_sample_file(self):
        source = self._bind()
        source._get_sample_file_paths.return_value = []
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")
        bucket = S3BucketResponse(Name="bucket")

        assert source._generate_container_details(bucket, entry) is None

    @patch("metadata.ingestion.source.storage.s3.metadata.S3Config")
    def test_creates_container_with_columns(self, mock_s3_config):
        from metadata.generated.schema.entity.data.table import Column, DataType

        source = self._bind()
        source._get_sample_file_paths.return_value = ["data/file.parquet"]
        source._get_columns_from_samples.return_value = [
            Column(name="id", dataType=DataType.INT),
            Column(name="value", dataType=DataType.STRING),
        ]
        entry = MetadataEntry(dataPath="data", structureFormat="parquet", isPartitioned=False)
        bucket = S3BucketResponse(Name="bucket", CreationDate=datetime.datetime(2024, 1, 1))

        result = source._generate_container_details(bucket, entry)

        assert result is not None
        assert result.name == "data"
        assert result.prefix == "/data"
        assert result.data_model.isPartitioned is False
        assert len(result.data_model.columns) == 2

    @patch("metadata.ingestion.source.storage.s3.metadata.S3Config")
    def test_returns_none_when_columns_extraction_fails(self, _):
        source = self._bind()
        source._get_sample_file_paths.return_value = ["data/file.parquet"]
        source._get_columns_from_samples.side_effect = Exception("Parse error")
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")
        bucket = S3BucketResponse(Name="bucket")

        result = source._generate_container_details(bucket, entry)

        assert result is None
        source.status.failed.assert_called_once()

    @patch("metadata.ingestion.source.storage.s3.metadata.S3Config")
    def test_reports_only_samples_consumed_before_extraction_fails(self, _):
        source = self._bind()
        first = "data/older/first.parquet"
        second = "data/newer/second.parquet"

        def sample_keys():
            yield first
            yield second
            pytest.fail("diagnostics must not exhaust the remaining samples")

        def fail_after_two_samples(*, sample_keys, **_):
            assert next(sample_keys) == first
            assert next(sample_keys) == second
            raise ValueError("Parse error")

        source._get_sample_file_paths.return_value = sample_keys()
        source._get_columns_from_samples.side_effect = fail_after_two_samples
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")
        bucket = S3BucketResponse(Name="bucket")

        assert source._generate_container_details(bucket, entry) is None

        source.status.failed.assert_called_once()
        error = source.status.failed.call_args.kwargs["error"]
        assert error.name == "bucket/data"
        assert f"files {[first, second]}" in error.error
        assert "Parse error" in error.error

    @patch("metadata.ingestion.source.storage.s3.metadata.S3Config")
    def test_returns_none_when_no_columns(self, _):
        source = self._bind()
        source._get_sample_file_paths.return_value = ["data/file.parquet"]
        source._get_columns_from_samples.return_value = []
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")
        bucket = S3BucketResponse(Name="bucket")

        result = source._generate_container_details(bucket, entry)

        assert result is None


class TestGenerateStructuredContainers:
    """S3Source._generate_structured_containers — dispatches by depth."""

    def _bind(self):
        source = _make_s3_source()
        source._generate_structured_containers = S3Source._generate_structured_containers.__get__(source)
        source._generate_container_details = Mock()
        source._generate_structured_containers_by_depth = Mock(return_value=[])
        return source

    def test_depth_zero_calls_generate_details(self):
        source = self._bind()
        source._generate_container_details.return_value = Mock()
        entry = MetadataEntry(dataPath="data", structureFormat="parquet", depth=0)
        bucket = S3BucketResponse(Name="bucket")

        results = list(source._generate_structured_containers(bucket, [entry]))

        source._generate_container_details.assert_called_once()
        source._generate_structured_containers_by_depth.assert_not_called()
        assert len(results) == 1

    def test_depth_nonzero_calls_depth_method(self):
        source = self._bind()
        entry = MetadataEntry(dataPath="data", structureFormat="parquet", depth=2)
        bucket = S3BucketResponse(Name="bucket")

        list(source._generate_structured_containers(bucket, [entry]))

        source._generate_structured_containers_by_depth.assert_called_once()
        source._generate_container_details.assert_not_called()

    def test_skips_none_results(self):
        source = self._bind()
        source._generate_container_details.return_value = None
        entry = MetadataEntry(dataPath="data", structureFormat="parquet", depth=0)
        bucket = S3BucketResponse(Name="bucket")

        results = list(source._generate_structured_containers(bucket, [entry]))

        assert results == []


class TestGenerateStructuredContainersByDepth:
    """S3Source._generate_structured_containers_by_depth — directory nesting."""

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_discovers_nested_directories(self, mock_list):
        source = _make_s3_source()
        source._generate_structured_containers_by_depth = S3Source._generate_structured_containers_by_depth.__get__(
            source
        )
        source._generate_container_details = Mock(return_value=Mock(spec=S3ContainerDetails))

        mock_list.return_value = [
            {"Key": "data/raw/users/part-00000.parquet"},
            {"Key": "data/raw/orders/part-00000.parquet"},
        ]

        entry = MetadataEntry(dataPath="data/raw", structureFormat="parquet", depth=1)
        bucket = S3BucketResponse(Name="bucket")

        results = list(source._generate_structured_containers_by_depth(bucket, entry))  # noqa: F841

        assert source._generate_container_details.call_count == 2

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_filters_delta_log_in_depth_scan(self, mock_list):
        source = _make_s3_source()
        source._generate_structured_containers_by_depth = S3Source._generate_structured_containers_by_depth.__get__(
            source
        )
        source._generate_container_details = Mock(return_value=Mock(spec=S3ContainerDetails))

        mock_list.return_value = [
            {"Key": "data/raw/users/part.parquet"},
            {"Key": "data/raw/_delta_log/00001.json"},
        ]

        entry = MetadataEntry(dataPath="data/raw", structureFormat="parquet", depth=1)
        bucket = S3BucketResponse(Name="bucket")

        results = list(source._generate_structured_containers_by_depth(bucket, entry))  # noqa: F841

        # Only users should be discovered, _delta_log filtered
        assert source._generate_container_details.call_count == 1

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_listing_error_records_status_failed(self, mock_list):
        """When list_s3_objects raises (e.g. AccessDenied), the error must be
        surfaced on ``status.failed`` instead of being silently logged —
        otherwise the workflow reports success with a partial/empty catalog."""
        source = _make_s3_source()
        source.status = Mock()
        source._generate_structured_containers_by_depth = S3Source._generate_structured_containers_by_depth.__get__(
            source
        )
        source._generate_container_details = Mock()

        mock_list.side_effect = ClientError(
            {"Error": {"Code": "AccessDenied", "Message": "AccessDenied"}}, "ListObjectsV2"
        )

        entry = MetadataEntry(dataPath="data/raw", structureFormat="parquet", depth=1)
        bucket = S3BucketResponse(Name="bucket")

        results = list(source._generate_structured_containers_by_depth(bucket, entry))

        assert results == []
        source.status.failed.assert_called_once()
        # The StackTraceError must carry the entry path and the error.
        failed_arg = source.status.failed.call_args[0][0]
        assert failed_arg.name == "data/raw"
        assert "AccessDenied" in failed_arg.error
        # A listing failure must mark the listing incomplete so that container
        # deletion is skipped (the source state is missing unlisted containers).
        assert source._listing_incomplete is True

    @patch("metadata.ingestion.source.storage.s3.metadata.list_s3_objects")
    def test_mid_pagination_listing_error_records_status_failed(self, mock_list):
        """A mid-pagination failure must also surface on status.failed, not
        be swallowed after yielding partial results."""

        def _gen(_client, **_):
            yield {"Key": "data/raw/users/part.parquet"}
            raise ClientError({"Error": {"Code": "Throttling", "Message": "Throttling"}}, "ListObjectsV2")

        source = _make_s3_source()
        source.status = Mock()
        source._generate_structured_containers_by_depth = S3Source._generate_structured_containers_by_depth.__get__(
            source
        )
        source._generate_container_details = Mock(return_value=Mock(spec=S3ContainerDetails))

        mock_list.side_effect = _gen

        entry = MetadataEntry(dataPath="data/raw", structureFormat="parquet", depth=1)
        bucket = S3BucketResponse(Name="bucket")

        list(source._generate_structured_containers_by_depth(bucket, entry))

        source.status.failed.assert_called_once()
        assert source._listing_incomplete is True

    def test_listing_failure_skips_container_deletion(self):
        """``mark_containers_as_deleted`` must yield nothing when an S3 listing
        failed mid-run, otherwise live containers absent from the incomplete
        source state would be marked deleted."""
        source = _make_s3_source()
        source._listing_incomplete = True
        source.mark_containers_as_deleted = S3Source.mark_containers_as_deleted.__get__(source)
        # If deletion were not skipped, the base implementation would be
        # invoked; here it must never be called.
        source.container_source_state = set()
        source.source_config.markDeletedContainers = True

        results = list(source.mark_containers_as_deleted())

        assert results == []

    def test_failed_bucket_list_marks_listing_incomplete(self):
        source = _make_s3_source()
        source._listing_incomplete = False
        source.service_connection.bucketNames = None
        source.s3_client.list_buckets.side_effect = ClientError(
            {"Error": {"Code": "AccessDenied", "Message": "AccessDenied"}}, "ListBuckets"
        )

        assert source.fetch_buckets() == []
        assert source._listing_incomplete is True

    def test_listing_complete_runs_container_deletion(self):
        """When no listing failed, containers missing from the run are deleted."""
        source = _make_s3_source()
        source._listing_incomplete = False
        source.source_config.markDeletedContainers = True
        source.metadata = Mock()
        source.container_source_state = set()
        with patch(
            "metadata.ingestion.source.storage.storage_service.delete_entity_from_source",
            return_value=iter([("deleted",)]),
        ):
            source.mark_containers_as_deleted = S3Source.mark_containers_as_deleted.__get__(source)
            results = list(source.mark_containers_as_deleted())
        assert results == [("deleted",)]


class TestGenerateUnstructuredContainers:
    """S3Source._generate_unstructured_containers — dispatches by format."""

    def _bind(self):
        source = _make_s3_source()
        source._generate_unstructured_containers = S3Source._generate_unstructured_containers.__get__(source)
        source._yield_nested_unstructured_containers = Mock(return_value=[])
        return source

    def test_skips_structured_entries(self):
        source = self._bind()
        entry = MetadataEntry(dataPath="data", structureFormat="parquet")
        bucket = S3BucketResponse(Name="bucket")

        results = list(  # noqa: F841
            source._generate_unstructured_containers(bucket, [entry], parent=None)
        )

        source._yield_nested_unstructured_containers.assert_not_called()

    def test_dispatches_unstructured_formats(self):
        source = self._bind()
        entry = MetadataEntry(dataPath="images", unstructuredFormats=["png", "jpg"])
        bucket = S3BucketResponse(Name="bucket")

        list(source._generate_unstructured_containers(bucket, [entry], parent=None))

        source._yield_nested_unstructured_containers.assert_called_once()

    def test_yields_simple_container_for_no_format(self):
        source = self._bind()
        source._get_object_source_url = Mock(return_value=None)
        source._get_full_path = S3Source._get_full_path.__get__(source)
        source._clean_path = S3Source._clean_path.__get__(source)
        source.get_size = Mock(return_value=0)
        entry = MetadataEntry(dataPath="docs")
        bucket = S3BucketResponse(Name="bucket", CreationDate=datetime.datetime(2024, 1, 1))

        results = list(source._generate_unstructured_containers(bucket, [entry], parent=None))

        assert len(results) == 1
        assert results[0].name == "docs"
        assert results[0].data_model is None


class TestSourceUrls:
    """S3Source console link generation for buckets and prefixes."""

    def _bind(self, endpoint_url=None, console_url=None):
        source = _make_s3_source()
        source._get_bucket_source_url = S3Source._get_bucket_source_url.__get__(source)
        source._get_object_source_url = S3Source._get_object_source_url.__get__(source)
        source.get_aws_bucket_region = Mock(return_value="eu-west-1")
        source.service_connection.awsConfig.endPointURL = endpoint_url
        source.service_connection.consoleEndpointURL = console_url
        return source

    def test_aws_bucket_url(self):
        source = self._bind()

        assert (
            source._get_bucket_source_url("my-bucket")
            == "https://s3.console.aws.amazon.com/s3/buckets/my-bucket?region=eu-west-1&tab=objects"
        )

    def test_aws_object_url(self):
        source = self._bind()

        assert source._get_object_source_url("my-bucket", "data/events") == (
            "https://s3.console.aws.amazon.com/s3/buckets/my-bucket"
            "?region=eu-west-1&prefix=data/events/&showversions=false"
        )

    def test_aws_object_url_encodes_prefix(self):
        source = self._bind()

        assert source._get_object_source_url("my-bucket", "raw/a&b #1") == (
            "https://s3.console.aws.amazon.com/s3/buckets/my-bucket"
            "?region=eu-west-1&prefix=raw/a%26b%20%231/&showversions=false"
        )

    def test_console_bucket_url(self):
        source = self._bind(endpoint_url="http://minio:9000", console_url="http://minio-console:9001/browser/")

        assert source._get_bucket_source_url("my-bucket") == "http://minio-console:9001/browser/my-bucket/"

    def test_console_object_url_encodes_prefix(self):
        source = self._bind(endpoint_url="http://minio:9000", console_url="http://minio-console:9001/browser")

        assert (
            source._get_object_source_url("my-bucket", "data/my events")
            == "http://minio-console:9001/browser/my-bucket/data/my%20events/"
        )

    def test_custom_endpoint_without_console_has_no_url(self):
        source = self._bind(endpoint_url="http://fakes3:4567")

        assert source._get_bucket_source_url("my-bucket") is None
        assert source._get_object_source_url("my-bucket", "data/events") is None
        source.get_aws_bucket_region.assert_not_called()

    def test_alternate_aws_endpoint_keeps_aws_console_url(self):
        source = self._bind(endpoint_url="https://bucket.vpce-0a1b2c3d-x.s3.eu-west-1.vpce.amazonaws.com")

        assert (
            source._get_bucket_source_url("my-bucket")
            == "https://s3.console.aws.amazon.com/s3/buckets/my-bucket?region=eu-west-1&tab=objects"
        )


class TestLoadMetadataFile:
    """Error-branch coverage for S3Source._load_metadata_file. The happy
    path + ReadException branch is already covered by integration tests;
    here we focus on JSON/schema errors the integration tests exercise
    but without the workflow overhead."""

    def _bind(self):
        """Build a minimal S3Source with _load_metadata_file bound and
        a stub s3_reader + status recorder."""
        source = Mock(spec=S3Source)
        source.s3_reader = Mock()
        source.status = Mock()
        source.status.warning = Mock()
        source._listing_incomplete = False
        source._load_metadata_file = S3Source._load_metadata_file.__get__(source)
        return source

    def test_returns_none_when_file_missing(self):
        from metadata.readers.file.base import FileMissingException

        source = self._bind()
        source.s3_reader.read.side_effect = FileMissingException("not found")

        assert source._load_metadata_file(bucket_name="b") is None
        # Missing file is expected — must not be surfaced as a warning.
        source.status.warning.assert_not_called()
        assert source._listing_incomplete is False

    def test_unreadable_manifest_marks_listing_incomplete(self):
        from metadata.readers.file.base import ReadException

        source = self._bind()
        source.s3_reader.read.side_effect = ReadException("AccessDenied")

        assert source._load_metadata_file(bucket_name="b") is None
        assert source._listing_incomplete is True

    def test_logs_and_warns_on_invalid_json(self):
        source = self._bind()
        source.s3_reader.read.return_value = b"{ not valid"

        result = source._load_metadata_file(bucket_name="bucket-bad-json")

        assert result is None
        # Status warning should carry the bucket name and mention JSON.
        assert source.status.warning.called
        call_args = source.status.warning.call_args[0]
        assert call_args[0] == "bucket-bad-json"
        assert "not valid JSON" in call_args[1]
        assert source._listing_incomplete is True

    def test_logs_and_warns_on_schema_violation(self):
        import json as _json

        source = self._bind()
        # Valid JSON, but entry is missing required dataPath.
        source.s3_reader.read.return_value = _json.dumps({"entries": [{"structureFormat": "parquet"}]}).encode()

        result = source._load_metadata_file(bucket_name="bucket-bad-schema")

        assert result is None
        assert source.status.warning.called
        call_args = source.status.warning.call_args[0]
        assert call_args[0] == "bucket-bad-schema"
        assert "schema" in call_args[1].lower()
        # Pydantic field paths surface in the message.
        assert "dataPath" in call_args[1]
        assert source._listing_incomplete is True

    def test_returns_parsed_config_on_happy_path(self):
        import json as _json

        source = self._bind()
        source.s3_reader.read.return_value = _json.dumps(
            {"entries": [{"dataPath": "data/events", "structureFormat": "parquet"}]}
        ).encode()

        result = source._load_metadata_file(bucket_name="bucket-ok")

        assert result is not None
        assert len(result.entries) == 1
        assert result.entries[0].dataPath == "data/events"
        # Happy path — no warnings.
        source.status.warning.assert_not_called()


class TestFetchS3Tags:
    """S3Source._fetch_s3_tags — object tags for leaf files, bucket tags for the bucket."""

    def _bind(self, object_tags=None, bucket_tags=None):
        source = _make_s3_source()
        source.s3_client = Mock()
        source.s3_client.get_object_tagging.return_value = {"TagSet": object_tags or []}
        source.s3_client.get_bucket_tagging.return_value = {"TagSet": bucket_tags or []}
        source._get_bucket_name_and_key = S3Source._get_bucket_name_and_key.__get__(source)
        source._get_root_bucket_name = S3Source._get_root_bucket_name.__get__(source)
        source._fetch_s3_tags = S3Source._fetch_s3_tags.__get__(source)
        return source

    @staticmethod
    def _cd(full_path, leaf):
        return S3ContainerDetails(name="x", prefix="/", container_fqn="svc.x", fullPath=full_path, leaf_container=leaf)

    def test_bucket_container_fetches_bucket_tags(self):
        source = self._bind(bucket_tags=[{"Key": "team", "Value": "data-eng"}])

        tags = source._fetch_s3_tags(self._cd("s3://my-bucket", leaf=False))

        assert [(t.Key, t.Value) for t in tags] == [("team", "data-eng")]
        source.s3_client.get_bucket_tagging.assert_called_once_with(Bucket="my-bucket")
        source.s3_client.get_object_tagging.assert_not_called()

    def test_root_level_leaf_fetches_object_tags(self):
        source = self._bind(object_tags=[{"Key": "pii", "Value": "true"}])

        tags = source._fetch_s3_tags(self._cd("s3://my-bucket/file.csv", leaf=True))

        assert [(t.Key, t.Value) for t in tags] == [("pii", "true")]
        source.s3_client.get_object_tagging.assert_called_once_with(Bucket="my-bucket", Key="file.csv")
        source.s3_client.get_bucket_tagging.assert_not_called()

    def test_nested_leaf_fetches_object_tags(self):
        source = self._bind(object_tags=[{"Key": "tier", "Value": "gold"}])

        tags = source._fetch_s3_tags(self._cd("s3://my-bucket/a/b/file.csv", leaf=True))

        assert [(t.Key, t.Value) for t in tags] == [("tier", "gold")]
        source.s3_client.get_object_tagging.assert_called_once_with(Bucket="my-bucket", Key="a/b/file.csv")

    def test_folder_container_yields_no_tags(self):
        source = self._bind(bucket_tags=[{"Key": "team", "Value": "data-eng"}])

        tags = source._fetch_s3_tags(self._cd("s3://my-bucket/folder", leaf=False))

        assert tags == []
        source.s3_client.get_bucket_tagging.assert_not_called()
        source.s3_client.get_object_tagging.assert_not_called()

    def test_deep_folder_container_yields_no_tags(self):
        source = self._bind(bucket_tags=[{"Key": "team", "Value": "data-eng"}])

        tags = source._fetch_s3_tags(self._cd("s3://my-bucket/a/b/c", leaf=False))

        assert tags == []
        source.s3_client.get_bucket_tagging.assert_not_called()

    def test_bucket_with_no_tags_returns_empty(self):
        source = self._bind(bucket_tags=[])

        tags = source._fetch_s3_tags(self._cd("s3://my-bucket", leaf=False))

        assert tags == []
        source.s3_client.get_bucket_tagging.assert_called_once_with(Bucket="my-bucket")

    def test_leaf_at_bucket_root_falls_back_to_bucket_tags(self):
        source = self._bind(bucket_tags=[{"Key": "team", "Value": "data-eng"}])

        tags = source._fetch_s3_tags(self._cd("s3://my-bucket", leaf=True))

        assert [(t.Key, t.Value) for t in tags] == [("team", "data-eng")]
        source.s3_client.get_object_tagging.assert_not_called()
        source.s3_client.get_bucket_tagging.assert_called_once_with(Bucket="my-bucket")

    def test_none_path_yields_no_tags(self):
        source = self._bind(bucket_tags=[{"Key": "team", "Value": "data-eng"}])

        tags = source._fetch_s3_tags(self._cd(None, leaf=False))

        assert tags == []
        source.s3_client.get_bucket_tagging.assert_not_called()
        source.s3_client.get_object_tagging.assert_not_called()

    def test_multiple_bucket_tags_all_returned(self):
        source = self._bind(bucket_tags=[{"Key": "team", "Value": "eng"}, {"Key": "env", "Value": "prod"}])

        tags = source._fetch_s3_tags(self._cd("s3://my-bucket", leaf=False))

        assert [(t.Key, t.Value) for t in tags] == [("team", "eng"), ("env", "prod")]


class TestYieldContainerTags:
    """S3Source.yield_container_tags — end-to-end guard + exception behavior."""

    def _bind(self):
        source = _make_s3_source()
        source.s3_client = Mock()
        source._get_bucket_name_and_key = S3Source._get_bucket_name_and_key.__get__(source)
        source._get_root_bucket_name = S3Source._get_root_bucket_name.__get__(source)
        source._fetch_s3_tags = S3Source._fetch_s3_tags.__get__(source)
        source.yield_container_tags = S3Source.yield_container_tags.__get__(source)
        return source

    def test_container_without_fqn_yields_nothing(self):
        source = self._bind()
        cd = S3ContainerDetails(name="x", prefix="/", container_fqn=None, fullPath="s3://b/f.csv", leaf_container=True)

        result = list(source.yield_container_tags(cd))

        assert result == []
        source.s3_client.get_object_tagging.assert_not_called()

    def test_s3_exception_is_swallowed(self):
        source = self._bind()
        source.s3_client.get_bucket_tagging.side_effect = Exception("AccessDenied")
        cd = S3ContainerDetails(name="x", prefix="/", container_fqn="svc.b", fullPath="s3://b", leaf_container=False)

        result = list(source.yield_container_tags(cd))

        assert result == []
