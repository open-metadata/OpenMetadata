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
"""A disposable Metabase per worker, backed by the Postgres fixture, and owned content per test.

The connector lists every collection and question in the instance, so a test only gets an exact
inventory if the instance holds nothing but its own objects. Each worker therefore owns a whole
Metabase; each test creates one collection with its questions and dashboards, checks that nothing
else exists before ingesting, and hard-deletes what it created on the way out.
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
from tenacity import Retrying, retry_if_exception_type, stop_after_delay, wait_fixed
from testcontainers.core.container import DockerContainer

from ..runtime.ci import mask_secrets
from .baseline import DASHBOARD_SEEDS, CardSeed, DashboardSeed, card_seeds

if TYPE_CHECKING:
    from collections.abc import Iterator

    from ..postgres.source import PostgresInstance, PostgresSource

logger = logging.getLogger(__name__)

# The current LTS line, multi-arch (amd64 and arm64), pinned by digest so a rebuilt tag cannot change a run.
METABASE_IMAGE = "metabase/metabase:v0.64.10@sha256:7ec36e06187071aae517c76cdb64598d907c655772aa5fd5bf39aa204b1abd54"
_PORT = 3000
_READY_SECONDS = 300
_SYNC_SECONDS = 120
_HTTP_TIMEOUT_SECONDS = 30
_SESSION_HEADER = "X-Metabase-Session"
_ENVIRONMENT = ("E2E_METABASE_HOST_PORT", "E2E_METABASE_USERNAME", "E2E_METABASE_PASSWORD")


class MetabaseApiError(RuntimeError):
    def __init__(self, method: str, path: str, status: int) -> None:
        super().__init__(f"Metabase {method} {path} returned HTTP {status}")
        self.status = status


@dataclass(frozen=True)
class MetabaseApi:
    """JSON calls as one Metabase user; never logs the session or request bodies."""

    base_url: str
    session: str = field(repr=False)

    def call(self, method: str, path: str, payload: Any = None) -> Any:
        response = requests.request(
            method,
            f"{self.base_url}/api{path}",
            json=payload,
            headers={_SESSION_HEADER: self.session},
            timeout=_HTTP_TIMEOUT_SECONDS,
        )
        if not response.ok:
            raise MetabaseApiError(method, path, response.status_code)
        return response.json() if response.content else None

    def get(self, path: str) -> Any:
        return self.call("GET", path)

    def post(self, path: str, payload: Any) -> Any:
        return self.call("POST", path, payload)

    def put(self, path: str, payload: Any) -> Any:
        return self.call("PUT", path, payload)

    def delete(self, path: str) -> None:
        self.call("DELETE", path)


def _password() -> str:
    # Metabase rejects passwords without mixed case, a digit and a symbol.
    value = f"{secrets.token_urlsafe(24)}aA1!"
    mask_secrets(value)
    return value


def _login(base_url: str, email: str, password: str) -> MetabaseApi:
    response = requests.post(
        f"{base_url}/api/session",
        json={"username": email, "password": password},
        timeout=_HTTP_TIMEOUT_SECONDS,
    )
    if not response.ok:
        raise MetabaseApiError("POST", "/session", response.status_code)
    session = response.json()["id"]
    mask_secrets(session)
    return MetabaseApi(base_url, session)


def _wait_until_healthy(base_url: str) -> None:
    def healthy() -> None:
        response = requests.get(f"{base_url}/api/health", timeout=5)
        assert response.ok and response.json().get("status") == "ok", f"Metabase not ready: {response.status_code}"

    Retrying(
        retry=retry_if_exception_type((AssertionError, requests.RequestException)),
        stop=stop_after_delay(_READY_SECONDS),
        wait=wait_fixed(1),
        reraise=True,
    )(healthy)


def _set_up_admin(base_url: str, email: str, password: str) -> MetabaseApi:
    token = requests.get(f"{base_url}/api/session/properties", timeout=_HTTP_TIMEOUT_SECONDS).json()["setup-token"]
    response = requests.post(
        f"{base_url}/api/setup",
        json={
            "token": token,
            "user": {"email": email, "password": password, "first_name": "E2E", "last_name": "Admin"},
            "prefs": {"site_name": "cli-e2e-v2", "allow_tracking": False},
        },
        timeout=_HTTP_TIMEOUT_SECONDS,
    )
    if not response.ok:
        raise MetabaseApiError("POST", "/setup", response.status_code)
    session = response.json()["id"]
    mask_secrets(session)
    return MetabaseApi(base_url, session)


def _all_users_group(admin: MetabaseApi) -> int:
    groups = admin.get("/permissions/group")
    return next(group["id"] for group in groups if group["name"] == "All Users")


def _restrict_collections_to_read(admin: MetabaseApi) -> None:
    """Every non-admin may only read the root collection, and so every collection created under it."""
    graph = admin.get("/collection/graph")
    group = str(_all_users_group(admin))
    admin.put("/collection/graph", {"revision": graph["revision"], "groups": {group: {"root": "read"}}})


@dataclass(frozen=True)
class MetabaseInstance:
    container: DockerContainer = field(repr=False)
    base_url: str
    admin: MetabaseApi = field(repr=False)
    ingestion: MetabaseApi = field(repr=False)
    ingestion_email: str
    database_id: int
    database_name: str


def _restore_environment(previous: dict[str, str | None]) -> None:
    for key, value in previous.items():
        if value is None:
            os.environ.pop(key, None)
        else:
            os.environ[key] = value


@contextmanager
def fresh_metabase_instance(postgres: PostgresInstance) -> Iterator[MetabaseInstance]:
    """Boot Metabase, create its admin and a read-only ingestion user, and register the Postgres source."""
    admin_email = "e2e-admin@example.com"
    ingestion_email = "e2e-ingestion@example.com"
    admin_password = _password()
    ingestion_password = _password()
    with ExitStack() as cleanup:
        container = (
            DockerContainer(METABASE_IMAGE)
            .with_env("MB_LOAD_SAMPLE_CONTENT", "false")
            .with_env("MB_ANON_TRACKING_ENABLED", "false")
            .with_env("MB_CHECK_FOR_UPDATES", "false")
            .with_env("JAVA_OPTS", "-Xmx768m")
            .with_exposed_ports(_PORT)
        )
        cleanup.callback(container.stop)
        container.start()
        base_url = f"http://{container.get_container_host_ip()}:{container.get_exposed_port(_PORT)}"
        _wait_until_healthy(base_url)
        admin = _set_up_admin(base_url, admin_email, admin_password)
        _restrict_collections_to_read(admin)
        admin.post(
            "/user",
            {"first_name": "E2E", "last_name": "Ingestion", "email": ingestion_email, "password": ingestion_password},
        )
        ingestion = _login(base_url, ingestion_email, ingestion_password)

        # Metabase reaches Postgres container-to-container; the CLI keeps using the published port.
        wrapped = postgres.container.get_wrapped_container()
        postgres_ip = postgres.container.get_docker_client().bridge_ip(wrapped.id)
        url = postgres.ingestion_engine.url
        database = admin.post(
            "/database",
            {
                "engine": "postgres",
                "name": "e2e_postgres",
                "details": {
                    "host": postgres_ip,
                    "port": 5432,
                    "dbname": url.database,
                    "user": url.username,
                    "password": url.password,
                    "ssl": False,
                },
            },
        )
        values = {
            "E2E_METABASE_HOST_PORT": base_url,
            "E2E_METABASE_USERNAME": ingestion_email,
            "E2E_METABASE_PASSWORD": ingestion_password,
        }
        cleanup.callback(_restore_environment, {key: os.environ.get(key) for key in _ENVIRONMENT})
        os.environ.update(values)
        logger.info("Owned Metabase container=%s image=%s", container.get_wrapped_container().id, METABASE_IMAGE)
        yield MetabaseInstance(
            container, base_url, admin, ingestion, ingestion_email, database["id"], url.database or ""
        )


@dataclass
class MetabaseSource:
    """One test's collection, questions and dashboards, with the IDs Metabase assigned them."""

    instance: MetabaseInstance = field(repr=False)
    schema: str
    collection_id: int
    collection_name: str
    cards: dict[str, CardSeed]
    dashboards: dict[str, DashboardSeed]
    card_ids: dict[str, int] = field(default_factory=dict)
    dashboard_ids: dict[str, int] = field(default_factory=dict)
    _closed: bool = field(default=False, init=False, repr=False)

    def require_active(self) -> None:
        if self._closed:
            raise ValueError("Metabase source has already been closed")

    def delete_card(self, key: str) -> None:
        self.require_active()
        self.instance.admin.delete(f"/card/{self.card_ids[key]}")
        _require_gone(self.instance.admin, f"/card/{self.card_ids[key]}")

    def delete_dashboard(self, key: str) -> None:
        self.require_active()
        self.instance.admin.delete(f"/dashboard/{self.dashboard_ids[key]}")
        _require_gone(self.instance.admin, f"/dashboard/{self.dashboard_ids[key]}")

    def update_dashboard(self, key: str, **changes: Any) -> None:
        self.require_active()
        self.instance.admin.put(f"/dashboard/{self.dashboard_ids[key]}", changes)

    def update_card(self, key: str, **changes: Any) -> None:
        self.require_active()
        self.instance.admin.put(f"/card/{self.card_ids[key]}", changes)


def _require_gone(api: MetabaseApi, path: str) -> None:
    try:
        api.get(path)
    except MetabaseApiError as error:
        if error.status == 404:
            return
        raise
    raise AssertionError(f"Metabase still serves {path} after deleting it")


def _delete_if_present(api: MetabaseApi, path: str) -> None:
    try:
        api.delete(path)
    except MetabaseApiError as error:
        if error.status != 404:
            raise


def instance_content(api: MetabaseApi) -> tuple[set[int], set[int], set[Any]]:
    """IDs of every question, dashboard and non-personal collection the connector could list."""
    cards = {card["id"] for card in api.get("/card")}
    collections = api.get("/collection")
    dashboards = {
        item["id"]
        for collection in collections
        for item in api.get(f"/collection/{collection['id']}/items?models=dashboard")["data"]
    }
    shared = {
        collection["id"]
        for collection in collections
        if collection["id"] != "root" and collection.get("personal_owner_id") is None
    }
    return cards, dashboards, shared


def _sync_tables(instance: MetabaseInstance, schema: str, names: set[str]) -> dict[str, int]:
    """Have Metabase discover the new schema and return its table IDs by name."""
    admin = instance.admin
    admin.post(f"/database/{instance.database_id}/sync_schema", {})

    def discovered() -> dict[str, int]:
        tables = admin.get(f"/database/{instance.database_id}/metadata")["tables"]
        found = {table["name"]: table["id"] for table in tables if table["schema"] == schema}
        assert names <= found.keys(), f"Metabase has not synced {sorted(names - found.keys())} yet"
        return found

    return Retrying(
        retry=retry_if_exception_type(AssertionError),
        stop=stop_after_delay(_SYNC_SECONDS),
        wait=wait_fixed(0.5),
        reraise=True,
    )(discovered)


def _dataset_query(seed: CardSeed, database_id: int, tables: dict[str, int]) -> dict[str, Any]:
    if seed.sql is not None:
        return {"type": "native", "native": {"query": seed.sql}, "database": database_id}
    return {"type": "query", "query": {"source-table": tables[seed.source_table or ""]}, "database": database_id}


def _create_content(source: MetabaseSource, tables: dict[str, int], cleanup: ExitStack) -> None:
    admin = source.instance.admin
    for seed in source.cards.values():
        card = admin.post(
            "/card",
            {
                "name": seed.name,
                "display": seed.display,
                "description": seed.description,
                "visualization_settings": {},
                "collection_id": source.collection_id,
                "dataset_query": _dataset_query(seed, source.instance.database_id, tables),
            },
        )
        source.card_ids[seed.key] = card["id"]
        cleanup.callback(_delete_if_present, admin, f"/card/{card['id']}")
    for seed in source.dashboards.values():
        dashboard = admin.post(
            "/dashboard",
            {"name": seed.name, "description": seed.description, "collection_id": source.collection_id},
        )
        source.dashboard_ids[seed.key] = dashboard["id"]
        cleanup.callback(_delete_if_present, admin, f"/dashboard/{dashboard['id']}")
        dashcards = [
            {"id": -position, "card_id": source.card_ids[key], "row": 0, "col": 4 * position, "size_x": 4, "size_y": 4}
            for position, key in enumerate(seed.cards, start=1)
        ]
        admin.put(f"/dashboard/{dashboard['id']}", {"dashcards": dashcards})


@contextmanager
def fresh_metabase_source(instance: MetabaseInstance, postgres_source: PostgresSource) -> Iterator[MetabaseSource]:
    admin = instance.admin
    leftovers = instance_content(admin)
    if any(leftovers):
        raise AssertionError(
            f"Metabase holds objects this test does not own (cards, dashboards, collections): {leftovers}"
        )
    tables = _sync_tables(instance, postgres_source.schema, {"customers", "transactions"})
    name = f"e2e_{uuid.uuid4().hex[:12]}"
    source: MetabaseSource | None = None
    try:
        with ExitStack() as cleanup:
            collection = admin.post("/collection", {"name": name, "color": "#509EE3"})
            cleanup.callback(_archive_collection, admin, collection["id"])
            source = MetabaseSource(
                instance,
                postgres_source.schema,
                collection["id"],
                name,
                {seed.key: seed for seed in card_seeds(postgres_source.schema)},
                {seed.key: seed for seed in DASHBOARD_SEEDS},
            )
            _create_content(source, tables, cleanup)
            owned = (set(source.card_ids.values()), set(source.dashboard_ids.values()), {source.collection_id})
            observed = instance_content(admin)
            if observed != owned:
                raise AssertionError(f"Metabase content {observed} is not exactly the owned {owned}")
            logger.info("Owned Metabase collection=%s", name)
            yield source
    finally:
        if source is not None:
            source._closed = True


def _archive_collection(api: MetabaseApi, collection_id: int) -> None:
    # Collections cannot be hard-deleted; an archived one is no longer listed to the connector.
    api.put(f"/collection/{collection_id}", {"archived": True})
