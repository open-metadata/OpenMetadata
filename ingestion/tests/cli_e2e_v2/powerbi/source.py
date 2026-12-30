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
"""Owned PowerBI workspaces, copied from the reviewed fixture, and the check-only source dashboard.

The tenant is shared, so the suite creates one `cli-e2e-v2-<uuid>` workspace per test, imports the
fixture reports into it and deletes the whole workspace afterwards, on success and on failure. It
never changes anything it did not create: the source workspace is only read and exported.

API budget: the connector's admin path spends one `GetGroupsAsAdmin` and one `GetDashboardsAsAdmin`
call (each capped at 50 per hour per tenant) per CLI run. This module spends neither: it reads with
the workspace APIs and checks scanned schemas with `PostWorkspaceInfo`, whose cap is 500 per hour.
"""

from __future__ import annotations

import logging
import time
import uuid
from contextlib import ExitStack, contextmanager
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any

import requests
from tenacity import Retrying, retry_if_exception_type, stop_after_delay, wait_fixed

from ..runtime.ci import mask_secrets
from ..server import Env
from .baseline import (
    OWNED_DASHBOARD,
    OWNED_WORKSPACE_PREFIX,
    REPORTS,
    REPORTS_BY_KEY,
    SOURCE_WORKSPACE_ID,
    SOURCE_WORKSPACE_NAME,
    TILE_DASHBOARD,
    Report,
)

if TYPE_CHECKING:
    from collections.abc import Iterator

logger = logging.getLogger(__name__)

CLIENT_ID_ENV = "E2E_POWERBI_CLIENT_ID"
CLIENT_SECRET_ENV = "E2E_POWERBI_CLIENT_SECRET"
TENANT_ID_ENV = "E2E_POWERBI_TENANT_ID"
_SCOPE = "https://analysis.windows.net/powerbi/api/.default"
_API = "https://api.powerbi.com/v1.0/myorg"
_HTTP_TIMEOUT_SECONDS = 120
_IMPORT_SECONDS = 180
_SCAN_SECONDS = 300
_TOKEN_MARGIN_SECONDS = 300
_RETRY_WAITS = (5, 15, 45)


class FixtureDriftError(AssertionError):
    """The shared source no longer matches `baseline.py`: re-review the fixture, then update the baseline."""


class PowerBIApiError(RuntimeError):
    def __init__(self, method: str, path: str, status: int, detail: str) -> None:
        super().__init__(f"PowerBI {method} {path.split('?', maxsplit=1)[0]} returned HTTP {status}: {detail[:300]}")
        self.status = status


@dataclass
class PowerBIApi:
    """REST calls as the service principal; never logs the token, the secret or request bodies."""

    tenant_id: str = field(repr=False)
    client_id: str = field(repr=False)
    client_secret: str = field(repr=False)
    _token: str = field(default="", repr=False)
    _expires_at: float = 0.0

    @classmethod
    def from_env(cls) -> PowerBIApi:
        api = cls(Env(TENANT_ID_ENV).get(), Env(CLIENT_ID_ENV).get(), Env(CLIENT_SECRET_ENV).get())
        mask_secrets(api.client_secret, api.tenant_id, api.client_id)
        return api

    def _bearer(self) -> str:
        if time.monotonic() > self._expires_at - _TOKEN_MARGIN_SECONDS:
            response = requests.post(
                f"https://login.microsoftonline.com/{self.tenant_id}/oauth2/v2.0/token",
                data={
                    "grant_type": "client_credentials",
                    "client_id": self.client_id,
                    "client_secret": self.client_secret,
                    "scope": _SCOPE,
                },
                timeout=_HTTP_TIMEOUT_SECONDS,
            )
            if not response.ok:
                raise PowerBIApiError("POST", "/oauth2/v2.0/token", response.status_code, "token request refused")
            body = response.json()
            self._token = body["access_token"]
            mask_secrets(self._token)
            self._expires_at = time.monotonic() + int(body["expires_in"])
        return self._token

    def call(self, method: str, path: str, *, payload: Any = None, files: Any = None, raw: bool = False) -> Any:
        """One call, retried on throttling and on the service's transient 5xx answers.

        Retrying a create is safe here: everything is created inside a workspace the test owns, whose
        contents are checked exactly before use, so a duplicate fails setup instead of going unnoticed.
        """
        for wait in (*_RETRY_WAITS, None):
            response = requests.request(
                method,
                f"{_API}{path}",
                json=payload,
                files=files,
                headers={"Authorization": f"Bearer {self._bearer()}"},
                timeout=_HTTP_TIMEOUT_SECONDS,
            )
            if wait is None or (response.status_code != 429 and response.status_code < 500):
                break
            logger.warning(
                "PowerBI %s %s answered %s; retrying", method, path.split("?", maxsplit=1)[0], response.status_code
            )
            time.sleep(wait)
        if not response.ok:
            raise PowerBIApiError(method, path, response.status_code, response.text)
        if raw:
            return response.content
        return response.json() if response.content else None

    def get(self, path: str) -> Any:
        return self.call("GET", path)

    def values(self, path: str) -> list[dict[str, Any]]:
        return self.get(path)["value"]


def _report_shape(api: PowerBIApi, workspace_id: str, report_id: str) -> tuple[str, tuple[tuple[str, str], ...]]:
    report = api.get(f"/groups/{workspace_id}/reports/{report_id}")
    pages = api.values(f"/groups/{workspace_id}/reports/{report_id}/pages")
    ordered = sorted(pages, key=lambda page: page.get("order", 0))
    return report["name"], tuple((page["name"], page["displayName"]) for page in ordered)


def _declared_shape(report: Report) -> tuple[str, tuple[tuple[str, str], ...]]:
    return report.name, tuple((page.name, page.display_name) for page in report.pages)


def _require(condition: bool, message: str) -> None:
    if not condition:
        raise FixtureDriftError(message)


def verify_source_fixture(api: PowerBIApi) -> None:
    """Every declared source report, page, dataset and tile, by ID; any difference is drift."""
    workspace = api.get(f"/groups?$filter=id eq '{SOURCE_WORKSPACE_ID}'")["value"]
    _require(
        [item["name"] for item in workspace] == [SOURCE_WORKSPACE_NAME],
        f"source workspace {SOURCE_WORKSPACE_ID} is {[item['name'] for item in workspace]}",
    )
    datasets = {item["id"]: item for item in api.values(f"/groups/{SOURCE_WORKSPACE_ID}/datasets")}
    for report in REPORTS:
        actual = _report_shape(api, SOURCE_WORKSPACE_ID, report.source_id)
        _require(
            actual == _declared_shape(report), f"source report {report.key}: {actual} != {_declared_shape(report)}"
        )
        bound = api.get(f"/groups/{SOURCE_WORKSPACE_ID}/reports/{report.source_id}")["datasetId"]
        _require(bound == report.source_dataset_id, f"source report {report.key} is bound to dataset {bound}")
        dataset = datasets.get(report.source_dataset_id)
        _require(dataset is not None, f"source dataset of {report.key} is missing")
        assert dataset is not None
        _require(
            (dataset["name"], dataset.get("description")) == (report.name, report.dataset_description),
            f"source dataset of {report.key}: {(dataset['name'], dataset.get('description'))}",
        )
    dashboard = api.get(f"/groups/{SOURCE_WORKSPACE_ID}/dashboards/{TILE_DASHBOARD.id}")
    _require(dashboard["displayName"] == TILE_DASHBOARD.display_name, f"source dashboard is {dashboard['displayName']}")
    tiles = {
        (tile["id"], tile.get("title"), tile.get("reportId"))
        for tile in api.values(f"/groups/{SOURCE_WORKSPACE_ID}/dashboards/{TILE_DASHBOARD.id}/tiles")
    }
    declared = {(tile.id, tile.title, REPORTS_BY_KEY[tile.report_key].source_id) for tile in TILE_DASHBOARD.tiles}
    _require(tiles == declared, f"source dashboard tiles {sorted(tiles)} != {sorted(declared)}")
    named = [
        item["displayName"]
        for item in api.values(f"/groups/{SOURCE_WORKSPACE_ID}/dashboards")
        if item["displayName"] == TILE_DASHBOARD.display_name
    ]
    reports = [
        item["name"]
        for item in api.values(f"/groups/{SOURCE_WORKSPACE_ID}/reports")
        if item["name"] == TILE_DASHBOARD.tiles[0].report_key
    ]
    # The check-only test filters the shared workspace by these names, so they must stay unique.
    _require(named == [TILE_DASHBOARD.display_name], f"dashboards named {TILE_DASHBOARD.display_name}: {len(named)}")
    _require(len(reports) == 1, f"reports named {TILE_DASHBOARD.tiles[0].report_key}: {len(reports)}")


@dataclass(frozen=True)
class PowerBIInstance:
    """The verified source fixture and its exported reports, held in memory only."""

    api: PowerBIApi = field(repr=False)
    exports: dict[str, bytes] = field(repr=False)


def powerbi_tenant() -> PowerBIInstance:
    """Verify the source fixture, then export its reports once for every test of the session."""
    api = PowerBIApi.from_env()
    verify_source_fixture(api)
    exports = {
        report.key: api.call("GET", f"/groups/{SOURCE_WORKSPACE_ID}/reports/{report.source_id}/Export", raw=True)
        for report in REPORTS
    }
    return PowerBIInstance(api, exports)


@dataclass
class OwnedWorkspace:
    """One test's workspace: the imported reports and datasets, and one empty dashboard."""

    api: PowerBIApi = field(repr=False)
    name: str
    id: str
    report_ids: dict[str, str] = field(default_factory=dict)
    dataset_ids: dict[str, str] = field(default_factory=dict)
    dashboard_id: str | None = None
    active: bool = True

    def require_active(self) -> None:
        if not self.active:
            raise RuntimeError(f"workspace {self.name} has been removed")

    @property
    def project_pattern(self) -> str:
        """Anchored, with nothing to escape: the connector sends it as `trim(name) eq '<name>'`."""
        return f"^{self.name}$"

    def delete_report(self, key: str) -> None:
        self.api.call("DELETE", f"/groups/{self.id}/reports/{self.report_ids[key]}")

    def delete_dataset(self, key: str) -> None:
        """PowerBI deletes the dataset's reports with it."""
        self.api.call("DELETE", f"/groups/{self.id}/datasets/{self.dataset_ids[key]}")

    def copy_report_content(self, target: str, source: str) -> None:
        """Replace `target`'s pages with `source`'s; the report keeps its ID, name and dataset."""
        self.api.call(
            "POST",
            f"/groups/{self.id}/reports/{self.report_ids[target]}/UpdateReportContent",
            payload={
                "sourceReport": {"sourceReportId": self.report_ids[source], "sourceWorkspaceId": self.id},
                "sourceType": "ExistingReport",
            },
        )

    def delete_dashboard(self) -> None:
        self.api.call("DELETE", f"/groups/{self.id}/dashboards/{self.dashboard_id}")

    def content(self) -> tuple[dict[str, tuple[str, str]], dict[str, str], dict[str, int]]:
        """Reports (name -> id, dataset id), datasets (name -> id) and dashboards (name -> tiles)."""
        reports = self.api.values(f"/groups/{self.id}/reports")
        datasets = self.api.values(f"/groups/{self.id}/datasets")
        dashboards = self.api.values(f"/groups/{self.id}/dashboards")
        return (
            {item["name"]: (item["id"], item["datasetId"]) for item in reports},
            {item["name"]: item["id"] for item in datasets},
            {
                item["displayName"]: len(self.api.values(f"/groups/{self.id}/dashboards/{item['id']}/tiles"))
                for item in dashboards
            },
        )

    def verify_copy(self) -> None:
        """The workspace holds exactly the imported fixture, each report with its declared pages."""
        reports, datasets, dashboards = self.content()
        _require(set(reports) == set(REPORTS_BY_KEY), f"owned reports {sorted(reports)}")
        _require(set(datasets) == set(REPORTS_BY_KEY), f"owned datasets {sorted(datasets)}")
        _require(dashboards == {OWNED_DASHBOARD: 0}, f"owned dashboards {dashboards}")
        described = {item["name"]: item.get("description") for item in self.api.values(f"/groups/{self.id}/datasets")}
        for report in REPORTS:
            report_id, dataset_id = reports[report.key]
            _require(dataset_id == datasets[report.key], f"owned report {report.key} is bound to {dataset_id}")
            actual = _report_shape(self.api, self.id, report_id)
            _require(actual == _declared_shape(report), f"owned report {report.key}: {actual}")
            # A dataset's description lives in the service, not in the .pbix, so an import has none.
            _require(described[report.key] is None, f"owned dataset {report.key} description {described[report.key]!r}")

    def scanned_schema(self) -> dict[str, dict[str, tuple[tuple[str, str], ...]]]:
        """Dataset -> table -> (column, type), as the admin scanner the connector reads reports them."""
        scan = self.api.call(
            "POST",
            "/admin/workspaces/getInfo?datasetExpressions=True&datasetSchema=True",
            payload={"workspaces": [self.id]},
        )
        for attempt in Retrying(
            stop=stop_after_delay(_SCAN_SECONDS), wait=wait_fixed(3), retry=retry_if_exception_type(AssertionError)
        ):
            with attempt:
                status = self.api.get(f"/admin/workspaces/scanStatus/{scan['id']}")["status"]
                assert status == "Succeeded", f"scan {status}"
        result = self.api.get(f"/admin/workspaces/scanResult/{scan['id']}")
        (workspace,) = result["workspaces"]
        return {
            dataset["name"]: {
                table["name"]: tuple((column["name"], column["dataType"]) for column in table.get("columns", []))
                for table in dataset.get("tables", [])
            }
            for dataset in workspace.get("datasets", [])
        }

    def verify_scanned_schema(self) -> None:
        """Wait until the scanner reports the declared tables and columns; drift if it never does."""
        declared = {
            report.key: {
                table.name: tuple((column.name, column.source_type) for column in table.columns)
                for table in report.tables
            }
            for report in REPORTS
            if report.key in self.dataset_ids
        }
        deadline = time.monotonic() + _SCAN_SECONDS
        while True:
            actual = self.scanned_schema()
            if actual == declared:
                return
            if time.monotonic() > deadline:
                raise FixtureDriftError(f"scanned schema {actual} != declared {declared}")
            time.sleep(15)


def _find_workspace(api: PowerBIApi, name: str) -> list[dict[str, Any]]:
    return api.values(f"/groups?$filter=name eq '{name}'")


def _delete_workspace(api: PowerBIApi, workspace_id: str, name: str) -> None:
    try:
        api.call("DELETE", f"/groups/{workspace_id}")
    except PowerBIApiError as error:
        if error.status != 404:
            raise
    if _find_workspace(api, name):
        raise RuntimeError(f"workspace {name} still exists after deletion")


def _create_workspace(api: PowerBIApi, name: str, cleanup: ExitStack) -> str:
    try:
        created = api.call("POST", "/groups?workspaceV2=True", payload={"name": name})
    except Exception:
        # A timed-out create may still have succeeded: remove whatever carries the owned name.
        for item in _find_workspace(api, name):
            _delete_workspace(api, item["id"], name)
        raise
    cleanup.callback(_delete_workspace, api, created["id"], name)
    return created["id"]


def _import(api: PowerBIApi, workspace: OwnedWorkspace, key: str, pbix: bytes) -> None:
    started = api.call(
        "POST",
        f"/groups/{workspace.id}/imports?datasetDisplayName={key}.pbix&nameConflict=Abort",
        files={"file": (f"{key}.pbix", pbix, "application/octet-stream")},
    )
    for attempt in Retrying(
        stop=stop_after_delay(_IMPORT_SECONDS), wait=wait_fixed(3), retry=retry_if_exception_type(AssertionError)
    ):
        with attempt:
            state = api.get(f"/groups/{workspace.id}/imports/{started['id']}")
            assert state["importState"] != "Publishing", "import still publishing"
    if state["importState"] != "Succeeded":
        raise RuntimeError(f"import of {key} ended {state['importState']}")
    (report,) = state["reports"]
    (dataset,) = state["datasets"]
    workspace.report_ids[key] = report["id"]
    workspace.dataset_ids[key] = dataset["id"]


def _create_content(workspace: OwnedWorkspace, instance: PowerBIInstance) -> None:
    for report in REPORTS:
        _import(instance.api, workspace, report.key, instance.exports[report.key])
    workspace.dashboard_id = instance.api.call(
        "POST", f"/groups/{workspace.id}/dashboards", payload={"name": OWNED_DASHBOARD}
    )["id"]


@contextmanager
def fresh_powerbi_workspace(instance: PowerBIInstance) -> Iterator[OwnedWorkspace]:
    """Create, fill and verify one owned workspace; delete it whatever happens."""
    name = f"{OWNED_WORKSPACE_PREFIX}{uuid.uuid4().hex}"
    with ExitStack() as cleanup:
        workspace_id = _create_workspace(instance.api, name, cleanup)
        workspace = OwnedWorkspace(instance.api, name, workspace_id)
        cleanup.callback(setattr, workspace, "active", False)
        _create_content(workspace, instance)
        workspace.verify_copy()
        logger.info("PowerBI owned workspace ready")
        yield workspace


def owned_workspace_names(api: PowerBIApi) -> set[str]:
    return {item["name"] for item in api.values(f"/groups?$filter=startswith(name,'{OWNED_WORKSPACE_PREFIX}')")}
