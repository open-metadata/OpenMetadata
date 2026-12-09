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
"""Test the Solr source and schema parser."""

import json
from unittest.mock import MagicMock, patch

import pytest
import requests

from metadata.generated.schema.api.data.createSearchIndex import (
    CreateSearchIndexRequest,
)
from metadata.generated.schema.entity.data.searchIndex import DataType, SearchIndexField
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.ingestion.source.search.solr.client import SolrClient
from metadata.ingestion.source.search.solr.metadata import SolrSource
from metadata.ingestion.source.search.solr.parser import (
    build_solr_index_settings,
    parse_solr_schema,
)

MOCK_SOLR_CONFIG = {
    "source": {
        "type": "solr",
        "serviceName": "local_solr",
        "serviceConnection": {
            "config": {
                "type": "Solr",
                "hostPort": "http://localhost:8983/solr",
                "username": "admin",
                "password": "admin",
            }
        },
        "sourceConfig": {"config": {"type": "SearchMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {
                "jwtToken": "eyJraWQiOiJHYjM4OWEtOWY3Ni1nZGpzLWE5MmotMDI0MmJrOTQzNTYiLCJ0eXAiOiJKV1QiLCJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJhZG1pbiIsImlzQm90IjpmYWxzZSwiaXNzIjoib3Blbi1tZXRhZGF0YS5vcmciLCJpYXQiOjE2NjM5Mzg0NjIsImVtYWlsIjoiYWRtaW5Ab3Blbm1ldGFkYXRhLm9yZyJ9.tS8um_5DKu7HgzGBzS1VTA5uUjKWOCU0B_j08WXBiEC0mr0zNREkqVfwFDD-d24HlNEbrqioLsBuFRiwIWKc1m_ZlVQbG7P36RUxhuv2vbSp80FKyNM-Tj93FDzq91jsyNmsQhyNv_fNr3TXfzzSPjHt8Go0FMMP66weoKMgW2PbXlhVKwEuXUHyakLLzewm9UMeQaEiRzhiTMU3UkLXcKbYEJJvfNFcLwSl9W8JCO_l0Yj3ud-qt_nQYEZwqW6u5nfdQllN133iikV4fM5QZsMCnm8Rq1mvLR0y9bmJiD7fwM1tmJ791TUWqmKaTnP49U493VanKpUAfzIiOiIbhg"
            },
        }
    },
}

MOCK_SCHEMA = {
    "name": "books",
    "fieldTypes": [
        {"name": "string", "class": "solr.StrField"},
        {"name": "text_general", "class": "solr.TextField"},
        {"name": "pint", "class": "solr.IntPointField"},
        {"name": "pdate", "class": "solr.DatePointField"},
        {"name": "boolean", "class": "solr.BoolField"},
    ],
    "fields": [
        {"name": "id", "type": "string"},
        {"name": "title", "type": "text_general"},
        {"name": "pages", "type": "pint"},
        {"name": "published", "type": "pdate"},
        {"name": "in_stock", "type": "boolean"},
        {"name": "mystery", "type": "unknown_type"},
    ],
    "dynamicFields": [
        {"name": "*_s", "type": "string"},
    ],
}


def test_parse_solr_schema_maps_field_types():
    fields = parse_solr_schema(MOCK_SCHEMA)
    by_name = {field.name.root: field for field in fields}

    assert by_name["id"].dataType == DataType.KEYWORD
    assert by_name["title"].dataType == DataType.TEXT
    assert by_name["pages"].dataType == DataType.INTEGER
    assert by_name["published"].dataType == DataType.DATETIME
    assert by_name["in_stock"].dataType == DataType.BOOLEAN
    # Unmapped field type is reported as UNKNOWN, not dropped.
    assert by_name["mystery"].dataType == DataType.UNKNOWN
    # Dynamic fields are included under their glob name.
    assert by_name["*_s"].dataType == DataType.KEYWORD
    assert by_name["id"].dataTypeDisplay == "string"


def test_parse_solr_schema_empty():
    assert parse_solr_schema(None) == []
    assert parse_solr_schema({}) == []


@pytest.fixture
def solr_source() -> SolrSource:
    with patch("metadata.ingestion.source.search.search_service.SearchServiceSource.test_connection"):
        config = OpenMetadataWorkflowConfig.model_validate(MOCK_SOLR_CONFIG)
        source = SolrSource.create(
            MOCK_SOLR_CONFIG["source"],
            config.workflowConfig.openMetadataServerConfig,
        )
    source.context.get().__dict__["search_service"] = "local_solr"
    return source


CLUSTER_STATUS = {
    "collections": {
        "books": {
            "shards": {"shard1": {}, "shard2": {}},
            "replicationFactor": 1,
            "configName": "_default",
            "router": {"name": "compositeId"},
            "health": "GREEN",
        },
        "movies": {"shards": {"shard1": {}}},
    },
    "aliases": {"catalog": "books,movies", "other": "movies"},
}


def _solr_http(routes: dict) -> SolrClient:
    """A real SolrClient whose HTTP layer answers from ``routes`` (path[?ACTION] -> JSON or HTTP status)."""
    client = SolrClient(base_url="http://localhost:8983/solr")

    def get(url, params=None, timeout=None):
        action = (params or {}).get("action")
        answer = routes[url.split("/solr/", 1)[1] + (f"?{action}" if action else "")]
        response = requests.Response()
        response.url = url
        response.status_code = answer if isinstance(answer, int) else 200
        if not isinstance(answer, int):
            response._content = json.dumps(answer).encode()
        return response

    client.session.get = get
    return client


def test_get_search_index_list_on_solrcloud_reads_collections_and_aliases(solr_source):
    solr_source.client = _solr_http(
        {"admin/info/system": {"mode": "solrcloud"}, "admin/collections?CLUSTERSTATUS": {"cluster": CLUSTER_STATUS}}
    )

    indexes = list(solr_source.get_search_index_list())

    assert [index["name"] for index in indexes] == ["books", "movies"]
    assert indexes[0]["aliases"] == ["catalog"]
    assert indexes[1]["aliases"] == ["catalog", "other"]


def test_get_search_index_list_on_standalone_lists_cores(solr_source):
    solr_source.client = _solr_http(
        {"admin/info/system": {"mode": "std"}, "admin/cores?STATUS": {"status": {"products": {}}}}
    )

    assert list(solr_source.get_search_index_list()) == [{"name": "products", "mode": "std"}]


def test_get_search_index_list_fails_when_solrcloud_listing_is_forbidden(solr_source):
    solr_source.client = _solr_http(
        {"admin/info/system": {"mode": "solrcloud"}, "admin/collections?CLUSTERSTATUS": 403}
    )

    with pytest.raises(requests.HTTPError):
        list(solr_source.get_search_index_list())


def test_yield_search_index_reports_schema_failure_and_keeps_index(solr_source):
    solr_source.client = MagicMock()
    solr_source.client.get_schema.side_effect = Exception("boom")

    [result] = list(solr_source.yield_search_index({"name": "movies"}))

    assert "movies" in result.left.error
    assert "local_solr.movies" in solr_source.index_source_state


def test_yield_search_index_builds_request_with_settings(solr_source):
    solr_source.client = MagicMock()
    solr_source.client.get_schema.return_value = {**MOCK_SCHEMA, "uniqueKey": "id"}
    details = {
        "name": "books",
        "mode": "solrcloud",
        "collection": CLUSTER_STATUS["collections"]["books"],
        "aliases": ["catalog"],
    }

    result = next(solr_source.yield_search_index(details)).right

    assert isinstance(result, CreateSearchIndexRequest)
    assert result.name.root == "books"
    assert result.service.root == "local_solr"
    assert SearchIndexField(name="id", dataType=DataType.KEYWORD, dataTypeDisplay="string") in result.fields
    assert result.searchIndexSettings.root == {
        "mode": "solrcloud",
        "uniqueKey": "id",
        "schemaName": "books",
        "numShards": "2",
        "replicationFactor": "1",
        "configName": "_default",
        "router": "compositeId",
        "aliases": "catalog",
    }


def test_build_solr_index_settings_leaves_out_run_to_run_values():
    settings = build_solr_index_settings({"collection": CLUSTER_STATUS["collections"]["books"]}, {})

    assert "health" not in settings


def test_sample_data_is_attached_to_the_index_being_processed(solr_source):
    solr_source.client = MagicMock()
    solr_source.client.get_sample_documents.return_value = [{"id": "m1"}]
    solr_source.context.get().__dict__["search_index"] = "books"  # left over from the previous index
    solr_source.metadata = MagicMock()
    solr_source.metadata.get_by_name.return_value = None

    list(solr_source.yield_search_index_sample_data({"name": "movies"}))

    assert solr_source.metadata.get_by_name.call_args.kwargs["fqn"] == "local_solr.movies"


def test_parse_solr_schema_maps_sortable_text_and_rank_fields():
    schema = {
        "fieldTypes": [
            {"name": "text_gen_sort", "class": "solr.SortableTextField"},
            {"name": "rank", "class": "solr.RankField"},
        ],
        "fields": [{"name": "name_sort", "type": "text_gen_sort"}, {"name": "popularity", "type": "rank"}],
    }

    assert [field.dataType for field in parse_solr_schema(schema)] == [DataType.TEXT, DataType.RANK_FEATURE]
