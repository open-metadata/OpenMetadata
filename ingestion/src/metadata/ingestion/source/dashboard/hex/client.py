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
"""
REST Auth & Client for Hex
"""

import traceback
from collections.abc import Iterator
from typing import TypeVar

import yaml

from metadata.generated.schema.entity.services.connections.dashboard.hexConnection import (
    HexConnection,
)
from metadata.ingestion.connections.source_api_client import TrackedREST
from metadata.ingestion.ometa.client import ClientConfig
from metadata.ingestion.source.dashboard.hex.models import (
    Cell,
    CellContents,
    CellListResponse,
    DataConnection,
    DataConnectionsResponse,
    PagedResponse,
    Project,
    ProjectExport,
    ProjectListResponse,
    ProjectRun,
    ProjectRunsResponse,
    SqlCellContents,
)
from metadata.utils.constants import AUTHORIZATION_HEADER
from metadata.utils.helpers import clean_uri
from metadata.utils.logger import utils_logger

logger = utils_logger()


class HexAccessDeniedError(Exception):
    """The token isn't allowed to read this; asking again won't change that"""


PageT = TypeVar("PageT", bound=PagedResponse)

# The token isn't allowed to read it, so it won't be readable on a retry either;
# any other failure is transient
UNAVAILABLE_STATUSES = {403, 404}

HEADERS = {
    "accept": "application/json",
    "Content-Type": "application/json",
}


class HexApiClient:
    """
    REST Auth & Client for Hex
    """

    client: TrackedREST
    # Single slot: the chart, data model and lineage stages of a project share its export
    _export: tuple[str, dict | Exception] | None = None
    _export_denied_logged = False
    _workspace_id: str | None = None
    # The token isn't allowed to read it, so asking again for every URL would only fail again
    _workspace_id_denied = False

    def __init__(self, config: HexConnection):
        self.config = config

        client_config = ClientConfig(
            base_url=clean_uri(config.hostPort),
            api_version="api/v1",
            auth_header=AUTHORIZATION_HEADER,
            auth_token=lambda: (self.config.token.get_secret_value(), 0),
            auth_token_mode="Bearer",
            extra_headers=HEADERS,
            # Hex allows ~30 requests/minute per endpoint and answers 429 past that;
            # the project export is called once per project, so 429 must be retried.
            retry_codes=[429, 503, 504],
            limit_codes=[],
        )

        self.client = TrackedREST(client_config, source_name="hex")

    def test_project(self) -> None:
        """
        Test the connection to Hex
        """
        try:
            response = self.client.get("/projects?limit=1")
            # Check if we got a successful response with data
            if not response or not isinstance(response, dict):
                raise Exception("Invalid response from Hex API")  # noqa: TRY002, TRY301
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Failed to test connection: {exc}")
            raise

    def get_projects(self) -> list[Project]:
        """
        Every project and component of the workspace. Raises when any page fails: the
        projects of the pages after it would otherwise read as deleted.
        """
        return [
            project
            for page in self._paginate("/projects", {"includeComponents": "true"}, ProjectListResponse)
            for project in page.values
        ]

    def get_project_cells(self, project_id: str) -> list[Cell] | None:
        """
        Fetch the SQL cells of a project, in notebook order. None means they could not
        be read this time, as opposed to a project with no cells.

        The export comes first: only it names each cell's result variable, which
        chained SQL cells query instead of a warehouse table. The cells API, which
        loses those chains, is only used when the export is not allowed at all; on a
        transient export failure the cells it would give are incomplete, so None.
        """
        try:
            return _flatten_export_cells(self._get_export(project_id).get("cells") or [])
        except Exception as exc:
            logger.debug(traceback.format_exc())
            if _status_code(exc) not in UNAVAILABLE_STATUSES:
                logger.warning("Error exporting Hex project %s: %s", project_id, exc)
                return None
            logger.debug("Hex project %s can't be exported, reading its cells instead: %s", project_id, exc)
        try:
            return [
                cell
                for page in self._paginate("/cells", {"projectId": project_id}, CellListResponse)
                for cell in page.values
            ]
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning("Error fetching cells for project %s: %s", project_id, exc)
            return None

    def get_component_ids(self, project_id: str) -> list[str] | None:
        """
        The components the project imports, in notebook order. Only the export names them:
        a project with no export (404) imports none, a token that may not export (403) raises
        HexAccessDeniedError, and None means the export failed this time.
        """
        try:
            return _flatten_component_ids(self._get_export(project_id).get("cells") or [])
        except Exception as exc:
            logger.debug(traceback.format_exc())
            if _status_code(exc) == 403:
                raise HexAccessDeniedError(
                    f"Hex denied the export of project {project_id} (HTTP 403): the token lacks export permission"
                ) from exc
            if _status_code(exc) == 404:
                return []
            logger.warning("Could not read the components of Hex project %s: %s", project_id, exc)
            return None

    def _get_export(self, project_id: str) -> dict:
        if not self._export or self._export[0] != project_id:
            try:
                export = ProjectExport.model_validate(
                    self.client.post("/projects/export", json={"projectId": project_id})
                )
                self._export = (project_id, _load_export(export.content))
            except Exception as exc:
                # Kept, so the next stage of the same project doesn't spend another call to fail again
                self._export = (project_id, exc)
                if _status_code(exc) in UNAVAILABLE_STATUSES and not self._export_denied_logged:
                    self._export_denied_logged = True
                    logger.warning(
                        "Hex denied the export of project %s (HTTP %s): without exports, SQL cells reading"
                        " another cell's dataframe get no lineage, and imported components are not read."
                        " Further denied exports are logged at DEBUG: %s",
                        project_id,
                        _status_code(exc),
                        exc,
                    )
        result = self._export[1]
        if isinstance(result, Exception):
            raise result
        return result

    def get_last_run(self, project_id: str, status: str | None = None) -> ProjectRun | None:
        """The project's most recent run, or its most recent one with this status"""
        params: dict = {"limit": 1, "runTriggerFilter": "ALL"}
        if status:
            params["statusFilter"] = status
        try:
            runs = ProjectRunsResponse.model_validate(self.client.get(f"/projects/{project_id}/runs", data=params)).runs
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning("Could not read the runs of Hex project %s: %s", project_id, exc)
            return None
        return runs[0] if runs else None

    def get_data_connections(self) -> dict[str, DataConnection] | None:
        """
        Data connections by id, for their warehouse type and default database and
        schema. None when they can't be read this time; HexAccessDeniedError when the
        token isn't allowed to read them, which a retry won't change.
        """
        try:
            return {
                connection.id: connection
                for page in self._paginate("/data-connections", {}, DataConnectionsResponse)
                for connection in page.values
            }
        except Exception as exc:
            logger.debug(traceback.format_exc())
            if _status_code(exc) in UNAVAILABLE_STATUSES:
                raise HexAccessDeniedError(f"Hex data connections can't be read with this token: {exc}") from exc
            logger.warning("Error fetching data connections: %s", exc)
            return None

    def _paginate(self, path: str, params: dict, model: type[PageT]) -> Iterator[PageT]:
        params = {**params, "limit": 100}
        cursors: set[str] = set()
        while True:
            page = model.model_validate(self.client.get(path, data=params))
            yield page
            if not page.pagination or not page.pagination.after:
                return
            if page.pagination.after in cursors:
                # Following it loops forever; stopping here would pass a partial listing off as whole
                raise RuntimeError(f"Hex returned the cursor of an earlier page again while listing {path}")
            cursors.add(page.pagination.after)
            params["after"] = page.pagination.after

    @property
    def workspace_id(self) -> str | None:
        """
        Hex app URLs are scoped by the workspace (org) UUID, which no project endpoint returns.
        Asked again after a transient failure, so one failed call doesn't drop every URL of the run.
        """
        if self._workspace_id is None and not self._workspace_id_denied:
            try:
                response = self.client.get("/users/me")
                if not isinstance(response, dict):
                    raise TypeError(f"Unexpected /users/me response: {response!r}")  # noqa: TRY301
                workspace_id = response["org"]["id"]
                if not workspace_id:
                    raise TypeError(f"Unexpected /users/me response: {response!r}")  # noqa: TRY301
                self._workspace_id = workspace_id
            except Exception as exc:
                logger.debug(traceback.format_exc())
                # A reply in a shape we can't read won't change on the next call; only HTTP errors may
                self._workspace_id_denied = isinstance(exc, (TypeError, KeyError)) or (
                    _status_code(exc) in UNAVAILABLE_STATUSES
                )
                logger.warning("Could not fetch the Hex workspace id, URLs are skipped until it is: %s", exc)
        return self._workspace_id

    def get_project_url(self, project: Project) -> str | None:
        """
        Build the URL for a project
        """
        if not self.workspace_id:
            return None
        # Only editors can open the notebook (/hex); a published app (/app) is viewable by everyone
        path = "app" if project.lastPublishedAt else "hex"
        return f"{clean_uri(self.config.hostPort)}/{self.workspace_id}/{path}/{project.id}"


class _ExportLoader(yaml.SafeLoader):
    """
    Every value the export gives is text, so only null is resolved: a cell labelled `no` or
    `2024` must not reach the model as a bool or an int
    """


_ExportLoader.yaml_implicit_resolvers = {
    first: [(tag, regexp) for tag, regexp in resolvers if tag == "tag:yaml.org,2002:null"]
    for first, resolvers in yaml.SafeLoader.yaml_implicit_resolvers.items()
}


def _load_export(content: str) -> dict:
    try:
        return yaml.load(content, Loader=_ExportLoader) or {}
    except yaml.YAMLError:
        # PyYAML rejects a tab inside a plain scalar (`text: id<TAB>email`), which YAML allows
        # and Hex writes; tabs are never indentation in valid YAML, so spaces keep the structure
        return yaml.load(content.replace("\t", " "), Loader=_ExportLoader) or {}


def _flatten_export_cells(export_cells: list[dict]) -> list[Cell]:
    """SQL cells of an export, with the ones nested in collapsible sections in place"""
    cells = []
    for export_cell in export_cells:
        config = export_cell.get("config") or {}
        if export_cell.get("cellType") == "SQL":
            cells.append(
                Cell(
                    # The export's cellId is the cells API's staticId, the id kept across versions
                    id=export_cell["cellId"],
                    staticId=export_cell["cellId"],
                    cellType="SQL",
                    label=export_cell.get("cellLabel"),
                    dataConnectionId=config.get("dataConnectionId"),
                    resultVariableName=config.get("resultVariableName"),
                    contents=CellContents(sqlCell=SqlCellContents(source=config.get("source"))),
                )
            )
        cells.extend(_flatten_export_cells(config.get("cells") or []))
    return cells


def _flatten_component_ids(export_cells: list[dict]) -> list[str]:
    """Ids of the components an export imports, with the ones nested in collapsible sections"""
    component_ids = []
    for export_cell in export_cells:
        config = export_cell.get("config") or {}
        if export_cell.get("cellType") == "COMPONENT_IMPORT":
            component_id = (config.get("component") or {}).get("id")
            if component_id and component_id not in component_ids:
                component_ids.append(component_id)
        component_ids.extend(
            nested for nested in _flatten_component_ids(config.get("cells") or []) if nested not in component_ids
        )
    return component_ids


def _status_code(exc: Exception) -> int | None:
    """HTTP status of a failed call: an APIError carries it, a requests HTTPError on its response"""
    status = getattr(exc, "status_code", None)
    return status if status is not None else getattr(getattr(exc, "response", None), "status_code", None)
