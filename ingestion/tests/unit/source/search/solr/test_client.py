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
"""Unit tests for the Solr HTTP client."""

import json
from unittest.mock import MagicMock

import pytest
import requests

from metadata.ingestion.source.search.solr.client import SolrClient


def _client() -> SolrClient:
    client = SolrClient(base_url="http://localhost:8983/solr/")
    client.session = MagicMock()
    return client


def _response(payload: dict):
    response = MagicMock()
    response.json.return_value = payload
    return response


def test_base_url_trailing_slash_is_stripped():
    client = SolrClient(base_url="http://localhost:8983/solr/")
    assert client.base_url == "http://localhost:8983/solr"


def test_client_cert_is_applied_to_session():
    client = SolrClient(
        base_url="https://localhost:8983/solr",
        cert=("/tmp/cert.pem", "/tmp/key.pem"),
    )
    assert client.session.cert == ("/tmp/cert.pem", "/tmp/key.pem")


def test_no_client_cert_leaves_session_cert_unset():
    client = SolrClient(base_url="https://localhost:8983/solr")
    assert not client.session.cert


def _solr(routes: dict) -> tuple[SolrClient, list[str]]:
    """A real SolrClient whose HTTP layer answers from ``routes`` (path[?ACTION] -> JSON or HTTP status)."""
    client = SolrClient(base_url="http://localhost:8983/solr")
    calls: list[str] = []

    def get(url, params=None, timeout=None):
        action = (params or {}).get("action")
        key = url.split("/solr/", 1)[1] + (f"?{action}" if action else "")
        calls.append(key)
        answer = routes[key]
        response = requests.Response()
        response.url = url
        response.status_code = answer if isinstance(answer, int) else 200
        if not isinstance(answer, int):
            response._content = json.dumps(answer).encode()
        return response

    client.session.get = get
    return client, calls


def test_list_collections_on_solrcloud_uses_collections_api():
    client, calls = _solr(
        {"admin/info/system": {"mode": "solrcloud"}, "admin/collections?LIST": {"collections": ["books", "films"]}}
    )

    assert client.list_collections() == ["books", "films"]
    assert "admin/cores?STATUS" not in calls


def test_list_collections_on_standalone_uses_cores_api():
    client, calls = _solr(
        {"admin/info/system": {"mode": "std"}, "admin/cores?STATUS": {"status": {"core1": {}, "core2": {}}}}
    )

    assert client.list_collections() == ["core1", "core2"]
    assert "admin/collections?LIST" not in calls


def test_list_collections_on_solrcloud_raises_instead_of_listing_replica_cores():
    client, calls = _solr(
        {
            "admin/info/system": {"mode": "solrcloud"},
            "admin/collections?LIST": 403,
            "admin/cores?STATUS": {"status": {"books_shard1_replica_n1": {}}},
        }
    )

    with pytest.raises(requests.HTTPError):
        client.list_collections()
    assert "admin/cores?STATUS" not in calls


def test_list_collections_on_empty_solrcloud_returns_no_cores():
    client, calls = _solr(
        {
            "admin/info/system": {"mode": "solrcloud"},
            "admin/collections?LIST": {"collections": []},
            "admin/cores?STATUS": {"status": {"stray_core": {}}},
        }
    )

    assert client.list_collections() == []
    assert "admin/cores?STATUS" not in calls


def test_get_cluster_status_returns_cluster_section():
    cluster = {"collections": {"books": {"shards": {}}}, "aliases": {"catalog": "books"}}
    client, _ = _solr({"admin/collections?CLUSTERSTATUS": {"cluster": cluster}})

    assert client.get_cluster_status() == cluster


def test_get_schema_returns_schema_section():
    client = _client()
    client.session.get.return_value = _response({"schema": {"fields": [{"name": "id"}]}})

    assert client.get_schema("books") == {"fields": [{"name": "id"}]}


def test_get_sample_documents_returns_docs():
    client = _client()
    client.session.get.return_value = _response({"response": {"docs": [{"id": "1"}, {"id": "2"}]}})

    assert client.get_sample_documents("books", size=2) == [{"id": "1"}, {"id": "2"}]
