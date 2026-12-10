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
"""Database context reuse between sampler setup and ORM construction."""

import gc
import json
from types import SimpleNamespace
from urllib.parse import parse_qs, urlsplit
from uuid import uuid4
from weakref import ref

import pytest
from requests import Response
from sqlalchemy import select
from sqlalchemy.dialects.mysql import dialect

from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import OpenMetadataConnection
from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
    DatabaseServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
from metadata.ingestion.ometa.client import APIError
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.mixins.sqalchemy.sqa_mixin import SQAInterfaceMixin
from metadata.profiler.api.models import ProfilerProcessorConfig
from metadata.profiler.orm.converter.base import get_orm_database
from metadata.sampler.entity_adapters import TableAdapter
from metadata.utils.profiler_utils import _get_database_cached, database_entities_cache


class EqualClient(OpenMetadata):
    def __eq__(self, other):
        return isinstance(other, OpenMetadata)

    def __hash__(self):
        return 1


@pytest.fixture
def catalog_client(monkeypatch):
    clients = []
    database_entities_cache.clear()

    def create(databases, database_status=200, client_type=OpenMetadata):
        client = client_type(
            OpenMetadataConnection(
                hostPort="http://catalog.invalid/api",
                authProvider="openmetadata",
                securityConfig={"jwtToken": "test-token"},
                enableVersionValidation=False,
            ),
            additional_client_config_arguments={"retry": 0},
        )
        service = DatabaseService(id=uuid4(), name="fixture", serviceType="Databricks")
        service_ref = {"id": service.id, "type": "databaseService"}
        entities = {f"/services/databaseServices/{service.id.root}": service}
        tables = []
        for database_id, database_name in databases:
            database = Database(id=database_id, name=database_name, service=service_ref)
            database_ref = {"id": database.id, "type": "database"}
            schema = DatabaseSchema(id=uuid4(), name="shared.schema", database=database_ref, service=service_ref)
            entities[f"/databases/{database.id.root}"] = database
            entities[f"/databaseSchemas/{schema.id.root}"] = schema
            tables.append(
                Table(
                    id=uuid4(),
                    name="orders",
                    serviceType="Databricks",
                    service=service_ref,
                    database=database_ref,
                    databaseSchema={"id": schema.id, "type": "databaseSchema"},
                    columns=[{"name": "id", "dataType": "INT"}],
                )
            )
        requests = []

        def request(method, url, **_):
            parsed = urlsplit(url)
            path = parsed.path.removeprefix("/api/v1")
            requests.append((method, path, parse_qs(parsed.query)))
            response = Response()
            response.status_code = database_status if path.startswith("/databases/") else 200
            response.url = url
            response._content = (
                entities[path].model_dump_json().encode()
                if response.status_code == 200
                else json.dumps({"code": response.status_code, "message": "Fixture database is unavailable"}).encode()
            )
            return response

        monkeypatch.setattr(client.client._session, "request", request)
        clients.append(ref(client))
        return client, tables, requests

    yield create
    for client_ref in clients:
        client = client_ref()
        if client is not None:
            client.close()
    database_entities_cache.clear()


def sampler_config():
    return OpenMetadataWorkflowConfig.model_validate(
        {
            "source": {
                "type": "databricks",
                "serviceName": "fixture",
                "serviceConnection": {
                    "config": {
                        "type": "Databricks",
                        "hostPort": "warehouse.invalid",
                        "httpPath": "fixture",
                        "authType": {"token": "test-token"},
                    }
                },
                "sourceConfig": {"config": {"type": "AutoClassification"}},
            },
            "workflowConfig": {"openMetadataServerConfig": {"hostPort": "http://catalog.invalid/api"}},
        }
    )


def test_sampler_context_reuses_database_names_for_distinct_catalogs(catalog_client):
    client, tables, requests = catalog_client([(uuid4(), "Catalog.A"), (uuid4(), "Catalog B")])
    config = sampler_config()
    models = []
    catalogs = []
    for table in tables:
        kwargs = TableAdapter().build_sampler_kwargs(
            config, client, table, ProfilerProcessorConfig(), DatabaseServiceAutoClassificationPipeline()
        )
        catalogs.append(kwargs["service_connection_config"].catalog)
        models.append(SQAInterfaceMixin().build_table_orm(table, kwargs["service_connection_config"], client))

    database_requests = [query for _, path, query in requests if path.startswith("/databases/")]
    assert database_requests == [{"fields": ["databaseProfilerConfig"]}] * 2
    assert catalogs == ["Catalog.A", "Catalog B"]
    assert [model.__name__ for model in models] == ["Catalog_A_shared_schema_orders", "Catalog B_shared_schema_orders"]
    assert [str(select(model).compile(dialect=dialect())) for model in models] == [
        "SELECT `shared.schema`.orders.id \nFROM `shared.schema`.orders"
    ] * 2
    schema_requests = [query for _, path, query in requests if path.startswith("/databaseSchemas/")]
    assert schema_requests == [
        {"fields": ["databaseSchemaProfilerConfig"]},
        {},
        {"fields": ["databaseSchemaProfilerConfig"]},
        {},
    ]


def test_database_cache_miss_uses_strict_request_without_populating(catalog_client):
    client, (table,), requests = catalog_client([(uuid4(), "Catalog.A")])

    assert get_orm_database(table, client) == "Catalog.A"
    assert get_orm_database(table, client) == "Catalog.A"

    assert [query for _, _, query in requests] == [{}, {}]
    assert len(database_entities_cache) == 0


def test_database_context_is_reused_by_later_sampler_setup(catalog_client):
    client, (table,), requests = catalog_client([(uuid4(), "Catalog.A")])

    first = _get_database_cached(table.database.id, client)
    second = _get_database_cached(table.database.id, client)

    assert first == second
    assert first.name.root == "Catalog.A"
    assert [query for _, _, query in requests] == [{"fields": ["databaseProfilerConfig"]}]


def test_missing_database_context_is_not_cached(catalog_client):
    client, (table,), requests = catalog_client([(uuid4(), "Catalog.A")], database_status=404)

    assert _get_database_cached(table.database.id, client) is None
    with pytest.raises(APIError) as failure:
        get_orm_database(table, client)

    assert failure.value.code == 404
    assert [query for _, _, query in requests] == [{"fields": ["databaseProfilerConfig"]}, {}]
    assert len(database_entities_cache) == 0


@pytest.mark.parametrize("status", [403, 404])
def test_database_cache_miss_preserves_strict_api_failure(catalog_client, status):
    client, (table,), requests = catalog_client([(uuid4(), "Catalog.A")], database_status=status)

    with pytest.raises(APIError) as failure:
        get_orm_database(table, client)

    assert failure.value.code == status
    assert [query for _, _, query in requests] == [{}]
    assert len(database_entities_cache) == 0


@pytest.mark.parametrize("client_type", [OpenMetadata, EqualClient])
def test_database_context_is_isolated_between_clients(catalog_client, client_type):
    database_id = uuid4()
    first, (first_table,), first_requests = catalog_client([(database_id, "First Catalog")], client_type=client_type)
    second, (second_table,), second_requests = catalog_client(
        [(database_id, "Second Catalog")], client_type=client_type
    )
    _get_database_cached(first_table.database.id, first)

    assert get_orm_database(second_table, second) == "Second Catalog"
    assert second_requests == [("GET", f"/databases/{database_id}", {})]

    assert _get_database_cached(second_table.database.id, second).name.root == "Second Catalog"
    assert get_orm_database(first_table, first) == "First Catalog"
    assert get_orm_database(second_table, second) == "Second Catalog"
    assert len(first_requests) == 1
    assert len(second_requests) == 2


@pytest.mark.parametrize("invalid_entry", ["empty_name", "different_id", "wrong_type"])
def test_unusable_database_cache_entry_falls_back_to_strict_get(catalog_client, invalid_entry):
    client, (table,), requests = catalog_client([(uuid4(), "Catalog.A")])
    database = _get_database_cached(table.database.id, client)
    requests.clear()
    invalid = {
        "empty_name": database.model_copy(update={"name": database.name.model_copy(update={"root": ""})}),
        "different_id": database.model_copy(update={"id": database.id.model_copy(update={"root": uuid4()})}),
        "wrong_type": "Catalog.A",
    }[invalid_entry]
    database_entities_cache.put((id(client), ref(client), table.database.id.root), invalid)

    assert get_orm_database(table, client) == "Catalog.A"
    assert [query for _, _, query in requests] == [{}]


def test_evicted_database_falls_back_to_strict_get(catalog_client, monkeypatch):
    client, tables, requests = catalog_client([(uuid4(), "Catalog.A"), (uuid4(), "Catalog B")])
    monkeypatch.setattr(database_entities_cache, "capacity", 1)
    for table in tables:
        _get_database_cached(table.database.id, client)
    requests.clear()

    assert get_orm_database(tables[0], client) == "Catalog.A"
    assert [query for _, _, query in requests] == [{}]
    assert len(database_entities_cache) == 1


def test_database_cache_does_not_retain_the_client(catalog_client):
    client, (table,), _ = catalog_client([(uuid4(), "Catalog.A")])
    _get_database_cached(table.database.id, client)
    client_ref = ref(client)
    assert len(database_entities_cache) == 1

    client.close()
    del client
    gc.collect()

    assert client_ref() is None
    assert len(database_entities_cache) == 1


def test_lightweight_client_without_weak_references_uses_strict_lookup(catalog_client):
    real_client, (table,), requests = catalog_client([(uuid4(), "Catalog.A")])
    client = SimpleNamespace(get_by_id=real_client.get_by_id)

    assert _get_database_cached(table.database.id, client).name.root == "Catalog.A"
    assert get_orm_database(table, client) == "Catalog.A"
    assert [query for _, _, query in requests] == [{"fields": ["databaseProfilerConfig"]}, {}]
    assert len(database_entities_cache) == 0


def test_retired_client_cannot_match_a_recycled_identity(catalog_client):
    client, (table,), requests = catalog_client([(uuid4(), "Catalog.A")], client_type=EqualClient)
    retired = EqualClient.__new__(EqualClient)
    retired_ref = ref(retired)
    stale = Database(id=table.database.id, name="Retired Catalog", service=table.service)
    database_entities_cache.put((id(client), retired_ref, table.database.id.root), stale)
    del retired
    gc.collect()
    assert retired_ref() is None

    assert get_orm_database(table, client) == "Catalog.A"
    assert [query for _, _, query in requests] == [{}]


@pytest.mark.parametrize("missing_reference", [False, True])
def test_database_reference_requires_an_id_before_cache_lookup(catalog_client, missing_reference):
    client, (table,), requests = catalog_client([(uuid4(), "Catalog.A")])
    _get_database_cached(table.database.id, client)
    requests.clear()
    if missing_reference:
        table.database = None
        message = "Table database must be set"
    else:
        table.database.id = None
        message = "Table database must include an id"

    with pytest.raises(ValueError, match=message):
        get_orm_database(table, client)

    assert requests == []
