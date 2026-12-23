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
"""Real Redash isolation, a read-only ingestion user, and cleanup on setup failures."""

import pytest

from . import source as source_module
from .source import RedashApiError, fresh_redash_source, instance_content


def _empty(redash_instance):
    assert instance_content(redash_instance) == (set(), set(), set())


def test_ingestion_user_can_read_but_cannot_mutate(redash_source, redash_instance):
    ingestion = redash_instance.ingestion
    owned = redash_source.dashboard_ids["sales"]
    dashboard = ingestion.get(f"/dashboards/{owned}")
    assert dashboard["name"] == "Sales Overview"
    # The connector's lineage needs the SQL behind every widget.
    assert {
        widget["visualization"]["query"]["query"] for widget in dashboard["widgets"] if widget.get("visualization")
    } == {redash_source.queries["revenue"].sql, redash_source.queries["transactions"].sql}
    query = redash_source.query_ids["revenue"]
    attempts = [
        ("POST", f"/dashboards/{owned}", {"name": "renamed"}),
        ("DELETE", f"/dashboards/{owned}", None),
        ("POST", f"/queries/{query}", {"name": "renamed"}),
        ("DELETE", f"/widgets/{redash_source.widget_ids['sales.revenue_bars']}", None),
        ("POST", "/dashboards", {"name": "intruder"}),
        (
            "POST",
            "/queries",
            {"name": "intruder", "query": "SELECT 1", "data_source_id": redash_instance.data_source_id},
        ),
        ("POST", "/query_results", {"query": "SELECT 1", "data_source_id": redash_instance.data_source_id}),
    ]
    for method, path, payload in attempts:
        with pytest.raises(RedashApiError) as error:
            ingestion.call(method, path, payload)
        assert error.value.status == 403, (method, path)
    assert redash_instance.admin.get(f"/dashboards/{owned}")["name"] == "Sales Overview"
    assert redash_instance.admin.get(f"/queries/{query}")["name"] == "Revenue by customer Query"


def test_sources_remove_their_content(redash_instance, postgres_source):
    _empty(redash_instance)
    with fresh_redash_source(redash_instance, postgres_source) as first:
        first.archive_dashboard("health")
        assert instance_content(redash_instance)[1] == {first.dashboard_ids["sales"]}
    _empty(redash_instance)
    with fresh_redash_source(redash_instance, postgres_source) as second:
        assert set(second.dashboard_ids.values()).isdisjoint(first.dashboard_ids.values())
        assert second.namespace != first.namespace
    _empty(redash_instance)


def test_setup_failure_removes_created_content(redash_instance, postgres_source, monkeypatch):
    create = source_module._create_content

    def fail_after_create(source, cleanup):
        create(source, cleanup)
        raise RuntimeError("injected setup failure")

    monkeypatch.setattr(source_module, "_create_content", fail_after_create)
    with (
        pytest.raises(RuntimeError, match="injected setup failure"),
        fresh_redash_source(redash_instance, postgres_source),
    ):
        pytest.fail("Setup should not yield")
    _empty(redash_instance)


def test_unowned_content_fails_setup(redash_instance, postgres_source):
    admin = redash_instance.admin
    stray = admin.post("/dashboards", {"name": "stray"})
    try:
        with (
            pytest.raises(AssertionError, match="does not own"),
            fresh_redash_source(redash_instance, postgres_source),
        ):
            pytest.fail("Setup should not yield")
    finally:
        admin.delete(f"/dashboards/{stray['id']}")
    _empty(redash_instance)
