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
Test the Pinecone source, client and profiler adaptor, with Pinecone faked at the
HTTP boundary. The fake answers in the shapes the 2025-10 API returned for a real
project.
"""

import json
import re
from collections.abc import Callable
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import MagicMock, patch
from urllib.parse import parse_qs, unquote, urlparse, urlsplit
from uuid import uuid4

import pytest
import requests
from requests.adapters import BaseAdapter

from metadata.core.connections.lifetime import Borrowed
from metadata.core.connections.test_connection import Evidence
from metadata.core.connections.test_connection.check import collect_checks
from metadata.data_quality.builders.validator_builder import ValidatorBuilder
from metadata.data_quality.interface.pandas.pinecone.test_suite_interface import (
    NAMESPACE_COUNT_SCOPE,
    VECTOR_NOT_READ,
    PineconeTestSuiteInterface,
)
from metadata.data_quality.validations.runtime_param_setter.evaluation_scope_params_setter import (
    EvaluationScopeParamsSetter,
)
from metadata.generated.schema.api.data.createTable import CreateTableRequest
from metadata.generated.schema.entity.data.table import (
    Column,
    ConstraintType,
    DataType,
    PartitionIntervalTypes,
    PartitionProfilerConfig,
    Table,
)
from metadata.generated.schema.entity.services.connections.database.pineconeConnection import (
    PineconeConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.tests.basic import TestCaseResult, TestCaseStatus
from metadata.generated.schema.tests.testCase import TestCase, TestCaseParameterValue
from metadata.generated.schema.type.basic import ProfileSampleType, Uuid
from metadata.generated.schema.type.dynamicSamplingConfig import DynamicSamplingConfig, Threshold
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.samplingConfig import ProfileSampleConfig, SampleConfigType
from metadata.generated.schema.type.staticSamplingConfig import StaticSamplingConfig
from metadata.ingestion.api.step import WorkflowFatalError
from metadata.ingestion.ometa.client import APIError
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.common_nosql_source import CommonNoSQLSource
from metadata.ingestion.source.database.pinecone import lineage as pinecone_lineage
from metadata.ingestion.source.database.pinecone.client import (
    API_VERSION,
    DEFAULT_TIMEOUT_SECONDS,
    FETCH_BATCH_SIZE,
    LIST_PAGE_LIMIT,
    NAMESPACE_PAGE_LIMIT,
    QUERY_TOP_K_LIMIT,
    NoPrivateEndpointError,
    PineconeClient,
)
from metadata.ingestion.source.database.pinecone.connection import (
    PINECONE_ERRORS,
    PineconeChecks,
    api_host_and_port,
)
from metadata.ingestion.source.database.pinecone.connection import (
    PineconeConnection as PineconeServiceConnection,
)
from metadata.ingestion.source.database.pinecone.lineage import (
    EDGE_MARKER,
    ContainerResolver,
    NamespaceSources,
    SourceContainer,
    ancestor_paths,
    is_stale,
    source_uris,
)
from metadata.ingestion.source.database.pinecone.metadata import PineconeSource
from metadata.ingestion.source.database.pinecone.models import IndexDescription, PineconeRecord
from metadata.ingestion.source.database.pinecone.service_spec import ServiceSpec
from metadata.profiler.api.models import ThreadPoolMetrics
from metadata.profiler.interface.pandas.pinecone.profiler_interface import (
    PineconeProfilerInterface,
)
from metadata.profiler.metrics.core import MetricTypes, StaticMetric
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.processor.default import get_default_metrics
from metadata.sampler.models import SampleConfig
from metadata.sampler.pandas.pinecone.sampler import (
    DEFAULT_PROFILE_RECORDS,
    MAX_PROFILE_RECORDS,
    PineconeSampler,
)
from metadata.utils import fqn

API_HOST = "api.pinecone.io"
DENSE_HOST = "om-test-dense-abc123.svc.aped-4627-b74a.pinecone.io"
POD_HOST = "legacy-pods-def456.svc.us-west1-gcp.pinecone.io"
PRIVATE_HOST = "om-test-dense-abc123.svc.private.aped-4627-b74a.pinecone.io"
SPARSE_HOST = "om-test-sparse-ghi789.svc.aped-4627-b74a.pinecone.io"

DENSE_INDEX = {
    "name": "om-test-dense",
    "vector_type": "dense",
    "metric": "cosine",
    "dimension": 8,
    "status": {"ready": True, "state": "Ready"},
    "host": DENSE_HOST,
    "spec": {"serverless": {"region": "us-east-1", "cloud": "aws", "read_capacity": {"mode": "OnDemand"}}},
    "deletion_protection": "disabled",
    "tags": {"purpose": "openmetadata-connector-test"},
}

SPARSE_INDEX = {
    "name": "om-test-sparse",
    "vector_type": "sparse",
    "metric": "dotproduct",
    "status": {"ready": True, "state": "Ready"},
    "host": SPARSE_HOST,
    "spec": {"serverless": {"region": "us-east-1", "cloud": "aws"}},
    "embed": {"model": "pinecone-sparse-english-v0", "field_map": {"text": "chunk_text"}},
}

POD_INDEX = {
    "name": "legacy-pods",
    "vector_type": "dense",
    "metric": "dotproduct",
    "dimension": 4,
    "status": {"ready": True, "state": "Ready"},
    "host": POD_HOST,
    "spec": {"pod": {"environment": "us-west1-gcp", "pod_type": "p1.x1", "pods": 1, "replicas": 1, "shards": 1}},
    "deletion_protection": "disabled",
}


def chunk(doc_id: str, index: int, uri: str, text: str, namespace: str) -> tuple[str, dict]:
    return f"{doc_id}#{index}", {
        "chunk_index": index,
        "doc_id": doc_id,
        "ingested_at": "2026-12-01T09:00:00Z",
        "source_uri": uri,
        "tags": ["rag", namespace],
        "text": text,
    }


def seeded_records() -> dict[str, dict[str, dict[str, dict]]]:
    """Records per index host and namespace, keyed by record ID."""
    leave = "s3://acme-rag-raw/hr/policies/leave-policy.pdf"
    expenses = "s3://acme-rag-raw/hr/policies/expenses.docx"
    sop = "s3://acme-rag-raw/clinical/sop-017.pdf"
    return {
        DENSE_HOST: {
            "hr-policies": dict(
                [
                    chunk("expenses", 0, expenses, "Submit receipts within 30 days of travel.", "hr-policies"),
                    chunk(
                        "expenses", 1, expenses, "Card queries go to John Smith, john.smith@example.com.", "hr-policies"
                    ),
                    chunk("leave-policy", 0, leave, "Employees accrue 25 days of leave per year.", "hr-policies"),
                    chunk("leave-policy", 1, leave, "Contact jane.doe@example.com for approvals.", "hr-policies"),
                    chunk("leave-policy", 2, leave, "Unused leave carries over until 31 March.", "hr-policies"),
                ]
            ),
            "clinical-sops": dict(
                [
                    chunk("sop-017", 0, sop, "Adverse events must be reported within 24 hours.", "clinical-sops"),
                    chunk("sop-017", 1, sop, "Subject SUBJ-00412 was withdrawn from cohort B.", "clinical-sops"),
                    chunk("sop-017", 2, sop, "Sample storage temperature is -80 C.", "clinical-sops"),
                ]
            ),
            "__default__": dict([chunk("readme", 0, "s3://acme-rag-raw/readme.txt", "General notes.", "default")]),
        },
        POD_HOST: {"legacy": dict([chunk("old", 0, "s3://legacy/old.pdf", "Legacy text.", "legacy")])},
    }


class FakePinecone(BaseAdapter):
    """Serves the Pinecone control and data plane endpoints the connector calls."""

    def __init__(self) -> None:
        super().__init__()
        self.indexes = [DENSE_INDEX, POD_INDEX]
        self.records = seeded_records()
        # Pinecone has been seen reporting 0 bytes for namespaces that hold records.
        self.bytes_per_record = 300
        self.failures: dict[tuple[str, str], int] = {}
        self.calls: list[tuple[str, str, dict, dict | None]] = []
        self.headers: list[dict] = []
        # What requests was told to verify the server's certificate against, per call.
        self.verified: list = []
        self.timeouts: list = []

    def session(self) -> requests.Session:
        session = requests.Session()
        session.mount("https://", self)
        return session

    def calls_to(self, method: str, path: str) -> list[tuple[str, str, dict, dict | None]]:
        return [call for call in self.calls if call[0] == method and call[1] == path]

    @staticmethod
    def parse_query(query: str) -> dict[str, list[str]]:
        """Pinecone decodes percent escapes but reads "+" as a plus sign, unlike form decoding."""
        parsed: dict[str, list[str]] = {}
        for pair in filter(None, query.split("&")):
            key, _, value = pair.partition("=")
            parsed.setdefault(unquote(key), []).append(unquote(value))
        return parsed

    def send(self, request, **kwargs) -> requests.Response:
        url = urlparse(request.url)
        query = self.parse_query(url.query)
        body = json.loads(request.body) if request.body else None
        self.calls.append((request.method, url.path, query, body))
        self.headers.append(dict(request.headers))
        self.verified.append(kwargs.get("verify"))
        self.timeouts.append(kwargs.get("timeout"))
        failure = self.failures.get((request.method, url.path))
        if failure:
            return self._response(request, failure, {"error": {"code": failure}})
        if url.path.startswith("/namespaces/"):
            return self._describe_namespace(request, url.netloc, unquote(url.path.removeprefix("/namespaces/")))
        return self._response(request, 200, self._answer(request.method, url.netloc, url.path, query, body))

    def _describe_namespace(self, request, host: str, name: str) -> requests.Response:
        records = self.records[host].get(name)
        if records is None:
            return self._response(request, 404, {"code": 5, "message": f"No namespace: '{name}' found"})
        return self._response(
            request,
            200,
            {"name": name, "record_count": str(len(records)), "size_bytes": str(self.bytes_per_record * len(records))},
        )

    def _answer(self, method: str, host: str, path: str, query: dict, body: dict | None) -> dict:
        if host == API_HOST and path == "/indexes":
            return {"indexes": self.indexes}
        if host == API_HOST and path.startswith("/indexes/"):
            return next(index for index in self.indexes if index["name"] == path.rsplit("/", 1)[-1])
        namespaces = self.records[host]
        if path == "/describe_index_stats":
            return {"namespaces": {name: {"vectorCount": len(records)} for name, records in namespaces.items()}}
        if path == "/namespaces":
            names = list(namespaces)
            start = int(query.get("paginationToken", ["0"])[0])
            end = start + int(query["limit"][0])
            page = {
                "namespaces": [
                    {
                        "name": name,
                        "record_count": str(len(namespaces[name])),
                        "size_bytes": str(self.bytes_per_record * len(namespaces[name])),
                    }
                    for name in names[start:end]
                ],
                "total_count": len(names),
            }
            if end < len(names):
                page["pagination"] = {"next": str(end)}
            return page
        if path == "/vectors/list":
            ids = sorted(namespaces.get(query["namespace"][0], {}))
            start = int(query.get("paginationToken", ["0"])[0])
            end = start + int(query["limit"][0])
            page = {"vectors": [{"id": record_id} for record_id in ids[start:end]]}
            if end < len(ids):
                page["pagination"] = {"next": str(end)}
            return page
        if path == "/vectors/fetch":
            records = namespaces.get(query["namespace"][0], {})
            return {
                "vectors": {
                    record_id: {"id": record_id, "values": [0.1, 0.2], "metadata": records[record_id]}
                    for record_id in query["ids"]
                    if record_id in records
                }
            }
        if path == "/query":
            records = namespaces.get(body["namespace"], {})
            matches = sorted(records.items())[: body["topK"]]
            return {"matches": [{"id": record_id, "score": 0.5, "metadata": meta} for record_id, meta in matches]}
        raise AssertionError(f"Unexpected call: {method} {host}{path}")

    @staticmethod
    def _response(request, status: int, payload: dict) -> requests.Response:
        response = requests.Response()
        response.status_code = status
        response._content = json.dumps(payload).encode()  # pylint: disable=protected-access
        response.headers["Content-Type"] = "application/json"
        response.url = request.url
        response.request = request
        return response

    def close(self) -> None:
        pass


@pytest.fixture(autouse=True)
def no_search_server(monkeypatch):
    """The base source looks each table up in the search index while listing them; answer that it is
    not there, so no test waits on a server."""
    monkeypatch.setattr(OpenMetadata, "es_search_from_fqn", lambda *_, **__: None)


@pytest.fixture
def pinecone() -> FakePinecone:
    return FakePinecone()


@pytest.fixture
def client(pinecone: FakePinecone) -> PineconeClient:
    return PineconeClient(api_key="pcsk_test", api_url="https://api.pinecone.io", session=pinecone.session())


def workflow_config(**connection) -> dict:
    return {
        "source": {
            "type": "pinecone",
            "serviceName": "local_pinecone",
            "serviceConnection": {"config": {"type": "Pinecone", "apiKey": "pcsk_test", **connection}},
            "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
        },
        "sink": {"type": "metadata-rest", "config": {}},
        "workflowConfig": {
            "openMetadataServerConfig": {
                "hostPort": "http://localhost:8585/api",
                "authProvider": "openmetadata",
                "securityConfig": {"jwtToken": "pinecone"},
            }
        },
    }


def build_source(client: PineconeClient, **connection) -> PineconeSource:
    config = workflow_config(**connection)
    server = OpenMetadataWorkflowConfig.model_validate(config).workflowConfig.openMetadataServerConfig
    with (
        patch.object(PineconeSource, "test_connection"),
        patch(
            "metadata.ingestion.source.database.pinecone.connection.PineconeConnection._get_client",
            return_value=client,
        ),
    ):
        source = PineconeSource.create(config["source"], OpenMetadata(server))
    (database,) = source.get_database_names()
    source.context.get().upsert("database_service", "local_pinecone")
    source.context.get().upsert("database", database)
    return source


def tables_in(source: PineconeSource, schema_name: str) -> dict[str, CreateTableRequest]:
    source.get_schema_name_list()
    source.context.get().upsert("database_schema", schema_name)
    requests_by_name = {}
    for table_name_and_type in source.get_tables_name_and_type() or []:
        (either,) = list(source.yield_table(table_name_and_type))
        assert either.right is not None, either.left
        requests_by_name[either.right.name.root] = either.right
    return requests_by_name


def columns_of(request: CreateTableRequest) -> dict[str, Column]:
    return {column.name.root: column for column in request.columns}


def namespace_table(namespace: str, index: str = "om-test-dense") -> Table:
    return Table(
        id=uuid4(),
        name=namespace,
        fullyQualifiedName=fqn._build("local_pinecone", "default", index, namespace),
        columns=[Column(name="id", dataType=DataType.STRING)],
    )


def run(check: Callable[[], Evidence | None]) -> Evidence:
    evidence = check()
    assert evidence is not None
    return evidence


class TestClient:
    def test_every_call_times_out_and_throttled_reads_are_retried(self, client, pinecone):
        client.list_indexes()
        client.list_namespaces(client.describe_index("om-test-dense"))
        assert set(pinecone.timeouts) == {DEFAULT_TIMEOUT_SECONDS}
        own_session = PineconeClient(api_key="pcsk_test", api_url="https://api.pinecone.io")
        retry = own_session._session.get_adapter("https://api.pinecone.io").max_retries  # pylint: disable=protected-access
        assert (retry.total, retry.backoff_factor, set(retry.status_forcelist), retry.allowed_methods) == (
            3,
            1,
            {429, 500, 502, 503, 504},
            None,
        )

    def test_every_call_sends_the_api_key_and_pinned_version(self, client, pinecone):
        client.list_indexes()
        (headers,) = pinecone.headers
        assert headers["Api-Key"] == "pcsk_test"
        assert headers["X-Pinecone-Api-Version"] == API_VERSION

    def test_indexes_carry_their_deployment(self, client):
        dense, pods = client.list_indexes()
        assert (dense.name, dense.dimension, dense.metric, dense.is_serverless) == ("om-test-dense", 8, "cosine", True)
        assert (pods.name, pods.is_serverless, pods.spec.pod.pod_type) == ("legacy-pods", False, "p1.x1")

    def test_namespaces_are_sorted_with_their_record_counts(self, client):
        dense = client.describe_index("om-test-dense")
        counts = [(namespace.name, namespace.record_count) for namespace in client.list_namespaces(dense)]
        assert counts == [("__default__", 1), ("clinical-sops", 3), ("hr-policies", 5)]

    def test_serverless_namespaces_page_through_the_namespaces_endpoint(self, client, pinecone):
        pinecone.records[DENSE_HOST].update({f"tenant-{n:03d}": {} for n in range(150)})
        dense = client.describe_index("om-test-dense")
        namespaces = client.list_namespaces(dense)
        assert len(namespaces) == 153
        assert [call[2]["limit"] for call in pinecone.calls_to("GET", "/namespaces")] == [
            [str(NAMESPACE_PAGE_LIMIT)]
        ] * 2
        assert pinecone.calls_to("POST", "/describe_index_stats") == []

    def test_a_pod_index_default_namespace_listed_unnamed_is_named_default(self, client, pinecone):
        pinecone.records[POD_HOST][""] = {"p#0": {}, "p#1": {}}
        pods = client.describe_index("legacy-pods")
        assert {namespace.name for namespace in client.list_namespaces(pods)} == {"__default__", "legacy"}
        assert client.describe_namespace(pods, "__default__").record_count == 2
        assert {record.id for record in client.sample_records(pods, "__default__", 10)} == {"p#0", "p#1"}
        (query,) = [call for call in pinecone.calls_to("POST", "/query") if call[3]["namespace"] == ""]
        assert query[3]["topK"] == 10

    def test_pod_namespaces_come_from_the_index_statistics(self, client, pinecone):
        pods = client.describe_index("legacy-pods")
        assert [(found.name, found.record_count) for found in client.list_namespaces(pods)] == [("legacy", 1)]
        assert len(pinecone.calls_to("POST", "/describe_index_stats")) == 1

    def test_describe_namespace_reads_one_namespace_with_its_size(self, client, pinecone):
        pinecone.records[DENSE_HOST]["team a/b"] = {"x#0": {}}
        dense = client.describe_index("om-test-dense")
        hr = client.describe_namespace(dense, "hr-policies")
        assert (hr.record_count, hr.size_bytes) == (5, 1500)
        assert client.describe_namespace(dense, "team a/b").record_count == 1
        assert client.describe_namespace(dense, "gone") is None
        assert pinecone.calls_to("GET", "/namespaces") == []

    def test_describe_namespace_raises_other_errors(self, client, pinecone):
        pinecone.failures[("GET", "/namespaces/hr-policies")] = 403
        dense = client.describe_index("om-test-dense")
        with pytest.raises(requests.HTTPError):
            client.describe_namespace(dense, "hr-policies")

    def test_pod_namespaces_are_described_from_the_index_statistics(self, client):
        pods = client.describe_index("legacy-pods")
        legacy = client.describe_namespace(pods, "legacy")
        assert (legacy.record_count, legacy.size_bytes) == (1, None)
        assert client.describe_namespace(pods, "gone") is None

    def test_namespaces_with_spaces_and_reserved_characters_are_sampled(self, client, pinecone):
        dense = client.describe_index("om-test-dense")
        for namespace in ("team a/b", "q?x#y%z", "a+b"):
            pinecone.records[DENSE_HOST][namespace] = {"r#0": {"owner": namespace}}
            (record,) = client.sample_records(dense, namespace, 10)
            assert record.metadata == {"owner": namespace}

    def test_serverless_sample_lists_ids_then_fetches_metadata(self, client, pinecone):
        dense = client.describe_index("om-test-dense")
        records = client.sample_records(dense, "hr-policies", 3)
        assert [record.id for record in records] == ["expenses#0", "expenses#1", "leave-policy#0"]
        assert records[0].metadata["source_uri"] == "s3://acme-rag-raw/hr/policies/expenses.docx"
        assert "values" not in records[0].as_row()
        (list_call,) = pinecone.calls_to("GET", "/vectors/list")
        assert list_call[2]["limit"] == ["3"]

    def test_large_samples_page_through_ids_and_fetch_in_batches(self, client, pinecone):
        pinecone.records[DENSE_HOST]["bulk"] = {f"r{n:04d}": {"n": n} for n in range(130)}
        dense = client.describe_index("om-test-dense")
        records = client.sample_records(dense, "bulk", 120)
        assert [record.id for record in records] == [f"r{n:04d}" for n in range(120)]
        page_sizes = [call[2]["limit"] for call in pinecone.calls_to("GET", "/vectors/list")]
        assert page_sizes == [[str(LIST_PAGE_LIMIT)], ["20"]]
        batch_sizes = [len(call[2]["ids"]) for call in pinecone.calls_to("GET", "/vectors/fetch")]
        assert batch_sizes == [FETCH_BATCH_SIZE, FETCH_BATCH_SIZE, 20]

    def test_sample_stops_at_the_last_page(self, client, pinecone):
        dense = client.describe_index("om-test-dense")
        assert len(client.sample_records(dense, "clinical-sops", 100)) == 3
        assert len(pinecone.calls_to("GET", "/vectors/list")) == 1

    def test_a_read_says_whether_it_reached_the_end_of_the_namespace(self, client, pinecone):
        dense = client.describe_index("om-test-dense")
        pods = client.describe_index("legacy-pods")
        pinecone.records[DENSE_HOST]["bulk"] = {f"r{n:04d}": {"n": n} for n in range(100)}
        pinecone.records[POD_HOST]["bulk"] = {f"r{n:04d}": {"n": n} for n in range(QUERY_TOP_K_LIMIT)}
        assert client.read_records(dense, "bulk", 100).complete
        assert not client.read_records(dense, "bulk", 99).complete
        # A query capped at its top K cannot tell a namespace of exactly that size from a larger one.
        assert not client.read_records(pods, "bulk", 5000).complete
        del pinecone.records[POD_HOST]["bulk"]["r0000"]
        assert client.read_records(pods, "bulk", 5000).complete

    def test_pod_index_samples_with_a_unit_vector_query(self, client, pinecone):
        pods = client.describe_index("legacy-pods")
        (record,) = client.sample_records(pods, "legacy", 5000)
        assert record.id == "old#0"
        (query,) = pinecone.calls_to("POST", "/query")
        body = query[3]
        assert body["vector"] == [0.5, 0.5, 0.5, 0.5]
        assert body["topK"] == 1000
        assert (body["includeMetadata"], body["includeValues"]) == (True, False)

    def test_sparse_pod_index_is_not_sampled(self, client, pinecone):
        sparse = IndexDescription.model_validate({**POD_INDEX, "vector_type": "sparse", "dimension": None})
        assert client.sample_records(sparse, "legacy", 10) == []
        assert pinecone.calls == []

    def test_describe_index_is_cached(self, client, pinecone):
        client.describe_index("om-test-dense")
        client.describe_index("om-test-dense")
        assert len(pinecone.calls_to("GET", "/indexes/om-test-dense")) == 1

    @pytest.mark.parametrize(
        ("status", "title"),
        [(401, "API key rejected"), (403, "API key lacks permission")],
    )
    def test_http_errors_are_raised_and_diagnosed(self, client, pinecone, status, title):
        pinecone.failures[("GET", "/indexes")] = status
        with pytest.raises(requests.HTTPError) as raised:
            client.list_indexes()
        diagnosis = PINECONE_ERRORS.classify(raised.value)
        assert diagnosis is not None
        assert diagnosis.title == title

    def test_an_index_refusing_a_key_its_project_accepts_points_at_private_endpoints(self, client, pinecone):
        pinecone.failures[("GET", "/namespaces")] = 401
        with pytest.raises(requests.HTTPError) as raised:
            client.list_namespaces(client.describe_index("om-test-dense"))
        diagnosis = PINECONE_ERRORS.classify(raised.value)
        assert diagnosis is not None
        assert diagnosis.title == "Index data refused"
        assert "private endpoints" in (diagnosis.remediation or "")


class TestPrivateEndpoints:
    @pytest.fixture
    def private(self, pinecone) -> FakePinecone:
        """The dense index behind a private endpoint, whose host serves its own namespace."""
        pinecone.indexes = [{**DENSE_INDEX, "private_host": PRIVATE_HOST}, POD_INDEX]
        pinecone.records[PRIVATE_HOST] = {"private-only": {"p#0": {"owner": "private"}}}
        return pinecone

    @staticmethod
    def private_client(pinecone: FakePinecone) -> PineconeClient:
        return PineconeClient(
            api_key="pcsk_test",
            api_url="https://api.pinecone.io",
            session=pinecone.session(),
            use_private_endpoints=True,
        )

    def test_index_data_is_read_through_the_private_host(self, private):
        client = self.private_client(private)
        dense = client.describe_index("om-test-dense")
        assert [namespace.name for namespace in client.list_namespaces(dense)] == ["private-only"]
        (record,) = client.sample_records(dense, "private-only", 10)
        assert record.metadata == {"owner": "private"}

    def test_without_the_switch_the_public_host_is_used(self, private, client):
        dense = client.describe_index("om-test-dense")
        assert "private-only" not in [namespace.name for namespace in client.list_namespaces(dense)]

    def test_an_index_without_a_private_host_is_diagnosed(self, private):
        client = self.private_client(private)
        pods = client.describe_index("legacy-pods")
        with pytest.raises(NoPrivateEndpointError) as raised:
            client.list_namespaces(pods)
        diagnosis = PINECONE_ERRORS.classify(raised.value)
        assert diagnosis is not None
        assert diagnosis.title == "No private endpoint for the index"
        assert "legacy-pods" in str(raised.value)

    def test_the_connection_setting_turns_it_on(self, private):
        config = PineconeConnection.model_validate(
            {"type": "Pinecone", "apiKey": "pcsk_test", "usePrivateEndpoints": True}
        )
        with patch(
            "metadata.ingestion.source.database.pinecone.client._retrying_session", return_value=private.session()
        ):
            client = PineconeServiceConnection(config).client
        dense = client.describe_index("om-test-dense")
        assert [namespace.name for namespace in client.list_namespaces(dense)] == ["private-only"]


# The real delete, kept before any test answers it from the fake catalog.
REAL_DELETE_LINEAGE_EDGE = OpenMetadata.delete_lineage_edge


def api_error(status: int) -> APIError:
    """An error the OpenMetadata server answers with, as its client raises it."""
    response = requests.Response()
    response.status_code = status
    return APIError({"code": status, "message": f"HTTP {status}"}, http_error=requests.HTTPError(response=response))


CA_PEM = "-----BEGIN CERTIFICATE-----\nMIIBszCCAVmgAwIBAgIUQ\n-----END CERTIFICATE-----\n"
TEST_CONNECTION_JSON = (
    Path(__file__).parents[5]
    / "openmetadata-service/src/main/resources/json/data/testConnections/database/pinecone.json"
)


def class_path(cls: type) -> str:
    return f"{cls.__module__}.{cls.__name__}"


class TestRegistration:
    def test_the_service_spec_registers_the_pinecone_classes(self):
        assert ServiceSpec.metadata_source_class == class_path(PineconeSource)
        assert ServiceSpec.profiler_class == class_path(PineconeProfilerInterface)
        assert ServiceSpec.sampler_class == class_path(PineconeSampler)
        assert ServiceSpec.connection_class == class_path(PineconeServiceConnection)
        assert ServiceSpec.test_suite_class == class_path(PineconeTestSuiteInterface)

    @pytest.mark.skipif(not TEST_CONNECTION_JSON.exists(), reason="service resources not on disk")
    def test_every_declared_test_connection_step_has_a_check(self, client):
        declared = {step["name"] for step in json.loads(TEST_CONNECTION_JSON.read_text())["steps"]}
        checks = PineconeChecks(
            client=Borrowed(lambda: client),  # pyright: ignore[reportArgumentType]
            connection=PineconeConnection.model_validate({"type": "Pinecone", "apiKey": "pcsk_test"}),
        )
        assert declared == {str(getattr(name, "value", name)) for name in collect_checks(checks)}


class TestTLS:
    @staticmethod
    def connect(pinecone: FakePinecone, ca_certificate: str) -> PineconeServiceConnection:
        config = PineconeConnection.model_validate(
            {
                "type": "Pinecone",
                "apiKey": "pcsk_test",
                "verifySSL": "validate",
                "sslConfig": {"caCertificate": ca_certificate},
            }
        )
        connection = PineconeServiceConnection(config)
        with patch(
            "metadata.ingestion.source.database.pinecone.client._retrying_session", return_value=pinecone.session()
        ):
            connection.client.list_indexes()
        return connection

    def test_a_pasted_ca_certificate_is_handed_to_requests_as_a_file(self, pinecone):
        connection = self.connect(pinecone, CA_PEM)
        (verify,) = set(pinecone.verified)
        assert Path(verify).read_text() == CA_PEM
        connection.close()
        assert not Path(verify).exists()

    def test_a_ca_certificate_path_is_used_as_it_is(self, pinecone, tmp_path):
        ca_file = tmp_path / "ca.pem"
        ca_file.write_text(CA_PEM)
        self.connect(pinecone, str(ca_file))
        assert set(pinecone.verified) == {str(ca_file)}


class TestSource:
    def test_a_run_that_could_not_list_an_index_fails(self, client, pinecone, monkeypatch):
        source = build_source(client)
        monkeypatch.setattr(source.metadata, "list_all_entities", lambda **_: iter([]))
        pinecone.failures[("GET", "/namespaces")] = 401
        tables_in(source, "om-test-dense")
        monkeypatch.setattr(CommonNoSQLSource, "_iter", lambda _self: iter(()))
        with pytest.raises(WorkflowFatalError, match="om-test-dense"):
            list(source._iter())  # pylint: disable=protected-access

    def test_database_is_the_configured_project(self, client):
        assert list(build_source(client, databaseName="rag-prod").get_database_names()) == ["rag-prod"]
        assert list(build_source(client).get_database_names()) == ["default"]

    def test_indexes_become_schemas_described_by_their_configuration(self, client):
        source = build_source(client)
        assert source.get_schema_name_list() == ["legacy-pods", "om-test-dense"]
        (dense,) = list(source.yield_database_schema("om-test-dense"))
        (pods,) = list(source.yield_database_schema("legacy-pods"))
        assert dense.right.description.root == (
            "Serverless index on aws us-east-1, holding 8-dimension dense vectors compared by cosine metric."
        )
        assert pods.right.description.root.startswith("Pod-based index on us-west1-gcp (p1.x1)")

    def test_a_sparse_index_embedded_by_pinecone_is_described_with_its_model(self, client, pinecone):
        pinecone.indexes = [DENSE_INDEX, POD_INDEX, SPARSE_INDEX]
        pinecone.records[SPARSE_HOST] = {"keywords": {"kw#0": {"chunk_text": "annual leave"}}}
        source = build_source(client)
        source.get_schema_name_list()
        (schema,) = list(source.yield_database_schema("om-test-sparse"))
        assert schema.right.description.root == (
            "Serverless index on aws us-east-1, holding sparse vectors compared by dotproduct metric. "
            "Pinecone embeds records with the `pinecone-sparse-english-v0` model."
        )
        vector = columns_of(tables_in(source, "om-test-sparse")["keywords"])["values"]
        assert (vector.dataType, vector.dataTypeDisplay) == (DataType.ARRAY, "sparse_vector<float>")

    def test_namespaces_become_tables(self, client):
        assert set(tables_in(build_source(client), "om-test-dense")) == {"__default__", "clinical-sops", "hr-policies"}

    def test_an_index_whose_namespaces_cannot_be_listed_is_left_out_of_table_deletion(
        self, client, pinecone, monkeypatch
    ):
        source = build_source(client)
        pinecone.failures[("GET", "/namespaces")] = 401
        assert tables_in(source, "om-test-dense") == {}
        assert set(tables_in(source, "legacy-pods")) == {"legacy"}
        swept = []

        def sweep(**kwargs):
            swept.append(kwargs["params"]["databaseSchema"])
            return iter(())

        monkeypatch.setattr("metadata.ingestion.source.database.pinecone.metadata.delete_entity_from_source", sweep)
        list(source.mark_tables_as_deleted())
        assert swept == ["local_pinecone.default.legacy-pods"]
        (failure,) = source.status.failures
        assert failure.name == "local_pinecone.default.om-test-dense"
        assert "kept" in failure.error

    def test_a_namespace_whose_records_cannot_be_read_keeps_its_table(self, client, pinecone):
        source = build_source(client)
        source.get_schema_name_list()
        source.context.get().upsert("database_schema", "om-test-dense")
        pinecone.failures[("GET", "/vectors/list")] = 503
        results = [
            either
            for name_and_type in source.get_tables_name_and_type() or []
            for either in source.yield_table(name_and_type)
        ]
        assert [either.right for either in results] == [None, None, None]
        expected = {
            fqn._build("local_pinecone", "default", "om-test-dense", name)
            for name in ("__default__", "clinical-sops", "hr-policies")
        }
        assert expected <= set(source.database_source_state)

    def test_columns_are_the_id_the_vector_then_the_sampled_metadata(self, client):
        table = tables_in(build_source(client), "om-test-dense")["hr-policies"]
        names = [column.name.root for column in table.columns]
        assert names[:2] == ["id", "values"]
        assert set(names[2:]) == {"chunk_index", "doc_id", "ingested_at", "source_uri", "tags", "text"}
        columns = columns_of(table)
        assert columns["id"].dataType == DataType.STRING
        vector = columns["values"]
        assert (vector.dataType, vector.arrayDataType, vector.dataTypeDisplay) == (
            DataType.ARRAY,
            DataType.FLOAT,
            "vector<float>(8)",
        )
        assert columns["source_uri"].dataType == DataType.STRING
        assert columns["text"].dataType == DataType.STRING
        assert columns["tags"].dataType == DataType.ARRAY
        (constraint,) = table.tableConstraints
        assert (constraint.constraintType, constraint.columns) == (ConstraintType.PRIMARY_KEY, ["id"])
        assert "up to 100 sampled records" in table.description.root

    def test_metadata_fields_named_id_or_values_do_not_clash(self, client, pinecone):
        pinecone.records[DENSE_HOST]["clashing"] = {"doc#0": {"id": "shadowed", "values": "a metadata field"}}
        columns = columns_of(tables_in(build_source(client), "om-test-dense")["clashing"])
        assert set(columns) == {"id", "values"}
        assert columns["values"].dataType == DataType.STRING

    def test_an_empty_namespace_still_has_its_id_and_vector(self, client, pinecone):
        pinecone.records[DENSE_HOST]["empty"] = {}
        columns = columns_of(tables_in(build_source(client), "om-test-dense")["empty"])
        assert list(columns) == ["id", "values"]

    def test_sample_size_is_configurable(self, client, pinecone):
        tables_in(build_source(client, sampleSize=2), "om-test-dense")
        assert {call[2]["limit"][0] for call in pinecone.calls_to("GET", "/vectors/list")} == {"2"}


NAMESPACE_COLUMNS = [
    ("id", DataType.STRING),
    ("values", DataType.ARRAY),
    ("chunk_index", DataType.INT),
    ("doc_id", DataType.STRING),
    ("ingested_at", DataType.STRING),
    ("source_uri", DataType.STRING),
    ("tags", DataType.ARRAY),
    ("text", DataType.STRING),
]


FLAG_COLUMNS = [
    ("id", DataType.STRING),
    ("values", DataType.ARRAY),
    ("label", DataType.STRING),
    ("rank", DataType.INT),
    ("reviewed", DataType.BOOLEAN),
]


def profiled_column(name: str, data_type: DataType) -> Column:
    """A column as the source builds it: an ARRAY named ``values`` is the vector."""
    if name == "values" and data_type == DataType.ARRAY:
        return Column(name=name, dataType=data_type, arrayDataType=DataType.FLOAT, dataTypeDisplay="vector<float>(8)")
    return Column(name=name, dataType=data_type)


def profiled_table(
    namespace: str, columns: list[tuple[str, DataType]] = NAMESPACE_COLUMNS, index: str = "om-test-dense"
) -> Table:
    """A namespace table as the source creates it, vector column included."""
    return Table(
        id=uuid4(),
        name=namespace,
        fullyQualifiedName=fqn._build("local_pinecone", "default", index, namespace),
        databaseSchema=EntityReference(id=uuid4(), type="databaseSchema", name=index),
        columns=[profiled_column(name, data_type) for name, data_type in columns],
    )


def static_sampling(sample_type: ProfileSampleType, value: float) -> SampleConfig:
    return SampleConfig(
        profileSampleConfig=ProfileSampleConfig(
            config=StaticSamplingConfig(profileSample=value, profileSampleType=sample_type)
        )
    )


def make_sampler(
    client: PineconeClient,
    namespace: str = "hr-policies",
    columns: list[tuple[str, DataType]] = NAMESPACE_COLUMNS,
    index: str = "om-test-dense",
) -> PineconeSampler:
    with patch("metadata.sampler.pandas.sampler.get_ssl_connection", return_value=client):
        return PineconeSampler(
            service_connection_config=PineconeConnection(apiKey="pcsk_test"),
            ometa_client=None,
            entity=profiled_table(namespace, columns, index),
        )


def scope_of(sampler: PineconeSampler):
    """What a data quality result reports it was measured on, read the way the test runner reads it."""
    return EvaluationScopeParamsSetter(
        ometa_client=None, service_connection_config=None, table_entity=sampler.entity, sampler=sampler
    ).get_parameters(None)


def list_limits(pinecone: FakePinecone) -> list[str]:
    return [call[2]["limit"][0] for call in pinecone.calls_to("GET", "/vectors/list")]


class TestSampler:
    def test_without_sampling_settings_the_profile_reads_the_default_number_of_records(self, client):
        sampler = make_sampler(client)
        assert sampler.profile_limit() == DEFAULT_PROFILE_RECORDS
        (frame,) = list(sampler.raw_dataset())
        assert len(frame) == 5
        assert list(frame.columns) == [name for name, _ in NAMESPACE_COLUMNS]
        assert frame["values"].isna().all()

    def test_rows_sampling_reads_that_many_records(self, client, pinecone):
        sampler = make_sampler(client)
        sampler.sample_config = static_sampling(ProfileSampleType.ROWS, 2)
        (frame,) = list(sampler.raw_dataset())
        assert list(frame["id"]) == ["expenses#0", "expenses#1"]
        assert list_limits(pinecone) == ["2"]

    def test_percentage_sampling_applies_to_the_namespace_record_count(self, client):
        sampler = make_sampler(client)
        sampler.sample_config = static_sampling(ProfileSampleType.PERCENTAGE, 50)
        assert sampler.profile_limit() == 3

    def test_the_read_is_capped(self, client):
        sampler = make_sampler(client)
        sampler.sample_config = static_sampling(ProfileSampleType.ROWS, MAX_PROFILE_RECORDS * 10)
        assert sampler.profile_limit() == MAX_PROFILE_RECORDS

    def test_the_sized_read_is_not_sampled_again(self, client):
        sampler = make_sampler(client)
        sampler.sample_config = static_sampling(ProfileSampleType.PERCENTAGE, 50)
        (frame,) = list(sampler.get_dataset()())
        assert len(frame) == 3

    def test_a_read_capped_below_the_namespace_is_reported_as_a_sample(self, client, monkeypatch):
        monkeypatch.setattr("metadata.sampler.pandas.pinecone.sampler.DEFAULT_PROFILE_RECORDS", 2)
        sampler = make_sampler(client)
        (frame,) = list(sampler.get_dataset()())
        assert (len(frame), sampler.applies_sampling) == (2, True)

    def test_a_read_of_the_whole_namespace_is_not_a_sample(self, client):
        assert make_sampler(client).applies_sampling is False

    def test_a_sample_query_filters_the_records_read(self, client):
        sampler = make_sampler(client)
        sampler.sample_query = "doc_id == 'expenses'"
        (frame,) = list(sampler.get_dataset()())
        assert list(frame["id"]) == ["expenses#0", "expenses#1"]
        assert sampler.applies_sampling is True

    def test_a_pod_namespace_larger_than_one_query_is_reported_as_a_sample(self, client, pinecone):
        pinecone.records[POD_HOST]["large"] = {f"r{i:04d}": {"n": i} for i in range(1500)}
        columns = [("id", DataType.STRING), ("values", DataType.ARRAY), ("n", DataType.INT)]
        sampler = make_sampler(client, "large", columns, index="legacy-pods")
        (frame,) = list(sampler.get_dataset()())
        scope = scope_of(sampler)
        assert len(frame) == 1000
        assert (scope.is_full_table, scope.profile_sample, scope.profile_sample_type) == (
            False,
            1000,
            ProfileSampleType.ROWS,
        )

    def test_a_read_cut_by_the_cap_reports_the_rows_read(self, client, monkeypatch):
        monkeypatch.setattr("metadata.sampler.pandas.pinecone.sampler.MAX_PROFILE_RECORDS", 2)
        sampler = make_sampler(client)
        sampler.sample_config = static_sampling(ProfileSampleType.PERCENTAGE, 100)
        (frame,) = list(sampler.get_dataset()())
        scope = scope_of(sampler)
        assert (len(frame), scope.is_full_table, scope.profile_sample, scope.profile_sample_type) == (
            2,
            False,
            2,
            ProfileSampleType.ROWS,
        )

    def test_a_dynamic_threshold_sizes_the_read(self, client, pinecone):
        sampler = make_sampler(client)
        sampler.sample_config = SampleConfig(
            profileSampleConfig=ProfileSampleConfig(
                sampleConfigType=SampleConfigType.DYNAMIC,
                config=DynamicSamplingConfig(
                    smartSampling=False,
                    thresholds=[
                        Threshold(rowCountThreshold=3, profileSample=2, profileSampleType=ProfileSampleType.ROWS)
                    ],
                ),
            )
        )
        (frame,) = list(sampler.get_dataset()())
        assert len(frame) == 2
        assert list_limits(pinecone) == ["2"]

    def test_a_read_of_every_record_is_reported_as_the_full_table(self, client):
        sampler = make_sampler(client)
        (frame,) = list(sampler.get_dataset()())
        scope = scope_of(sampler)
        assert (len(frame), scope.is_full_table, scope.profile_sample) == (5, True, None)

    def test_a_partition_set_on_the_table_filters_the_read(self, client):
        sampler = make_sampler(client)
        sampler.partition_details = PartitionProfilerConfig(
            enablePartitioning=True,
            partitionColumnName="doc_id",
            partitionIntervalType=PartitionIntervalTypes.COLUMN_VALUE,
            partitionValues=["expenses"],
        )
        (frame,) = list(sampler.get_dataset()())
        assert list(frame["id"]) == ["expenses#0", "expenses#1"]
        assert scope_of(sampler).is_partitioned

    def test_a_namespace_that_is_gone_is_looked_up_once(self, client, pinecone):
        sampler = make_sampler(client, "gone")
        assert sampler.namespace_stats() is None
        assert sampler._get_asset_row_count() == 0  # pylint: disable=protected-access
        sampler.profile_limit()
        assert sampler.namespace_stats() is None
        assert len(pinecone.calls_to("GET", "/namespaces/gone")) == 1

    def test_the_row_count_is_the_namespace_record_count(self, client):
        sampler = make_sampler(client)
        sampler.sample_config = static_sampling(ProfileSampleType.ROWS, 1)
        assert sampler._get_asset_row_count() == 5  # pylint: disable=protected-access

    def test_sample_data_reads_only_what_it_shows_and_leaves_out_the_vector(self, client, pinecone):
        sampler = make_sampler(client, "clinical-sops")
        data = sampler.fetch_sample_data()
        names = [model_str(column) for column in data.columns]
        assert "values" not in names
        assert names[0] == "id"
        assert [row[0] for row in data.rows] == ["sop-017#0", "sop-017#1", "sop-017#2"]
        assert list_limits(pinecone) == [str(min(sampler.sample_limit, 100))]


def profile(
    client: PineconeClient,
    sampling: SampleConfig | None = None,
    namespace: str = "hr-policies",
    columns: list[tuple[str, DataType]] = NAMESPACE_COLUMNS,
    narrow: dict | None = None,
) -> dict:
    sampler = make_sampler(client, namespace, columns)
    if sampling:
        sampler.sample_config = sampling
    for name, value in (narrow or {}).items():
        setattr(sampler, name, value)
    table = sampler.entity
    connection = SimpleNamespace(client=SimpleNamespace(_client=None))
    with patch("metadata.profiler.interface.profiler_interface.get_ssl_connection", return_value=connection):
        interface = PineconeProfilerInterface(
            service_connection_config=PineconeConnection(apiKey="pcsk_test"),
            ometa_client=None,
            entity=table,
            source_config=None,
            sampler=sampler,
        )
    metrics = get_default_metrics(Metrics, table)
    static = [m for m in metrics if issubclass(m, StaticMetric) and m.is_col_metric() and not m.is_window_metric()]
    funcs = [
        ThreadPoolMetrics(
            metrics=[m for m in metrics if not m.is_col_metric() and not m.is_system_metrics()],
            metric_type=MetricTypes.Table,
            column=None,
            table=table,
        )
    ] + [
        ThreadPoolMetrics(metrics=static, metric_type=MetricTypes.Static, column=column, table=table)
        for column in interface.get_columns()
    ]
    return interface.get_all_metrics(funcs)


# Settings that narrow hr-policies to the 2 records of the expenses document.
NARROWED_TABLES = [
    {"sample_query": "doc_id == 'expenses'"},
    {
        "partition_details": PartitionProfilerConfig(
            enablePartitioning=True,
            partitionColumnName="doc_id",
            partitionIntervalType=PartitionIntervalTypes.COLUMN_VALUE,
            partitionValues=["expenses"],
        )
    },
]


def suite_test(
    sampler: PineconeSampler, definition: str, parameters: dict[str, str], column: str | None = None
) -> TestCaseResult:
    """Run a table test, or a test of ``column``, through the Pinecone test suite interface, as the runner does."""
    column_link = f"::columns::{column}" if column else ""
    test_case = TestCase(
        name=definition,
        entityLink=f"<#E::table::{model_str(sampler.entity.fullyQualifiedName)}{column_link}>",
        testSuite=EntityReference(id=uuid4(), type="testSuite"),
        testDefinition=EntityReference(id=uuid4(), type="testDefinition", fullyQualifiedName=definition),
        parameterValues=[TestCaseParameterValue(name=name, value=value) for name, value in parameters.items()],
    )
    test_definition = SimpleNamespace(
        entityType=SimpleNamespace(value="COLUMN" if column else "TABLE"),
        fullyQualifiedName=SimpleNamespace(root=definition),
        validatorClass=f"{definition[0].upper()}{definition[1:]}Validator",
    )
    server = MagicMock()
    server.get_by_id.return_value = test_definition
    server.get_by_name.return_value = test_definition
    interface = PineconeTestSuiteInterface.create(
        service_connection_config=PineconeConnection(apiKey="pcsk_test"),
        ometa_client=server,
        sampler=sampler,
        table_entity=sampler.entity,
        validator_builder=ValidatorBuilder,
    )
    response = interface.run_test_case(test_case)
    assert response is not None
    return response.testCaseResult


class TestDataQuality:
    def test_table_shape_tests_see_the_columns_the_catalog_shows(self, client):
        sampler = make_sampler(client)
        column_count = suite_test(sampler, "tableColumnCountToEqual", {"columnCount": str(len(NAMESPACE_COLUMNS))})
        vector_exists = suite_test(sampler, "tableColumnNameToExist", {"columnName": "values"})
        assert (column_count.testCaseStatus, vector_exists.testCaseStatus) == (
            TestCaseStatus.Success,
            TestCaseStatus.Success,
        )

    @pytest.mark.parametrize(
        ("definition", "parameters"),
        [("tableRowCountToEqual", {"value": "5"}), ("tableRowCountToBeBetween", {"minValue": "5", "maxValue": "5"})],
    )
    def test_row_count_tests_count_the_namespace_not_the_read(self, client, monkeypatch, definition, parameters):
        monkeypatch.setattr("metadata.sampler.pandas.pinecone.sampler.DEFAULT_PROFILE_RECORDS", 2)
        sampler = make_sampler(client)
        result = suite_test(sampler, definition, parameters)
        assert result.testCaseStatus == TestCaseStatus.Success, result.result
        assert result.result.endswith(NAMESPACE_COUNT_SCOPE), result.result
        assert "SQL" not in result.result
        assert result.evaluationScope is not None
        assert result.evaluationScope.sampled is False

    @pytest.mark.parametrize("narrow", NARROWED_TABLES, ids=["sample query", "partition"])
    def test_row_count_tests_count_the_records_a_partition_or_query_keeps(self, client, narrow):
        sampler = make_sampler(client)
        for name, value in narrow.items():
            setattr(sampler, name, value)
        result = suite_test(sampler, "tableRowCountToEqual", {"value": "2"})
        assert result.testCaseStatus == TestCaseStatus.Success, result.result
        assert not result.result.endswith(NAMESPACE_COUNT_SCOPE), result.result

    def test_a_column_test_on_the_vector_column_is_aborted(self, client, pinecone):
        sampler = make_sampler(client)
        vector = suite_test(sampler, "columnValuesToBeNotNull", {}, column="values")
        assert (vector.testCaseStatus, vector.result) == (TestCaseStatus.Aborted, VECTOR_NOT_READ)
        assert vector.evaluationScope is None
        # A metadata field holding a list is an array too, and is tested over the records read.
        tags = suite_test(sampler, "columnValuesToBeNotNull", {}, column="tags")
        assert tags.testCaseStatus == TestCaseStatus.Success, tags.result

    def test_a_suite_of_row_count_tests_reads_no_records(self, client, pinecone):
        result = suite_test(make_sampler(client), "tableRowCountToEqual", {"value": "5"})
        assert result.testCaseStatus == TestCaseStatus.Success, result.result
        assert pinecone.calls_to("GET", "/vectors/list") == []
        assert pinecone.calls_to("GET", "/vectors/fetch") == []

    def test_other_tests_still_say_they_were_measured_on_a_sample(self, client, monkeypatch):
        monkeypatch.setattr("metadata.sampler.pandas.pinecone.sampler.DEFAULT_PROFILE_RECORDS", 2)
        sampler = make_sampler(client)
        result = suite_test(sampler, "tableColumnCountToEqual", {"columnCount": str(len(NAMESPACE_COLUMNS))})
        assert result.testCaseStatus == TestCaseStatus.Success, result.result
        assert "Evaluated on a sample of 2 rows" in result.result
        assert result.evaluationScope is not None
        assert result.evaluationScope.sampled is True


class TestProfiler:
    def test_table_counts_describe_the_whole_namespace_not_the_sample(self, client):
        results = profile(client, static_sampling(ProfileSampleType.ROWS, 2))
        assert results["table"]["rowCount"] == 5
        assert results["table"]["columnCount"] == len(NAMESPACE_COLUMNS)
        assert results["table"]["sizeInBytes"] == 1500

    @pytest.mark.parametrize("narrow", NARROWED_TABLES, ids=["sample query", "partition"])
    def test_a_partition_or_query_counts_the_records_it_keeps(self, client, narrow):
        assert profile(client, narrow=narrow)["table"]["rowCount"] == 2

    def test_columns_are_profiled_over_the_sampled_records(self, client):
        columns = profile(client)["columns"]
        assert "values" not in columns
        assert (columns["chunk_index"]["min"], columns["chunk_index"]["max"]) == (0, 2)
        assert columns["doc_id"]["distinctCount"] == 2
        assert columns["text"]["nullCount"] == 0
        assert columns["text"]["valuesCount"] == 5

    def test_text_and_flags_missing_from_some_records_count_as_nulls(self, client, pinecone):
        pinecone.records[DENSE_HOST]["flags"] = {
            "r0": {"label": "a", "reviewed": True, "rank": 1},
            "r1": {"label": "b", "reviewed": False, "rank": 2},
            "r2": {"rank": 3},
        }
        columns = profile(client, namespace="flags", columns=FLAG_COLUMNS)["columns"]
        label = columns["label"]
        assert (label["valuesCount"], label["nullCount"], label["distinctCount"]) == (2, 1, 2)
        assert (columns["reviewed"]["valuesCount"], columns["reviewed"]["nullCount"]) == (2, 1)

    def test_numbers_missing_from_some_records_count_as_nulls(self, client, pinecone):
        pinecone.records[DENSE_HOST]["flags"] = {
            "r0": {"label": "a", "reviewed": True, "rank": 1},
            "r1": {"label": "b", "reviewed": False},
            "r2": {"label": "c", "reviewed": True, "rank": 3},
        }
        columns = profile(client, namespace="flags", columns=FLAG_COLUMNS)["columns"]
        rank = columns["rank"]
        assert (rank["nullCount"], rank["min"], rank["max"], rank["mean"]) == (1, 1, 3, 2)

    def test_a_namespace_reported_as_zero_bytes_while_holding_records_has_no_size(self, client, pinecone):
        pinecone.bytes_per_record = 0
        assert "sizeInBytes" not in profile(client)["table"]

    def test_a_namespace_with_a_dot_in_its_name_is_profiled(self, client, pinecone):
        pinecone.records[DENSE_HOST]["acme.com"] = {"r0": {"label": "a"}, "r1": {"label": "b"}}
        results = profile(client, namespace="acme.com", columns=FLAG_COLUMNS)
        assert results["table"]["rowCount"] == 2
        assert results["columns"]["label"]["valuesCount"] == 2

    def test_a_metadata_field_named_values_is_profiled(self, client, pinecone):
        pinecone.records[DENSE_HOST]["clashing"] = {"r0": {"values": "x"}, "r1": {"values": "y"}, "r2": {}}
        columns = profile(client, namespace="clashing", columns=[("id", DataType.STRING), ("values", DataType.STRING)])[
            "columns"
        ]
        assert (columns["values"]["valuesCount"], columns["values"]["nullCount"]) == (2, 1)

    def test_an_empty_namespace_is_profiled_as_empty(self, client, pinecone):
        pinecone.records[DENSE_HOST]["empty"] = {}
        table = profile(client, namespace="empty", columns=[("id", DataType.STRING), ("values", DataType.ARRAY)])[
            "table"
        ]
        assert (table["rowCount"], table["sizeInBytes"]) == (0, 0)


class TestConnectionChecks:
    def checks(self, client: PineconeClient) -> PineconeChecks:
        return PineconeChecks(
            client=Borrowed(lambda: client),  # pyright: ignore[reportArgumentType]
            connection=PineconeConnection.model_validate({"type": "Pinecone", "apiKey": "pcsk_test"}),
        )

    @pytest.mark.parametrize(
        ("api_url", "expected"),
        [
            ("https://api.pinecone.io", ("api.pinecone.io", 443)),
            ("http://localhost:4010", ("localhost", 4010)),
            ("https://proxy.example.com:8443/pinecone", ("proxy.example.com", 8443)),
        ],
    )
    def test_api_host_and_port(self, api_url, expected):
        assert api_host_and_port(api_url) == expected

    def test_check_access_probes_the_api_then_lists_indexes(self, client, pinecone):
        with patch("metadata.ingestion.source.database.pinecone.connection.probe_or_fail") as probe:
            evidence = run(self.checks(client).check_access)
        probe.assert_called_once_with("api.pinecone.io", 443)
        assert evidence.summary == "authenticated"
        assert len(pinecone.calls_to("GET", "/indexes")) == 1

    def test_get_indexes_then_namespaces(self, client):
        checks = self.checks(client)
        assert run(checks.get_indexes).summary == "2 indexes enumerated"
        assert run(checks.get_namespaces).summary == "3 namespaces enumerated in index 'om-test-dense'"

    def test_an_empty_project_is_a_caveat_not_a_failure(self, client, pinecone):
        pinecone.indexes = []
        checks = self.checks(client)
        evidence = run(checks.get_indexes)
        assert evidence.caveat is not None
        assert evidence.caveat.title == "No indexes visible"
        assert run(checks.get_namespaces).summary == "no index to read namespaces from"


BUCKET = "s3://acme-rag-raw"


class FakeCatalog:
    """The containers a storage connector ingested, the tables a run created, and their lineage."""

    def __init__(
        self,
        paths: list[str],
        unsearchable: tuple[str, ...] = (),
        failing: tuple[str, ...] = (),
        duplicated: tuple[str, ...] = (),
    ) -> None:
        self.containers = {
            path: SimpleNamespace(id=uuid4(), fullyQualifiedName=f"s3_raw.{path.removeprefix('s3://')}", fullPath=path)
            for path in paths
        }
        # Containers that exist but that the search misses, as when the index lags behind.
        self.unsearchable = set(unsearchable)
        # Paths whose search fails, and paths a second storage service also catalogs.
        self.failing = set(failing)
        self.duplicated = set(duplicated)
        self.tables: dict[str, SimpleNamespace] = {}
        self.lineage: dict[str, dict] = {}
        self.searches: list[str] = []
        self.deleted: list[tuple[str, str]] = []

    def es_search_container_by_path(self, full_path: str, fields: str | None = None, raise_on_error: bool = False):
        self.searches.append(full_path)
        if full_path in self.failing:
            if raise_on_error:
                raise RuntimeError(f"search failed for {full_path}")
            return None
        # Like the server's wildcard query on the keyword fullPath, * and ? in the path are patterns.
        pattern = re.compile("".join({"*": ".*", "?": "."}.get(char, re.escape(char)) for char in full_path))
        found = [
            container
            for path, container in self.containers.items()
            if pattern.fullmatch(path) and path not in self.unsearchable
        ]
        if found and full_path in self.duplicated:
            twin = SimpleNamespace(id=uuid4(), fullyQualifiedName=f"s3_other.{full_path}", fullPath=full_path)
            return [*found, twin]
        return found or None

    def get_by_name(self, entity, fqn: str, *args, **kwargs):
        return self.tables.setdefault(fqn, SimpleNamespace(id=Uuid(uuid4())))

    def get_by_id(self, entity, entity_id, *args, **kwargs):
        return next((c for c in self.containers.values() if str(c.id) == str(entity_id)), None)

    def get_lineage_by_id(self, entity, entity_id, up_depth: int = 1, down_depth: int = 1):
        return self.lineage.get(str(entity_id))

    def delete_lineage_edge(self, edge) -> None:
        self.deleted.append((str(edge.fromEntity.id.root), str(edge.toEntity.id.root)))

    def table_id(self, namespace: str, index: str = "om-test-dense") -> str:
        return str(self.get_by_name(Table, fqn._build("local_pinecone", "default", index, namespace)).id.root)

    def earlier_edge(
        self,
        namespace: str,
        path: str,
        source: str = "ExternalTableLineage",
        description: str | None = None,
        index: str = "om-test-dense",
    ):
        """An edge an earlier run left from the container at path into the namespace's table."""
        table_id, container_id = self.table_id(namespace, index), str(self.containers[path].id)
        lineage = self.lineage.setdefault(table_id, {"nodes": [], "upstreamEdges": []})
        lineage["nodes"].append({"id": container_id, "type": "container"})
        lineage["upstreamEdges"].append(
            {
                "fromEntity": container_id,
                "toEntity": table_id,
                "lineageDetails": {
                    "source": source,
                    "description": description or f"{EDGE_MARKER} `{path}` or a file under it",
                },
            }
        )
        return container_id, table_id


@pytest.fixture
def catalog() -> FakeCatalog:
    # Only leave-policy.pdf is cataloged as a file; the rest resolve to a folder or the bucket.
    return FakeCatalog(
        [BUCKET, f"{BUCKET}/hr/policies", f"{BUCKET}/hr/policies/leave-policy.pdf", f"{BUCKET}/clinical"]
    )


def answer_from(monkeypatch, catalog: FakeCatalog) -> FakeCatalog:
    """Answer the source's container, table and lineage calls from the fake catalog."""
    monkeypatch.setattr(
        OpenMetadata,
        "es_search_container_by_path",
        lambda _self, full_path, fields=None, **kwargs: catalog.es_search_container_by_path(
            full_path, fields, **kwargs
        ),
    )
    monkeypatch.setattr(
        OpenMetadata, "get_by_name", lambda _self, entity, fqn, *args, **kwargs: catalog.get_by_name(entity, fqn)
    )
    monkeypatch.setattr(
        OpenMetadata,
        "get_by_id",
        lambda _self, entity, entity_id, *args, **kwargs: catalog.get_by_id(entity, entity_id),
    )
    monkeypatch.setattr(
        OpenMetadata,
        "get_lineage_by_id",
        lambda _self, entity, entity_id, up_depth=1, down_depth=1: catalog.get_lineage_by_id(entity, entity_id),
    )
    monkeypatch.setattr(OpenMetadata, "delete_lineage_edge", lambda _self, edge, **_: catalog.delete_lineage_edge(edge))
    return catalog


@pytest.fixture
def catalog_backed(monkeypatch, catalog: FakeCatalog) -> FakeCatalog:
    return answer_from(monkeypatch, catalog)


def edges_by_namespace(
    source: PineconeSource, catalog: FakeCatalog, index: str = "om-test-dense"
) -> dict[str, dict[str, str]]:
    """Namespace -> source container path -> edge description."""
    tables_in(source, index)
    edges: dict[str, dict[str, str]] = {}
    for either in source.yield_external_table_lineage():
        assert either.right is not None, either.left
        edge = either.right.edge
        assert edge.lineageDetails.source == LineageSource.ExternalTableLineage
        namespace = next(
            fqn.rsplit(".", 1)[-1]
            for fqn, table in catalog.tables.items()
            if str(table.id.root) == str(edge.toEntity.id.root)
        )
        path = next(p for p, c in catalog.containers.items() if str(c.id) == str(edge.fromEntity.id.root))
        edges.setdefault(namespace, {})[path] = edge.lineageDetails.description
    return edges


class TestLineagePaths:
    def test_ancestor_paths_walk_up_to_the_bucket(self):
        assert ancestor_paths(f"{BUCKET}/hr/policies/leave-policy.pdf") == [
            f"{BUCKET}/hr/policies/leave-policy.pdf",
            f"{BUCKET}/hr/policies",
            f"{BUCKET}/hr",
            BUCKET,
        ]
        assert ancestor_paths("s3://bucket/folder/") == ["s3://bucket/folder", "s3://bucket"]

    @pytest.mark.parametrize("value", ["leave-policy.pdf", "doc-123", "s3://", ""])
    def test_values_without_a_location_have_no_ancestors(self, value):
        assert ancestor_paths(value) == []

    def test_source_uris_count_records_and_accept_lists(self):
        records = [
            PineconeRecord(id="a", metadata={"source_uri": "s3://b/x.pdf"}),
            PineconeRecord(id="b", metadata={"source_uri": " s3://b/x.pdf "}),
            PineconeRecord(id="c", metadata={"source_uri": ["s3://b/y.pdf", "s3://b/x.pdf"]}),
            PineconeRecord(id="d", metadata={"source_uri": 42}),
            PineconeRecord(id="e", metadata={}),
        ]
        assert source_uris(records, "source_uri") == {"s3://b/x.pdf": 3, "s3://b/y.pdf": 1}


class TestContainerResolver:
    def test_a_container_path_reaches_the_search_as_written(self, monkeypatch):
        queries = []
        monkeypatch.setattr(
            OpenMetadata,
            "_search_es_entity",
            lambda _self, entity_type, query_string, fields=None: queries.append(query_string),
        )
        path = "s3://acme-rag-raw/R&D/team#2/a+b c%?*.pdf"
        object.__new__(OpenMetadata).es_search_container_by_path(full_path=path)
        (query,) = queries
        assert parse_qs(urlsplit(query).query)["fieldValue"] == [path]

    def test_the_container_search_raises_only_when_asked(self, monkeypatch):
        def unavailable(_self, **_):
            raise RuntimeError("search unavailable")

        monkeypatch.setattr(OpenMetadata, "_search_es_entity", unavailable)
        metadata = object.__new__(OpenMetadata)
        assert metadata.es_search_container_by_path(full_path=f"{BUCKET}/hr") is None
        with pytest.raises(RuntimeError):
            metadata.es_search_container_by_path(full_path=f"{BUCKET}/hr", raise_on_error=True)

    def test_a_path_the_search_reads_as_a_wildcard_resolves_only_to_itself(self):
        catalog = FakeCatalog([BUCKET, f"{BUCKET}/hr", f"{BUCKET}/hr/faq1.pdf"])
        found = ContainerResolver(catalog).resolve(f"{BUCKET}/hr/faq?.pdf")
        assert found.full_path == f"{BUCKET}/hr"

    def test_a_path_two_storage_services_catalog_does_not_resolve(self):
        catalog = FakeCatalog([BUCKET, f"{BUCKET}/hr"], duplicated=(f"{BUCKET}/hr",))
        assert ContainerResolver(catalog).resolve(f"{BUCKET}/hr/policy.pdf") is None

    def test_a_cataloged_file_resolves_to_itself(self, catalog):
        found = ContainerResolver(catalog).resolve(f"{BUCKET}/hr/policies/leave-policy.pdf")
        assert found.full_path == f"{BUCKET}/hr/policies/leave-policy.pdf"
        assert found.fully_qualified_name == "s3_raw.acme-rag-raw/hr/policies/leave-policy.pdf"

    def test_an_uncataloged_file_rolls_up_to_its_nearest_folder_then_the_bucket(self, catalog):
        resolver = ContainerResolver(catalog)
        assert resolver.resolve(f"{BUCKET}/hr/policies/expenses.docx").full_path == f"{BUCKET}/hr/policies"
        assert resolver.resolve(f"{BUCKET}/readme.txt").full_path == BUCKET

    def test_hadoop_schemes_match_containers_recorded_as_s3(self, catalog):
        assert ContainerResolver(catalog).resolve("s3a://acme-rag-raw/clinical/sop-017.pdf").full_path == (
            f"{BUCKET}/clinical"
        )

    def test_locations_outside_any_ingested_storage_do_not_resolve(self, catalog):
        resolver = ContainerResolver(catalog)
        assert resolver.resolve("https://example.sharepoint.com/sites/hr/policy.docx") is None
        assert resolver.resolve("leave-policy.pdf") is None

    def test_folder_lookups_are_shared_between_files(self, catalog):
        resolver = ContainerResolver(catalog)
        resolver.resolve(f"{BUCKET}/hr/policies/expenses.docx")
        searches = len(catalog.searches)
        resolver.resolve(f"{BUCKET}/hr/policies/travel.docx")
        new_searches = catalog.searches[searches:]
        assert f"{BUCKET}/hr/policies" not in new_searches
        assert all(path.startswith(f"{BUCKET}/hr/policies/travel.docx") for path in new_searches)


class TestSourceLineage:
    def test_each_namespace_gets_an_edge_from_the_containers_its_records_cite(self, client, catalog_backed):
        source = build_source(client, sourceUriField="source_uri")
        edges = edges_by_namespace(source, catalog_backed)
        assert {namespace: set(paths) for namespace, paths in edges.items()} == {
            "hr-policies": {f"{BUCKET}/hr/policies/leave-policy.pdf", f"{BUCKET}/hr/policies"},
            "clinical-sops": {f"{BUCKET}/clinical"},
            "__default__": {BUCKET},
        }
        assert edges["hr-policies"][f"{BUCKET}/hr/policies/leave-policy.pdf"] == (
            f"Records in this namespace were embedded from `{BUCKET}/hr/policies/leave-policy.pdf` or a file "
            "under it, per their `source_uri` field."
        )

    def test_lineage_reads_past_the_schema_sample(self, client, catalog_backed, pinecone):
        pinecone.records[DENSE_HOST]["bulk"] = {
            f"r{n:03d}": {"source_uri": f"{BUCKET}/clinical/doc-{n % 3}.pdf"} for n in range(150)
        }
        source = build_source(client, sourceUriField="source_uri", sampleSize=2, lineageRecordLimit=120)
        edges = edges_by_namespace(source, catalog_backed)
        assert set(edges["bulk"]) == {f"{BUCKET}/clinical"}
        bulk_lists = [
            call[2]["limit"] for call in pinecone.calls_to("GET", "/vectors/list") if call[2]["namespace"] == ["bulk"]
        ]
        assert bulk_lists == [["100"], ["20"]]

    def test_unresolved_sources_produce_no_edge(self, client, catalog_backed, pinecone):
        pinecone.records[DENSE_HOST]["sharepoint"] = {
            "doc#0": {"source_uri": "https://example.sharepoint.com/sites/hr/policy.docx"}
        }
        assert "sharepoint" not in edges_by_namespace(build_source(client, sourceUriField="source_uri"), catalog_backed)

    def test_edges_per_namespace_are_capped_at_the_most_cited(self, client, catalog_backed, monkeypatch):
        monkeypatch.setattr(pinecone_lineage, "MAX_SOURCES_PER_NAMESPACE", 1)
        edges = edges_by_namespace(build_source(client, sourceUriField="source_uri"), catalog_backed)
        assert list(edges["hr-policies"]) == [f"{BUCKET}/hr/policies/leave-policy.pdf"]

    def test_without_a_source_uri_field_there_is_no_lineage_and_no_extra_read(self, client, catalog_backed, pinecone):
        source = build_source(client)
        assert edges_by_namespace(source, catalog_backed) == {}
        assert catalog_backed.searches == []
        assert {call[2]["limit"][0] for call in pinecone.calls_to("GET", "/vectors/list")} == {"100"}


@pytest.fixture
def stale_catalog(monkeypatch) -> FakeCatalog:
    catalog = FakeCatalog(
        [
            BUCKET,
            f"{BUCKET}/hr/policies",
            f"{BUCKET}/hr/policies/leave-policy.pdf",
            f"{BUCKET}/clinical",
            f"{BUCKET}/hr/retired.pdf",
            "s3://other-bucket/docs",
        ],
        unsearchable=("s3://other-bucket/docs",),
    )
    return answer_from(monkeypatch, catalog)


def run_lineage(client: PineconeClient, catalog: FakeCatalog) -> dict[str, dict[str, str]]:
    return edges_by_namespace(build_source(client, sourceUriField="source_uri"), catalog)


class TestLineageFailures:
    def test_a_failed_table_lookup_is_reported_and_the_other_namespaces_get_their_lineage(
        self, client, catalog_backed, monkeypatch
    ):
        source = build_source(client, sourceUriField="source_uri")
        tables_in(source, "om-test-dense")
        lookup = catalog_backed.get_by_name

        def failing(entity, name):
            if name.endswith("hr-policies"):
                raise RuntimeError("server unavailable")
            return lookup(entity, name)

        monkeypatch.setattr(catalog_backed, "get_by_name", failing)
        results = list(source.yield_external_table_lineage())
        assert [either.left.name for either in results if either.left] == [
            "local_pinecone.default.om-test-dense.hr-policies"
        ]
        assert any(either.right for either in results)


class TestStaleLineage:
    def test_a_failed_delete_is_reported_and_every_namespace_still_gets_its_lineage(
        self, client, stale_catalog, monkeypatch
    ):
        stale_catalog.earlier_edge("hr-policies", f"{BUCKET}/hr/retired.pdf")

        def connection_reset(edge):
            raise ConnectionError("connection reset by peer")

        monkeypatch.setattr(stale_catalog, "delete_lineage_edge", connection_reset)
        source = build_source(client, sourceUriField="source_uri")
        tables_in(source, "om-test-dense")
        results = list(source.yield_external_table_lineage())
        (failure,) = [either.left for either in results if either.left]
        assert "connection reset by peer" in failure.error
        drawn_into = {str(either.right.edge.toEntity.id.root) for either in results if either.right}
        assert drawn_into == {
            stale_catalog.table_id(namespace) for namespace in ("__default__", "clinical-sops", "hr-policies")
        }

    @pytest.mark.parametrize(("status", "reported"), [(403, True), (500, True), (404, False)])
    def test_a_delete_the_server_rejects_is_reported_and_a_missing_edge_is_not(
        self, client, stale_catalog, monkeypatch, status, reported
    ):
        stale_catalog.earlier_edge("hr-policies", f"{BUCKET}/hr/retired.pdf")
        monkeypatch.setattr(OpenMetadata, "delete_lineage_edge", REAL_DELETE_LINEAGE_EDGE)
        source = build_source(client, sourceUriField="source_uri")

        def answer(path):
            raise api_error(status)

        monkeypatch.setattr(source.metadata.client, "delete", answer)
        tables_in(source, "om-test-dense")
        results = list(source.yield_external_table_lineage())
        assert len([either for either in results if either.left]) == (1 if reported else 0)
        assert any(either.right for either in results)

    def test_an_edge_from_a_file_no_record_cites_is_removed(self, client, stale_catalog):
        retired = stale_catalog.earlier_edge("hr-policies", f"{BUCKET}/hr/retired.pdf")
        edges = run_lineage(client, stale_catalog)
        assert stale_catalog.deleted == [retired]
        assert set(edges["hr-policies"]) == {f"{BUCKET}/hr/policies/leave-policy.pdf", f"{BUCKET}/hr/policies"}

    def test_a_folder_edge_superseded_by_more_specific_containers_is_removed(self, client, stale_catalog):
        bucket_edge = stale_catalog.earlier_edge("hr-policies", BUCKET)
        run_lineage(client, stale_catalog)
        assert stale_catalog.deleted == [bucket_edge]

    def test_an_edge_from_a_container_past_the_cap_is_removed(self, client, stale_catalog, monkeypatch):
        monkeypatch.setattr(pinecone_lineage, "MAX_SOURCES_PER_NAMESPACE", 1)
        folder_edge = stale_catalog.earlier_edge("hr-policies", f"{BUCKET}/hr/policies")
        edges = run_lineage(client, stale_catalog)
        assert stale_catalog.deleted == [folder_edge]
        assert list(edges["hr-policies"]) == [f"{BUCKET}/hr/policies/leave-policy.pdf"]

    def test_a_current_edge_is_kept(self, client, stale_catalog):
        stale_catalog.earlier_edge("hr-policies", f"{BUCKET}/hr/policies/leave-policy.pdf")
        run_lineage(client, stale_catalog)
        assert stale_catalog.deleted == []

    def test_an_edge_whose_files_fail_to_resolve_is_kept(self, client, stale_catalog, pinecone):
        pinecone.records[DENSE_HOST]["elsewhere"] = {"doc#0": {"source_uri": "s3://other-bucket/docs/a.pdf"}}
        stale_catalog.earlier_edge("elsewhere", "s3://other-bucket/docs")
        edges = run_lineage(client, stale_catalog)
        assert stale_catalog.deleted == []
        assert "elsewhere" not in edges

    @pytest.mark.parametrize(
        ("source", "description"),
        [("Manual", None), ("ExternalTableLineage", "Loaded by the nightly sync job")],
    )
    def test_edges_drawn_by_others_are_never_removed(self, client, stale_catalog, source, description):
        stale_catalog.earlier_edge("hr-policies", f"{BUCKET}/hr/retired.pdf", source=source, description=description)
        run_lineage(client, stale_catalog)
        assert stale_catalog.deleted == []

    def test_a_failed_check_keeps_edges_and_the_run_going(self, client, stale_catalog, monkeypatch):
        stale_catalog.earlier_edge("hr-policies", f"{BUCKET}/hr/retired.pdf")

        def broken(*args, **kwargs):
            raise RuntimeError("lineage API unavailable")

        monkeypatch.setattr(OpenMetadata, "get_lineage_by_id", broken)
        edges = run_lineage(client, stale_catalog)
        assert stale_catalog.deleted == []
        assert "hr-policies" in edges

    def test_edges_are_kept_when_the_namespace_was_not_read_in_full(self, client, stale_catalog, pinecone):
        pinecone.records[DENSE_HOST]["bulk"] = {
            "a0": {"source_uri": f"{BUCKET}/clinical/x.pdf"},
            "a1": {"source_uri": f"{BUCKET}/clinical/y.pdf"},
            "a2": {"source_uri": f"{BUCKET}/clinical/z.pdf"},
            "z9": {"source_uri": f"{BUCKET}/hr/retired.pdf"},
        }
        stale_catalog.earlier_edge("bulk", f"{BUCKET}/hr/retired.pdf")
        source = build_source(client, sourceUriField="source_uri", sampleSize=1, lineageRecordLimit=3)
        edges = edges_by_namespace(source, stale_catalog)
        assert stale_catalog.deleted == []
        assert set(edges["bulk"]) == {f"{BUCKET}/clinical"}

    def test_a_pod_namespace_larger_than_one_query_keeps_its_edges(self, client, stale_catalog, pinecone):
        records = {f"r{i:04d}": {"source_uri": f"{BUCKET}/clinical/doc-{i}.pdf"} for i in range(1500)}
        records["z9999"] = {"source_uri": f"{BUCKET}/hr/retired.pdf"}
        pinecone.records[POD_HOST]["large"] = records
        stale_catalog.earlier_edge("large", f"{BUCKET}/hr/retired.pdf", index="legacy-pods")
        source = build_source(client, sourceUriField="source_uri", lineageRecordLimit=2000)
        edges = edges_by_namespace(source, stale_catalog, index="legacy-pods")
        assert stale_catalog.deleted == []
        assert set(edges["large"]) == {f"{BUCKET}/clinical"}

    def test_a_pod_namespace_that_outgrows_one_query_before_it_is_read_keeps_its_edges(
        self, client, stale_catalog, pinecone
    ):
        records = {f"r{i:04d}": {"source_uri": f"{BUCKET}/clinical/doc-{i}.pdf"} for i in range(985)}
        records.update({f"z{i}": {"source_uri": f"{BUCKET}/hr/retired.pdf"} for i in range(5)})
        pinecone.records[POD_HOST]["live"] = records
        stale_catalog.earlier_edge("live", f"{BUCKET}/hr/retired.pdf", index="legacy-pods")
        source = build_source(client, sourceUriField="source_uri", lineageRecordLimit=2000)
        source.get_schema_name_list()
        source.context.get().upsert("database_schema", "legacy-pods")
        tables = list(source.get_tables_name_and_type() or [])
        # Upserted after the listing counted 990 records, these push the z records past the query's top K.
        records.update({f"a{i:03d}": {"source_uri": f"{BUCKET}/clinical/new-{i}.pdf"} for i in range(20)})
        for table in tables:
            list(source.yield_table(table))
        list(source.yield_external_table_lineage())
        assert stale_catalog.deleted == []

    def test_a_file_whose_search_fails_does_not_fall_back_to_its_folder(self, client, pinecone, monkeypatch):
        leave = f"{BUCKET}/hr/policies/leave-policy.pdf"
        catalog = answer_from(monkeypatch, FakeCatalog([BUCKET, f"{BUCKET}/hr/policies", leave], failing=(leave,)))
        pinecone.records[DENSE_HOST]["solo"] = {"doc#0": {"source_uri": leave}}
        edges = run_lineage(client, catalog)
        assert "solo" not in edges

    def test_an_edge_from_a_file_the_search_missed_is_kept(self, client, monkeypatch):
        leave = f"{BUCKET}/hr/policies/leave-policy.pdf"
        catalog = answer_from(
            monkeypatch,
            FakeCatalog([BUCKET, f"{BUCKET}/hr/policies", leave, f"{BUCKET}/clinical"], unsearchable=(leave,)),
        )
        catalog.earlier_edge("hr-policies", leave)
        run_lineage(client, catalog)
        assert catalog.deleted == []

    def test_a_failed_search_keeps_the_edges_under_the_file(self, client, monkeypatch):
        leave = f"{BUCKET}/hr/policies/leave-policy.pdf"
        catalog = answer_from(
            monkeypatch, FakeCatalog([BUCKET, f"{BUCKET}/hr/policies", leave, f"{BUCKET}/clinical"], failing=(leave,))
        )
        catalog.earlier_edge("hr-policies", leave)
        edges = run_lineage(client, catalog)
        assert catalog.deleted == []
        assert leave not in edges["hr-policies"]

    def test_a_sibling_folder_with_a_common_prefix_is_not_under_the_container(self):
        sibling = SourceContainer(id="c1", fully_qualified_name="s3_raw.b.hr-old", full_path="s3://b/hr-old")
        sources = NamespaceSources(resolved={"s3://b/hr-old/x.pdf": sibling})
        assert is_stale("c2", "s3://b/hr", sources)
        assert not is_stale("c2", "s3://b/hr", NamespaceSources(unresolved={"s3://b/hr/x.pdf": 1}))
