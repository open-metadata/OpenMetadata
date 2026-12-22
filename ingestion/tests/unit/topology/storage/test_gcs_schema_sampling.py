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

import pytest
from google.auth.credentials import AnonymousCredentials
from google.cloud.storage import Client

from metadata.generated.schema.entity.data.table import DataType
from metadata.generated.schema.metadataIngestion.storage.containerMetadataConfig import (
    MetadataEntry,
    PartitionColumn,
)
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
def sample_schema(monkeypatch, opened_keys):
    client = Client(project=PROJECT, credentials=AnonymousCredentials())
    source = GcsSource.__new__(GcsSource)
    source.gcs_clients = SimpleNamespace(storage_client=SimpleNamespace(clients={PROJECT: client}))
    source.service_connection = SimpleNamespace(credentials=None)
    source.inference_limits = NO_LIMITS
    source.status = Status()
    source._listing_incomplete = False
    entry = MetadataEntry(
        dataPath="orders",
        structureFormat="json",
        isPartitioned=True,
        partitionColumns=[PartitionColumn(name="year", dataType=DataType.INT)],
    )

    def run(objects: dict[str, bytes], page_size: int):
        keys = sorted(objects)
        request_offsets = []

        def list_objects(*, method, path, query_params, **_):
            assert method == "GET"
            assert path == f"/b/{BUCKET}/o"
            assert query_params["prefix"] == "orders/"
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
        (details,) = source._generate_structured_containers(
            GCSBucketResponse(name=BUCKET, project_id=PROJECT),
            [entry],
        )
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


def test_gcs_sampling_ignores_json_log_after_empty_matching_exports(sample_schema, opened_keys):
    log_key = "orders/year=2026/debug.log"
    objects = {**empty_exports_and_markers(500), log_key: b'{"log_only": true}\n'}

    columns, offsets, source = sample_schema(objects, 1000)

    assert columns == ["year"]
    assert offsets == [0, 1000]
    assert opened_keys and log_key not in opened_keys
    assert not source._listing_incomplete
    assert any(
        "No columns could be inferred" in warning.get(f"{BUCKET}/orders", "") for warning in source.status.warnings
    )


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


@pytest.mark.parametrize("page_size, expected_offsets", [(1000, [0]), (500, [0, 500])])
def test_gcs_sampling_healthy_window_does_not_use_continuation(sample_schema, page_size, expected_offsets):
    objects = success_markers(999)
    objects["orders/year=2024/part.json.gz"] = POPULATED_EXPORT
    objects[POPULATED_KEY] = POPULATED_EXPORT

    columns, offsets, source = sample_schema(objects, page_size)

    assert columns == EXPECTED_COLUMNS
    assert offsets == expected_offsets
    assert not source.status.warnings
    assert not source._listing_incomplete


def test_gcs_sampling_exhaustion_stops_at_configured_budget(sample_schema):
    objects = {**empty_exports_and_markers(1000), POPULATED_KEY: POPULATED_EXPORT}

    columns, offsets, source = sample_schema(objects, 1000)

    assert columns == ["year"]
    assert offsets == [0, 1000]
    assert source._listing_incomplete
    assert any(
        "No columns could be inferred" in warning.get(f"{BUCKET}/orders", "") for warning in source.status.warnings
    )
