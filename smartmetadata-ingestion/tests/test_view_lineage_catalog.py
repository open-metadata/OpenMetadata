# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""CatalogViewEnumerator: view definitions come from the catalog's
own search index (the REST form of pin's ``yield_es_view_def``) —
never from a live-catalog read."""

from __future__ import annotations

import json
import logging
from typing import Any

from smartmetadata_ingestion.lineage.view_lineage import CatalogViewEnumerator


def _hit(fqn: str, definition: str | None, sort: list[Any] | None = None) -> dict[str, Any]:
    source: dict[str, Any] = {"fullyQualifiedName": fqn}
    if definition is not None:
        source["schemaDefinition"] = definition
    hit: dict[str, Any] = {"_source": source}
    if sort is not None:
        hit["sort"] = sort
    return hit


class _FakeSearchClient:
    """Duck-typed RestClient: canned search pages, call capture."""

    def __init__(self, pages: list[list[dict[str, Any]]]) -> None:
        self._pages = pages
        self.calls: list[dict[str, Any]] = []

    def iter_search(
        self,
        index: str,
        query_filter: str,
        *,
        include_fields: list[str] | None = None,
        page_size: int = 100,
        sort_field: str = "fullyQualifiedName",
        sort_order: str = "desc",
    ):
        self.calls.append(
            {
                "index": index,
                "query_filter": query_filter,
                "include_fields": include_fields,
                "page_size": page_size,
                "sort_field": sort_field,
                "sort_order": sort_order,
            }
        )
        for page in self._pages:
            yield from page


def _filter_of(client: _FakeSearchClient) -> dict[str, Any]:
    assert len(client.calls) == 1
    return json.loads(client.calls[0]["query_filter"])


def test_filter_matches_pin_yield_es_view_def() -> None:
    client = _FakeSearchClient([[]])
    enumerator = CatalogViewEnumerator(client, service_name="svc")
    assert list(enumerator.iter_views()) == []
    query = _filter_of(client)
    # Pin: {"query": {"bool": {"must": [...]}}} (es_mixin.py:667).
    must = query["query"]["bool"]["must"]
    assert {"bool": {"should": [{"term": {"service.name.keyword": "svc"}}]}} in must
    table_types = next(
        clause["bool"]["must"][0]["bool"]["should"]
        for clause in must
        if "tableType" in json.dumps(clause)
    )
    assert sorted(term["term"]["tableType"] for term in table_types) == sorted(
        ["View", "MaterializedView", "SecureView", "Dynamic", "Stream"]
    )
    assert {"bool": {"should": [{"term": {"deleted": False}}]}} in must
    assert {"bool": {"should": [{"exists": {"field": "schemaDefinition"}}]}} in must
    assert client.calls[0]["index"] == "table_search_index"
    assert client.calls[0]["include_fields"] == [
        "schemaDefinition",
        "fullyQualifiedName",
    ]


def test_hit_maps_fqn_and_definition() -> None:
    client = _FakeSearchClient(
        [
            [
                _hit(
                    "svc.db.public.orders_v",
                    "SELECT id FROM public.orders",
                    sort=["svc.db.public.orders_v", "id-1"],
                )
            ]
        ]
    )
    enumerator = CatalogViewEnumerator(client, service_name="svc")
    views = list(enumerator.iter_views())
    assert len(views) == 1
    assert views[0].database == "db"
    assert views[0].schema == "public"
    assert views[0].name == "orders_v"
    assert views[0].definition == "SELECT id FROM public.orders"
    assert views[0].fqn("svc") == "svc.db.public.orders_v"


def test_quoted_fqn_segment_survives_split() -> None:
    client = _FakeSearchClient(
        [[_hit('svc.db.public."weird.name"', "SELECT 1", sort=["x", "id-1"])]]
    )
    enumerator = CatalogViewEnumerator(client, service_name="svc")
    views = list(enumerator.iter_views())
    assert len(views) == 1
    assert views[0].name == "weird.name"
    assert views[0].fqn("svc") == 'svc.db.public."weird.name"'


def test_hit_without_definition_is_skipped() -> None:
    client = _FakeSearchClient(
        [
            [
                _hit("svc.db.public.no_def", None, sort=["a", "id-1"]),
                _hit("svc.db.public.empty_def", "   ", sort=["b", "id-2"]),
                _hit("svc.db.public.good", "SELECT 1", sort=["c", "id-3"]),
            ]
        ]
    )
    enumerator = CatalogViewEnumerator(client, service_name="svc")
    views = list(enumerator.iter_views())
    assert [view.name for view in views] == ["good"]


def test_malformed_fqn_is_skipped_with_warning(caplog) -> None:
    client = _FakeSearchClient(
        [
            [
                _hit("svc.db.public", "SELECT 1", sort=["a", "id-1"]),
                _hit("svc.db.public.good", "SELECT 1", sort=["b", "id-2"]),
            ]
        ]
    )
    enumerator = CatalogViewEnumerator(client, service_name="svc")
    with caplog.at_level(logging.WARNING):
        views = list(enumerator.iter_views())
    assert [view.name for view in views] == ["good"]
    assert "svc.db.public" in caplog.text


def test_pages_are_all_consumed() -> None:
    client = _FakeSearchClient(
        [
            [_hit("svc.db.public.v1", "SELECT 1", sort=["a", "id-1"])],
            [_hit("svc.db.public.v2", "SELECT 2", sort=["b", "id-2"])],
        ]
    )
    enumerator = CatalogViewEnumerator(client, service_name="svc")
    views = list(enumerator.iter_views())
    assert [view.name for view in views] == ["v1", "v2"]
