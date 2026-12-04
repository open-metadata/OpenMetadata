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
"""The shared Tableau template, checked before use, and per-test projects holding copies of it.

The site is shared with the v1 suite and other teams, so this module only ever reads the template
and only ever changes or deletes what it published itself, by the LUIDs it recorded at creation.

A Tableau personal access token allows one session at a time: a second sign-in ends the first. The
CLI signs in with the same token, so every operation here opens its own session and signs out
before returning, and no session is ever held across a `cli.run`.

Two halves, because Tableau's Metadata API, which the connector reads data models, fields, upstream
tables and custom SQL from, did not index a freshly published copy within 28 minutes:

- `verify_template()` checks the pre-provisioned template (REST and Metadata API) against
  `baseline.py` and returns the IDs the catalog contracts expect. Nothing is written.
- `owned_project()` publishes copies of the template into a project the test owns. Workbooks,
  views and tags come from REST and are visible at once, so the repeat, deletion and filter
  contracts run against these copies with data models switched off.
"""

from __future__ import annotations

import logging
import re
import tempfile
import time
import uuid
import zipfile
from contextlib import ExitStack, contextmanager
from dataclasses import dataclass, field
from pathlib import Path
from typing import TYPE_CHECKING

import requests
import tableauserverclient as tsc
from defusedxml import ElementTree
from tableauserverclient.server.endpoint.exceptions import InternalServerError, ServerResponseError
from tenacity import Retrying, retry_if_exception_type, stop_after_attempt, wait_fixed

from ..runtime.ci import mask_secrets
from ..server import Env
from . import baseline
from .catalog import CUSTOM_SQL_QUERY, WORKBOOK_QUERY, WorkbookCatalog, workbook_catalog

if TYPE_CHECKING:
    from collections.abc import Iterable, Iterator

logger = logging.getLogger(__name__)

API_VERSION = "3.26"
OWNED_PREFIX = "cli-e2e-v2-"
_GONE_SECONDS = 60
_NOT_FOUND = "404"


class FixtureDriftError(AssertionError):
    """The pre-provisioned template no longer matches `baseline.py`; review it and update the baseline."""


def _host() -> str:
    return Env("E2E_TABLEAU_HOST_PORT").get().rstrip("/")


@contextmanager
def tableau_session() -> Iterator[tsc.Server]:
    """One signed-in session, always signed out; never hold one across a CLI run."""
    secret = Env("E2E_TABLEAU_PAT_SECRET").get()
    mask_secrets(secret)
    auth = tsc.PersonalAccessTokenAuth(Env("E2E_TABLEAU_PAT_NAME").get(), secret, site_id=Env("E2E_TABLEAU_SITE").get())
    server = tsc.Server(_host(), use_server_version=False)
    server.version = API_VERSION
    server.auth.sign_in(auth)
    mask_secrets(server.auth_token or "")
    try:
        yield server
    finally:
        server.auth.sign_out()


@dataclass(frozen=True)
class PublishedView:
    luid: str
    name: str
    content_url: str
    tags: frozenset[str]


@dataclass(frozen=True)
class PublishedWorkbook:
    """A workbook as REST reports it: the names OM gives its dashboard and charts."""

    luid: str
    name: str
    project: str
    content_url: str
    webpage_url: str
    tags: frozenset[str]
    views: tuple[PublishedView, ...]

    def view(self, name: str) -> PublishedView:
        return next(view for view in self.views if view.name == name)


def _read_workbook(server: tsc.Server, luid: str) -> PublishedWorkbook:
    item = server.workbooks.get_by_id(luid)
    server.workbooks.populate_views(item)
    return PublishedWorkbook(
        luid=item.id,
        name=item.name,
        project=item.project_name,
        content_url=item.content_url,
        webpage_url=item.webpage_url,
        tags=frozenset(item.tags),
        views=tuple(
            sorted(
                (PublishedView(view.id, view.name, view.content_url, frozenset(view.tags)) for view in item.views),
                key=lambda view: view.name,
            )
        ),
    )


def _check_published(workbook: PublishedWorkbook, *, name: str, project: str) -> None:
    diffs = []
    if workbook.name != name or workbook.project != project:
        diffs.append(f"workbook {workbook.name!r} in {workbook.project!r}, expected {name!r} in {project!r}")
    if {view.name for view in workbook.views} != {view.name for view in baseline.VIEWS}:
        diffs.append(f"views {sorted(view.name for view in workbook.views)}")
    if workbook.tags != baseline.TAGS:
        diffs.append(f"workbook tags {sorted(workbook.tags)}")
    diffs += [f"view {view.name} tags {sorted(view.tags)}" for view in workbook.views if view.tags != baseline.TAGS]
    if diffs:
        raise FixtureDriftError("; ".join(diffs))


# -----------------------------------------------------------------------------
# template files
# -----------------------------------------------------------------------------


def _xml_member(archive: Path, suffix: str) -> tuple[str, str]:
    with zipfile.ZipFile(archive) as packaged:
        members = [name for name in packaged.namelist() if name.endswith(suffix)]
        if len(members) != 1:
            raise FixtureDriftError(f"{archive.name}: expected one {suffix} member, found {members}")
        return members[0], packaged.read(members[0]).decode("utf-8")


def check_template_files(workbook_xml: str, datasource_xml: str) -> None:
    """Fail on any difference between the downloaded template and `baseline.py`."""
    workbook = ElementTree.fromstring(workbook_xml)
    kinds = {sheet.get("name"): "worksheet" for sheet in workbook.iter("worksheet")}
    zones = {}
    for dashboard in workbook.iter("dashboard"):
        kinds[dashboard.get("name")] = "story" if dashboard.get("type") == "storyboard" else "dashboard"
        named = frozenset(zone.get("name") for zone in dashboard.iter("zone") if zone.get("name"))
        if named:
            zones[dashboard.get("name")] = named
    diffs = []
    if kinds != {view.name: view.kind for view in baseline.VIEWS}:
        diffs.append(f"workbook views {kinds}")
    if zones != baseline.DASHBOARD_ZONES:
        diffs.append(f"dashboard zones {zones}")
    references = {
        connection.get("dbname") for connection in workbook.iter("connection") if connection.get("class") == "sqlproxy"
    }
    if references != {baseline.TEMPLATE_DATASOURCE_CONTENT_URL}:
        diffs.append(f"workbook datasource references {references}")
    datasource = ElementTree.fromstring(datasource_xml)
    queries = {
        baseline.normalized_sql(relation.text or "")
        for relation in datasource.iter("relation")
        if relation.get("type") == "text"
    }
    if queries != {baseline.normalized_sql(baseline.CUSTOM_SQL)}:
        diffs.append("datasource custom SQL differs from baseline.CUSTOM_SQL")
    calculated = {column.get("caption") for column in datasource.iter("column") if column.get("formula") is not None}
    calculated |= {
        column.get("caption")
        for column in datasource.iter("column")
        if any(child.tag == "calculation" for child in column)
    }
    if calculated != set(baseline.CALCULATED_FIELDS):
        diffs.append(f"datasource calculated fields {sorted(str(name) for name in calculated)}")
    if diffs:
        raise FixtureDriftError("template files drifted: " + "; ".join(diffs))


@dataclass(frozen=True)
class TemplateFiles:
    workbook: Path
    datasource: Path
    workbook_member: str
    workbook_xml: str


def _download_template(server: tsc.Server, directory: Path) -> TemplateFiles:
    workbook = Path(
        server.workbooks.download(
            baseline.TEMPLATE_WORKBOOK_LUID, filepath=str(directory / "workbook"), include_extract=False
        )
    )
    datasource = Path(
        server.datasources.download(
            baseline.TEMPLATE_DATASOURCE_LUID, filepath=str(directory / "datasource"), include_extract=False
        )
    )
    member, workbook_xml = _xml_member(workbook, ".twb")
    _, datasource_xml = _xml_member(datasource, ".tds")
    check_template_files(workbook_xml, datasource_xml)
    return TemplateFiles(workbook, datasource, member, workbook_xml)


def repoint_workbook(workbook_xml: str, content_url: str) -> str:
    """Point the workbook's published-datasource connection at `content_url` instead of the template's."""
    template = baseline.TEMPLATE_DATASOURCE_CONTENT_URL
    replacements = (
        (f"dbname='{template}'", f"dbname='{content_url}'"),
        (f"id='{template}'", f"id='{content_url}'"),
        (f"/datasources/{template}?", f"/datasources/{content_url}?"),
    )
    for old, new in replacements:
        if old not in workbook_xml:
            raise FixtureDriftError(f"template workbook has no {old!r} to repoint")
        workbook_xml = workbook_xml.replace(old, new)
    if re.search(rf"['/]{re.escape(template)}['?]", workbook_xml):
        raise FixtureDriftError("template workbook still references the template datasource after repointing")
    return workbook_xml


# -----------------------------------------------------------------------------
# check-only template
# -----------------------------------------------------------------------------


def _metadata_query(server: tsc.Server, query: str, variables: dict[str, str] | None = None) -> dict:
    """A Metadata API read, retried on the transient 5xx and dropped connections the site returns."""
    return Retrying(
        retry=retry_if_exception_type((InternalServerError, requests.ConnectionError)),
        stop=stop_after_attempt(5),
        wait=wait_fixed(10),
        reraise=True,
    )(server.metadata.query, query, variables=variables)


@dataclass(frozen=True)
class TemplateFixture:
    workbook: PublishedWorkbook
    catalog: WorkbookCatalog


def verify_template() -> TemplateFixture:
    """Read the template over REST and the Metadata API and fail on any difference from the baseline."""
    with tableau_session() as server, tempfile.TemporaryDirectory(prefix="e2e_tableau_") as directory:
        workbook = _read_workbook(server, baseline.TEMPLATE_WORKBOOK_LUID)
        _check_published(workbook, name=baseline.WORKBOOK_NAME, project=baseline.TEMPLATE_PROJECT)
        datasource = server.datasources.get_by_id(baseline.TEMPLATE_DATASOURCE_LUID)
        if datasource.project_name != baseline.TEMPLATE_PROJECT or datasource.name != baseline.DATASOURCE_NAME:
            raise FixtureDriftError(f"template datasource is {datasource.name!r} in {datasource.project_name!r}")
        item = server.workbooks.get_by_id(baseline.TEMPLATE_WORKBOOK_LUID)
        updated = {
            "workbook": item.updated_at.isoformat() if item.updated_at else None,
            "datasource": datasource.updated_at.isoformat() if datasource.updated_at else None,
        }
        if updated != baseline.TEMPLATE_UPDATED_AT:
            raise FixtureDriftError(
                f"template republished: updatedAt {updated}, baseline {baseline.TEMPLATE_UPDATED_AT}"
            )
        _download_template(server, Path(directory))
        try:
            catalog = workbook_catalog(
                _metadata_query(server, WORKBOOK_QUERY, {"luid": baseline.TEMPLATE_WORKBOOK_LUID}),
                _metadata_query(server, CUSTOM_SQL_QUERY),
                workbook_luid=baseline.TEMPLATE_WORKBOOK_LUID,
                workbook_name=baseline.WORKBOOK_NAME,
                project_name=baseline.TEMPLATE_PROJECT,
                datasource_luid=baseline.TEMPLATE_DATASOURCE_LUID,
            )
        except AssertionError as error:
            raise FixtureDriftError(f"template catalog drifted: {error}") from error
    return TemplateFixture(workbook, catalog)


# -----------------------------------------------------------------------------
# owned copies
# -----------------------------------------------------------------------------


def _gone(fetch, luid: str) -> bool:
    try:
        fetch(luid)
    except ServerResponseError as error:
        if str(error.code).startswith(_NOT_FOUND):
            return True
        raise
    return False


def _delete_verified(delete, fetch, luid: str, kind: str) -> None:
    """Delete by LUID and wait for the item itself to 404; listings lag behind deletes."""
    if not _gone(fetch, luid):
        try:
            delete(luid)
        except ServerResponseError as error:
            if not str(error.code).startswith(_NOT_FOUND):
                raise
    deadline = time.monotonic() + _GONE_SECONDS
    while not _gone(fetch, luid):
        if time.monotonic() > deadline:
            raise RuntimeError(f"owned Tableau {kind} {luid} still exists after delete")
        time.sleep(2)


@dataclass
class OwnedProject:
    """A project this test created, the datasource copy and the workbook copies published into it."""

    name: str
    project_id: str
    datasource_luid: str
    workbooks: dict[str, PublishedWorkbook] = field(default_factory=dict)
    deleted: set[str] = field(default_factory=set)

    def require_active(self, key: str) -> PublishedWorkbook:
        if key in self.deleted or key not in self.workbooks:
            raise ValueError(f"workbook {key} is not an active copy in {self.name}")
        return self.workbooks[key]

    def rename_workbook(self, key: str, name: str) -> PublishedWorkbook:
        workbook = self.require_active(key)
        with tableau_session() as server:
            item = server.workbooks.get_by_id(workbook.luid)
            item.name = name
            server.workbooks.update(item)
            self.workbooks[key] = _read_workbook(server, workbook.luid)
        if self.workbooks[key].name != name:
            raise RuntimeError(f"rename of {workbook.luid} did not take effect")
        return self.workbooks[key]

    def retag_workbook(self, key: str, *, add: Iterable[str] = (), remove: Iterable[str] = ()) -> PublishedWorkbook:
        workbook = self.require_active(key)
        with tableau_session() as server:
            added, removed = set(add), set(remove)
            if added:
                server.workbooks.add_tags(workbook.luid, added)
            for tag in removed:
                server.workbooks.delete_tags(workbook.luid, tag)
            self.workbooks[key] = _read_workbook(server, workbook.luid)
        if self.workbooks[key].tags != (workbook.tags | added) - removed:
            raise RuntimeError(f"retag of {workbook.luid} did not take effect: {sorted(self.workbooks[key].tags)}")
        return self.workbooks[key]

    def delete_workbook(self, key: str) -> None:
        workbook = self.require_active(key)
        with tableau_session() as server:
            _delete_verified(server.workbooks.delete, server.workbooks.get_by_id, workbook.luid, "workbook")
        self.deleted.add(key)


def _publish_workbook(server: tsc.Server, project: OwnedProject, name: str, xml: str) -> str:
    with tempfile.TemporaryDirectory(prefix="e2e_tableau_twb_") as directory:
        path = Path(directory) / f"{name}.twb"
        path.write_text(xml, encoding="utf-8")
        # The server would otherwise sign in to Redshift through the datasource copy, which
        # carries no embedded credentials; ingestion reads only Tableau's metadata.
        item = server.workbooks.publish(
            tsc.WorkbookItem(project.project_id, name=name, show_tabs=True),
            str(path),
            tsc.Server.PublishMode.CreateNew,
            skip_connection_check=True,
        )
    return item.id


def _check_repointed(server: tsc.Server, luid: str, content_url: str) -> None:
    """The stored copy must read the datasource copy, never the template datasource the other suites use."""
    with tempfile.TemporaryDirectory(prefix="e2e_tableau_check_") as directory:
        path = Path(server.workbooks.download(luid, filepath=str(Path(directory) / "copy"), include_extract=False))
        xml = path.read_text(encoding="utf-8") if path.suffix == ".twb" else _xml_member(path, ".twb")[1]
    references = {
        connection.get("dbname")
        for connection in ElementTree.fromstring(xml).iter("connection")
        if connection.get("class") == "sqlproxy"
    }
    if references != {content_url}:
        raise RuntimeError(f"workbook copy {luid} reads datasources {sorted(map(str, references))}")


@contextmanager
def owned_project(workbook_names: dict[str, str]) -> Iterator[OwnedProject]:
    """A fresh project with one datasource copy and one workbook copy per `workbook_names` entry.

    Cleanup is registered as soon as the project exists, deletes every recorded item by LUID before
    the project, and confirms each is gone; it runs on setup failures as well as after the test.
    """
    if not workbook_names or len(set(workbook_names.values())) != len(workbook_names):
        raise ValueError("workbook copies need distinct names")
    name = f"{OWNED_PREFIX}{uuid.uuid4().hex}"
    with ExitStack() as cleanup:
        with tableau_session() as server:
            created = server.projects.create(
                tsc.ProjectItem(name=name, description="Owned by a CLI E2E v2 test; deleted when it ends.")
            )
            project = OwnedProject(name=name, project_id=created.id, datasource_luid="")
            cleanup.callback(_remove_project, project)
            with tempfile.TemporaryDirectory(prefix="e2e_tableau_") as directory:
                files = _download_template(server, Path(directory))
                datasource = server.datasources.publish(
                    tsc.DatasourceItem(project.project_id, name=baseline.DATASOURCE_NAME),
                    str(files.datasource),
                    tsc.Server.PublishMode.CreateNew,
                )
                project.datasource_luid = datasource.id
                xml = repoint_workbook(files.workbook_xml, datasource.content_url)
                for key, workbook_name in workbook_names.items():
                    luid = _publish_workbook(server, project, workbook_name, xml)
                    project.workbooks[key] = _read_workbook(server, luid)
                    _check_repointed(server, luid, datasource.content_url)
                    server.workbooks.add_tags(luid, set(baseline.TAGS))
                    for view in project.workbooks[key].views:
                        server.views.add_tags(view.luid, set(baseline.TAGS))
                    project.workbooks[key] = _read_workbook(server, luid)
                    _check_published(project.workbooks[key], name=workbook_name, project=name)
        yield project


def _remove_project(project: OwnedProject) -> None:
    with tableau_session() as server:
        for workbook in project.workbooks.values():
            _delete_verified(server.workbooks.delete, server.workbooks.get_by_id, workbook.luid, "workbook")
        if project.datasource_luid:
            _delete_verified(
                server.datasources.delete, server.datasources.get_by_id, project.datasource_luid, "datasource"
            )
        _delete_verified(server.projects.delete, server.projects.get_by_id, project.project_id, "project")


def owned_leftovers() -> list[str]:
    """Names of projects this suite owns that still exist on the site."""
    with tableau_session() as server:
        return sorted(item.name for item in tsc.Pager(server.projects) if item.name.startswith(OWNED_PREFIX))


__all__ = [
    "FixtureDriftError",
    "OwnedProject",
    "PublishedWorkbook",
    "TemplateFixture",
    "owned_leftovers",
    "owned_project",
    "tableau_session",
    "verify_template",
]
