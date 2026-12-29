#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Verify GCS schema sampling with the real paginated client and JSON reader."""

import gzip
from io import BytesIO
from types import SimpleNamespace
from unittest.mock import Mock
from uuid import UUID

import pytest
from google.auth.credentials import AnonymousCredentials
from google.cloud.storage import Client

from metadata.generated.schema.entity.data.table import DataType
from metadata.generated.schema.metadataIngestion.storage.containerMetadataConfig import (
    MetadataEntry,
    PartitionColumn,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.api.status import Status
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.storage.gcs.metadata import GCSBucketResponse, GcsSource
from metadata.utils.schema_inference import NO_LIMITS

PROJECT = "synthetic-project"
BUCKET = "synthetic-bucket"
EMPTY_EXPORT = gzip.compress(b"", mtime=0)
POPULATED_EXPORT = gzip.compress(b'{"order_id": 42, "amount": 12.50}\n', mtime=0)
POPULATED_KEY = "orders/year=2026/part.json.gz"
EXPECTED_COLUMNS = ["year", "order_id", "amount"]


@pytest.fixture
def opened_keys():
    return []


@pytest.fixture
def gcs_listing(monkeypatch, opened_keys):
    client = Client(project=PROJECT, credentials=AnonymousCredentials())
    source = GcsSource.__new__(GcsSource)
    source.gcs_clients = SimpleNamespace(storage_client=SimpleNamespace(clients={PROJECT: client}))
    source.service_connection = SimpleNamespace(credentials=None)
    source.inference_limits = NO_LIMITS
    source.status = Status()
    source._listing_incomplete = False
    source.context.get().objectstore_service = "synthetic"
    source.source_config = SimpleNamespace(markDeletedContainers=True)
    source.metadata = Mock()
    source.metadata.es_search_from_fqn.return_value = []
    source.metadata.get_by_id.return_value = SimpleNamespace(
        fullyQualifiedName=SimpleNamespace(root=f"synthetic.{BUCKET}")
    )
    source.container_source_state.update({f"synthetic.{BUCKET}", "synthetic.other"})

    def configure(objects: dict[str, bytes], page_size: int):
        request_offsets = []

        def list_objects(*, method, path, query_params, **_):
            assert method == "GET"
            assert path == f"/b/{BUCKET}/o"
            prefix = query_params["prefix"]
            keys = sorted(key for key in objects if key.startswith(prefix))
            start = int(query_params.get("pageToken", 0))
            request_offsets.append(start)
            count = min(page_size, int(query_params.get("maxResults", page_size)))
            page = {
                "items": [
                    {"bucket": BUCKET, "name": key, "size": str(len(objects[key]))}
                    for key in keys[start : start + count]
                ]
            }
            if start + count < len(keys):
                page["nextPageToken"] = str(start + count)
            return page

        def open_object(path, mode):
            assert mode == "rb"
            assert path.startswith(f"gs://{BUCKET}/")
            key = path.removeprefix(f"gs://{BUCKET}/")
            opened_keys.append(key)
            return BytesIO(objects[key])

        monkeypatch.setattr(client._connection, "api_request", list_objects)
        monkeypatch.setattr("gcsfs.GCSFileSystem", lambda **_: SimpleNamespace(open=open_object))
        return source, request_offsets

    return configure


@pytest.fixture
def sample_schema(gcs_listing):
    def run(objects: dict[str, bytes], page_size: int, *, depth=0):
        source, request_offsets = gcs_listing(objects, page_size)
        entry = MetadataEntry(
            dataPath="orders",
            structureFormat="json",
            isPartitioned=True,
            partitionColumns=[PartitionColumn(name="year", dataType=DataType.INT)],
            depth=depth,
        )
        (details,) = source._generate_structured_containers(
            GCSBucketResponse(name=BUCKET, project_id=PROJECT),
            [entry],
            parent=EntityReference(id=UUID(int=1), type="container"),
        )
        list(source.yield_create_container_requests(details))
        columns = [model_str(column.name) for column in details.data_model.columns]
        return columns, request_offsets, source

    return run


def empty_exports_and_markers(partitions: int) -> dict[str, bytes]:
    return {
        f"orders/year=2021/partition={index:04d}/{filename}": data
        for index in range(partitions)
        for filename, data in (("part.json.gz", EMPTY_EXPORT), ("_SUCCESS", b""))
    }


def success_markers(partitions: int) -> dict[str, bytes]:
    return {f"orders/year=2021/partition={index:04d}/_SUCCESS": b"" for index in range(partitions)}


@pytest.mark.parametrize("page_size, expected_offsets", [(1000, [0, 1000]), (500, [0, 500, 1000])])
def test_gcs_sampling_recovers_columns_after_initial_window(sample_schema, page_size, expected_offsets):
    objects = {**empty_exports_and_markers(500), POPULATED_KEY: POPULATED_EXPORT}

    columns, offsets, source = sample_schema(objects, page_size)

    assert columns == EXPECTED_COLUMNS
    assert offsets == expected_offsets
    assert not source.status.warnings
    assert not source._listing_incomplete


def test_gcs_sampling_recovers_when_initial_window_has_no_candidates(sample_schema):
    objects = {**success_markers(1000), POPULATED_KEY: POPULATED_EXPORT}

    columns, offsets, source = sample_schema(objects, 1000)

    assert columns == EXPECTED_COLUMNS
    assert offsets == [0, 1000]
    assert not source.status.warnings


@pytest.mark.parametrize("filename", ["debug.log", "debug.LOG.1.gz"])
def test_gcs_sampling_ignores_json_log_after_empty_matching_exports(sample_schema, opened_keys, filename):
    log_key = f"orders/year=2026/{filename}"
    log = b'{"log_only": true}\n'
    objects = {**empty_exports_and_markers(500), log_key: gzip.compress(log) if filename.endswith(".gz") else log}

    columns, offsets, source = sample_schema(objects, 1000)

    assert columns == ["year"]
    assert offsets == [0, 1000]
    assert opened_keys and log_key not in opened_keys
    assert not source._listing_incomplete
    assert any(
        "No columns could be inferred" in warning.get(f"{BUCKET}/orders", "") for warning in source.status.warnings
    )


@pytest.mark.parametrize("markers, expected_offsets", [(0, [0]), (999, [0, 1000])])
@pytest.mark.parametrize("filename", ["part-00000", "export.data", "export.custom"])
def test_gcs_sampling_reads_fallback_after_zero_byte_match(
    sample_schema, opened_keys, markers, expected_offsets, filename
):
    key = f"orders/year=2026.01/{filename}"
    objects = {
        **success_markers(markers),
        "orders/year=2022/empty.json": b"",
        "orders/year=2023/debug.log": b'{"log_only": true}\n',
        key: gzip.decompress(POPULATED_EXPORT),
    }

    columns, offsets, source = sample_schema(objects, 1000)

    assert columns == EXPECTED_COLUMNS
    # The JSON reader opens the same object for format detection and parsing.
    assert opened_keys == [key, key]
    assert offsets == expected_offsets
    list(source.mark_containers_as_deleted())
    source.metadata.delete_stale_entities.assert_called_once()
    live = source.metadata.delete_stale_entities.call_args.kwargs["live_fqns"]
    assert live == {f"synthetic.{BUCKET}", f"synthetic.{BUCKET}.orders", "synthetic.other"}


@pytest.mark.parametrize(
    "empty_key, empty_data, full_key, full_data",
    [
        ("empty.json.gz", EMPTY_EXPORT, "part-00000", gzip.decompress(POPULATED_EXPORT)),
        ("empty.json", b"[]", "part.json.gz", POPULATED_EXPORT),
        ("empty.json", b"", "part-00000.gz", POPULATED_EXPORT),
        ("empty.json", b"", "part-00000.ndjson", gzip.decompress(POPULATED_EXPORT)),
        ("empty.json", b"", "export", gzip.decompress(POPULATED_EXPORT)),
        ("empty.json.gz", EMPTY_EXPORT, "export.data.gz", POPULATED_EXPORT),
    ],
    ids=[
        "empty-gzip",
        "empty-array",
        "gzip-without-inner-suffix",
        "newline-delimited-json",
        "unnamed-format",
        "custom-gzip",
    ],
)
def test_gcs_sampling_uses_remaining_slots_after_empty_match(
    sample_schema, opened_keys, empty_key, empty_data, full_key, full_data
):
    objects = {
        f"orders/{empty_key}": empty_data,
        "orders/debug.log.gz": gzip.compress(b'{"log_only": true}\n'),
        f"orders/{full_key}": full_data,
    }

    columns, offsets, source = sample_schema(objects, 1000)

    assert columns == EXPECTED_COLUMNS
    assert offsets == [0]
    assert "orders/debug.log.gz" not in opened_keys
    assert not source.status.warnings


@pytest.mark.parametrize("sidecar", ["metadata", "metadata.custom"])
def test_gcs_sampling_prefers_later_export_to_ambiguous_sidecar(sample_schema, opened_keys, sidecar):
    objects = {
        **success_markers(998),
        "orders/year=2022/empty.json": b"",
        f"orders/year=2022/{sidecar}": b'{"meta": true}\n',
        POPULATED_KEY: POPULATED_EXPORT,
    }

    columns, offsets, _ = sample_schema(objects, 1000)

    assert columns == EXPECTED_COLUMNS
    assert offsets == [0, 1000]
    assert set(opened_keys) == {POPULATED_KEY}


def test_gcs_sampling_keeps_fallback_when_no_export_matches(sample_schema):
    objects = {
        **success_markers(999),
        "orders/year=2022/empty.log.gz": EMPTY_EXPORT,
        "orders/year=2026/export.log": b'{"order_id": 42, "amount": 12.50}\n',
    }

    columns, offsets, source = sample_schema(objects, 1000)

    assert columns == EXPECTED_COLUMNS
    assert offsets == [0, 1000]
    assert not source.status.warnings


@pytest.mark.parametrize("filename", ["export.data", "part.json"])
@pytest.mark.parametrize("payload", [b"[]", b"invalid"], ids=["empty", "invalid"])
def test_gcs_complete_listing_protects_only_unresolved_child(gcs_listing, opened_keys, filename, payload):
    key = f"orders/v1.2/{filename}"
    source, offsets = gcs_listing({"orders/v1.2/empty.json": b"", key: payload}, 1000)
    entry = MetadataEntry(dataPath="orders/v1.2/", structureFormat="json")

    assert source._generate_container_details(GCSBucketResponse(name=BUCKET, project_id=PROJECT), entry) is None
    assert offsets == [0]
    assert opened_keys == [key, key]
    list(source.mark_containers_as_deleted())

    source.metadata.delete_stale_entities.assert_called_once()
    request = source.metadata.delete_stale_entities.call_args.kwargs
    assert request["live_fqns"] == {f"synthetic.{BUCKET}", f'synthetic.{BUCKET}."orders/v1.2"', "synthetic.other"}
    assert source.container_source_state == {f"synthetic.{BUCKET}", "synthetic.other"}


@pytest.mark.parametrize("include_export", [True, False], ids=["filtered", "markers-only"])
def test_gcs_cleanup_remembers_filtered_files_across_batches(gcs_listing, opened_keys, include_export):
    objects = {"orders/empty.json": b"", **success_markers(1000)}
    if include_export:
        objects["orders/export.csv"] = b'{"order_id": 42}\n'
    source, offsets = gcs_listing(objects, 1000)
    entry = MetadataEntry(dataPath="orders", structureFormat="json")

    assert source._generate_container_details(GCSBucketResponse(name=BUCKET, project_id=PROJECT), entry) is None
    assert offsets == [0, 1000]
    assert opened_keys == []
    list(source.mark_containers_as_deleted())

    source.metadata.delete_stale_entities.assert_called_once()
    expected = {f"synthetic.{BUCKET}", "synthetic.other"}
    if include_export:
        expected.add(f"synthetic.{BUCKET}.orders")
    assert source.metadata.delete_stale_entities.call_args.kwargs["live_fqns"] == expected


def test_gcs_unresolved_child_cannot_protect_an_unregistered_parent(gcs_listing):
    source, _ = gcs_listing({"orders/export.json": b"[]"}, 1000)
    entry = MetadataEntry(dataPath="orders", structureFormat="json")
    assert source._generate_container_details(GCSBucketResponse(name=BUCKET, project_id=PROJECT), entry) is None
    source.container_source_state.remove(f"synthetic.{BUCKET}")

    list(source.mark_containers_as_deleted())
    source.metadata.delete_stale_entities.assert_not_called()


@pytest.mark.parametrize("page_size, expected_offsets", [(1000, [0]), (500, [0, 500])])
def test_gcs_sampling_healthy_window_does_not_use_continuation(sample_schema, opened_keys, page_size, expected_offsets):
    objects = success_markers(998)
    objects["orders/year=2023/export.data"] = b'{"wrong": true}\n'
    objects["orders/year=2024/part.json.gz"] = POPULATED_EXPORT
    objects[POPULATED_KEY] = POPULATED_EXPORT

    columns, offsets, source = sample_schema(objects, page_size)

    assert columns == EXPECTED_COLUMNS
    assert offsets == expected_offsets
    assert opened_keys == ["orders/year=2024/part.json.gz"] * 2
    assert not source.status.warnings
    assert not source._listing_incomplete


def test_gcs_success_in_last_window_with_more_objects_allows_cleanup(sample_schema):
    objects = {**success_markers(1999), POPULATED_KEY: POPULATED_EXPORT, "orders/year=2027/_SUCCESS": b""}

    columns, offsets, source = sample_schema(objects, 1000)

    assert columns == EXPECTED_COLUMNS
    assert offsets == [0, 1000]
    assert not source.status.warnings
    list(source.mark_containers_as_deleted())
    source.metadata.delete_stale_entities.assert_called_once()


def test_gcs_sampling_exhaustion_stops_at_configured_budget(sample_schema):
    objects = {**empty_exports_and_markers(1000), POPULATED_KEY: POPULATED_EXPORT}

    columns, offsets, source = sample_schema(objects, 1000)

    assert columns == ["year"]
    assert offsets == [0, 1000]
    assert any("Stopped schema sampling" in warning.get(f"{BUCKET}/orders", "") for warning in source.status.warnings)
    assert any(
        "No columns could be inferred" in warning.get(f"{BUCKET}/orders", "") for warning in source.status.warnings
    )
    list(source.mark_containers_as_deleted())
    source.metadata.delete_stale_entities.assert_called_once()
    request = source.metadata.delete_stale_entities.call_args.kwargs
    assert request["scope_params"] == {"service": "synthetic"}
    assert request["live_fqns"] == {f"synthetic.{BUCKET}", f"synthetic.{BUCKET}.orders", "synthetic.other"}


@pytest.mark.parametrize("missing_fqn", [f"synthetic.{BUCKET}", f"synthetic.{BUCKET}.orders"])
def test_gcs_sampling_cap_protects_unregistered_bucket_or_container(sample_schema, missing_fqn):
    objects = {**empty_exports_and_markers(1000), POPULATED_KEY: POPULATED_EXPORT}

    columns, _, source = sample_schema(objects, 1000)
    source.container_source_state.remove(missing_fqn)

    assert columns == ["year"]
    assert list(source.mark_containers_as_deleted()) == []
    source.metadata.delete_stale_entities.assert_not_called()


@pytest.mark.parametrize("first_folder_size", [1000, 2001])
def test_gcs_depth_discovery_does_not_reconcile_unseen_siblings(sample_schema, first_folder_size):
    objects = {f"orders/a/{i:04d}.json.gz": EMPTY_EXPORT for i in range(first_folder_size)}
    if first_folder_size > 1000:
        objects["orders/b/part.json.gz"] = POPULATED_EXPORT

    columns, offsets, source = sample_schema(objects, 1000, depth=1)

    assert columns == ["year"]
    assert f"synthetic.{BUCKET}.orders/a" in source.container_source_state
    list(source.mark_containers_as_deleted())
    if first_folder_size == 1000:
        assert offsets == [0, 0]
        source.metadata.delete_stale_entities.assert_called_once()
    else:
        assert offsets == [0, 0, 1000]
        source.metadata.delete_stale_entities.assert_not_called()
        assert any("discovery" in warning.get(f"{BUCKET}/orders", "") for warning in source.status.warnings)


def test_gcs_truncated_unstructured_discovery_protects_unseen_files(gcs_listing):
    objects = {f"docs/a{i:04d}.txt": b"ignored" for i in range(1000)}
    objects["docs/b.pdf"] = b"outside the first window"
    source, offsets = gcs_listing(objects, 1000)
    entry = MetadataEntry(dataPath="docs/", unstructuredFormats=["pdf"])
    bucket = GCSBucketResponse(name=BUCKET, project_id=PROJECT)

    assert list(source._generate_unstructured_containers(bucket, [entry])) == []

    assert offsets == [0]
    assert list(source.mark_containers_as_deleted()) == []
    source.metadata.delete_stale_entities.assert_not_called()
