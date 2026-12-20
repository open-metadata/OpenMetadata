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
"""Offline Datalake S3 scoping and cleanup: the run and the teardown stay inside the owned prefix."""

import pytest

from ..datalake_s3 import source as source_module
from ..datalake_s3.baseline import build_files
from ..datalake_s3.connector import datalake_invocation
from ..datalake_s3.source import DatalakeBucket, DatalakeSource, fresh_datalake_source
from ..features.database.pipelines import MetadataPipeline
from ..server import ServerConfig

_SERVER = ServerConfig("http://127.0.0.1:1/api", "synthetic-token", "env")
_PREFIX = "cli-e2e-v2/" + "a" * 32 + "/"


class _S3:
    """An in-memory bucket; fails the put whose key ends with `fail_on`."""

    def __init__(self, keys=(), fail_on=None):
        self.objects, self.fail_on = dict.fromkeys(keys, b""), fail_on
        self.undeletable: set[str] = set()

    # Keyword arguments arrive with boto3's capitalised names.
    def put_object(self, **kwargs):
        if self.fail_on and kwargs["Key"].endswith(self.fail_on):
            raise RuntimeError("injected put failure")
        self.objects[kwargs["Key"]] = kwargs["Body"]

    def delete_object(self, **kwargs):
        self.objects.pop(kwargs["Key"], None)

    def get_paginator(self, _):
        objects = self.objects

        class _Paginator:
            def paginate(self, **kwargs):
                prefix = kwargs["Prefix"]
                yield {"Contents": [{"Key": key} for key in sorted(objects) if key.startswith(prefix)]}

        return _Paginator()

    def delete_objects(self, **kwargs):
        errors = []
        for item in kwargs["Delete"]["Objects"]:
            if item["Key"] in self.undeletable:
                errors.append({"Key": item["Key"], "Code": "AccessDenied"})
            else:
                self.objects.pop(item["Key"])
        return {"Errors": errors} if errors else {}


@pytest.fixture
def bucket_env(monkeypatch):
    monkeypatch.setenv("E2E_DATALAKE_S3_BUCKET", "e2e-bucket")
    monkeypatch.setenv("E2E_DATALAKE_S3_REGION", "us-east-2")
    monkeypatch.setenv("OM_SERVER_URL", "http://127.0.0.1:1/api")
    monkeypatch.setenv("OM_JWT_TOKEN", "synthetic-token")


def _source(s3=None, prefix=_PREFIX):
    return DatalakeSource(DatalakeBucket("e2e-bucket", "us-east-2", s3 or _S3()), prefix)


def test_invocation_reads_only_the_owned_prefix_of_the_named_bucket(bucket_env):
    invocation = datalake_invocation(
        service_name="e2e_service",
        source=_source(),
        options=MetadataPipeline(),
        filters={"tableFilterPattern": {"includes": [".*csv"]}},
        server=_SERVER,
    )
    source = invocation.config["source"]
    connection = source["serviceConnection"]["config"]
    assert connection["bucketName"] == "${E2E_DATALAKE_S3_BUCKET}"
    assert connection["prefix"] == _PREFIX
    assert source["sourceConfig"]["config"]["tableFilterPattern"] == {"includes": [".*csv"]}


@pytest.mark.parametrize(
    "filters", [{"schemaFilterPattern": {"includes": ["x"]}}, {"databaseFilterPattern": {"includes": ["x"]}}]
)
def test_invocation_refuses_filters_that_would_not_scope_the_run(bucket_env, filters):
    with pytest.raises(ValueError, match="Unsupported filter"):
        datalake_invocation(
            service_name="e2e_service", source=_source(), options=MetadataPipeline(), filters=filters, server=_SERVER
        )


def test_invocation_refuses_a_source_of_another_bucket(bucket_env, monkeypatch):
    monkeypatch.setenv("E2E_DATALAKE_S3_BUCKET", "someone-elses-bucket")
    with pytest.raises(ValueError, match="does not identify"):
        datalake_invocation(
            service_name="e2e_service", source=_source(), options=MetadataPipeline(), filters={}, server=_SERVER
        )


def test_cleanup_fails_when_s3_keeps_an_object():
    prefix = "cli-e2e-v2/" + "a" * 32 + "/"
    s3 = _S3(keys=[prefix + "kept.csv", prefix + "gone.csv"])
    s3.undeletable = {prefix + "kept.csv"}
    with pytest.raises(RuntimeError, match=r"kept\.csv"):
        source_module._delete_prefix(DatalakeBucket("e2e-bucket", "us-east-2", s3), prefix)
    assert set(s3.objects) == {prefix + "kept.csv"}


@pytest.mark.parametrize("prefix", ["", "cli-e2e-v2/", "other/" + "a" * 32 + "/", "cli-e2e-v2/" + "a" * 32])
def test_cleanup_and_writes_refuse_a_prefix_the_suite_does_not_own(prefix):
    s3 = _S3(keys=["other/file.csv"])
    with pytest.raises(ValueError, match="suite-owned"):
        source_module._delete_prefix(DatalakeBucket("e2e-bucket", "us-east-2", s3), prefix)
    with pytest.raises(ValueError, match="suite-owned"):
        _source(s3, prefix).put("x.csv", b"")
    assert set(s3.objects) == {"other/file.csv"}


def test_failed_upload_deletes_only_the_owned_prefix():
    neighbour = "cli-e2e-v2/" + "b" * 32 + "/sales/sales.csv"
    s3 = _S3(keys=[neighbour, "unrelated/data.csv"], fail_on="orders.parquet")
    with pytest.raises(RuntimeError, match="injected"), fresh_datalake_source(DatalakeBucket("e2e-bucket", "r", s3)):
        pytest.fail("setup should not yield")
    assert set(s3.objects) == {neighbour, "unrelated/data.csv"}


def test_source_uploads_every_baseline_file_and_removes_them_afterwards():
    s3 = _S3(keys=["unrelated/data.csv"])
    with fresh_datalake_source(DatalakeBucket("e2e-bucket", "r", s3)) as source:
        assert {key.removeprefix(source.prefix) for key in s3.objects if key.startswith(source.prefix)} == set(
            build_files()
        )
    assert set(s3.objects) == {"unrelated/data.csv"}
    with pytest.raises(ValueError, match="closed"):
        source.put("late.csv", b"")
