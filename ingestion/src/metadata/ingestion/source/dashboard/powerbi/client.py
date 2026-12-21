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
REST Auth & Client for PowerBi
"""

import base64
import json
import math
import traceback
from collections.abc import Callable
from contextlib import suppress
from copy import deepcopy
from dataclasses import dataclass
from enum import Enum
from http import HTTPStatus
from time import monotonic, sleep
from typing import Any, cast

import msal
import requests
from cachetools import LRUCache
from dateutil.parser import isoparse
from pydantic import BaseModel, ConfigDict

from metadata.generated.schema.entity.services.connections.dashboard.powerBIConnection import (
    PowerBIConnection,
)
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.connections.source_api_client import TrackedREST
from metadata.ingestion.ometa.client import ClientConfig, LimitsException
from metadata.ingestion.source.dashboard.powerbi.file_client import PowerBiFileClient
from metadata.ingestion.source.dashboard.powerbi.models import (
    DashboardsResponse,
    DataflowExportResponse,
    Dataset,
    DatasetResponse,
    Datasource,
    DatasourcesResponse,
    Group,
    GroupsResponse,
    PowerBIDashboard,
    PowerBIDirectQueryRefreshSchedule,
    PowerBIRefreshSchedule,
    PowerBIReport,
    PowerBiTable,
    PowerBiToken,
    ReportPage,
    ReportPagesAPIResponse,
    ReportsResponse,
    TablesResponse,
    Tile,
    TilesResponse,
    Workspaces,
    WorkSpaceScanResponse,
)
from metadata.utils.filters import validate_regex
from metadata.utils.helpers import clean_uri
from metadata.utils.logger import utils_logger
from metadata.utils.time_utils import datetime_to_timestamp

logger = utils_logger()

GETGROUPS_DEFAULT_PARAMS = {"$top": "1", "$skip": "0"}
API_RESPONSE_MESSAGE_KEY = "message"
AUTH_TOKEN_MAX_RETRIES = 5
AUTH_TOKEN_RETRY_WAIT = 120

# GetGroupsAsAdmin caps $top at 5000 and is rate limited to 50 requests/hour per
# tenant, so paging in the largest allowed chunks keeps the shared quota intact.
# https://learn.microsoft.com/en-us/rest/api/power-bi/admin/groups-get-groups-as-admin#limitations
MAX_PAGINATION_ENTITY_PER_PAGE = 5000
# Mirrors the schema default, applied when the connection sets the field to null.
DEFAULT_PAGINATION_ENTITY_PER_PAGE = 100

# Bounds the error body kept in the step's error log.
ERROR_DETAIL_LIMIT = 200

# Retry budget for bounded GETs, summing to 6s. Both must be capped: the client is
# retry=100/retry_wait=30 for ingestion throughput and the sleep grows per attempt,
# so a rate-limited call sleeps ~42h - and ~2.8h if only the wait is capped.
BOUNDED_GET_MAX_RETRIES = 2
BOUNDED_GET_RETRY_WAIT_SECONDS = 2
REFRESH_HISTORY_LIMIT = 60
# Admin mode can list thousands of workspaces. Each is read once per run, so an evicted
# workspace's reachability is never needed again.
REFRESH_HISTORY_WORKSPACES_TRACKED = 1000

# Dataflow Gen2 with CI/CD is a Fabric item: its definition is only readable through the
# Fabric REST API, which accepts the Power BI token (both are the same Entra resource).
# ponytail: public cloud only; map sovereign-cloud apiURLs to their Fabric hosts once a tenant needs it.
PUBLIC_POWERBI_API_URL = "https://api.powerbi.com"
FABRIC_API_URL = "https://api.fabric.microsoft.com"
# ADR:2026-12-09-powerbi-fabric-dataflow-definition-waits-at-most-120s
FABRIC_OPERATION_TIMEOUT_SECONDS = 120
FABRIC_OPERATION_DEFAULT_WAIT_SECONDS = 2
FABRIC_MAX_RETRIES = 3
FABRIC_RETRY_WAIT_SECONDS = 10


def _completed_refresh_timestamp(entry: object, group_id: str, dataset_id: str) -> int | None:
    if not isinstance(entry, dict) or entry.get("status") != "Completed":
        return None
    end_time = entry.get("endTime")
    completed_at = None
    if isinstance(end_time, str):
        with suppress(ValueError, OverflowError):
            parsed = isoparse(end_time)
            if parsed.tzinfo is not None:
                completed_at = datetime_to_timestamp(parsed, milliseconds=True)
    if completed_at is None:
        logger.debug(
            "Ignoring a completed refresh of Power BI dataset %s in workspace %s: endTime %r is not a "
            "timezone-aware ISO 8601 time.",
            dataset_id,
            group_id,
            end_time,
        )
    return completed_at


class RefreshReadIssue(Enum):
    """Why a refresh history or refresh schedule read produced nothing."""

    THROTTLED = "throttled"
    NO_PERMISSION = "no_permission"
    WORKSPACE_UNREACHABLE = "workspace_unreachable"
    UNSUPPORTED = "unsupported"
    UNAVAILABLE = "unavailable"


@dataclass(frozen=True)
class RefreshHistoryRead:
    """The newest successful completion in a model's refresh history, or why there is none."""

    completed_at: int | None = None
    issue: RefreshReadIssue | None = None
    detail: str = ""


@dataclass(frozen=True)
class RefreshScheduleRead:
    """The schedule Power BI keeps for a model, or why there is none."""

    schedule: PowerBIRefreshSchedule | PowerBIDirectQueryRefreshSchedule | None = None
    issue: RefreshReadIssue | None = None
    detail: str = ""


class PowerBiApiError(Exception):
    """A Power BI REST API call answered with a non-success HTTP status."""

    def __init__(self, status_code: int, path: str, detail: str) -> None:
        super().__init__(f"Power BI API returned HTTP {status_code} for {path}: {detail}")
        self.status_code = status_code
        self.path = path


# Similar inner methods with mode client. That's fine.
# pylint: disable=duplicate-code
class PowerBiApiClient:
    """
    REST Auth & Client for PowerBi
    """

    client: TrackedREST

    def __init__(self, config: PowerBIConnection):
        self.config = config
        self._refresh_history_rate_limited = False
        self._refresh_history_reachable: LRUCache[str, bool] = LRUCache(maxsize=REFRESH_HISTORY_WORKSPACES_TRACKED)
        self._refresh_schedule_rate_limited = False
        self.pagination_entity_per_page = min(
            MAX_PAGINATION_ENTITY_PER_PAGE,
            self.config.pagination_entity_per_page or DEFAULT_PAGINATION_ENTITY_PER_PAGE,
        )
        self.msal_client = msal.ConfidentialClientApplication(
            client_id=self.config.clientId,
            client_credential=self.config.clientSecret.get_secret_value(),
            authority=self.config.authorityURI + self.config.tenantId,
        )
        client_config = ClientConfig(
            base_url=clean_uri(self.config.apiURL),
            api_version="v1.0",
            auth_token=self.get_auth_token,
            auth_header="Authorization",
            allow_redirects=True,
            retry_codes=[429],
            retry=100,
            retry_wait=30,
        )
        self.client = TrackedREST(client_config, source_name="powerbi")
        self.fabric_client = TrackedREST(
            ClientConfig(
                base_url=FABRIC_API_URL,
                api_version="v1",
                auth_token=self.get_auth_token,
                auth_header="Authorization",
                retry_codes=[429],
                retry=FABRIC_MAX_RETRIES,
                retry_wait=FABRIC_RETRY_WAIT_SECONDS,
            ),
            source_name="powerbi",
        )

    def get_auth_token(self) -> tuple[str, str]:
        """
        Method to generate PowerBi access token
        """
        logger.info("Generating PowerBi access token")

        response_data = self.get_auth_token_from_cache()
        if not response_data:
            logger.info("Token does not exist in the cache. Getting a new token.")
            response_data = self.generate_new_auth_token()
        response_data = response_data or {}
        auth_response = PowerBiToken(**response_data)
        if not auth_response.access_token:
            raise InvalidSourceException(
                f"Failed to generate the PowerBi access token. Please check provided config {response_data}"
            )

        logger.info("PowerBi Access Token generated successfully")
        return auth_response.access_token, auth_response.expires_in

    def generate_new_auth_token(self) -> dict | None:
        """generate new auth token"""
        retry = AUTH_TOKEN_MAX_RETRIES
        while retry:
            try:
                response_data = self.msal_client.acquire_token_for_client(scopes=self.config.scope)
                return response_data  # noqa: RET504, TRY300
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Error generating new auth token: {exc}")
                # wait for time and retry
                retry -= 1
                if retry:
                    logger.warning(
                        f"Error generating new token: {exc}, "
                        f"sleep {AUTH_TOKEN_RETRY_WAIT} seconds retrying {retry} more times.."
                    )
                    sleep(AUTH_TOKEN_RETRY_WAIT)
                else:
                    logger.warning("Could not generate new token after maximum retries, Please check provided configs")
        return None

    def get_auth_token_from_cache(self) -> dict | None:
        """fetch auth token from cache"""
        retry = AUTH_TOKEN_MAX_RETRIES
        while retry:
            try:
                response_data = self.msal_client.acquire_token_silent(scopes=self.config.scope, account=None)
                return response_data  # noqa: RET504, TRY300
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Error getting token from cache: {exc}")
                retry -= 1
                if retry:
                    logger.warning(
                        f"Error getting token from cache: {exc}, "
                        f"sleep {AUTH_TOKEN_RETRY_WAIT} seconds retrying {retry} more times.."
                    )
                    sleep(AUTH_TOKEN_RETRY_WAIT)
                else:
                    logger.warning(
                        "Could not get token from cache after maximum retries, Please check provided configs"
                    )
        return None

    def fetch_dashboards(self) -> list[PowerBIDashboard] | None:
        """Get dashboards method
        Returns:
            List[PowerBIDashboard]
        """
        if self.config.useAdminApis:
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/admin/dashboards)"  # pylint: disable=protected-access  # noqa: RUF010
                " to get dashboards"
            )
            response_data = self.client.get("/myorg/admin/dashboards")
            response = DashboardsResponse(**response_data)
            return response.value
        group = self.fetch_all_workspaces()[0]
        return self.fetch_all_org_dashboards(group_id=group.id)

    def _bounded_get(self, path: str, params: dict | None = None, *, retries: int = BOUNDED_GET_MAX_RETRIES) -> Any:
        """Authenticated GET that raises PowerBiApiError on a non-success status.

        Power BI nests its error code under ``error``. ``get_raw`` keeps the HTTP
        status so callers can distinguish permission failures and throttling.

        An exhausted 429 surfaces as ``LimitsException`` without a message. Map it
        to a status error so diagnostics include the HTTP status.
        """
        try:
            response = self.client.get_raw(
                path,
                data=params,
                retry_wait=BOUNDED_GET_RETRY_WAIT_SECONDS,
                retries=retries,
            )
        except LimitsException as limit_reached:
            raise PowerBiApiError(HTTPStatus.TOO_MANY_REQUESTS, path, str(limit_reached)) from limit_reached
        if not response.ok:
            raise PowerBiApiError(response.status_code, path, response.text[:ERROR_DETAIL_LIMIT])
        return self._response_json(response, path)

    @staticmethod
    def _response_json(response: requests.Response, path: str) -> Any:
        """Decode a success body, rejecting the 200-with-``message`` error shape.

        Power BI can answer 200 with a bare ``{"message": ...}`` instead of the
        expected payload; without this the caller's model would raise an
        unclassifiable ValidationError.
        """
        data = response.json()
        if isinstance(data, dict) and API_RESPONSE_MESSAGE_KEY in data and "value" not in data:
            raise PowerBiApiError(response.status_code, path, str(data[API_RESPONSE_MESSAGE_KEY])[:ERROR_DETAIL_LIMIT])
        return data

    def test_fetch_dashboards(self) -> list[PowerBIDashboard] | None:
        """Fetch dashboards for the test-connection GetDashboards step.

        Separate from ``fetch_dashboards``, which is the ingestion path: that one
        swallows failures and returns None by design, which as a check would report
        "0 dashboards" for an outright error.
        """
        if self.config.useAdminApis:
            response = DashboardsResponse(**self._bounded_get("/myorg/admin/dashboards"))
            return response.value
        groups = GroupsResponse(**self._bounded_get("/myorg/groups", params=GETGROUPS_DEFAULT_PARAMS))
        if not groups.value:
            return []
        group_id = groups.value[0].id
        return DashboardsResponse(**self._bounded_get(f"/myorg/groups/{group_id}/dashboards")).value

    def fetch_all_org_dashboards(self, group_id: str) -> list[PowerBIDashboard] | None:
        """Method to fetch all powerbi dashboards within the group
        Returns:
            List[PowerBIDashboard]
        """
        try:
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/groups/{group_id}/dashboards)"  # pylint: disable=protected-access  # noqa: RUF010
                " to get group dashboards"
            )
            response_data = self.client.get(f"/myorg/groups/{group_id}/dashboards")
            response = DashboardsResponse(**response_data)
            return response.value  # noqa: TRY300
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching group dashboards: {exc}")

        return None

    def fetch_all_org_reports(self, group_id: str) -> list[PowerBIReport] | None:
        """Method to fetch all powerbi reports within the group
        Returns:
            List[PowerBIReport]
        """
        try:
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/groups/{group_id}/reports)"  # pylint: disable=protected-access  # noqa: RUF010
                " to get group reports"
            )
            response_data = self.client.get(f"/myorg/groups/{group_id}/reports")
            response = ReportsResponse(**response_data)
            return response.value  # noqa: TRY300
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching group reports: {exc}")

        return None

    def fetch_all_org_datasets(self, group_id: str) -> list[Dataset] | None:
        """Method to fetch all powerbi datasets within the group
        Returns:
            List[Dataset]
        """
        try:
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/groups/{group_id}/datasets)"  # pylint: disable=protected-access  # noqa: RUF010
                " to get group datasets"
            )
            response_data = self.client.get(f"/myorg/groups/{group_id}/datasets")
            response = DatasetResponse(**response_data)
            return response.value  # noqa: TRY300
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching group datasets: {exc}")

        return None

    def fetch_dataset_last_successful_refresh(self, group_id: str, dataset_id: str) -> RefreshHistoryRead:
        """Read the latest successful completion in a bounded dataset refresh history window.

        A failed read is returned as an issue for the caller to report, not logged here.
        """
        if self._refresh_history_rate_limited or self._refresh_history_reachable.get(group_id) is False:
            return RefreshHistoryRead()
        path = f"/myorg/groups/{group_id}/datasets/{dataset_id}/refreshes"
        try:
            response = self._bounded_get(path, params={"$top": REFRESH_HISTORY_LIMIT}, retries=0)
        except PowerBiApiError as exc:
            return self._unread_refresh_history(group_id, dataset_id, exc.status_code)
        except Exception as exc:  # pylint: disable=broad-except
            return RefreshHistoryRead(
                issue=RefreshReadIssue.UNAVAILABLE,
                detail=(
                    f"Could not read refresh history for Power BI dataset {dataset_id} in workspace {group_id} "
                    f"({type(exc).__name__}). Check Power BI API availability and try again."
                ),
            )

        self._refresh_history_reachable[group_id] = True
        refreshes = response.get("value") if isinstance(response, dict) else None
        if not isinstance(refreshes, list):
            return RefreshHistoryRead(
                issue=RefreshReadIssue.UNAVAILABLE,
                detail=(
                    f"Power BI returned unexpected refresh history for dataset {dataset_id} in workspace {group_id}."
                ),
            )
        return RefreshHistoryRead(
            completed_at=max(
                (
                    timestamp
                    for entry in refreshes[:REFRESH_HISTORY_LIMIT]
                    if (timestamp := _completed_refresh_timestamp(entry, group_id, dataset_id)) is not None
                ),
                default=None,
            )
        )

    def _unread_refresh_history(self, group_id: str, dataset_id: str, status_code: int) -> RefreshHistoryRead:
        """Classify a refused history read and record what it means for the rest of the run."""
        issue = RefreshReadIssue.UNAVAILABLE
        advice = "Check Power BI API availability and try again."
        if status_code == HTTPStatus.TOO_MANY_REQUESTS:
            self._refresh_history_rate_limited = True
            issue = RefreshReadIssue.THROTTLED
            advice = "Power BI throttled the request. Skipping remaining refresh history reads for this run."
        elif status_code in (HTTPStatus.UNAUTHORIZED, HTTPStatus.FORBIDDEN):
            issue = RefreshReadIssue.NO_PERMISSION
            advice = "Verify Power BI authentication and dataset Write permission for the ingestion identity."
        elif (
            status_code == HTTPStatus.NOT_FOUND
            and self.config.useAdminApis
            and group_id not in self._refresh_history_reachable
        ):
            # Admin APIs also list workspaces the identity is not a member of, and there the
            # history endpoint answers 404 for every model.
            self._refresh_history_reachable[group_id] = False
            issue = RefreshReadIssue.WORKSPACE_UNREACHABLE
            advice = (
                "Make the ingestion identity a member of the workspace with Write permission on its semantic "
                "models: admin APIs list the workspace but do not grant access to its refresh history. "
                "Skipping refresh history for the remaining models in this workspace."
            )
        elif status_code == HTTPStatus.UNSUPPORTED_MEDIA_TYPE:
            issue = RefreshReadIssue.UNSUPPORTED
            advice = "Power BI keeps no refresh history for a model that queries its source directly."
        elif status_code in (HTTPStatus.BAD_REQUEST, HTTPStatus.NOT_FOUND):
            advice = "Verify the model supports refresh history and is accessible in this workspace."
        return RefreshHistoryRead(
            issue=issue,
            detail=(
                f"Could not read refresh history for Power BI dataset {dataset_id} in workspace {group_id} "
                f"(HTTP {status_code}). {advice}"
            ),
        )

    def fetch_dataset_refresh_schedule(self, group_id: str, dataset: Dataset) -> RefreshScheduleRead:
        """Read the scheduled refresh of a model that imports its data, or the query cache refresh of one
        that queries its source directly. Each kind has its own endpoint, and the workspace listing's
        isRefreshable tells the kinds apart; without it no read is made.

        A failed read is returned as an issue for the caller to report, not logged here.
        """
        if self._refresh_schedule_rate_limited or dataset.isRefreshable is None:
            return RefreshScheduleRead()
        endpoint = "refreshSchedule" if dataset.isRefreshable else "directQueryRefreshSchedule"
        schedule_type = PowerBIRefreshSchedule if dataset.isRefreshable else PowerBIDirectQueryRefreshSchedule
        try:
            response = self._bounded_get(f"/myorg/groups/{group_id}/datasets/{dataset.id}/{endpoint}", retries=0)
        except PowerBiApiError as exc:
            return self._unread_refresh_schedule(group_id, dataset.id, exc.status_code)
        except Exception as exc:  # pylint: disable=broad-except
            return RefreshScheduleRead(
                issue=RefreshReadIssue.UNAVAILABLE,
                detail=(
                    f"Could not read the refresh schedule of Power BI dataset {dataset.id} in workspace {group_id} "
                    f"({type(exc).__name__}). Check Power BI API availability and try again."
                ),
            )
        return RefreshScheduleRead(schedule=schedule_type.model_validate(response))

    def _unread_refresh_schedule(self, group_id: str, dataset_id: str, status_code: int) -> RefreshScheduleRead:
        """Classify a refused schedule read and record what it means for the rest of the run."""
        issue = RefreshReadIssue.UNAVAILABLE
        advice = "Check Power BI API availability and try again."
        if status_code == HTTPStatus.TOO_MANY_REQUESTS:
            self._refresh_schedule_rate_limited = True
            issue = RefreshReadIssue.THROTTLED
            advice = "Power BI throttled the request. Skipping remaining refresh schedule reads for this run."
        elif status_code in (HTTPStatus.UNAUTHORIZED, HTTPStatus.FORBIDDEN):
            issue = RefreshReadIssue.NO_PERMISSION
            advice = "Verify Power BI authentication and the ingestion identity's access to the semantic model."
        elif status_code in (HTTPStatus.BAD_REQUEST, HTTPStatus.NOT_FOUND, HTTPStatus.UNSUPPORTED_MEDIA_TYPE):
            # Power BI answers these for a model without a schedule of the kind asked for, such as a Fabric item.
            issue = RefreshReadIssue.UNSUPPORTED
            advice = "Power BI keeps no refresh schedule of this kind for the model."
        return RefreshScheduleRead(
            issue=issue,
            detail=(
                f"Could not read the refresh schedule of Power BI dataset {dataset_id} in workspace {group_id} "
                f"(HTTP {status_code}). {advice}"
            ),
        )

    def fetch_all_org_tiles(self, group_id: str, dashboard_id: str) -> list[Tile] | None:
        """Method to fetch all powerbi dashboard tiles
        Returns:
            List[Tile]
        """
        try:
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/groups/{group_id}/dashboards/{dashboard_id}/tiles)"  # pylint: disable=protected-access  # noqa: RUF010
                " to get dashboard tiles"
            )
            response_data = self.client.get(f"/myorg/groups/{group_id}/dashboards/{dashboard_id}/tiles")
            response = TilesResponse(**response_data)
            return response.value  # noqa: TRY300
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching dashboard tiles: {exc}")

        return None

    def fetch_dataset_tables(self, group_id: str, dataset_id: str) -> list[PowerBiTable] | None:
        """Method to fetch dataset tables
        Returns:
            List[PowerBiTable]
        """
        try:
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/groups/{group_id}/datasets/{dataset_id}/tables)"  # pylint: disable=protected-access  # noqa: RUF010
                " to get dataset tables"
            )
            response_data = self.client.get(f"/myorg/groups/{group_id}/datasets/{dataset_id}/tables")
            if response_data:
                response = TablesResponse(**response_data)
                return response.value
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching dataset tables: {exc}")

        return None

    def fetch_report_pages(self, group_id: str, report_id: str) -> list[ReportPage] | None:
        """Fetch the pages of a report in a group: empty when it has none, None when they cannot be read
        API: https://learn.microsoft.com/en-us/rest/api/power-bi/reports/get-pages-in-group
        """
        try:
            # https://api.powerbi.com/v1.0/myorg/groups/4e57dcbb-***/reports/a2902011-***/pages
            response_data = self.client.get(f"/myorg/groups/{group_id}/reports/{report_id}/pages")
            if response_data:
                response = ReportPagesAPIResponse(**response_data)
                if not response.value:
                    logger.debug(
                        "Report pages API returned no pages for report [%s] in workspace [%s]", report_id, group_id
                    )
                return response.value or []
            # REST.get answers None for an error status, as Power BI nests the error `code` under `error`
            logger.debug(
                "Report pages API returned an empty response for report [%s] in workspace [%s]", report_id, group_id
            )
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching report pages: {exc}")
        return None

    def fetch_report_datasources(self, group_id: str, report_id: str) -> list[Datasource] | None:
        """Fetch datasources for a report in a group
        API: https://learn.microsoft.com/en-us/rest/api/power-bi/reports/get-datasources-in-group
        """
        try:
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/groups/{group_id}/reports/{report_id}/datasources)"  # pylint: disable=protected-access  # noqa: RUF010
                " to get report datasources"
            )
            response_data = self.client.get(f"/myorg/groups/{group_id}/reports/{report_id}/datasources")
            if response_data:
                response = DatasourcesResponse(**response_data)
                return response.value
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching report datasources: {exc}")
        return None

    def regex_to_odata_condition(self, regex: str) -> str:
        """
        Convert a regex pattern to an OData filter condition
        """
        try:
            # Handle empty pattern
            if not regex:
                return ""

            # Exact match
            if regex.startswith("^") and regex.endswith("$"):
                literal = regex[1:-1]
                return f"trim(name) eq '{literal}'"

            # Starts with
            if regex.startswith("^"):
                remaining = regex[1:]
                parts = remaining.split(".*", 1)
                literal = parts[0] if parts else ""
                return f"startswith(name, '{literal}')"

            # Ends with
            if regex.endswith("$"):
                remaining = regex[:-1]
                parts = remaining.split(".*")
                literal = parts[-1] if parts else ""
                return f"endswith(name, '{literal}')"

            # Contains
            if regex.startswith(".*") and regex.endswith(".*"):
                parts = regex.split(".*")
                literal = parts[1] if len(parts) > 1 else ""
            else:
                literal = regex
            return f"contains(name, '{literal}')"  # noqa: TRY300
        except Exception as exc:
            logger.warning(f"Error converting regex '{regex}' to OData condition: {exc}")
            return ""

    def create_filter_query(self, filter_pattern) -> str | None:
        """
        Create a complete filter query for workspaces from filter_pattern
        """
        try:
            validate_regex(filter_pattern.includes)
            validate_regex(filter_pattern.excludes)
            project_to_include = filter_pattern.includes
            project_to_exclude = filter_pattern.excludes
            filter_conditions = []
            if project_to_include:
                include_conditions = []
                for pattern in project_to_include:
                    condition = self.regex_to_odata_condition(pattern)
                    if condition:
                        include_conditions.append(f"{condition}")

                if include_conditions:
                    filter_conditions.append(f"{' or '.join(include_conditions)}")

            if project_to_exclude:
                exclude_conditions = []
                for pattern in project_to_exclude:
                    condition = self.regex_to_odata_condition(pattern)
                    if condition:
                        exclude_conditions.append(f"not({condition})")

                if exclude_conditions:
                    filter_conditions.append(f"{' and '.join(exclude_conditions)}")

            filter_query = " and ".join(filter_conditions) if filter_conditions else ""
            return filter_query if filter_query else None  # noqa: TRY300
        except Exception as exc:
            logger.warning(
                f"Creating filter query from the project filter pattern failed: {exc}. "
                "The projects will be filtered further inside OpenMetadata."
            )
            return None

    # pylint: disable=too-many-branches,too-many-statements
    def fetch_all_workspaces(  # noqa: C901
        self,
        filter_pattern: FilterPattern | None = None,
        on_incomplete: Callable[[], None] | None = None,
    ) -> list[Group] | None:
        """Method to fetch all powerbi workspace details
        Args:
            filter_pattern: project filter, sent as an OData $filter
            on_incomplete: called when the returned list may be missing workspaces, because the
                workspace count could not be read or fewer workspaces were fetched than it
        Returns:
            Group
        """
        try:
            admin = "admin/" if self.config.useAdminApis else ""
            api_url = f"/myorg/{admin}groups"
            entities_per_page = self.pagination_entity_per_page
            failed_indexes = []
            parsed_filter_query = None
            if filter_pattern:
                parsed_filter_query = self.create_filter_query(filter_pattern)
                logger.debug(f"Filter query applied = {parsed_filter_query}")
            params_data = deepcopy(GETGROUPS_DEFAULT_PARAMS)
            if parsed_filter_query:
                params_data["$filter"] = parsed_filter_query
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/{admin}groups)"  # pylint: disable=protected-access  # noqa: RUF010
                " to get workspaces(initial call to get count of workspaces and then"
                " further paginate all workspace calls)"
            )
            response = self.client.get(api_url, data=params_data)
            is_count_known = True
            if (
                not response
                or API_RESPONSE_MESSAGE_KEY in response
                or len(response) != len(GroupsResponse.__annotations__)
            ):
                logger.warning("Error fetching workspaces between results: (0, 1)")
                if response and response.get(API_RESPONSE_MESSAGE_KEY):
                    logger.warning(f"Error message from API response: {str(response.get(API_RESPONSE_MESSAGE_KEY))}")  # noqa: RUF010
                failed_indexes.append(params_data)
                count = 0
                is_count_known = False
            else:
                try:
                    response = GroupsResponse(**response)
                    count = response.odata_count
                except Exception as exc:
                    logger.warning(f"Error processing GetGroups response: {exc}")
                    count = 0
                    is_count_known = False
            indexes = math.ceil(count / entities_per_page)
            logger.debug(
                f"Total {count} workspaces found, Will run {indexes} iterations fetching"
                f" maximum {entities_per_page} workspaces in a single iteration"
            )
            workspaces = []
            for index in range(indexes):
                params_data = {
                    "$top": str(entities_per_page),
                    "$skip": str(index * entities_per_page),
                }
                if parsed_filter_query:
                    params_data["$filter"] = parsed_filter_query
                index_range = (
                    int(params_data.get("$skip")),
                    int(params_data.get("$skip")) + int(params_data.get("$top")),
                )
                logger.debug(
                    f"Calling the API({str(self.client._base_url)}/myorg/{admin}groups)"  # pylint: disable=protected-access  # noqa: RUF010
                    f" to get workspaces between results: {str(index_range)}"  # noqa: RUF010
                )
                response = self.client.get(api_url, data=params_data)
                if (
                    not response
                    or API_RESPONSE_MESSAGE_KEY in response
                    or len(response) != len(GroupsResponse.__annotations__)
                ):
                    logger.warning(f"Error fetching workspaces between results: {str(index_range)}")  # noqa: RUF010
                    if response and response.get(API_RESPONSE_MESSAGE_KEY):
                        logger.warning(
                            f"Error message from API response: {str(response.get(API_RESPONSE_MESSAGE_KEY))}"  # noqa: RUF010
                        )
                    failed_indexes.append(params_data)
                    continue
                try:
                    response = GroupsResponse(**response)
                    workspaces.extend(response.value)
                except Exception as exc:
                    logger.warning(f"Error processing GetGroups response: {exc}")

            if failed_indexes:
                logger.info("Retrying one more time on failed indexes to get workspaces")
                for params_data in failed_indexes:
                    index_range = (
                        int(params_data.get("$skip")),
                        int(params_data.get("$skip")) + int(params_data.get("$top")),
                    )
                    logger.debug(
                        f"Calling the API({str(self.client._base_url)}/myorg/{admin}groups)"  # pylint: disable=protected-access  # noqa: RUF010
                        f" to get workspaces between results: {str(index_range)}"  # noqa: RUF010
                    )
                    response = self.client.get(api_url, data=params_data)
                    if (
                        not response
                        or API_RESPONSE_MESSAGE_KEY in response
                        or len(response) != len(GroupsResponse.__annotations__)
                    ):
                        logger.warning(
                            f"Workspaces between results {str(index_range)} could not be fetched on multiple attempts"  # noqa: RUF010
                        )
                        if response and response.get(API_RESPONSE_MESSAGE_KEY):
                            logger.warning(
                                f"Error message from API response: {str(response.get(API_RESPONSE_MESSAGE_KEY))}"  # noqa: RUF010
                            )
                        continue
                    try:
                        response = GroupsResponse(**response)
                        workspaces.extend(response.value)
                    except Exception as exc:
                        logger.warning(f"Error processing GetGroups response: {exc}")
            if on_incomplete and (not is_count_known or len(workspaces) < count):
                on_incomplete()
            return workspaces  # noqa: TRY300
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching workspaces: {exc}")
        return None

    def initiate_workspace_scan(self, workspace_ids: list[str]) -> WorkSpaceScanResponse | None:
        """Method to initiate workspace scan
        Args:
            workspace_ids:
        Returns:
            WorkSpaceScanResponse
        """
        try:
            data = json.dumps({"workspaces": workspace_ids})
            path = (
                "/myorg/admin/workspaces/getInfo?"
                "datasetExpressions=True&datasetSchema=True"
                "&datasourceDetails=True&getArtifactUsers=True&lineage=True"
            )
            logger.debug(
                f"Calling the API({str(self.client._base_url)}{path})"  # pylint: disable=protected-access  # noqa: RUF010
                " to initiate workspace scan"
            )
            response_data = self.client.post(path=path, data=data)
            return WorkSpaceScanResponse(**response_data)
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error initiating workspace scan: {exc}")

        return None

    def fetch_workspace_scan_status(self, scan_id: str) -> WorkSpaceScanResponse | None:
        """Get Workspace scan status by id method
        Args:
            scan_id:
        Returns:
            WorkSpaceScanResponse
        """
        try:
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/admin/workspaces/scanStatus/{scan_id})"  # pylint: disable=protected-access  # noqa: RUF010
                " to get workspace scan status"
            )
            response_data = self.client.get(f"/myorg/admin/workspaces/scanStatus/{scan_id}")
            return WorkSpaceScanResponse(**response_data)
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching workspace scan status: {exc}")

        return None

    def fetch_workspace_scan_result(self, scan_id: str) -> Workspaces | None:
        """Get Workspace scan result by id method.

        Parse each workspace individually so a single malformed workspace
        (or any nested entity that still fails validation) does not invalidate
        the whole scan-result response and drop the entire chunk of workspaces.
        """
        try:
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/admin/workspaces/scanResult/{scan_id})"  # pylint: disable=protected-access  # noqa: RUF010
                " to get workspace scan result"
            )
            response_data = self.client.get(f"/myorg/admin/workspaces/scanResult/{scan_id}")
            if not response_data:
                return None
            parsed_workspaces: list[Group] = []
            for raw_ws in response_data.get("workspaces", []) or []:  # pyright: ignore[reportAttributeAccessIssue]
                if isinstance(raw_ws, dict) and raw_ws.get("id") is not None:
                    try:
                        parsed_workspaces.append(Group(**raw_ws))
                    except Exception as ws_exc:  # pylint: disable=broad-except
                        logger.debug(traceback.format_exc())
                        logger.warning(
                            "Skipping workspace [id=%s] in scan [%s] due to parse error: %s",
                            raw_ws.get("id"),
                            scan_id,
                            ws_exc,
                        )
                else:
                    workspace_entry_type = type(raw_ws).__name__
                    logger.warning(
                        "Skipping a workspace in scan [%s] due to missing 'id' field or invalid format. Entry type: %s",
                        scan_id,
                        workspace_entry_type,
                    )
            return Workspaces(workspaces=parsed_workspaces)
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching workspace scan result: {exc}")

        return None

    def wait_for_scan_complete(self, scan_id, timeout=180) -> bool:
        """
        Method to poll the scan status endpoint until the timeout
        """
        min_sleep_time = 3
        if min_sleep_time > timeout:
            logger.info(f"Timeout is set to minimum sleep time: {timeout}")
            timeout = min_sleep_time

        max_poll = timeout // min_sleep_time
        poll = 1
        while True:
            logger.info(f"Starting poll - {poll}/{max_poll}")
            response = self.fetch_workspace_scan_status(scan_id=scan_id)
            status = response.status
            if status:  # noqa: SIM102
                if status.lower() == "succeeded":
                    return True

            if poll == max_poll:
                break
            logger.info(f"Sleeping for {min_sleep_time} seconds")
            sleep(min_sleep_time)
            poll += 1

        return False

    def fetch_dataflow_export(self, dataflow_id: str) -> DataflowExportResponse | None:
        """Method to export dataflow definition using admin API
        API: https://api.powerbi.com/v1.0/myorg/admin/dataflows/{dataflowId}/export
        API doc: https://learn.microsoft.com/en-us/rest/api/power-bi/admin/dataflows-export-dataflow-as-admin
        Args:
            dataflow_id: The ID of the dataflow to export
        Returns:
            DataflowExportResponse containing entities and their attributes
        """
        try:
            logger.debug(
                f"Calling the API({str(self.client._base_url)}/myorg/admin/dataflows/{dataflow_id}/export)"  # pylint: disable=protected-access  # noqa: RUF010
                " to export dataflow definition"
            )
            response_data = self.client.get(f"/myorg/admin/dataflows/{dataflow_id}/export")
            if response_data:
                return DataflowExportResponse(**response_data)
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Error exporting dataflow {dataflow_id}: {exc}")

        return None

    def fetch_dataflow_definition(self, workspace_id: str, dataflow_id: str) -> DataflowExportResponse | None:
        """Read the M document of a Dataflow Gen2 with CI/CD, which the admin export API rejects
        API doc: https://learn.microsoft.com/en-us/rest/api/fabric/dataflow/items/get-dataflow-definition
        """
        if clean_uri(self.config.apiURL or PUBLIC_POWERBI_API_URL) != PUBLIC_POWERBI_API_URL:
            logger.warning(
                "Skipping the definition of Dataflow Gen2 %s: it is read through the Fabric API,"
                " which is supported only with the public cloud API URL %s, not %s",
                dataflow_id,
                PUBLIC_POWERBI_API_URL,
                self.config.apiURL,
            )
            return None
        path = f"/workspaces/{workspace_id}/dataflows/{dataflow_id}/getDefinition"
        try:
            logger.debug("Calling the Fabric API(%s/v1%s) to get the dataflow definition", FABRIC_API_URL, path)
            # raw: a 202 hands out the operation to poll in its headers, which the decoded body drops
            response = cast(
                "requests.Response",
                self.fabric_client._request("POST", path, raw=True),  # pylint: disable=protected-access
            )
            response.raise_for_status()
            payload = (
                self._wait_for_fabric_operation(response)
                if response.status_code == HTTPStatus.ACCEPTED
                else response.json()
            )
            return dataflow_definition_to_export(payload)
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(
                "Could not read the definition of Dataflow Gen2 %s from the Fabric API: %s."
                " Its table lineage needs the service principal to be allowed to call Fabric public APIs"
                " and to have the Contributor role on the workspace.",
                dataflow_id,
                exc,
            )
        return None

    def _wait_for_fabric_operation(self, response: requests.Response) -> dict:
        """Poll a Fabric long running operation and return its result
        API doc: https://learn.microsoft.com/en-us/rest/api/fabric/articles/long-running-operation
        """
        operation_id = response.headers["x-ms-operation-id"]
        wait = int(response.headers.get("Retry-After") or FABRIC_OPERATION_DEFAULT_WAIT_SECONDS)
        deadline = monotonic() + FABRIC_OPERATION_TIMEOUT_SECONDS
        status = "NotStarted"
        while status in ("NotStarted", "Running"):
            remaining = deadline - monotonic()
            if remaining <= 0:
                raise TimeoutError(
                    f"Fabric operation {operation_id} did not finish within {FABRIC_OPERATION_TIMEOUT_SECONDS}s"
                )
            sleep(min(wait, remaining))
            operation = self.fabric_client.get(f"/operations/{operation_id}")
            status = operation.get("status") if isinstance(operation, dict) else None
        if status != "Succeeded":
            raise RuntimeError(f"Fabric operation {operation_id} ended with status {status}")
        return cast("dict", self.fabric_client.get(f"/operations/{operation_id}/result"))


def dataflow_definition_to_export(payload: dict) -> DataflowExportResponse:
    """Map a Fabric dataflow definition (mashup.pq + queryMetadata.json) to the admin export shape"""
    parts = {
        part["path"]: base64.b64decode(part["payload"]).decode("utf-8")
        for part in payload["definition"]["parts"]
        if part.get("payloadType") == "InlineBase64"
    }
    query_metadata = json.loads(parts.get("queryMetadata.json") or "{}")
    # The definition writes loadEnabled only for queries that do not load, e.g. parameters
    queries_metadata = {
        name: {"loadEnabled": True, **meta} for name, meta in (query_metadata.get("queriesMetadata") or {}).items()
    }
    return DataflowExportResponse.model_validate(
        {
            "name": query_metadata.get("name"),
            "pbi:mashup": {"document": parts.get("mashup.pq"), "queriesMetadata": queries_metadata},
        }
    )


class PowerBiClient(BaseModel):
    model_config = ConfigDict(arbitrary_types_allowed=True)

    api_client: PowerBiApiClient
    file_client: PowerBiFileClient | None
