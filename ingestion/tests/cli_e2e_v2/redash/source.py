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
"""A disposable Redash per worker, backed by the Postgres fixture, and owned content per test.

The connector lists every dashboard its API key can see, so a test only gets an exact inventory if
the instance holds nothing but its own objects. Each worker therefore owns a whole Redash (its
metadata database lives in the worker's Postgres, beside the source schemas); each test creates its
queries, visualizations and published dashboards, checks that nothing else is listed before
ingesting, and archives what it created on the way out. Redash cannot hard-delete a dashboard or a
query; an archived one is no longer listed.

Only the web server runs. Query execution, schema refresh and schedules need Redash's RQ worker and
scheduler, and the connector uses none of them.
"""

from __future__ import annotations

import logging
import os
import secrets
import uuid
from contextlib import ExitStack, contextmanager
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any

import requests
from sqlalchemy import create_engine, text
from tenacity import Retrying, retry_if_exception_type, stop_after_delay, wait_fixed
from testcontainers.core.container import DockerContainer

from ..runtime.ci import mask_secrets
from .baseline import DASHBOARD_SEEDS, VISUALIZATION_SEEDS, DashboardSeed, QuerySeed, VisualizationSeed, query_seeds

if TYPE_CHECKING:
    from collections.abc import Iterator

    from ..postgres.source import PostgresInstance, PostgresSource

logger = logging.getLogger(__name__)

# Multi-arch (amd64 and arm64) releases, pinned by index digest so a rebuilt tag cannot change a run.
REDASH_IMAGE = "redash/redash:26.9.0@sha256:fced015dbdb8bf171cbffe73e7841c9331c088b0fbf9542427cf4e72daa7f3c3"
REDIS_IMAGE = "redis:7.4-alpine@sha256:7f7d30b7fdd09467bac58198a1f166dd69789d348d4fe859cccb20e0cf287fbe"
REDASH_VERSION = "26.9.0"
_PORT = 5000
_METADATA_DATABASE = "redash"
_READY_SECONDS = 180
_CREATE_DB_SECONDS = 180
_HTTP_TIMEOUT_SECONDS = 30
_PAGE_SIZE = 250
# The ingestion user's only group may list dashboards and read the queries behind them, nothing else.
_READER_PERMISSIONS = ("list_dashboards", "view_query")
_ENVIRONMENT = ("E2E_REDASH_HOST_PORT", "E2E_REDASH_USERNAME", "E2E_REDASH_API_KEY")


class RedashApiError(RuntimeError):
    def __init__(self, method: str, path: str, status: int) -> None:
        super().__init__(f"Redash {method} {path} returned HTTP {status}")
        self.status = status


@dataclass(frozen=True)
class RedashApi:
    """JSON calls with one user's API key; never logs the key or request bodies."""

    base_url: str
    api_key: str = field(repr=False)

    def call(self, method: str, path: str, payload: Any = None) -> Any:
        response = requests.request(
            method,
            f"{self.base_url}/api{path}",
            json=payload,
            headers={"Authorization": f"Key {self.api_key}"},
            timeout=_HTTP_TIMEOUT_SECONDS,
        )
        if not response.ok:
            raise RedashApiError(method, path, response.status_code)
        return response.json() if response.content else None

    def get(self, path: str) -> Any:
        return self.call("GET", path)

    def post(self, path: str, payload: Any) -> Any:
        return self.call("POST", path, payload)

    def delete(self, path: str) -> None:
        self.call("DELETE", path)

    def all(self, path: str) -> list[dict[str, Any]]:
        """Every item of a paginated listing."""
        items: list[dict[str, Any]] = []
        page = 1
        while True:
            response = self.get(f"{path}?page={page}&page_size={_PAGE_SIZE}")
            items.extend(response["results"])
            if page * _PAGE_SIZE >= response["count"]:
                return items
            page += 1


def _secret() -> str:
    value = secrets.token_urlsafe(24)
    mask_secrets(value)
    return value


def _wait_until_ready(base_url: str) -> None:
    def ready() -> None:
        response = requests.get(f"{base_url}/ping", timeout=5)
        assert response.ok and response.text.startswith("PONG"), f"Redash not ready: {response.status_code}"

    Retrying(
        retry=retry_if_exception_type((AssertionError, requests.RequestException)),
        stop=stop_after_delay(_READY_SECONDS),
        wait=wait_fixed(1),
        reraise=True,
    )(ready)


def _set_up_admin(base_url: str, email: str, password: str) -> RedashApi:
    """Create the organization and its admin through the setup form, then read the admin's API key."""
    browser = requests.Session()
    response = browser.post(
        f"{base_url}/setup",
        data={"name": "E2E Admin", "email": email, "password": password, "org_name": "cli-e2e-v2"},
        allow_redirects=False,
        timeout=_HTTP_TIMEOUT_SECONDS,
    )
    if response.status_code != 302:
        raise RedashApiError("POST", "/setup", response.status_code)
    user_id = browser.get(f"{base_url}/api/session", timeout=_HTTP_TIMEOUT_SECONDS).json()["user"]["id"]
    # `/api/users/me` fails on this release; the admin may read its own key by ID.
    api_key = browser.get(f"{base_url}/api/users/{user_id}", timeout=_HTTP_TIMEOUT_SECONDS).json()["api_key"]
    mask_secrets(api_key)
    return RedashApi(base_url, api_key)


def _group_id(admin: RedashApi, name: str) -> int:
    return next(group["id"] for group in admin.get("/groups") if group["name"] == name)


def _create_reader(admin: RedashApi, postgres: PostgresInstance, email: str) -> tuple[RedashApi, int]:
    """A user whose only group may list dashboards and read queries; returns its API and group."""
    group = admin.post("/groups", {"name": "e2e_readers"})["id"]
    # Group permissions have no API; Redash keeps them in its own metadata database.
    metadata = create_engine(
        postgres.admin_engine.url.set(database=_METADATA_DATABASE), connect_args={"connect_timeout": 3}
    )
    try:
        with metadata.begin() as connection:
            connection.execute(
                text("UPDATE groups SET permissions = :permissions WHERE id = :id"),
                {"permissions": list(_READER_PERMISSIONS), "id": group},
            )
    finally:
        metadata.dispose()
    user = admin.post("/users", {"name": "E2E Ingestion", "email": email})
    # Every new user joins `default`, which may create and edit; the reader belongs to its own group only.
    admin.delete(f"/groups/{_group_id(admin, 'default')}/members/{user['id']}")
    admin.post(f"/groups/{group}/members", {"user_id": user["id"]})
    api_key = admin.get(f"/users/{user['id']}")["api_key"]
    mask_secrets(api_key)
    return RedashApi(admin.base_url, api_key), group


@dataclass(frozen=True)
class RedashInstance:
    container: DockerContainer = field(repr=False)
    base_url: str
    admin: RedashApi = field(repr=False)
    ingestion: RedashApi = field(repr=False)
    ingestion_email: str
    data_source_id: int


def _restore_environment(previous: dict[str, str | None]) -> None:
    for key, value in previous.items():
        if value is None:
            os.environ.pop(key, None)
        else:
            os.environ[key] = value


def _bridge_ip(container: DockerContainer) -> str:
    container_id = container.get_wrapped_container().id
    if container_id is None:
        raise RuntimeError("container has not started")
    return container.get_docker_client().bridge_ip(container_id)


def _create_tables(environment: dict[str, str]) -> None:
    """Run Redash's one-shot schema creation and require it to succeed."""
    job = DockerContainer(REDASH_IMAGE).with_command("create_db")
    for key, value in environment.items():
        job = job.with_env(key, value)
    job.start()
    try:
        status = job.get_wrapped_container().wait(timeout=_CREATE_DB_SECONDS)["StatusCode"]
    finally:
        job.stop()
    if status != 0:
        raise RuntimeError(f"Redash create_db exited with {status}")


@contextmanager
def fresh_redash_instance(postgres: PostgresInstance) -> Iterator[RedashInstance]:
    """Boot Redis and Redash, create the admin, a read-only ingestion user, and the Postgres data source."""
    admin_email = "e2e-admin@example.com"
    ingestion_email = "e2e-ingestion@example.com"
    with ExitStack() as cleanup:
        with postgres.admin_engine.connect().execution_options(isolation_level="AUTOCOMMIT") as connection:
            connection.execute(text(f"CREATE DATABASE {_METADATA_DATABASE}"))
        redis = DockerContainer(REDIS_IMAGE)
        cleanup.callback(redis.stop)
        redis.start()

        # Redash reaches Redis and Postgres container to container; the CLI uses the published port.
        postgres_ip = _bridge_ip(postgres.container)
        admin_url = postgres.admin_engine.url
        environment = {
            "REDASH_DATABASE_URL": admin_url.set(
                drivername="postgresql", host=postgres_ip, port=5432, database=_METADATA_DATABASE
            ).render_as_string(hide_password=False),
            "REDASH_REDIS_URL": f"redis://{_bridge_ip(redis)}:6379/0",
            "REDASH_COOKIE_SECRET": _secret(),
            "REDASH_SECRET_KEY": _secret(),
            "REDASH_WEB_WORKERS": "1",
        }
        _create_tables(environment)
        container = DockerContainer(REDASH_IMAGE).with_command("server").with_exposed_ports(_PORT)
        for key, value in environment.items():
            container = container.with_env(key, value)
        cleanup.callback(container.stop)
        container.start()
        base_url = f"http://{container.get_container_host_ip()}:{container.get_exposed_port(_PORT)}"
        _wait_until_ready(base_url)
        admin = _set_up_admin(base_url, admin_email, _secret())
        ingestion, readers = _create_reader(admin, postgres, ingestion_email)

        source_url = postgres.ingestion_engine.url
        data_source = admin.post(
            "/data_sources",
            {
                "name": "e2e_postgres",
                "type": "pg",
                "options": {
                    "host": postgres_ip,
                    "port": 5432,
                    "dbname": source_url.database,
                    "user": source_url.username,
                    "password": source_url.password,
                },
            },
        )
        admin.post(f"/groups/{readers}/data_sources", {"data_source_id": data_source["id"]})
        admin.post(f"/groups/{readers}/data_sources/{data_source['id']}", {"view_only": True})
        values = {
            "E2E_REDASH_HOST_PORT": base_url,
            "E2E_REDASH_USERNAME": ingestion_email,
            "E2E_REDASH_API_KEY": ingestion.api_key,
        }
        cleanup.callback(_restore_environment, {key: os.environ.get(key) for key in _ENVIRONMENT})
        os.environ.update(values)
        logger.info("Owned Redash container=%s image=%s", container.get_wrapped_container().id, REDASH_IMAGE)
        yield RedashInstance(container, base_url, admin, ingestion, ingestion_email, data_source["id"])


@dataclass
class RedashSource:
    """One test's queries, visualizations, dashboards and widgets, with the IDs Redash assigned them.

    Widgets, and so charts, are keyed `<dashboard>.<visualization>`.
    """

    instance: RedashInstance = field(repr=False)
    schema: str
    namespace: str
    queries: dict[str, QuerySeed]
    visualizations: dict[str, VisualizationSeed]
    dashboards: dict[str, DashboardSeed]
    query_ids: dict[str, int] = field(default_factory=dict)
    visualization_ids: dict[str, int] = field(default_factory=dict)
    dashboard_ids: dict[str, int] = field(default_factory=dict)
    widget_ids: dict[str, int] = field(default_factory=dict)
    _closed: bool = field(default=False, init=False, repr=False)

    def require_active(self) -> None:
        if self._closed:
            raise ValueError("Redash source has already been closed")

    def tag(self, suffix: str) -> str:
        return f"{self.namespace}_{suffix}"

    def tags(self, key: str) -> tuple[str, ...]:
        return tuple(self.tag(suffix) for suffix in self.dashboards[key].tags)

    @property
    def all_tags(self) -> frozenset[str]:
        return frozenset(tag for key in self.dashboards for tag in self.tags(key))

    def archive_dashboard(self, key: str) -> None:
        self.require_active()
        path = f"/dashboards/{self.dashboard_ids[key]}"
        self.instance.admin.delete(path)
        if not self.instance.admin.get(path)["is_archived"]:
            raise AssertionError(f"Redash did not archive {path}")

    def delete_widget(self, chart: str) -> None:
        self.require_active()
        widget = self.widget_ids[chart]
        self.instance.admin.delete(f"/widgets/{widget}")
        dashboard = self.instance.admin.get(f"/dashboards/{self.dashboard_ids[chart.split('.', maxsplit=1)[0]]}")
        if widget in {item["id"] for item in dashboard["widgets"]}:
            raise AssertionError(f"Redash still shows widget {widget} after deleting it")

    def update_dashboard(self, key: str, **changes: Any) -> None:
        self.require_active()
        self.instance.admin.post(f"/dashboards/{self.dashboard_ids[key]}", changes)

    def update_visualization(self, key: str, **changes: Any) -> None:
        self.require_active()
        self.instance.admin.post(f"/visualizations/{self.visualization_ids[key]}", changes)


def _archive_if_present(api: RedashApi, path: str) -> None:
    try:
        api.delete(path)
    except RedashApiError as error:
        if error.status != 404:
            raise


def instance_content(instance: RedashInstance) -> tuple[set[int], set[int], set[int]]:
    """IDs of every listed dashboard (as the admin and as the connector's user) and every query."""
    return (
        {item["id"] for item in instance.admin.all("/dashboards")},
        {item["id"] for item in instance.ingestion.all("/dashboards")},
        {item["id"] for item in instance.admin.all("/queries")},
    )


def _create_content(source: RedashSource, cleanup: ExitStack) -> None:
    admin = source.instance.admin
    for seed in source.queries.values():
        query = admin.post(
            "/queries",
            {"name": seed.name, "query": seed.sql, "data_source_id": source.instance.data_source_id, "options": {}},
        )
        source.query_ids[seed.key] = query["id"]
        cleanup.callback(_archive_if_present, admin, f"/queries/{query['id']}")
        admin.post(f"/queries/{query['id']}", {"is_draft": False})
    for seed in source.visualizations.values():
        options = {} if seed.series is None else {"globalSeriesType": seed.series}
        visualization = admin.post(
            "/visualizations",
            {
                "query_id": source.query_ids[seed.query],
                "type": seed.type,
                "name": seed.name,
                "description": seed.description or "",
                "options": options,
            },
        )
        source.visualization_ids[seed.key] = visualization["id"]
    for seed in source.dashboards.values():
        dashboard = admin.post("/dashboards", {"name": seed.name})
        source.dashboard_ids[seed.key] = dashboard["id"]
        cleanup.callback(_archive_if_present, admin, f"/dashboards/{dashboard['id']}")
        if seed.text is not None:
            admin.post(
                "/widgets",
                {
                    "dashboard_id": dashboard["id"],
                    "visualization_id": None,
                    "text": seed.text,
                    "width": 1,
                    "options": {},
                },
            )
        for key in seed.visualizations:
            widget = admin.post(
                "/widgets",
                {
                    "dashboard_id": dashboard["id"],
                    "visualization_id": source.visualization_ids[key],
                    "text": "",
                    "width": 1,
                    "options": {},
                },
            )
            source.widget_ids[f"{seed.key}.{key}"] = widget["id"]
        admin.post(f"/dashboards/{dashboard['id']}", {"is_draft": False, "tags": list(source.tags(seed.key))})


@contextmanager
def fresh_redash_source(instance: RedashInstance, postgres_source: PostgresSource) -> Iterator[RedashSource]:
    leftovers = instance_content(instance)
    if any(leftovers):
        raise AssertionError(
            f"Redash lists objects this test does not own (dashboards, reader's dashboards, queries): {leftovers}"
        )
    source: RedashSource | None = None
    try:
        with ExitStack() as cleanup:
            source = RedashSource(
                instance,
                postgres_source.schema,
                f"e2e{uuid.uuid4().hex[:12]}",
                {seed.key: seed for seed in query_seeds(postgres_source.schema)},
                {seed.key: seed for seed in VISUALIZATION_SEEDS},
                {seed.key: seed for seed in DASHBOARD_SEEDS},
            )
            _create_content(source, cleanup)
            dashboards = set(source.dashboard_ids.values())
            owned = (dashboards, dashboards, set(source.query_ids.values()))
            observed = instance_content(instance)
            if observed != owned:
                raise AssertionError(f"Redash content {observed} is not exactly the owned {owned}")
            logger.info("Owned Redash content namespace=%s", source.namespace)
            yield source
    finally:
        if source is not None:
            source._closed = True
