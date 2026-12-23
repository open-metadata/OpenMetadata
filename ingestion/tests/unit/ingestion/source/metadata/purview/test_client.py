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

import copy
import json
from unittest.mock import MagicMock, patch
from urllib.parse import urlsplit

import pytest
import requests

from metadata.generated.schema.entity.services.connections.metadata.purviewConnection import PurviewConnection
from metadata.ingestion.source.metadata.purview.client import (
    DATA_QUALITY_API_VERSION,
    UNIFIED_API_VERSION,
    PurviewApiError,
    PurviewClient,
    PurviewHttpClient,
    build_authenticator,
)
from metadata.ingestion.source.metadata.purview.known_sources import KNOWN_SOURCES
from metadata.ingestion.source.metadata.purview.models import ClassicEntity, UnifiedAsset, UnifiedDomain

from . import real_payloads  # noqa: TID252


def response(status: int, payload=None, headers=None) -> requests.Response:
    result = requests.Response()
    result.status_code = status
    result._content = json.dumps(payload).encode() if payload is not None else b""
    result.headers.update(headers or {})
    return result


def connection(**overrides) -> PurviewConnection:
    values = {
        "accountName": "catalog",
        "tenantId": "tenant",
        "clientId": "client",
        "authType": {"clientSecret": "secret"},
        "assetMappings": [
            {
                "purviewType": "azure_sql_table",
                "targetEntity": "Table",
                "serviceName": "sql",
                "qualifiedNamePattern": "(?P<qualified>.*)",
                "targetFqnTemplate": "{service}.{qualified}",
            }
        ],
    }
    return PurviewConnection(**{**values, **overrides})


def test_retries_throttled_read_and_uses_retry_after():
    authenticator = MagicMock()
    authenticator.get_token.return_value = ("token", 3600)
    sleeps = []
    client = PurviewHttpClient("https://api.purview-service.microsoft.com", authenticator, 30, 2, sleeps.append)
    client.session.request = MagicMock(
        side_effect=[response(429, {"error": "throttled"}, {"Retry-After": "7"}), response(200, {"value": []})]
    )

    assert client.get("/datagovernance/catalog/terms") == {"value": []}
    assert sleeps == [7]
    assert client.session.request.call_count == 2
    assert client.session.request.call_args.kwargs["headers"]["Authorization"] == "Bearer token"


def test_continuation_url_cannot_change_origin():
    client = PurviewHttpClient("https://api.purview-service.microsoft.com", MagicMock(), 30, 0)

    with pytest.raises(PurviewApiError, match="different origin"):
        client.continuation_path("https://attacker.example/datagovernance/catalog/terms?skipToken=abc")


def test_unified_offset_and_token_pagination():
    client = PurviewClient.__new__(PurviewClient)
    client.connection = connection()
    client.catalog = MagicMock()
    client.catalog.get.side_effect = [{"value": [{"id": "1", "name": "Finance"}]}]

    domains = list(client._iter_catalog("businessdomains", UnifiedDomain, token="$skipToken", page_size=1))

    assert [domain.name for domain in domains] == ["Finance"]
    assert client.catalog.get.call_count == 1

    client.catalog.get.reset_mock()
    client.catalog.get.side_effect = [
        {"values": [{"id": "policy-1"}], "skipToken": "next"},
        {"values": [{"id": "policy-2"}]},
    ]
    policies = list(client.iter_policies())
    assert [policy["id"] for policy in policies] == ["policy-1", "policy-2"]
    assert client.catalog.get.call_args.kwargs["params"] == {
        "api-version": UNIFIED_API_VERSION,
        "skipToken": "next",
    }


def test_classic_search_filters_to_mapped_types_and_batches_bulk_reads():
    client = PurviewClient.__new__(PurviewClient)
    client.connection = connection()
    client.data_map = MagicMock()
    client.data_map.post.side_effect = [
        {
            "value": [
                {
                    "id": "asset-1",
                    "endorsement": ["Certified"],
                    "contact": [{"id": "owner", "info": "owner@example.com", "contactType": "Owner"}],
                }
            ],
            "continuationToken": "next",
        },
        {"value": [{"id": "asset-2"}]},
    ]
    client.data_map.get.side_effect = [
        {"entities": [{"guid": "asset-1", "typeName": "azure_sql_table", "attributes": {"qualifiedName": "qn-1"}}]},
        {"entities": [{"guid": "asset-2", "typeName": "azure_sql_table", "attributes": {"qualifiedName": "qn-2"}}]},
    ]

    assets = list(client.iter_classic_entities())

    assert [asset.guid for asset in assets] == ["asset-1", "asset-2"]
    assert assets[0].endorsement == ["Certified"]
    assert assets[0].contact[0].description == "owner@example.com"
    first_body = client.data_map.post.call_args_list[0].args[1]
    assert first_body["filter"] == {
        "and": [{"or": [{"entityType": entity_type} for entity_type in sorted(KNOWN_SOURCES)]}]
    }
    assert client.data_map.post.call_args_list[0].kwargs["params"] == {"api-version": "2023-09-01"}
    assert client.data_map.post.call_args_list[1].args[1]["continuationToken"] == "next"
    assert ("minExtInfo", "true") in client.data_map.get.call_args.kwargs["params"]


def test_both_catalogs_disabled_fail_before_authentication():
    with pytest.raises(ValueError, match="At least one"):
        PurviewClient(connection(enableClassicCatalog=False, enableUnifiedCatalog=False))


@pytest.mark.parametrize(
    ("classic", "unified"),
    [(True, False), (False, True), (True, True)],
)
def test_each_enabled_catalog_combination_is_accepted(classic, unified):
    with patch(
        "metadata.ingestion.source.metadata.purview.client.build_authenticator",
        return_value=MagicMock(),
    ):
        client = PurviewClient(connection(enableClassicCatalog=classic, enableUnifiedCatalog=unified))
        client.close()


def test_unified_asset_discards_technical_response_fields():
    asset = UnifiedAsset.model_validate(
        {
            "id": "asset",
            "name": "orders",
            "description": "Curated",
            "type": "AzureSqlTable",
            "typeProperties": {"databaseName": "db", "schemaName": "dbo"},
            "schema": [{"name": "id", "type": "nvarchar", "description": "technical"}],
        }
    )

    assert asset.description == "Curated"
    assert "typeProperties" not in asset.model_dump()
    assert "schema" not in asset.model_dump()


@pytest.mark.parametrize("status", [401, 403, 404])
def test_client_errors_fail_at_once_and_mark_the_api_unavailable(status):
    authenticator = MagicMock()
    authenticator.get_token.return_value = ("token", 3600)
    sleeps = []
    client = PurviewHttpClient("https://api.purview-service.microsoft.com", authenticator, 30, 3, sleeps.append)
    client.session.request = MagicMock(return_value=response(status, {"error": "denied"}))

    with pytest.raises(PurviewApiError) as raised:
        client.get("/datagovernance/dataaccess/dataProducts/p/policySets/effective")

    assert raised.value.status_code == status
    assert raised.value.unavailable is True
    assert client.session.request.call_count == 1
    assert sleeps == []


def test_server_errors_after_retries_are_not_treated_as_unavailable():
    authenticator = MagicMock()
    authenticator.get_token.return_value = ("token", 3600)
    client = PurviewHttpClient("https://api.purview-service.microsoft.com", authenticator, 30, 1, lambda _: None)
    client.session.request = MagicMock(return_value=response(500, {"error": "boom"}))

    with pytest.raises(PurviewApiError) as raised:
        client.get("/datagovernance/quality/business-domains/d/data-products/p/data-assets/a/rules")

    assert raised.value.unavailable is False


def test_quality_rules_page_by_next_link_under_the_quality_api():
    client = PurviewClient.__new__(PurviewClient)
    client.connection = connection()
    client.catalog = PurviewHttpClient("https://api.purview-service.microsoft.com", MagicMock(), 30, 0)
    client.catalog.get = MagicMock(
        side_effect=[
            {
                "value": [{"id": "r1", "type": "UniqueCheck"}],
                "nextLink": "https://api.purview-service.microsoft.com/datagovernance/quality/next?page=2",
            },
            {"value": [{"id": "r2", "type": "NotNull"}]},
        ]
    )

    rules = list(client.iter_quality_rules("domain", "product", "asset"))

    assert [rule.id for rule in rules] == ["r1", "r2"]
    first, second = client.catalog.get.call_args_list
    assert first.args[0] == (
        "/datagovernance/quality/business-domains/domain/data-products/product/data-assets/asset/rules"
    )
    assert first.kwargs["params"] == {"api-version": DATA_QUALITY_API_VERSION}
    assert second.args[0] == "/datagovernance/quality/next?page=2"


def http_client(max_retries: int = 2, sleeps: list | None = None) -> PurviewHttpClient:
    authenticator = MagicMock()
    authenticator.get_token.return_value = ("token", 3600)
    return PurviewHttpClient(
        "https://api.purview-service.microsoft.com",
        authenticator,
        30,
        max_retries,
        (sleeps if sleeps is not None else []).append,
    )


def test_network_errors_are_retried_with_backoff_then_succeed():
    sleeps = []
    client = http_client(max_retries=2, sleeps=sleeps)
    client.session.request = MagicMock(
        side_effect=[requests.ConnectionError("reset"), requests.Timeout("slow"), response(200, {"value": [1]})]
    )

    assert client.get("/datagovernance/catalog/terms") == {"value": [1]}
    assert sleeps == [1, 2]


def test_network_errors_past_the_retry_budget_fail_without_an_unavailable_status():
    client = http_client(max_retries=1)
    client.session.request = MagicMock(side_effect=requests.ConnectionError("reset"))

    with pytest.raises(PurviewApiError, match="ConnectionError") as raised:
        client.get("/datagovernance/catalog/terms")

    assert raised.value.status_code is None
    assert raised.value.unavailable is False
    assert client.session.request.call_count == 2


def test_throttling_honours_an_http_date_retry_after_and_caps_the_wait():
    sleeps = []
    client = http_client(max_retries=1, sleeps=sleeps)
    client.session.request = MagicMock(
        side_effect=[
            response(429, {}, {"Retry-After": "Wed, 21 Oct 2099 07:28:00 GMT"}),
            response(200, {"value": []}),
        ]
    )

    client.get("/datagovernance/catalog/terms")

    assert sleeps == [300]


def test_a_list_response_is_wrapped_so_callers_always_get_a_mapping():
    client = http_client()
    client.session.request = MagicMock(return_value=response(200, [{"id": "a"}]))

    assert client.get("/datagovernance/catalog/terms") == {"value": [{"id": "a"}]}


def test_continuation_urls_must_stay_under_the_api_they_came_from():
    client = http_client()

    with pytest.raises(PurviewApiError, match="outside"):
        client.continuation_path("https://api.purview-service.microsoft.com/datagovernance/quality/rules?page=2")
    assert (
        client.continuation_path(
            "https://api.purview-service.microsoft.com/datagovernance/quality/rules?page=2",
            "/datagovernance/quality/",
        )
        == "/datagovernance/quality/rules?page=2"
    )


def test_a_repeated_continuation_marker_stops_instead_of_looping():
    client = PurviewClient.__new__(PurviewClient)
    client.connection = connection()
    client.catalog = MagicMock()
    client.catalog.get.return_value = {"values": [{"id": "p"}], "skipToken": "same"}

    with pytest.raises(PurviewApiError, match="repeated"):
        list(client.iter_policies())


def reading_client() -> PurviewClient:
    client = PurviewClient.__new__(PurviewClient)
    client.connection = connection()
    client.data_map = MagicMock()
    client.catalog = MagicMock()
    return client


def test_classic_glossary_reads_fetch_each_glossary_in_full():
    client = reading_client()
    client.data_map.get.side_effect = [
        {"value": [{"guid": "g1"}, {"name": "no guid"}]},
        {"guid": "g1", "name": "Business", "terms": [{"termGuid": "t1"}]},
        {"guid": "t1", "name": "Revenue", "status": "Approved", "abbreviation": "REV"},
        {"guid": "c1", "displayName": "Finance"},
    ]

    (glossary,) = list(client.iter_classic_glossaries())
    term = client.get_classic_term("t1")
    category = client.get_classic_category("c1")

    assert glossary.terms == [{"termGuid": "t1"}]
    assert (term.status, term.abbreviation) == ("Approved", "REV")
    assert category.display_name == "Finance"
    paths = [call.args[0] for call in client.data_map.get.call_args_list]
    assert paths == [
        "/datamap/api/atlas/v2/glossary",
        "/datamap/api/atlas/v2/glossary/g1",
        "/datamap/api/atlas/v2/glossary/term/t1",
        "/datamap/api/atlas/v2/glossary/category/c1",
    ]


def test_type_definition_and_lineage_reads():
    client = reading_client()
    client.data_map.get.side_effect = [{"entityDefs": []}, {"relations": []}]

    assert client.get_typedefs() == {"entityDefs": []}
    assert client.get_lineage("a/b") == {"guidEntityMap": {}, "relations": []}

    lineage_call = client.data_map.get.call_args_list[1]
    assert lineage_call.args[0] == "/datamap/api/atlas/v2/lineage/a%2Fb/next"
    assert lineage_call.kwargs["params"]["direction"] == "OUTPUT"


def column_mapping_client() -> PurviewClient:
    client = reading_client()
    table_mapping = connection().assetMappings[0].model_dump()
    column_mapping = {**table_mapping, "purviewType": "azure_sql_column", "columnNameGroup": "qualified"}
    client.connection = connection(assetMappings=[table_mapping, column_mapping])
    return client


def test_columns_of_a_scanned_table_are_read_through_its_relationships():
    """Data Map search does not index columns, so mapped columns are reached from their table."""
    client = column_mapping_client()
    client.data_map.post.return_value = real_payloads.SEARCH_RESULT
    client.data_map.get.side_effect = [real_payloads.TABLE_BULK, real_payloads.COLUMNS_BULK]

    entities = list(client.iter_classic_entities())

    assert [entity.guid for entity in entities] == [
        real_payloads.TABLE_GUID,
        real_payloads.ID_COLUMN_GUID,
        real_payloads.EMAIL_COLUMN_GUID,
    ]
    email = entities[2]
    assert email.attributes.user_description == "<p>Primary contact email.</p>"
    assert [classification.type_name for classification in email.classifications] == ["MICROSOFT.PERSONAL.EMAIL"]
    column_read = client.data_map.get.call_args_list[1].kwargs["params"]
    assert [value for key, value in column_read if key == "guid"] == [
        real_payloads.ID_COLUMN_GUID,
        real_payloads.EMAIL_COLUMN_GUID,
    ]


def test_columns_are_not_read_when_their_type_is_not_matched():
    client = reading_client()
    table = copy.deepcopy(real_payloads.TABLE_BULK)
    for column in table["entities"][0]["relationshipAttributes"]["columns"]:
        column["typeName"] = "other_column"
    client.data_map.post.return_value = real_payloads.SEARCH_RESULT
    client.data_map.get.side_effect = [table]

    assert [entity.guid for entity in client.iter_classic_entities()] == [real_payloads.TABLE_GUID]
    assert client.data_map.get.call_count == 1


def test_lineage_reads_hand_drawn_edges_from_the_next_endpoint():
    """The classic lineage endpoint returned no relations for a hand-drawn edge; this one does."""
    client = reading_client()
    client.data_map.get.return_value = real_payloads.LINEAGE_NEXT

    lineage = client.get_lineage(real_payloads.ORDERS_GUID)

    assert client.data_map.get.call_args.args[0] == f"/datamap/api/atlas/v2/lineage/{real_payloads.ORDERS_GUID}/next"
    assert lineage["relations"] == real_payloads.LINEAGE_NEXT["relations"]
    assert set(lineage["guidEntityMap"]) == {real_payloads.REVENUE_GUID}


def test_lineage_follows_process_hops_and_pages_through_wide_results():
    client = reading_client()
    first_page = {
        "guidEntityMap": {f"t{index}": {"typeName": "azure_sql_table"} for index in range(100)},
        "relations": [{"fromEntityId": "orders", "toEntityId": f"t{index}"} for index in range(100)],
    }
    second_page = {
        "guidEntityMap": {"etl": {"typeName": "my_etl"}},
        "relations": [{"fromEntityId": "orders", "toEntityId": "etl"}],
    }
    process_hop = {
        "guidEntityMap": {"archive": {"typeName": "azure_sql_table"}},
        "relations": [{"fromEntityId": "etl", "toEntityId": "archive"}],
    }
    client.data_map.get.side_effect = [first_page, second_page, process_hop]

    lineage = client.get_lineage("orders", through={"my_etl"})

    reads = [(call.args[0], call.kwargs["params"]["offset"]) for call in client.data_map.get.call_args_list]
    assert reads == [
        ("/datamap/api/atlas/v2/lineage/orders/next", 0),
        ("/datamap/api/atlas/v2/lineage/orders/next", 100),
        ("/datamap/api/atlas/v2/lineage/etl/next", 0),
    ]
    assert {"fromEntityId": "etl", "toEntityId": "archive"} in lineage["relations"]
    assert {"etl", "archive"} <= set(lineage["guidEntityMap"])


def test_lineage_keeps_each_relation_once_across_pages_and_hops():
    client = reading_client()
    shared = {"fromEntityId": "orders", "toEntityId": "etl"}
    onward = {"fromEntityId": "etl", "toEntityId": "archive"}
    client.data_map.get.side_effect = [
        {"guidEntityMap": {"etl": {"typeName": "my_etl"}}, "relations": [shared, dict(shared)]},
        {"relations": [{"toEntityId": "etl", "fromEntityId": "orders"}, onward]},
    ]

    lineage = client.get_lineage("orders", through={"my_etl"})

    assert lineage["relations"] == [shared, onward]


def test_data_column_and_access_policy_reads():
    client = reading_client()
    client.catalog.get.side_effect = [
        {"id": "c", "name": "amount", "source": {"assetId": "a"}},
        {"policies": {"managerApprovalRequired": True}},
        {"managerApprovalRequired": False},
        {"policies": "unexpected"},
    ]

    column = client.get_data_column("c")

    assert (column.name, column.source.asset_id) == ("amount", "a")
    assert client.get_data_product_policies("p") == {"managerApprovalRequired": True}
    assert client.get_data_product_policies("p") == {"managerApprovalRequired": False}
    assert client.get_data_product_policies("p") == {}
    policy_call = client.catalog.get.call_args_list[1]
    assert policy_call.args[0] == "/datagovernance/dataaccess/dataProducts/p/policySets/effective"
    assert policy_call.kwargs["params"] == {"api-version": "2023-10-01-preview"}


def test_only_objectives_remain_inventory_only():
    client = reading_client()

    with pytest.raises(ValueError, match="Unsupported"):
        list(client.iter_unsupported("criticalDataElements"))


def test_a_malformed_record_is_reported_and_the_listing_continues():
    client = reading_client()
    reported = []
    client.report_invalid = lambda key, reason: reported.append((key, reason))
    client.catalog.get.side_effect = [
        {"value": [{"id": "1", "name": "Finance"}, {"id": "2"}, "not an object"], "nextLink": NEXT},
        {"value": [{"id": "3", "name": "Sales"}]},
    ]

    domains = list(client.iter_unified_domains())

    assert [domain.name for domain in domains] == ["Finance", "Sales"]
    assert [key for key, _ in reported] == ["businessdomains:2", "businessdomains:unknown"]
    assert "name" in reported[0][1]


def test_max_items_counts_only_records_that_were_read():
    client = reading_client()
    client.report_invalid = lambda key, reason: None
    client.catalog.get.return_value = {"value": [{"id": "bad"}, {"id": "1", "name": "Finance"}]}

    assert [domain.id for domain in client.iter_unified_domains(max_items=1)] == ["1"]


def test_malformed_classic_assets_and_glossaries_are_skipped():
    client = reading_client()
    reported = []
    client.report_invalid = lambda key, reason: reported.append(key)
    client.data_map.post.return_value = {"value": [{"id": "a"}, {"id": "b"}]}
    client.data_map.get.side_effect = [
        {"entities": [{"guid": "a", "typeName": "azure_sql_table", "attributes": {}}, {"guid": "b"}]},
        {"value": [{"guid": "g1"}, {"guid": "g2"}]},
        {"guid": "g1"},
        {"guid": "g2", "name": "Business"},
    ]

    assert [asset.guid for asset in client.iter_classic_entities()] == ["a"]
    assert [glossary.name for glossary in client.iter_classic_glossaries()] == ["Business"]
    assert reported == ["classic-asset:b", "classic-glossary:g1"]


NEXT = "https://api.purview-service.microsoft.com/datagovernance/catalog/businessdomains?page=2"


def test_offset_paging_requests_the_next_page_only_after_a_full_page():
    client = reading_client()
    client.catalog.get.side_effect = [
        {"value": [{"id": str(index), "name": f"t{index}"} for index in range(2)]},
        {"value": [{"id": "2", "name": "t2"}]},
    ]

    terms = list(client._iter_catalog("terms", UnifiedDomain, page_size=2))

    assert [term.id for term in terms] == ["0", "1", "2"]
    assert [call.kwargs["params"]["skip"] for call in client.catalog.get.call_args_list] == [2, 2]
    assert client.catalog.get.call_args_list[0].kwargs["params"]["top"] == 2


def test_offset_paging_stops_on_an_empty_page_after_an_exactly_full_one():
    client = reading_client()
    client.catalog.get.side_effect = [{"value": [{"id": "0", "name": "a"}]}, {"value": []}]

    assert len(list(client._iter_catalog("terms", UnifiedDomain, page_size=1))) == 1
    assert client.catalog.get.call_count == 2


def test_a_full_page_after_a_next_link_does_not_fall_back_to_offsets():
    client = reading_client()
    client.catalog.continuation_path = http_client().continuation_path
    client.catalog.get.side_effect = [
        {"value": [{"id": "0", "name": "a"}], "nextLink": NEXT.replace("businessdomains", "terms")},
        {"value": [{"id": "1", "name": "b"}]},
    ]

    assert [item.id for item in client._iter_catalog("terms", UnifiedDomain, page_size=1)] == ["0", "1"]
    assert client.catalog.get.call_args.args[0] == "/datagovernance/catalog/terms?page=2"
    assert client.catalog.get.call_args.kwargs["params"] == {}


def test_a_relative_next_link_is_followed():
    client = http_client()

    assert client.continuation_path("/datagovernance/catalog/terms?skip=50") == "/datagovernance/catalog/terms?skip=50"
    assert client.continuation_path("/datagovernance/catalog/terms") == "/datagovernance/catalog/terms"
    with pytest.raises(PurviewApiError, match="different origin"):
        client.continuation_path("http://api.purview-service.microsoft.com/datagovernance/catalog/terms")


def test_quality_rules_page_by_next_link_only():
    client = reading_client()
    client.catalog.get.return_value = {"value": [{"id": "r", "type": "NotNull"}]}

    assert len(list(client.iter_quality_rules("d", "p", "a"))) == 1
    assert client.catalog.get.call_count == 1


@pytest.mark.parametrize(
    ("headers", "expected"),
    [
        ({"Retry-After": "0"}, 0),
        ({"Retry-After": "100000"}, 300),
        ({"Retry-After": "1.5"}, 1),
        ({"Retry-After": "soon"}, 1),
        ({"Retry-After": "Wed, 21 Oct 2015 07:28:00 GMT"}, 0),
        ({}, 1),
    ],
)
def test_retry_delay_is_bounded_whatever_the_server_says(headers, expected):
    sleeps = []
    client = http_client(max_retries=1, sleeps=sleeps)
    client.session.request = MagicMock(side_effect=[response(503, {}, headers), response(200, {})])

    client.get("/datagovernance/catalog/terms")

    assert sleeps == [expected]


def test_server_errors_are_retried_until_the_budget_runs_out():
    sleeps = []
    client = http_client(max_retries=2, sleeps=sleeps)
    client.session.request = MagicMock(return_value=response(502, {"error": "bad gateway"}))

    with pytest.raises(PurviewApiError) as raised:
        client.get("/datagovernance/catalog/terms")

    assert raised.value.status_code == 502
    assert raised.value.unavailable is False
    assert client.session.request.call_count == 3
    assert sleeps == [1, 2]


@pytest.mark.parametrize("status", [400, 405, 409, 422])
def test_other_client_errors_fail_at_once_without_marking_the_api_unavailable(status):
    client = http_client(max_retries=3)
    client.session.request = MagicMock(return_value=response(status, {}))

    with pytest.raises(PurviewApiError) as raised:
        client.get("/datagovernance/catalog/terms")

    assert raised.value.unavailable is False
    assert client.session.request.call_count == 1


def test_a_success_status_with_a_non_json_body_is_retried_then_reported():
    client = http_client(max_retries=1)
    page = requests.Response()
    page.status_code = 200
    page._content = b"<html>gateway</html>"
    client.session.request = MagicMock(return_value=page)

    with pytest.raises(PurviewApiError, match="JSONDecodeError"):
        client.get("/datagovernance/catalog/terms")
    assert client.session.request.call_count == 2


def test_an_empty_body_is_an_empty_result():
    client = http_client()
    client.session.request = MagicMock(return_value=response(204))

    assert client.get("/datagovernance/catalog/terms") == {}


def test_a_fresh_token_is_asked_for_on_every_attempt():
    client = http_client(max_retries=1)
    client.authenticator.get_token.side_effect = [("old", 1), ("new", 3600)]
    client.session.request = MagicMock(side_effect=[response(503, {}), response(200, {})])

    client.get("/datagovernance/catalog/terms")

    assert client.session.request.call_args.kwargs["headers"]["Authorization"] == "Bearer new"


def test_identifiers_with_reserved_characters_are_escaped_in_paths():
    client = reading_client()
    client.catalog.get.return_value = {"value": []}

    list(client.iter_relationships("terms", "a b/c#d?e", "TERM"))
    list(client.iter_quality_rules("d/1", "p 2", "a#3"))

    paths = [call.args[0] for call in client.catalog.get.call_args_list]
    assert paths == [
        "/datagovernance/catalog/terms/a%20b%2Fc%23d%3Fe/relationships",
        "/datagovernance/quality/business-domains/d%2F1/data-products/p%202/data-assets/a%233/rules",
    ]


def test_connection_probe_reads_one_item_from_each_enabled_catalog():
    client = reading_client()
    client.connection = connection(enableClassicCatalog=True, enableUnifiedCatalog=True)
    client.catalog.get.return_value = {"value": [{"id": "1", "name": "a"}, {"id": "2", "name": "b"}], "nextLink": NEXT}

    client.test_connection()

    assert client.data_map.post.call_args.args[1] == {"keywords": "*", "limit": 1}
    assert client.catalog.get.call_count == 1


def test_classic_search_without_asset_mappings_reads_the_types_matched_on_their_own():
    client = reading_client()
    client.connection = connection(assetMappings=[])
    client.data_map.post.return_value = {"value": []}

    assert list(client.iter_classic_entities()) == []
    searched = client.data_map.post.call_args.args[1]["filter"]["and"][0]["or"]
    assert [clause["entityType"] for clause in searched] == sorted(KNOWN_SOURCES)


def test_an_advanced_mapping_adds_its_type_to_the_known_ones():
    client = reading_client()
    mapping = {**connection().assetMappings[0].model_dump(), "purviewType": "teradata_table"}
    client.connection = connection(assetMappings=[mapping])
    client.data_map.post.return_value = {"value": []}

    list(client.iter_classic_entities())

    searched = client.data_map.post.call_args.args[1]["filter"]["and"][0]["or"]
    assert [clause["entityType"] for clause in searched] == sorted([*KNOWN_SOURCES, "teradata_table"])


def test_classic_bulk_reads_are_batched_by_one_hundred():
    client = reading_client()
    client.data_map.post.return_value = {"value": [{"id": f"g{index}"} for index in range(250)] + [{"no": "id"}]}
    client.data_map.get.return_value = {"entities": []}

    list(client.iter_classic_entities())

    batches = [
        [value for key, value in call.kwargs["params"] if key == "guid"] for call in client.data_map.get.call_args_list
    ]
    assert [len(batch) for batch in batches] == [100, 100, 50]


@pytest.mark.parametrize(
    ("auth_type", "credential_key"),
    [
        ({"clientSecret": "secret"}, "client_secret"),
        ({"certificate": "CERT", "privateKey": "KEY", "privateKeyPassphrase": "pass"}, "certificate"),
        ({"certificate": "CERT", "privateKey": "KEY"}, "certificate"),
    ],
)
def test_authenticator_uses_the_configured_credential(auth_type, credential_key):
    module = "metadata.ingestion.source.metadata.purview.client"
    with (
        patch(f"{module}.PurviewAuthenticator") as authenticator,
        patch(f"{module}.load_certificate_credential", return_value="loaded") as load,
    ):
        build_authenticator(connection(authType=auth_type, maxRetries=0))

    kwargs = authenticator.call_args.kwargs
    assert credential_key in kwargs
    assert kwargs["max_attempts"] == 1
    assert kwargs["authority_uri"] == "https://login.microsoftonline.com/"
    if credential_key == "certificate":
        assert load.call_args.args[2] == auth_type.get("privateKeyPassphrase")


def test_endpoints_default_from_the_account_and_honour_overrides():
    module = "metadata.ingestion.source.metadata.purview.client"
    with patch(f"{module}.build_authenticator"):
        default = PurviewClient(connection())
        custom = PurviewClient(
            connection(
                dataMapEndpoint="https://datamap.example.com",
                unifiedCatalogEndpoint="https://catalog.example.com",
                maxRetries=0,
                requestTimeoutSeconds=5,
            )
        )

    assert urlsplit(default.data_map.endpoint)[:2] == ("https", "catalog.purview.azure.com")
    assert urlsplit(default.catalog.endpoint)[:2] == ("https", "api.purview-service.microsoft.com")
    assert default.data_map.max_retries == 5
    assert urlsplit(custom.data_map.endpoint)[:2] == ("https", "datamap.example.com")
    assert (custom.catalog.max_retries, custom.catalog.timeout_seconds) == (0, 5)


def test_a_forbidden_unified_catalog_probe_names_the_likely_causes():
    """A new Purview account has no Unified Catalog, so a 403 there must say so, not only the URL."""
    client = reading_client()
    client.connection.enableClassicCatalog = False
    client.connection.enableUnifiedCatalog = True
    client.catalog.get.side_effect = PurviewApiError(
        "Purview GET /datagovernance/catalog/businessdomains failed with status 403", status_code=403
    )

    with pytest.raises(PurviewApiError) as raised:
        client.test_connection()

    assert raised.value.status_code == 403
    message = str(raised.value)
    assert "businessdomains" in message
    assert "Unified Catalog" in message and "role" in message
    assert "enableUnifiedCatalog" in message


def test_a_forbidden_data_map_probe_names_the_missing_role():
    client = reading_client()
    client.connection.enableClassicCatalog = True
    client.connection.enableUnifiedCatalog = False
    client.data_map.post.side_effect = PurviewApiError(
        "Purview POST /datamap/api/search/query failed with status 403", status_code=403
    )

    with pytest.raises(PurviewApiError) as raised:
        client.test_connection()

    assert raised.value.status_code == 403
    assert "Data Reader" in str(raised.value)


def test_a_probe_failure_that_is_not_a_permission_error_is_raised_unchanged():
    client = reading_client()
    client.connection.enableClassicCatalog = True
    client.connection.enableUnifiedCatalog = False
    error = PurviewApiError("Purview POST /datamap/api/search/query failed with status 404", status_code=404)
    client.data_map.post.side_effect = error

    with pytest.raises(PurviewApiError) as raised:
        client.test_connection()

    assert raised.value is error


@pytest.mark.parametrize("relation", ["columns", "table_columns", "view_columns"])
def test_columns_are_found_under_each_name_purview_gives_the_relation(relation):
    entity = ClassicEntity.model_validate(
        {
            "guid": "t1",
            "typeName": "snowflake_table",
            "attributes": {"qualifiedName": "snowflake://acct/databases/D/schemas/S/tables/T"},
            "relationshipAttributes": {relation: [{"guid": "c1", "typeName": "snowflake_table_column"}]},
        }
    )

    assert entity.column_guids == ["c1"]
