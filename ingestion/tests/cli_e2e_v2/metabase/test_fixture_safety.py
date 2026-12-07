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
"""Real Metabase isolation, a read-only ingestion user, and cleanup on setup failures."""

import pytest

from . import source as source_module
from .source import MetabaseApiError, fresh_metabase_source, instance_content


def _empty(metabase_instance):
    assert instance_content(metabase_instance.admin) == (set(), set(), set())


def test_ingestion_user_can_read_but_cannot_mutate(metabase_source, metabase_instance):
    ingestion = metabase_instance.ingestion
    owned = metabase_source.dashboard_ids["sales"]
    assert ingestion.get(f"/dashboard/{owned}")["name"] == "Sales overview"
    assert {card["id"] for card in ingestion.get("/card")} == set(metabase_source.card_ids.values())
    attempts = [
        ("PUT", f"/dashboard/{owned}", {"name": "renamed"}),
        ("DELETE", f"/card/{metabase_source.card_ids['revenue']}", None),
        (
            "POST",
            "/card",
            {
                "name": "intruder",
                "display": "table",
                "visualization_settings": {},
                "collection_id": metabase_source.collection_id,
                "dataset_query": {
                    "type": "native",
                    "native": {"query": "SELECT 1"},
                    "database": metabase_instance.database_id,
                },
            },
        ),
    ]
    for method, path, payload in attempts:
        with pytest.raises(MetabaseApiError) as error:
            ingestion.call(method, path, payload)
        assert error.value.status == 403, (method, path)
    assert metabase_instance.admin.get(f"/dashboard/{owned}")["name"] == "Sales overview"


def test_sources_remove_their_content(metabase_instance, postgres_source):
    _empty(metabase_instance)
    with fresh_metabase_source(metabase_instance, postgres_source) as first:
        first.delete_card("statuses")
        assert instance_content(metabase_instance.admin)[0] == {
            card for key, card in first.card_ids.items() if key != "statuses"
        }
    _empty(metabase_instance)
    with fresh_metabase_source(metabase_instance, postgres_source) as second:
        assert set(second.card_ids.values()).isdisjoint(first.card_ids.values())
    _empty(metabase_instance)


def test_setup_failure_removes_created_content(metabase_instance, postgres_source, monkeypatch):
    create = source_module._create_content

    def fail_after_create(source, tables, cleanup):
        create(source, tables, cleanup)
        raise RuntimeError("injected setup failure")

    monkeypatch.setattr(source_module, "_create_content", fail_after_create)
    with (
        pytest.raises(RuntimeError, match="injected setup failure"),
        fresh_metabase_source(metabase_instance, postgres_source),
    ):
        pytest.fail("Setup should not yield")
    _empty(metabase_instance)


def test_unowned_content_fails_setup(metabase_instance, postgres_source):
    admin = metabase_instance.admin
    stray = admin.post(
        "/card",
        {
            "name": "stray",
            "display": "table",
            "visualization_settings": {},
            "dataset_query": {
                "type": "native",
                "native": {"query": "SELECT 1"},
                "database": metabase_instance.database_id,
            },
        },
    )
    try:
        with (
            pytest.raises(AssertionError, match="does not own"),
            fresh_metabase_source(metabase_instance, postgres_source),
        ):
            pytest.fail("Setup should not yield")
    finally:
        admin.delete(f"/card/{stray['id']}")
    _empty(metabase_instance)
