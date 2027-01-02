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
"""PowerBI source module"""

import re
import traceback
from collections import Counter
from collections.abc import Callable, Iterable
from copy import deepcopy
from dataclasses import dataclass
from typing import Any, TypeVar

from pydantic import EmailStr
from pydantic_core import PydanticCustomError

from metadata.generated.schema.api.data.createChart import CreateChartRequest
from metadata.generated.schema.api.data.createDashboard import CreateDashboardRequest
from metadata.generated.schema.api.data.createDashboardDataModel import (
    CreateDashboardDataModelRequest,
)
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.chart import Chart, ChartType
from metadata.generated.schema.entity.data.dashboard import Dashboard, DashboardType
from metadata.generated.schema.entity.data.dashboardDataModel import (
    DashboardDataModel,
    DataModelType,
)
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.connections.dashboard.powerBIConnection import (
    PowerBIConnection,
)
from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import (
    OpenMetadataConnection,
)
from metadata.generated.schema.entity.services.dashboardService import (
    DashboardServiceType,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import (
    EntityName,
    FullyQualifiedEntityName,
    Markdown,
    SourceUrl,
    Timestamp,
)
from metadata.generated.schema.type.entityLineage import ColumnLineage, LineageDetails
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.generated.schema.type.lifeCycle import AccessDetails, LifeCycle
from metadata.ingestion.api.delete import SourceListing
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.lineage.models import Dialect
from metadata.ingestion.lineage.parser import LineageParser
from metadata.ingestion.lineage.sql_lineage import get_column_fqn
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.models.ometa_lineage import OMetaFQNLineageRequest
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.progress.modes import ProgressMode
from metadata.ingestion.source.dashboard.dashboard_service import DashboardServiceSource
from metadata.ingestion.source.dashboard.powerbi.client import RefreshHistoryIssue
from metadata.ingestion.source.dashboard.powerbi.constants import (
    BIGQUERY_QUERY_EXPRESSION_KW,
    DATABRICKS_QUERY_EXPRESSION_KW,
    DEFAULT_REPORTS_PREFIX,
    M_TEXT_LITERAL_OR_COMMENT_PATTERN,
    MAX_PROJECT_FILTER_SIZE,
    OWNER_ACCESS_RIGHTS_KEYWORDS,
    RDL_REPORT_FORMAT,
    RDL_REPORTS_PREFIX,
    SNOWFLAKE_QUERY_EXPRESSION_KW,
    SQL_LINE_COMMENT_PATTERN,
)
from metadata.ingestion.source.dashboard.powerbi.databricks_parser import (
    parse_databricks_native_query_source,
)
from metadata.ingestion.source.dashboard.powerbi.metrics import (
    build_metric_request,
    measure_dimensions,
    metric_measures_parents_first,
    powerbi_metric_name,
    referenced_columns,
    related_measures,
)
from metadata.ingestion.source.dashboard.powerbi.models import (
    Dataflow,
    DataflowExportResponse,
    Datamart,
    Dataset,
    FabricDataflow,
    Group,
    PowerBIDashboard,
    PowerBiMeasureModel,
    PowerBiMeasures,
    PowerBIReport,
    PowerBiTable,
    ReportPage,
)
from metadata.ingestion.source.dashboard.powerbi.workspace_state import WorkspaceState
from metadata.ingestion.source.database.column_helpers import truncate_column_name
from metadata.ingestion.source.database.column_type_parser import ColumnTypeParser
from metadata.utils import fqn
from metadata.utils.filters import (
    filter_by_chart,
    filter_by_dashboard,
    filter_by_datamodel,
)
from metadata.utils.fqn import build_es_fqn_search_string
from metadata.utils.helpers import clean_uri
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

ListedItemT = TypeVar("ListedItemT")

REFRESH_HISTORY_ACCESS_GAPS = frozenset({RefreshHistoryIssue.NO_PERMISSION, RefreshHistoryIssue.WORKSPACE_UNREACHABLE})


@dataclass(frozen=True)
class LineageTargetSpec:
    """OM entity type and `fqn.build` kwarg for a lineage target kind.

    `DATAMODEL_TARGET` and `DASHBOARD_TARGET` are the valid instances.
    """

    entity_type: type
    fqn_kwarg: str


DATAMODEL_TARGET = LineageTargetSpec(
    entity_type=DashboardDataModel,
    fqn_kwarg="data_model_name",
)
DASHBOARD_TARGET = LineageTargetSpec(
    entity_type=Dashboard,
    fqn_kwarg="dashboard_name",
)

# Enter-data tables embed their rows as a compressed blob in the M expression
MAX_LOGGED_EXPRESSION_CHARS = 2000


def _datamodel_label(datamodel_entity: DashboardDataModel) -> str:
    """'<dataset name> [<dataset id>]': logs name the model the way users know it, not by id alone"""
    dataset_id = model_str(datamodel_entity.name)
    return f"'{datamodel_entity.displayName}' [{dataset_id}]" if datamodel_entity.displayName else dataset_id


def _truncate(text: str) -> str:
    if len(text) <= MAX_LOGGED_EXPRESSION_CHARS:
        return text
    return f"{text[:MAX_LOGGED_EXPRESSION_CHARS]}... ({len(text)} chars)"


def _column_key(name: str) -> str:
    return re.sub(r"[\W_]+", "", name).lower()


def _renamed_column_fqn(table_entity: Table, column: str) -> str | None:
    """
    The warehouse column a model column was renamed from ('Card Number' from card_number): the
    scan gives no sourceColumn, so names are compared ignoring case, spaces and punctuation, and
    only a single match links
    """
    key = _column_key(column)
    matches = [
        model_str(tbl_column.fullyQualifiedName)
        for tbl_column in table_entity.columns or []
        if key and tbl_column.fullyQualifiedName and _column_key(tbl_column.name.root) == key
    ]
    return matches[0] if len(matches) == 1 else None


class PowerbiSource(DashboardServiceSource):
    """PowerBi Source Class"""

    progress_mode = ProgressMode.MANUAL

    config: WorkflowSource
    metadata_config: OpenMetadataConnection

    def __init__(
        self,
        config: WorkflowSource,
        metadata: OpenMetadata,
    ):
        super().__init__(config, metadata)
        self.pagination_entity_per_page = min(100, self.service_connection.pagination_entity_per_page)
        self.datamodel_file_mappings = []
        self.state = WorkspaceState()
        if self.source_config.includeMetrics and not self.source_config.includeDataModels:
            logger.warning(
                "includeMetrics is enabled but includeDataModels is disabled: measures are read "
                "off the PowerBI datasets, so no Metric will be ingested. "
                "Enable includeDataModels to ingest metrics."
            )

    def _mark_workspace_listing_failed(self) -> None:
        """A workspace that could not be read hides both its dashboards and its data models."""
        self.dashboard_listing.mark_failed()
        self.datamodel_listing.mark_failed()

    @staticmethod
    def _listed_items(items: list[ListedItemT] | None, listing: SourceListing) -> list[ListedItemT]:
        """The API client returns `None` for a failed fetch and a list, possibly empty, otherwise."""
        if items is None:
            listing.mark_failed()
        return items or []

    def get_org_workspace_data(self) -> Iterable[Group | None]:
        """
        fetch all the workspace data for non-admin users
        """
        filter_pattern = self.source_config.projectFilterPattern
        paginated_filter_patterns = self._paginate_project_filter_pattern(filter_pattern)
        if len(paginated_filter_patterns) > 1:
            logger.info(
                f"Paginating workspace fetch with {len(paginated_filter_patterns)}"
                f" batches to accommodate OData filter node limit"
            )
        workspace_total = 0
        for filter_pattern in paginated_filter_patterns:
            workspaces = self.client.api_client.fetch_all_workspaces(
                filter_pattern, on_incomplete=self._mark_workspace_listing_failed
            )
            if workspaces is None:
                self._mark_workspace_listing_failed()
            if workspaces:
                workspace_total += len(workspaces)
                self.progress_tracking.manual.set_total("Workspaces", workspace_total)
                for workspace in workspaces:
                    # add the dashboards to the workspace
                    workspace.dashboards.extend(
                        self._listed_items(
                            self.client.api_client.fetch_all_org_dashboards(group_id=workspace.id),
                            self.dashboard_listing,
                        )
                    )
                    # Tiles and tables are read only for the dashboards and data models the
                    # filters keep; the workspace still lists every one, for the listing counters.
                    for dashboard in workspace.dashboards:
                        if not self._kept_dashboard(dashboard):
                            continue
                        dashboard.tiles.extend(
                            self.client.api_client.fetch_all_org_tiles(group_id=workspace.id, dashboard_id=dashboard.id)
                            or []
                        )

                    # add the reports to the workspaces
                    workspace.reports.extend(
                        self._listed_items(
                            self.client.api_client.fetch_all_org_reports(group_id=workspace.id),
                            self.dashboard_listing,
                        )
                    )

                    # add the datasets to the workspaces
                    workspace.datasets.extend(
                        self._listed_items(
                            self.client.api_client.fetch_all_org_datasets(group_id=workspace.id),
                            self.datamodel_listing,
                        )
                    )
                    for dataset in workspace.datasets:
                        if not self._kept_datamodel(dataset):
                            continue
                        dataset.tables.extend(
                            self.client.api_client.fetch_dataset_tables(group_id=workspace.id, dataset_id=dataset.id)
                            or []
                        )
                    yield workspace
            else:
                logger.error("Unable to fetch any PowerBI workspaces")

    def _kept_dashboard(self, dashboard: PowerBIDashboard) -> bool:
        """Whether `get_dashboard` will process the dashboard. Decides only; it does not report."""
        name = self.get_dashboard_name(dashboard)
        return bool(name) and not filter_by_dashboard(self.source_config.dashboardFilterPattern, name)

    def _kept_datamodel(self, dataset: Dataset) -> bool:
        """Whether `_filtered_datamodels` will keep the dataset. Decides only; it does not report."""
        return bool(dataset.name) and not filter_by_datamodel(self.source_config.dataModelFilterPattern, dataset.name)

    def _paginate_project_filter_pattern(self, filter_pattern):
        """
        paginate include filters if more then `10` filters
        in single call
        """
        if not filter_pattern:
            # default include filter needed to include all
            # workspaces
            return [FilterPattern(includes=[".*"])]
        # case handling if only exclude filters
        # are provided.
        paginated_include_filters = [filter_pattern]
        if filter_pattern.includes:
            # if include filters are present then paginate them
            # in the batch of `MAX_PROJECT_FILTER_SIZE` while
            # keeping exclude filters same across all batches
            include_filters = [
                filter_pattern.includes[i : i + MAX_PROJECT_FILTER_SIZE]
                for i in range(0, len(filter_pattern.includes), MAX_PROJECT_FILTER_SIZE)
            ]
            paginated_include_filters = []
            for include_filter in include_filters:
                filter_pattern_copy = deepcopy(filter_pattern)
                filter_pattern_copy.includes = include_filter
                paginated_include_filters.append(filter_pattern_copy)
        return paginated_include_filters

    def get_admin_workspace_data(self) -> Iterable[Group | None]:
        """
        fetch all the workspace data
        """
        filter_pattern = self.source_config.projectFilterPattern
        paginated_filter_patterns = self._paginate_project_filter_pattern(filter_pattern)
        if len(paginated_filter_patterns) > 1:
            logger.info(
                f"Paginating workspace fetch with {len(paginated_filter_patterns)}"
                f" batches to accommodate OData filter node limit"
            )
        active_workspace_total = 0
        for filter_pattern in paginated_filter_patterns:
            workspaces = self.client.api_client.fetch_all_workspaces(
                filter_pattern, on_incomplete=self._mark_workspace_listing_failed
            )
            if workspaces is None:
                self._mark_workspace_listing_failed()
            if workspaces:
                workspace_id_list = [workspace.id for workspace in workspaces]
                workspace_name_by_id = {workspace.id: workspace.name for workspace in workspaces}

                # Start the scan of the available workspaces for dashboard metadata
                workspace_paginated_list = [
                    workspace_id_list[i : i + self.pagination_entity_per_page]
                    for i in range(0, len(workspace_id_list), self.pagination_entity_per_page)
                ]
                count = 1
                for workspace_ids_chunk in workspace_paginated_list:
                    logger.info(f"Scanning {count}/{len(workspace_paginated_list)} set of workspaces")
                    workspace_scan = self.client.api_client.initiate_workspace_scan(workspace_ids_chunk)
                    if not workspace_scan:
                        logger.error(
                            f"Error initiating workspace scan for ids:{str(workspace_ids_chunk)}\n moving to next set of workspaces"  # noqa: RUF010
                        )
                        self._mark_workspace_listing_failed()
                        count += 1
                        continue

                    # Keep polling the scan status endpoint to check if scan is succeeded
                    workspace_scan_status = self.client.api_client.wait_for_scan_complete(scan_id=workspace_scan.id)
                    if not workspace_scan_status:
                        logger.error(
                            f"Max poll hit to scan status for scan_id: {workspace_scan.id}, moving to next set of workspaces"
                        )
                        self._mark_workspace_listing_failed()
                        count += 1
                        continue

                    # Get scan result for successfull scan
                    response = self.client.api_client.fetch_workspace_scan_result(scan_id=workspace_scan.id)
                    if not response:
                        logger.error(f"Error getting workspace scan result for scan_id: {workspace_scan.id}")
                        self._mark_workspace_listing_failed()
                        count += 1
                        continue
                    active_workspaces = []
                    skipped_by_state = Counter()
                    scan_workspace_ids = set()
                    for workspace in response.workspaces:
                        scan_workspace_ids.add(workspace.id)
                        if workspace.state == "Active":
                            active_workspaces.append(workspace)
                        else:
                            skipped_by_state[workspace.state or "<missing>"] += 1
                    missing_from_scan = set(workspace_ids_chunk) - scan_workspace_ids
                    if missing_from_scan:
                        self._mark_workspace_listing_failed()
                    logger.info(
                        "PowerBI workspace scan summary: requested=%s, returned=%s, active=%s, skippedByState=%s, missingFromScan=%s",
                        len(workspace_ids_chunk),
                        len(response.workspaces),
                        len(active_workspaces),
                        dict(skipped_by_state),
                        len(missing_from_scan),
                    )
                    if skipped_by_state or missing_from_scan:
                        skipped_workspaces = [
                            f"{workspace.id}:{workspace.name}:{workspace.state or '<missing>'}"
                            for workspace in response.workspaces
                            if workspace.state != "Active"
                        ]
                        missing_workspaces = [
                            f"{workspace_id}:{workspace_name_by_id.get(workspace_id)}"
                            for workspace_id in sorted(missing_from_scan)
                        ]
                        logger.debug(
                            "PowerBI workspace scan skipped details: nonActive=%s, missingFromScan=%s",
                            skipped_workspaces,
                            missing_workspaces,
                        )
                    active_workspace_total += len(active_workspaces)
                    self.progress_tracking.manual.set_total("Workspaces", active_workspace_total)
                    yield from active_workspaces
                    count += 1
            else:
                logger.error("Unable to fetch any PowerBI workspaces")

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config = WorkflowSource.model_validate(config_dict)
        connection: PowerBIConnection = config.serviceConnection.root.config
        if not isinstance(connection, PowerBIConnection):
            raise InvalidSourceException(f"Expected PowerBIConnection, but got {connection}")
        return cls(config, metadata)

    def _prepare_workspace_data(self) -> Iterable[Group]:
        """
        - Since we get all the required info i.e. reports, dashboards, charts, datasets
          with workflow scan approach, we are populating bulk data for workspace.
        - Some individual APIs are not able to yield data with details.
        - Workspaces that failed to fetch (None) are filtered out at the producer.
        """
        producer = (
            self.get_admin_workspace_data() if self.service_connection.useAdminApis else self.get_org_workspace_data()
        )
        for workspace in producer:
            if workspace is None:
                continue
            yield workspace

    def _progress_group_name(self) -> str:
        workspace = self.context.get().workspace  # pyright: ignore[reportAttributeAccessIssue]
        return str(getattr(workspace, "name", None) or getattr(workspace, "id", "<unknown>"))

    def get_dashboard(self) -> Any:
        """
        Method to iterate through dashboard lists filter dashboards & yield dashboard details
        """
        self._declare_progress_groups("Workspaces", None)
        workspaces_read = 0
        for workspace in self._prepare_workspace_data():
            workspace_name = str(getattr(workspace, "name", None) or getattr(workspace, "id", "<unknown>"))
            opened = False
            try:
                self.state.enter(workspace)
                self.context.get().workspace = workspace  # pyright: ignore[reportAttributeAccessIssue]
                for dashboard in self.get_dashboards_list() or []:
                    dashboard_details = self.get_dashboard_details(dashboard)
                    dashboard_name = self.get_dashboard_name(dashboard_details)
                    if not dashboard_name:
                        logger.debug(
                            "Skipping PowerBI dashboard with empty name on workspace [%s]",
                            workspace.name,  # pyright: ignore[reportOptionalMemberAccess]
                        )
                        continue
                    self.dashboard_listing.count_listed()
                    if filter_by_dashboard(
                        self.source_config.dashboardFilterPattern,
                        dashboard_name,
                    ):
                        self.dashboard_listing.count_filtered()
                        self.status.filter(
                            dashboard_name,
                            "Dashboard Filtered Out",
                        )
                        continue
                    self.state.add_filtered_dashboard(dashboard_details)
                self._open_group_progress(
                    workspace_name,
                    {
                        "Dashboard": len(self.state.filtered_dashboards),
                        "Chart": None,
                        "DashboardDataModel": None,
                    },
                )
                opened = True
                workspaces_read += 1
                yield workspace
            except Exception as exc:  # pylint: disable=broad-except
                self._mark_workspace_listing_failed()
                ws_name = getattr(workspace, "name", None) or getattr(workspace, "id", "<unknown>")
                logger.warning("Failed to process PowerBI workspace '%s': %s", ws_name, exc)
                self.status.failed(
                    StackTraceError(
                        name=f"Workspace {ws_name}",
                        error=f"Failed to process workspace '{ws_name}': {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )
            finally:
                if opened:
                    self._close_group_progress(workspace_name)
                self.state.exit()
        # Zero workspaces is never a confirmation: the non-admin API lists only the workspaces
        # the principal can access, so lost access looks the same as an empty tenant.
        if workspaces_read:
            self.dashboard_listing.mark_complete()
            self.datamodel_listing.mark_complete()

    def get_dashboards_list(
        self,
    ) -> list[PowerBIDashboard | PowerBIReport] | None:
        """
        Get List of all dashboards
        """
        return self.context.get().workspace.reports + self.context.get().workspace.dashboards  # pyright: ignore[reportAttributeAccessIssue]

    def get_dashboard_name(self, dashboard: PowerBIDashboard | PowerBIReport) -> str | None:  # pyright: ignore[reportIncompatibleMethodOverride]
        """
        Get Dashboard Name
        """
        if isinstance(dashboard, PowerBIDashboard):
            return dashboard.displayName
        return dashboard.name

    def get_dashboard_details(
        self,
        dashboard: PowerBIDashboard | PowerBIReport,
    ) -> PowerBIDashboard | PowerBIReport:
        """
        Get Dashboard Details
        """
        return dashboard

    def _get_dashboard_url(self, workspace_id: str, dashboard_id: str) -> str:
        """
        Method to build the dashboard url
        """
        return (
            f"{clean_uri(self.service_connection.hostPort)}/groups/"
            f"{workspace_id}/dashboards/{dashboard_id}?experience=power-bi"
        )

    def _get_report_pages(self, workspace_id: str, report_id: str) -> list[ReportPage] | None:
        """
        Read a report's pages once per workspace, None when they cannot be read: the chart stage
        ingests them as charts and the dashboard stage builds the report url from the same response
        """
        if not self.state.has_cached_report_pages(report_id):
            self.state.cache_report_pages(report_id, self.client.api_client.fetch_report_pages(workspace_id, report_id))
        return self.state.get_report_pages(report_id)

    def _get_report_url(self, workspace_id: str, dashboard_details: PowerBIReport, page_name: str | None = None) -> str:
        """
        Method to build the report url, opened on `page_name` when one is given
        """
        reports_prefix = RDL_REPORTS_PREFIX if dashboard_details.format == RDL_REPORT_FORMAT else DEFAULT_REPORTS_PREFIX
        page_path = f"/{page_name}" if page_name else ""
        # https://app.powerbi.com/groups/4e57dcbb-***/reports/a2902011-***/098b***?experience=power-bi
        return (
            f"{clean_uri(self.service_connection.hostPort)}/groups/"
            f"{workspace_id}/{reports_prefix}/{dashboard_details.id}{page_path}?experience=power-bi"
        )

    def _get_dataset_url(self, workspace_id: str, dataset_id: str) -> str:
        """
        Method to build the dataset url
        """
        return (
            f"{clean_uri(self.service_connection.hostPort)}/groups/"
            f"{workspace_id}/datasets/{dataset_id}/details?experience=power-bi"
        )

    def _get_dataflow_url(self, workspace_id: str, dataflow_id: str) -> str:
        """
        Method to build the dataset url
        """
        return (
            f"{clean_uri(self.service_connection.hostPort)}/groups/"
            f"{workspace_id}/dataflows/{dataflow_id}?experience=power-bi"
        )

    def _get_datamart_url(self, workspace_id: str, datamart_id: str) -> str:
        """
        Method to build the datamart url
        """
        return (
            f"{clean_uri(self.service_connection.hostPort)}/groups/"
            f"{workspace_id}/datamarts/{datamart_id}?experience=power-bi"
        )

    def _get_chart_url(self, report_id: str | None, workspace_id: str, dashboard_id: str) -> str:
        """
        Method to build the chart url
        """
        chart_url_postfix = f"reports/{report_id}" if report_id else f"dashboards/{dashboard_id}"
        return f"{clean_uri(self.service_connection.hostPort)}/groups/{workspace_id}/{chart_url_postfix}"

    def yield_dashboard(self, dashboard_details: Group) -> Iterable[Either[CreateDashboardRequest]]:
        """
        Method to Get Dashboard Entity, Dashboard Charts & Lineage
        """
        try:
            for dashboard in self.state.filtered_dashboards:
                dashboard_details = self.get_dashboard_details(dashboard)
                if isinstance(dashboard_details, PowerBIDashboard):
                    dashboard_request = CreateDashboardRequest(
                        name=EntityName(dashboard_details.id),
                        sourceUrl=SourceUrl(
                            self._get_dashboard_url(
                                workspace_id=self.context.get().workspace.id,  # pyright: ignore[reportAttributeAccessIssue]
                                dashboard_id=dashboard_details.id,
                            )
                        ),
                        project=self.get_project_name(dashboard_details),
                        displayName=dashboard_details.displayName,
                        dashboardType=DashboardType.Dashboard,
                        charts=self._get_chart_fqns(dashboard_details.id),
                        service=FullyQualifiedEntityName(self.context.get().dashboard_service),  # pyright: ignore[reportAttributeAccessIssue]
                        owners=self.get_owner_ref(dashboard_details=dashboard_details),
                    )
                else:
                    description = Markdown(dashboard_details.description) if dashboard_details.description else None
                    workspace_id = self.context.get().workspace.id  # pyright: ignore[reportAttributeAccessIssue]
                    report_pages = self._get_report_pages(workspace_id, dashboard_details.id)
                    dashboard_request = CreateDashboardRequest(
                        name=EntityName(dashboard_details.id),
                        dashboardType=DashboardType.Report,
                        sourceUrl=SourceUrl(
                            self._get_report_url(
                                workspace_id=workspace_id,
                                dashboard_details=dashboard_details,
                                page_name=report_pages[0].name if report_pages else None,
                            )
                        ),
                        project=self.get_project_name(dashboard_details),
                        displayName=dashboard_details.name,
                        description=description,
                        charts=self._get_chart_fqns(dashboard_details.id),
                        service=self.context.get().dashboard_service,  # pyright: ignore[reportAttributeAccessIssue]
                        owners=self.get_owner_ref(dashboard_details=dashboard_details),
                    )
                    if self.state.are_report_charts_unknown(dashboard_details.id):
                        # Sending it would replace the charts the server holds under the report with none
                        self.register_record(dashboard_request=dashboard_request)
                        continue
                yield Either(right=dashboard_request)
                self.register_record(dashboard_request=dashboard_request)
                self._advance_group_progress(self._progress_group_name(), "Dashboard")
        except Exception as exc:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name=dashboard_details.name,
                    error=f"Error creating dashboard [{dashboard_details}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _get_chart_fqns(self, dashboard_id: str) -> list[FullyQualifiedEntityName]:
        """
        FQNs of the charts the chart stage recorded under a dashboard or report
        """
        return [
            FullyQualifiedEntityName(
                fqn.build(  # pyright: ignore[reportArgumentType]  # always a str for Chart
                    self.metadata,
                    entity_type=Chart,
                    service_name=self.context.get().dashboard_service,  # pyright: ignore[reportAttributeAccessIssue]
                    chart_name=chart_name,
                )
            )
            for chart_name in self.state.pop_dashboard_chart_ids(dashboard_id)
        ]

    def _keep_stored_report_charts(self, report: PowerBIReport) -> Iterable[Either[CreateChartRequest]]:
        """
        Keep the charts the server already lists under a report whose pages cannot be read this run,
        so a failed read neither soft-deletes them (markDeletedCharts) nor empties the report's charts.
        When the server cannot answer either, the report's charts are unknown: the report is left as
        stored and the stale-chart pass is skipped
        """
        try:
            report_fqn = fqn.build(
                self.metadata,
                entity_type=Dashboard,
                service_name=self.context.get().dashboard_service,  # pyright: ignore[reportAttributeAccessIssue]
                dashboard_name=report.id,
            )
            stored_report = self.metadata.get_by_name(entity=Dashboard, fqn=report_fqn, fields=["charts"])  # pyright: ignore[reportArgumentType]
            stored_charts = stored_report.charts.root if stored_report and stored_report.charts else []
            for chart in stored_charts:
                if chart.name and chart.fullyQualifiedName:
                    self.state.add_dashboard_chart(report.id, chart.name)
                    self.chart_source_state.add(chart.fullyQualifiedName)
            if stored_charts:
                logger.warning(
                    "Could not read the pages of PowerBI report [%s], keeping its %s ingested charts",
                    report.id,
                    len(stored_charts),
                )
        except Exception as exc:
            self.state.mark_report_charts_unknown(report.id)
            yield Either(
                left=StackTraceError(
                    name=report.name or report.id,
                    error=(
                        f"Could not read the pages of report [{report.id}] nor its stored charts, so the report is"
                        f" left as stored and no chart is marked deleted this run: {exc}"
                    ),
                    stackTrace=traceback.format_exc(),
                ),
                right=None,
            )

    def _yield_chart(
        self, dashboard_id: str, chart_name: str, display_name: str, source_url: str
    ) -> Iterable[Either[CreateChartRequest]]:
        """
        Yield one chart and record it under the dashboard or report it belongs to
        """
        try:
            if filter_by_chart(self.source_config.chartFilterPattern, display_name):
                self.status.filter(display_name, "Chart Pattern not Allowed")
                return
            chart_request = CreateChartRequest(
                name=EntityName(chart_name),
                displayName=display_name,
                chartType=ChartType.Other,
                sourceUrl=SourceUrl(source_url),
                service=FullyQualifiedEntityName(self.context.get().dashboard_service),  # pyright: ignore[reportAttributeAccessIssue]
            )
            yield Either(left=None, right=chart_request)
            self.state.add_dashboard_chart(dashboard_id, chart_name)
            self.register_record_chart(chart_request=chart_request)
            self._advance_group_progress(self._progress_group_name(), "Chart")
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=display_name,
                    error=f"Error creating chart [{display_name}]: {exc}",
                    stackTrace=traceback.format_exc(),
                ),
                right=None,
            )

    def yield_dashboard_chart(self, dashboard_details: Group) -> Iterable[Either[CreateChartRequest]]:
        """
        Yield the tiles of each dashboard and the pages of each report as charts
        """
        workspace_id = self.context.get().workspace.id  # pyright: ignore[reportAttributeAccessIssue]
        for dashboard in self.state.filtered_dashboards:
            dashboard_details = self.get_dashboard_details(dashboard)
            if isinstance(dashboard_details, PowerBIDashboard):
                for tile in dashboard_details.tiles or []:
                    yield from self._yield_chart(
                        dashboard_id=dashboard_details.id,
                        chart_name=tile.id,
                        display_name=tile.title or tile.id,
                        source_url=self._get_chart_url(
                            report_id=tile.reportId,
                            workspace_id=workspace_id,
                            dashboard_id=dashboard_details.id,
                        ),
                    )
            elif isinstance(dashboard_details, PowerBIReport):
                pages = self._get_report_pages(workspace_id, dashboard_details.id)
                if pages is None:
                    yield from self._keep_stored_report_charts(dashboard_details)
                    continue
                for page in pages:
                    if not page.name:
                        logger.warning("Skipping a page without a name in PowerBI report [%s]", dashboard_details.id)
                        continue
                    yield from self._yield_chart(
                        dashboard_id=dashboard_details.id,
                        # Page names repeat across reports (`ReportSection` is the default first
                        # page), so the report id keeps the chart name unique within the service
                        chart_name=f"{dashboard_details.id}_{page.name}",
                        display_name=page.displayName or page.name,
                        source_url=self._get_report_url(workspace_id, dashboard_details, page_name=page.name),
                    )

    def mark_charts_as_deleted(self) -> Iterable[Either]:
        """
        Skip the stale-chart pass when some report's charts could not be read: they are missing from
        the run's live set, so the pass would soft-delete them
        """
        if self.state.any_report_charts_unknown:
            logger.warning("Not marking charts as deleted: the charts of some PowerBI reports could not be read")
            return
        yield from super().mark_charts_as_deleted()

    def _get_child_measures(self, table: PowerBiTable) -> list[Column]:
        """
        Extract the measures of the table
        """
        measures = []
        for measure in table.measures or []:
            if not measure.name:
                logger.debug(
                    "Skipping PowerBI measure with empty name on table [%s]",
                    table.name,
                )
                continue
            if measure.isHidden and not self.service_connection.includeHiddenFields:
                logger.debug("Skipping hidden PowerBI measure [%s]", measure.name)
                continue
            try:
                measure_type = DataType.MEASURE_VISIBLE
                if measure.isHidden:
                    measure_type = DataType.MEASURE_HIDDEN
                expression_text = f"Expression : {measure.expression}" if measure.expression else ""
                description_text = f"Description : {measure.description}" if measure.description else ""
                description_field_text = f"{expression_text}\n\n{description_text}"
                parsed_measure = PowerBiMeasureModel(
                    dataType=measure_type,
                    dataTypeDisplay=measure_type,
                    name=truncate_column_name(measure.name),
                    displayName=measure.name,
                    description=description_field_text,
                )
                measures.append(Column(**parsed_measure.model_dump()))
            except Exception as err:
                logger.debug(traceback.format_exc())
                logger.debug(f"Error processing datamodel nested measure: {err}")
        return measures

    def _get_child_columns(self, table: PowerBiTable) -> list[Column]:
        """
        Extract the child columns from the fields
        """
        columns = []
        for column in table.columns or []:
            if not column.name:
                logger.debug(
                    "Skipping PowerBI column with empty name on table [%s]",
                    table.name,
                )
                continue
            if column.isHidden and not self.service_connection.includeHiddenFields:
                logger.debug("Skipping hidden PowerBI column [%s]", column.name)
                continue
            try:
                parsed_column = {
                    "dataTypeDisplay": (column.dataType if column.dataType else DataType.UNKNOWN.value),
                    "dataType": ColumnTypeParser.get_column_type(column.dataType if column.dataType else None),
                    "name": truncate_column_name(column.name),
                    "displayName": column.name,
                    "description": column.description,
                }
                if column.dataType and column.dataType == DataType.ARRAY.value:
                    parsed_column["arrayDataType"] = DataType.UNKNOWN
                columns.append(Column(**parsed_column))
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Error processing datamodel nested column: {exc}")
        return columns

    def _get_column_info(self, dataset: Dataset) -> list[Column] | None:
        """Build columns from dataset"""
        datasource_columns = []
        for table in dataset.tables or []:
            if not table.name:
                logger.debug(
                    "Skipping PowerBI table with empty name on dataset [id=%s]",
                    dataset.id,
                )
                continue
            if table.isHidden and not self.service_connection.includeHiddenFields:
                logger.debug("Skipping hidden PowerBI table [%s]", table.name)
                continue
            try:
                table_display_name = None
                if self.service_connection.displayTableNameFromSource:
                    table_display_name = self.parse_table_name_from_source(table=table)
                    if table_display_name:
                        logger.debug(f"Parsed Table display name: {table_display_name} for table: {table.name}")
                if not table_display_name:
                    table_display_name = table.name
                parsed_table = {
                    "dataTypeDisplay": "PowerBI Table",
                    "dataType": DataType.TABLE,
                    "name": truncate_column_name(table.name),
                    "displayName": table_display_name,
                    "description": table.description,
                    "children": [],
                }
                child_columns = self._get_child_columns(table=table)
                child_measures = self._get_child_measures(table=table)
                if child_columns:
                    parsed_table["children"] = child_columns
                if child_measures:
                    parsed_table["children"].extend(child_measures)
                datasource_columns.append(Column(**parsed_table))
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Error to yield datamodel column: {exc}")
        return datasource_columns

    def _get_dataflow_column_info(self, dataflow_export: DataflowExportResponse) -> list[Column] | None:
        """Build columns from dataflow export response entities"""
        datasource_columns = []
        for entity in dataflow_export.entities or []:
            if not entity.name:
                logger.debug("Skipping PowerBI dataflow column entity with empty name")
                continue
            try:
                parsed_table = {
                    "dataTypeDisplay": "PowerBI Table",
                    "dataType": DataType.TABLE,
                    "name": truncate_column_name(entity.name),
                    "displayName": entity.name,
                    "description": entity.description,
                    "children": [],
                }
                child_columns = []
                for attribute in entity.attributes or []:
                    if not attribute.name:
                        logger.debug(
                            "Skipping PowerBI dataflow attribute(column entity) with empty name on entity [%s]",
                            entity.name,
                        )
                        continue
                    try:
                        parsed_column = {
                            "dataTypeDisplay": (attribute.dataType if attribute.dataType else DataType.UNKNOWN.value),
                            "dataType": ColumnTypeParser.get_column_type(
                                attribute.dataType if attribute.dataType else None
                            ),
                            "name": truncate_column_name(attribute.name),
                            "displayName": attribute.name,
                            "description": attribute.description,
                        }
                        if attribute.dataType and attribute.dataType == DataType.ARRAY.value:
                            parsed_column["arrayDataType"] = DataType.UNKNOWN
                        child_columns.append(Column(**parsed_column))
                    except Exception as exc:
                        logger.debug(traceback.format_exc())
                        logger.warning(f"Error processing dataflow entity attribute: {exc}")
                if child_columns:
                    parsed_table["children"] = child_columns
                datasource_columns.append(Column(**parsed_table))
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Error to yield dataflow entity column: {exc}")
        return datasource_columns

    def _get_datamodels_list(self) -> list[Dataset | Dataflow | Datamart]:
        """
        Get All the Powerbi Datasets, Dataflows, and Datamarts
        """
        workspace = self.context.get().workspace  # pyright: ignore[reportAttributeAccessIssue]
        return (
            workspace.datasets + workspace.dataflows + (workspace.fabric_dataflows or []) + (workspace.datamarts or [])
        )

    def _filtered_datamodels(self) -> list:
        """Filtered datamodels for the current workspace, memoised on first call."""
        cached = self.state.filtered_datamodels
        if cached is not None:
            return cached
        filtered: list = []
        for dataset in self._get_datamodels_list() or []:
            if not dataset.name:
                logger.debug(
                    "Skipping PowerBI data model with empty name [id=%s]",
                    dataset.id,
                )
                continue
            self.datamodel_listing.count_listed()
            if filter_by_datamodel(self.source_config.dataModelFilterPattern, dataset.name):
                self.datamodel_listing.count_filtered()
                self.status.filter(dataset.name, "Data model filtered out.")
                continue
            filtered.append(dataset)
        self.state.set_filtered_datamodels(filtered)
        return filtered

    def _source_update_lifecycle(self, workspace_id: str, dataset: Dataset) -> LifeCycle | None:
        """The model's latest successful refresh, recorded as its update at the source."""
        if not dataset.keeps_refresh_history:
            return None
        read = self.client.api_client.fetch_dataset_last_successful_refresh(workspace_id, dataset.id)
        if read.issue is RefreshHistoryIssue.UNSUPPORTED:
            # A DirectQuery model the listing did not flag answers 415; that is expected, not a failure.
            logger.debug("%s", read.detail)
        elif read.issue in REFRESH_HISTORY_ACCESS_GAPS:
            # A missing grant repeats on every run while the rest of the metadata ingests, and every warning
            # logged during a run counts in its summary, so it stays at info level
            # (ADR:2026-12-15-powerbi-lifecycle-uses-completed-refresh-history).
            logger.info("%s", read.detail)
        elif read.issue is not None:
            logger.warning("%s", read.detail)
        if read.completed_at is None:
            return None
        return LifeCycle(updated=AccessDetails(timestamp=Timestamp(read.completed_at)))

    def yield_datamodel(self, dashboard_details: Group) -> Iterable[Either[CreateDashboardDataModelRequest]]:
        """
        Get All the Powerbi Datasets
        """
        if not self.source_config.includeDataModels:
            return
        try:
            datasets = self._filtered_datamodels()
        except Exception as exc:
            self.datamodel_listing.mark_failed()
            yield Either(
                left=StackTraceError(
                    name="datamodels",
                    error=f"Error fetching PowerBI data models: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )
            return
        for dataset in datasets:
            try:
                life_cycle = None
                if isinstance(dataset, Dataset):
                    data_model_type = DataModelType.PowerBIDataModel.value
                    datamodel_columns = self._get_column_info(dataset)
                    source_url = self._get_dataset_url(workspace_id=dashboard_details.id, dataset_id=dataset.id)
                    life_cycle = self._source_update_lifecycle(dashboard_details.id, dataset)
                elif isinstance(dataset, Dataflow):
                    data_model_type = DataModelType.PowerBIDataFlow.value
                    datamodel_columns = []
                    source_url = self._get_dataflow_url(
                        workspace_id=self.context.get().workspace.id,  # pyright: ignore[reportAttributeAccessIssue]
                        dataflow_id=dataset.id,
                    )
                    dataflow_export = (
                        self.client.api_client.fetch_dataflow_definition(
                            workspace_id=self.context.get().workspace.id,  # pyright: ignore[reportAttributeAccessIssue]
                            dataflow_id=dataset.id,
                        )
                        if isinstance(dataset, FabricDataflow)
                        else self.client.api_client.fetch_dataflow_export(dataflow_id=dataset.id)
                    )
                    if dataflow_export:
                        self.state.cache_dataflow_export(dataset.id, dataflow_export)
                        datamodel_columns = self._get_dataflow_column_info(dataflow_export)
                elif isinstance(dataset, Datamart):
                    data_model_type = DataModelType.PowerBIDatamart.value
                    datamodel_columns = []
                    source_url = self._get_datamart_url(
                        workspace_id=self.context.get().workspace.id,  # pyright: ignore[reportAttributeAccessIssue]
                        datamart_id=dataset.id,
                    )
                else:
                    logger.warning(f"Unknown dataset type: {type(dataset)}, name: {dataset.name}")
                    continue
                data_model_request = CreateDashboardDataModelRequest(  # pyright: ignore[reportCallIssue]
                    name=EntityName(dataset.id),
                    displayName=dataset.name,
                    description=(Markdown(dataset.description) if dataset.description else None),
                    service=FullyQualifiedEntityName(self.context.get().dashboard_service),  # pyright: ignore[reportAttributeAccessIssue]
                    dataModelType=data_model_type,
                    serviceType=DashboardServiceType.PowerBI.value,
                    columns=datamodel_columns,
                    project=self.get_project_name(dashboard_details=dataset),
                    owners=self.get_owner_ref(dashboard_details=dataset),
                    sourceUrl=SourceUrl(source_url),
                    lifeCycle=life_cycle,
                )
                yield Either(right=data_model_request)  # pyright: ignore[reportCallIssue]
                self.register_record_datamodel(datamodel_request=data_model_request)
                self._advance_group_progress(self._progress_group_name(), "DashboardDataModel")
            except Exception as exc:
                dataset_name = dataset.name or dataset.id or ""
                yield Either(  # pyright: ignore[reportCallIssue]
                    left=StackTraceError(
                        name=dataset_name,
                        error=f"Error yielding Data Model [{dataset_name}]: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    def create_report_dashboard_lineage(
        self,
        dashboard_details: PowerBIDashboard,
    ) -> Iterable[Either[AddLineageRequest]]:
        """Create lineage between tile-pinned reports and the dashboard.

        Reports referenced by tiles may live in a different workspace; we
        resolve them via the cross-workspace registry on `WorkspaceState`
        rather than walking a global `workspace_data` list.
        """
        try:
            dashboard_fqn = fqn.build(
                self.metadata,
                entity_type=Dashboard,
                service_name=self.context.get().dashboard_service,  # pyright: ignore[reportAttributeAccessIssue]
                dashboard_name=dashboard_details.id,
            )
            if not dashboard_fqn:
                logger.warning(
                    "Cannot build Dashboard FQN for tile-pinned report lineage: dashboard=%s",
                    dashboard_details.id,
                )
                return
            dashboard_entity = self.metadata.get_by_name(entity=Dashboard, fqn=dashboard_fqn)
            if not dashboard_entity:
                logger.debug(
                    "Dashboard entity not found for tile-pinned report lineage: dashboard=%s",
                    dashboard_details.id,
                )
                return
            tile_report_ids = [
                chart.reportId for chart in dashboard_details.tiles or [] if self.state.is_known_report(chart.reportId)
            ]
        except Exception as exc:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name="Report and Dashboard Lineage",
                    error=f"Error resolving dashboard for tile-pinned report lineage [{dashboard_details.id}]: {exc}",
                    stackTrace=traceback.format_exc(),
                ),
                right=None,
            )
            return
        yield from self._emit_om_target_lineage(
            to_entity=dashboard_entity,
            target_ids=tile_report_ids,
            target=DASHBOARD_TARGET,
            error_name="Report and Dashboard Lineage",
        )

    def _get_dataset_ids_from_report_datasources(self, report_id: str) -> list[str]:
        """
        Fetch report datasources and extract dataset IDs from connectionDetails.database.
        The database field follows the pattern: sobe_wowvirtualserver-{DATASET_ID}
        """
        dataset_ids = []
        workspace_id = self.context.get().workspace.id  # pyright: ignore[reportAttributeAccessIssue]
        datasources = self.client.api_client.fetch_report_datasources(group_id=workspace_id, report_id=report_id)
        if not datasources:
            return dataset_ids
        for datasource in datasources:
            if datasource.connectionDetails and datasource.connectionDetails.database:
                match = re.match(
                    r"sobe_wowvirtualserver-(.+)",
                    datasource.connectionDetails.database,
                )
                if match:
                    dataset_ids.append(match.group(1))
        if dataset_ids:
            logger.debug(f"Extracted dataset IDs from report datasources API call for report_id={report_id}")
        return dataset_ids

    def create_datamodel_report_lineage(
        self,
        db_service_prefix: str | None,
        dashboard_details: PowerBIReport,
    ) -> Iterable[Either[CreateDashboardRequest]]:
        """
        create the lineage between datamodel and report
        """
        try:
            logger.debug(f"Processing to create datamodel and report lineage for report: {dashboard_details.id}")
            report_fqn = fqn.build(
                self.metadata,
                entity_type=Dashboard,
                service_name=self.config.serviceName,
                dashboard_name=dashboard_details.id,
            )
            report_entity = self.metadata.get_by_name(
                entity=Dashboard,
                fqn=report_fqn,
            )
            if not report_entity:
                logger.debug(
                    f"Report entity not found to create lineage between datamodel and report for report: {dashboard_details.id}"
                )
                return
            dataset_ids = []
            if dashboard_details.datasetId:
                logger.debug(f"Report linked datasetId is present in api response for report: {dashboard_details.id}")
                dataset_ids = [dashboard_details.datasetId]
            else:
                logger.debug(
                    f"Processing to get report datasources from API to extract datasetIds for report: {dashboard_details.id} as datasetId is not present in api response"
                )
                dataset_ids = self._get_dataset_ids_from_report_datasources(report_id=dashboard_details.id)

            if dataset_ids:
                for dataset_id in dataset_ids:
                    datamodel_fqn = fqn.build(
                        self.metadata,
                        entity_type=DashboardDataModel,
                        service_name=self.context.get().dashboard_service,  # pyright: ignore[reportAttributeAccessIssue]
                        data_model_name=dataset_id,
                    )
                    datamodel_entity = self.metadata.get_by_name(
                        entity=DashboardDataModel,
                        fqn=datamodel_fqn,
                    )
                    if not datamodel_entity:
                        logger.debug(
                            f"Data model entity not found for dataset_id={str(dataset_id)} while creating lineage with report={str(dashboard_details.id)}"  # noqa: RUF010
                        )
                    if datamodel_entity and report_entity:
                        logger.debug(
                            f"Creating lineage between datamodel={str(dataset_id)} and report={str(dashboard_details.id)}"  # noqa: RUF010
                        )
                        yield self._get_add_lineage_request(
                            to_entity=report_entity,
                            from_entity=datamodel_entity,
                        )
            else:
                logger.debug(
                    f"Skipping datamodel and report lineage for report: {dashboard_details.id} as datasetId is not found on api response and also could not be extracted from report datasources API call"
                )

        except Exception as exc:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name="Datamodel and Report Lineage",
                    error=(f"Error to yield datamodel and report lineage details: {exc}"),
                    stackTrace=traceback.format_exc(),
                )
            )

    @staticmethod
    def _get_data_model_column_fqn(
        data_model_entity: DashboardDataModel, column: str, table_name: str | None = None
    ) -> str | None:
        """
        Get fqn of column if exist in data model entity or its child columns, only under the data
        model table named `table_name` when one is given: tables of a dataset share column names
        """
        try:
            if not data_model_entity:
                return None
            for tbl_column in data_model_entity.columns:
                if table_name is not None and tbl_column.name.root.lower() != truncate_column_name(table_name).lower():
                    continue
                for child_column in tbl_column.children or []:
                    if column.lower() == child_column.name.root.lower():
                        return child_column.fullyQualifiedName.root
            return None  # noqa: TRY300
        except Exception as exc:
            logger.debug(f"Error to get data_model_column_fqn {exc}")
            logger.debug(traceback.format_exc())

    def parse_table_name_from_source(self, table: PowerBiTable) -> str | None:
        """
        Parse the snowflake table name
        """
        try:
            if not isinstance(table.source, list):
                return None
            source_expression = table.source[0].expression
            if not source_expression:
                logger.debug(f"No source expression found for table: {table.name}")
                return None

            if "Snowflake.Databases" in source_expression:
                # snowflake expression
                table_match = re.search(r'\[Name=(?:"([^"]+)"|([^,]+)),Kind="Table"\]', source_expression)
                view_match = re.search(r'\[Name=(?:"([^"]+)"|([^,]+)),Kind="View"\]', source_expression)
                table = table_match.group(1) if table_match else None
                view = view_match.group(1) if view_match else None
                return table if table else view

            # other general expressions
            table_match = re.findall(r'\[Name="([^"]+)"\]', source_expression)
            table = None
            if isinstance(table_match, list):
                table = table_match[1] if len(table_match) > 1 else None
            return table  # noqa: TRY300
        except Exception as exc:
            logger.debug(f"Error to parse display table name: {exc}")
            logger.debug(traceback.format_exc())
        return None

    def _parse_expression_regex_exp(self, match: re.Match, datamodel_entity: DashboardDataModel) -> str | None:
        """parse snowflake regex expression"""
        try:
            if not match:
                return None
            elif match.group(1):  # noqa: RET505
                return match.group(1)
            elif match.group(2):
                return self._get_dataset_parameter(match.group(2), datamodel_entity)
        except Exception as exc:
            logger.debug(f"Error to parse snowflake regex expression: {exc}")
            logger.debug(traceback.format_exc())
        return None

    def _get_dataset_parameter(self, name: str, datamodel_entity: DashboardDataModel) -> str | None:
        """Value of a Power Query text parameter (`"VALUE" meta [IsParameterQuery=true, ...]`) of the dataset"""
        dataset = self.state.find_dataset(datamodel_entity.name.root)
        for dexpression in (dataset.expressions or []) if dataset else []:
            if dexpression.name == name and isinstance(dexpression.expression, str):
                kw_match = re.search(r'^"([^"]+)"\s+meta', dexpression.expression)
                if kw_match:
                    return kw_match.group(1)
        logger.debug("No text value found for parameter [%s] in dataset [%s]", name, datamodel_entity.name.root)
        return None

    def _parse_redshift_source(self, source_expression: str) -> list[dict] | None:
        try:
            db_match = re.search(r'AmazonRedshift\.Database\("[^"]+","([^"]+)"\)', source_expression)
            if not db_match:
                # not valid redshift source
                return None
            schema_table_match = re.findall(r'\[Name="([^"]+)"\]', source_expression)

            database = db_match.group(1) if db_match else None
            schema = table = None
            if isinstance(schema_table_match, list):
                schema = schema_table_match[0] if len(schema_table_match) > 0 else None
                table = schema_table_match[1] if len(schema_table_match) > 1 else None

            if table:  # atlease table should be fetched
                return [{"database": database, "schema": schema, "table": table}]
            return None  # noqa: TRY300
        except Exception as exc:
            logger.debug(f"Error to parse redshift table source: {exc}")
            logger.debug(traceback.format_exc())
        return None

    def _parse_bigquery_query_source(self, source_expression: str) -> list[dict] | None:
        """
        Parse BigQuery Value.NativeQuery source expressions containing inline SQL.

        Example:
        Value.NativeQuery(GoogleBigQuery.Database([BillingProject="project"]){[Name="project"]}[Data],
            "SELECT ... FROM `dataset.table` ...", null, [EnableFolding=true])
        """
        try:
            # Strip M comments (/* ... */ and //) outside M text literals: the SQL is one of those literals
            cleaned_expression = re.sub(
                M_TEXT_LITERAL_OR_COMMENT_PATTERN,
                lambda match: match.group(1) or "",
                source_expression,
                flags=re.DOTALL,
            )

            # Extract the project from BillingProject parameter
            billing_match = re.search(r'BillingProject="([^"]+)"', cleaned_expression)
            project = billing_match.group(1) if billing_match else None

            # Extract the SQL query string (second argument to Value.NativeQuery)
            # Use a pattern that handles doubled quotes ("") inside M expression strings
            sql_match = re.search(
                r'\[Data\],\s*"((?:[^"]|"")+)"(?:,\s*null|\s*\))',
                cleaned_expression,
                re.DOTALL,
            )
            if not sql_match:
                logger.debug("SQL query not found in BigQuery NativeQuery expression")
                return None

            # SQL comments are left to LineageParser, which knows where a string literal ends. Line
            # breaks are kept so that a -- or # comment ends at its line.
            sql_query = sql_match.group(1).replace('""', '"')
            sql_query = sql_query.replace("#(lf)", "\n")
            sql_query = sql_query.replace("#(tab)", "\t").strip()

            logger.debug(f"Extracted BigQuery SQL query: {sql_query[:200]}")

            try:
                parser = LineageParser(
                    sql_query,
                    dialect=Dialect.BIGQUERY,
                    timeout_seconds=30,
                    parser_type=self.get_query_parser_type(),
                )
            except Exception as parser_exc:
                logger.debug(f"LineageParser failed for BigQuery query: {parser_exc}")
                return None

            if not parser.source_tables:
                logger.debug("No tables found in BigQuery query through parser")
                return None

            lineage_tables_list = []
            for source_table in parser.source_tables:
                database = project
                schema = None
                if hasattr(source_table, "schema") and source_table.schema:
                    schema_str = (
                        source_table.schema.raw_name
                        if hasattr(source_table.schema, "raw_name")
                        else str(source_table.schema)
                    )
                    if "." in schema_str:
                        parts = schema_str.split(".")
                        database = parts[0]
                        schema = parts[1] if len(parts) > 1 else None
                    else:
                        schema = schema_str

                table_name = source_table.raw_name
                if table_name:
                    logger.debug(f"BigQuery NativeQuery table found: {database}.{schema}.{table_name}")
                    lineage_tables_list.append(
                        {
                            "database": database,
                            "schema": schema,
                            "table": table_name,
                        }
                    )
            return lineage_tables_list or None  # noqa: TRY300

        except Exception as exc:
            logger.debug(f"Error parsing BigQuery query source: {exc}")
            logger.debug(traceback.format_exc())
        return None

    def _parse_bigquery_source(
        self,
        source_expression: str,
        datamodel_entity: DashboardDataModel,
        table: PowerBiTable,
    ) -> list[dict] | None:
        """
        Parse BigQuery source from Power Query M expressions.
        Handles direct BigQuery connections, Value.NativeQuery with inline SQL,
        and references to dataset expressions.

        Examples:
        1. Direct: GoogleBigQuery.Database()[Name="project"][Data][Name="dataset",Kind="Schema"][Data][Name="table",Kind="Table"][Data]
        2. NativeQuery: Value.NativeQuery(GoogleBigQuery.Database([BillingProject="project"]){...}[Data], "SELECT ... FROM `dataset.table`", ...)
        3. Via expression reference: Source = S_PJ_CODE (where S_PJ_CODE is a dataset expression)
        """
        try:
            # Check if source expression references a dataset expression
            # Pattern: Source = <expression_name>
            source_ref_match = re.search(
                r'Source\s*=\s*([A-Za-z0-9_#"&\s]+?)\s*,',
                source_expression,
                re.MULTILINE,
            )

            if source_ref_match:
                ref_name = source_ref_match.group(1).strip().strip('"').strip("#").strip('"')
                logger.debug(f"Table source references expression: {ref_name}, resolving...")

                # Fetch the dataset to get its expressions
                dataset = self.state.find_dataset(datamodel_entity.name.root)
                if dataset and dataset.expressions:
                    for dexpression in dataset.expressions:
                        if dexpression.name == ref_name and dexpression.expression:
                            logger.debug(f"Found referenced expression '{ref_name}', checking for BigQuery")
                            # Recursively parse the referenced expression
                            return self._parse_bigquery_source(dexpression.expression, datamodel_entity, table)

            # Check if this is a direct BigQuery connection
            if "GoogleBigQuery.Database" not in source_expression:
                return None

            # Handle Value.NativeQuery with inline SQL
            if BIGQUERY_QUERY_EXPRESSION_KW in source_expression:
                logger.debug(
                    "Parsing BigQuery NativeQuery source expression "
                    f"through query parser: {source_expression}\nfor "
                    f"datamodel: {datamodel_entity.name.root}, table: {table.name}"
                )
                return self._parse_bigquery_query_source(source_expression)

            logger.debug(f"Found GoogleBigQuery.Database in expression")  # noqa: F541
            # Extract project, dataset (schema), and table from BigQuery M expression
            # Pattern: [Name="project"][Data][Name="dataset",Kind="Schema"][Data][Name="table",Kind="Table"]

            # Extract all Name= patterns
            name_matches = re.findall(r'\[Name="([^"]+)"(?:,Kind="([^"]+)")?\]', source_expression)

            if not name_matches:
                logger.debug(
                    "No Name patterns found in BigQuery expression for "
                    f"datamodel: {datamodel_entity.name.root}, table: {table.name}"
                )
                return None

            # BigQuery structure: project -> dataset (Schema) -> table (Table/View)
            project = None
            dataset = None
            table_name = None

            for name, kind in name_matches:
                if kind == "Schema":
                    dataset = name
                elif kind == "Table" or kind == "View":  # noqa: PLR1714
                    table_name = name
                elif not kind and not project:
                    # First Name without Kind is likely the project
                    project = name

            logger.debug(f"Extracted BigQuery info: project={project}, dataset={dataset}, table={table_name}")
            if not table_name:
                logger.debug(
                    "Table name not found in Parsing BigQuery source expression for "
                    f"datamodel: {datamodel_entity.name.root}, powerbi table ({table.name}): {source_expression}"
                )
            if table_name:
                return [{"database": project, "schema": dataset, "table": table_name}]

            return None  # noqa: TRY300

        except Exception as exc:
            logger.debug(f"Error to parse BigQuery table source: {exc}")
            logger.debug(traceback.format_exc())
        return None

    @staticmethod
    def _get_native_query_database(
        source_expression: str, resolve_parameter: Callable[[str], str | None]
    ) -> str | None:
        """Database the NativeQuery step selects (`{[Name=...]}[Data], "<sql>"`), where SQL naming no database runs"""
        db_match = re.search(r'\{\[Name\s*=\s*(?:"([^"]+)"|(\w+))[^\]]*\]\}\s*\[Data\],\s*"', source_expression)
        if not db_match:
            return None
        return db_match.group(1) or resolve_parameter(db_match.group(2))

    @staticmethod
    def _get_query_table_database(sql_database: str | None, connection_database: str | None) -> str | None:
        """An unresolved parameter (PLACEHOLDER_DB) stays unknown; SQL naming no database runs in the step's one"""
        if sql_database and sql_database.upper() == "PLACEHOLDER_DB":
            return None
        return sql_database or connection_database

    def _parse_snowflake_query_source(
        self, source_expression: str, resolve_parameter: Callable[[str], str | None]
    ) -> list[dict] | None:
        """
        Parse snowflake query source
        source expressions like `Value.NativeQuery(Snowflake.Databases())`
        """
        try:
            logger.debug(f"parsing source expression through query parser: {source_expression[:100]}")
            # Strip M comments outside M text literals, so a commented-out step is not taken for the live one
            source_expression = re.sub(
                M_TEXT_LITERAL_OR_COMMENT_PATTERN,
                lambda match: match.group(1) or "",
                source_expression,
                flags=re.DOTALL,
            )

            # Look for SQL query after [Data],
            # The pattern needs to handle the concatenated strings with & operators
            m = re.search(
                r'\[Data\],\s*"(.+?)"\s*(?:,\s*null|\))',
                source_expression,
                re.IGNORECASE | re.DOTALL,
            )

            if not m:
                logger.debug("sql query not found in source expression")
                return None

            # Extract and clean the SQL query
            sql_query = m.group(1).replace('""', '"')

            connection_database = self._get_native_query_database(source_expression, resolve_parameter)

            # Substitute PowerBI parameter concatenation (e.g. `" & P_DB & "`) with the parameter's value;
            # an unresolved one becomes a placeholder that stays unresolved.
            def _substitute_parameter(param: re.Match) -> str:
                value = resolve_parameter(param.group(1))
                return f"{value}{param.group(2)}" if value else "%."

            sql_query_cleaned = re.sub(r'"?\s*&\s*(\w+)\s*&\s*"?(\.?)', _substitute_parameter, sql_query)

            logger.debug(f"Extracted SQL query: {sql_query}")
            logger.debug(f"Cleaned SQL query: {sql_query_cleaned}")

            if not sql_query_cleaned:
                logger.debug("Empty SQL query after extraction")
                return None

            # Clean the query for parser
            # 1. Replace % with a placeholder database name
            parser_query = sql_query_cleaned.replace("%", "PLACEHOLDER_DB")

            # 2. Remove PowerBI line feed markers #(lf) and clean up the query
            parser_query = parser_query.replace("#(lf)", "\n")

            # 3. Remove SQL comments that might cause issues (// style comments)
            parser_query = re.sub(SQL_LINE_COMMENT_PATTERN, "", parser_query)

            # 4. Clean up excessive whitespace
            parser_query = re.sub(r"\s+", " ", parser_query).strip()

            logger.debug(f"Attempting LineageParser with cleaned query: {parser_query[:200]}")

            try:
                parser = LineageParser(
                    parser_query,
                    dialect=Dialect.SNOWFLAKE,
                    timeout_seconds=30,
                    parser_type=self.get_query_parser_type(),
                )
                query_hash = parser.query_hash
            except Exception as parser_exc:
                logger.debug(f"LineageParser failed with error: {parser_exc}")
                logger.debug(f"Failed query was: {parser_query[:200]}...")
                return None

            if parser.source_tables:
                logger.debug(f"[{query_hash}] LineageParser found {len(parser.source_tables)} source table(s)")
                for table in parser.source_tables:
                    schema_name = table.schema if hasattr(table, "schema") else "N/A"
                    logger.debug(f"[{query_hash}] source table: {table.raw_name}, schema: {schema_name}")
                lineage_tables_list = []
                for source_table in parser.source_tables:
                    # source_table = parser.source_tables[0]

                    # Extract database from schema's parent if it exists
                    database = None
                    schema = None

                    if hasattr(source_table, "schema") and source_table.schema:
                        # Log what we have in the schema object
                        logger.debug(f"Schema object type: {type(source_table.schema)}, value: {source_table.schema}")

                        # Get schema as string first
                        schema_str = (
                            source_table.schema.raw_name
                            if hasattr(source_table.schema, "raw_name")
                            else str(source_table.schema)
                        )

                        # If schema contains dots, it might be database.schema format
                        if "." in schema_str:
                            parts = schema_str.split(".")
                            if len(parts) == 2:
                                # Format: database.schema
                                database = parts[0]
                                schema = parts[1]
                            else:
                                # Just use as is
                                schema = schema_str
                        else:
                            schema = schema_str
                            # Check if schema has a parent (database)
                            if hasattr(source_table.schema, "parent") and source_table.schema.parent:
                                database = (
                                    source_table.schema.parent.raw_name
                                    if hasattr(source_table.schema.parent, "raw_name")
                                    else str(source_table.schema.parent)
                                )

                    database = self._get_query_table_database(database, connection_database)

                    table = source_table.raw_name

                    if table:
                        logger.debug(f"tables found = {database}.{schema}.{table}")
                        lineage_tables_list.append(
                            {
                                "database": database,
                                "schema": schema,
                                "table": table,
                            }
                        )
                return lineage_tables_list
            logger.debug("tables in query not found through parser")
            return None  # noqa: TRY300
        except Exception as exc:
            logger.debug(f"Error parsing snowflake query source: {exc}")
            logger.debug(traceback.format_exc())
        return None

    def _parse_catalog_table_definition(
        self, source_expression: str, datamodel_entity: DashboardDataModel
    ) -> list[dict] | None:
        """parse catalog table definition"""
        db_match = re.search(r'\[Name=(?:"([^"]+)"|([^,]+)),Kind="Database"\]', source_expression)
        schema_match = re.search(r'\[Name=(?:"([^"]+)"|([^,]+)),Kind="Schema"\]', source_expression)
        table_match = re.search(r'\[Name=(?:"([^"]+)"|([^,]+)),Kind="Table"\]', source_expression)
        view_match = re.search(r'\[Name=(?:"([^"]+)"|([^,]+)),Kind="View"\]', source_expression)
        try:
            database = self._parse_expression_regex_exp(db_match, datamodel_entity)
            schema = self._parse_expression_regex_exp(schema_match, datamodel_entity)
            table = self._parse_expression_regex_exp(table_match, datamodel_entity)
            view = self._parse_expression_regex_exp(view_match, datamodel_entity)
            if table or view:  # at least table or view should be present
                return [
                    {
                        "database": database,
                        "schema": schema,
                        "table": table if table else view,
                    }
                ]
        except Exception as exc:
            logger.debug(f"Error to parse databricks table source: {exc}")
            logger.debug(traceback.format_exc())
        return None

    def _parse_databricks_source(
        self, source_expression: str, datamodel_entity: DashboardDataModel
    ) -> list[dict] | None:
        if not any(
            source_type in source_expression for source_type in ("Databricks.Catalogs", "DatabricksMultiCloud.Catalogs")
        ):
            return None
        dataset = self.state.find_dataset(datamodel_entity.name.root)
        if dataset and dataset.expressions:
            try:
                if DATABRICKS_QUERY_EXPRESSION_KW in source_expression:
                    return parse_databricks_native_query_source(
                        source_expression,
                        dataset,
                        parser_type=self.get_query_parser_type(),
                    )
                else:  # noqa: RET505
                    return self._parse_catalog_table_definition(source_expression, datamodel_entity)
            except Exception as exc:
                logger.debug(f"Error to parse databricks table source: {exc}")
                logger.debug(traceback.format_exc())
        return None

    def _parse_snowflake_source(
        self, source_expression: str, datamodel_entity: DashboardDataModel
    ) -> list[dict] | None:
        try:
            if "Snowflake.Databases" not in source_expression:
                # Not a snowflake valid expression
                return None
            if SNOWFLAKE_QUERY_EXPRESSION_KW in re.sub(r"\s+", "", source_expression):
                # snowflake query source identified
                return self._parse_snowflake_query_source(
                    source_expression, lambda name: self._get_dataset_parameter(name, datamodel_entity)
                )
            return self._parse_catalog_table_definition(source_expression, datamodel_entity)
        except Exception as exc:
            logger.debug(f"Error to parse snowflake table source: {exc}")
            logger.debug(traceback.format_exc())
        return None

    def _parse_table_info_from_source_exp(
        self, table: PowerBiTable, datamodel_entity: DashboardDataModel
    ) -> list[dict] | None:
        datamodel_label = _datamodel_label(datamodel_entity)
        try:
            if not isinstance(table.source, list) or not table.source:
                logger.debug(
                    "PowerBI table '%s' of data model %s has no source in the scan result",
                    table.name,
                    datamodel_label,
                )
                return None
            source_expression = table.source[0].expression
            # the model validator joins a list expression into one string
            if not source_expression or not isinstance(source_expression, str):
                logger.debug(
                    "PowerBI table '%s' of data model %s has an empty source expression", table.name, datamodel_label
                )
                return None

            parsers = (
                lambda: self._parse_snowflake_source(source_expression, datamodel_entity),
                lambda: self._parse_redshift_source(source_expression),
                lambda: self._parse_bigquery_source(source_expression, datamodel_entity, table),
                lambda: self._parse_databricks_source(source_expression, datamodel_entity),
                # generic Sql.Database / PostgreSQL.Database / MySQL.Database source
                # (inline query, native query, catalog access)
                lambda: self._parse_sql_source(source_expression),
            )
            for parse in parsers:
                table_info_list = parse()
                if isinstance(table_info_list, list):
                    logger.debug(
                        "Parsed source of PowerBI table '%s' of data model %s: %s",
                        table.name,
                        datamodel_label,
                        table_info_list,
                    )
                    return table_info_list

            # DirectLake entity partitions expose the source table as a bare name, without its
            # lakehouse, so the same schema.table can exist in several lakehouses. A lakehouse
            # without schemas gives no schemaName
            # (ADR:2026-12-03-powerbi-directlake-lineage-links-only-a-unique-source-table)
            schema_name = table.source[0].schemaName
            entity_name = source_expression.strip()
            if re.fullmatch(r"[\w-]+", entity_name):
                logger.debug(
                    "PowerBI table '%s' of data model %s is a DirectLake entity: %s (schemaName=%s)",
                    table.name,
                    datamodel_label,
                    entity_name,
                    schema_name,
                )
                return [{"schema": schema_name, "table": entity_name, "unique_match": True}]

            # The expression is what support otherwise has to ask the customer to export.
            logger.debug(
                "No parser recognised the source of PowerBI table '%s' of data model %s"
                " (schemaName=%s); expression: %s",
                table.name,
                datamodel_label,
                schema_name,
                _truncate(source_expression),
            )
            return None  # noqa: TRY300
        except Exception as exc:
            logger.debug(f"Error to parse table source: {exc}")
            logger.debug(traceback.format_exc())
        return None

    def _get_dataset_tables_lineage(
        self, dataset: Dataset, datamodel_entity: DashboardDataModel, db_service_prefix: str | None
    ) -> Iterable[Either[AddLineageRequest]]:
        if not dataset.tables:
            logger.debug(
                "Data model %s has no tables in the scan result, so no table lineage",
                _datamodel_label(datamodel_entity),
            )
        for table in dataset.tables or []:
            yield from self._get_table_and_datamodel_lineage(
                db_service_prefix=db_service_prefix,
                table=table,
                datamodel_entity=datamodel_entity,
            )

    def _get_table_and_datamodel_lineage(
        self,
        db_service_prefix: str | None,
        table: PowerBiTable,
        datamodel_entity: DashboardDataModel,
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Method to create lineage between table and datamodels
        """
        # The data model has no hidden tables or columns when includeHiddenFields is off. A hidden
        # table still feeds the model's measures, so it keeps its table-level edge and only loses
        # column lineage.
        skip_hidden = not self.service_connection.includeHiddenFields
        (
            prefix_service_name,
            prefix_database_name,
            prefix_schema_name,
            prefix_table_name,
        ) = self.parse_db_service_prefix(db_service_prefix)

        try:
            table_info_list = self._parse_table_info_from_source_exp(table, datamodel_entity)
            if not table_info_list:
                # if tables are not found from source expression
                # try establishing lineage using powerbi's table name.
                # PowerBiTable.name is now Optional, so skip nameless tables here
                # to match _get_column_info and avoid build_es_fqn_search_string
                # raising on a None table_name (which surfaces as a noisy lineage
                # error rather than a quiet skip).
                if not table.name:
                    logger.debug(
                        "Skipping PowerBI table with empty name for lineage to datamodel [%s]",
                        datamodel_entity.name,
                    )
                    return
                logger.debug(
                    "Searching for PowerBI table '%s' of data model %s by its model table name",
                    table.name,
                    _datamodel_label(datamodel_entity),
                )
                table_info_list = [{"table": table.name}]
            if isinstance(table_info_list, list):
                for table_info in table_info_list:
                    table_name = table_info.get("table") or table.name
                    schema_name = table_info.get("schema")
                    database_name = table_info.get("database")
                    if prefix_table_name and table_name and prefix_table_name.lower() != table_name.lower():
                        logger.debug(f"Table {table_name} does not match prefix {prefix_table_name}")
                        return

                    if prefix_schema_name and schema_name and prefix_schema_name.lower() != schema_name.lower():
                        logger.debug(f"Schema {table_info.get('schema')} does not match prefix {prefix_schema_name}")
                        return

                    if prefix_database_name and database_name and prefix_database_name.lower() != database_name.lower():
                        logger.debug(
                            f"Database {table_info.get('database')} does not match prefix {prefix_database_name}"
                        )
                        return

                    try:
                        fqn_search_string = build_es_fqn_search_string(
                            service_name=prefix_service_name or "*",
                            table_name=(prefix_table_name or table_name),
                            schema_name=(prefix_schema_name or schema_name),
                            database_name=(prefix_database_name or database_name),
                        )
                    except ValueError:
                        logger.debug(f"Skipping table '{table_name}' with invalid FQN characters")
                        continue
                    table_entity = self.metadata.search_in_any_service(
                        entity_type=Table,
                        fqn_search_string=fqn_search_string,
                        fetch_multiple_entities=table_info.get("unique_match") is True,
                    )
                    if isinstance(table_entity, list):
                        if len(table_entity) > 1:
                            logger.debug(
                                "Skipping lineage for %s: %d tables match", fqn_search_string, len(table_entity)
                            )
                            continue
                        table_entity = table_entity[0]
                    if not table_entity:
                        logger.debug(
                            "No table in OpenMetadata matches %s for PowerBI table '%s' of data model %s",
                            fqn_search_string,
                            table.name,
                            _datamodel_label(datamodel_entity),
                        )
                    if table_entity and datamodel_entity:
                        logger.debug(
                            "Creating lineage between db table=%s and datamodel=%s",
                            table_entity.name.root,  # pyright: ignore[reportAttributeAccessIssue]
                            datamodel_entity.name.root,
                        )
                        columns_list = (
                            []
                            if table.isHidden and skip_hidden
                            else [
                                column.name
                                for column in (table.columns or [])
                                if column.name and not (column.isHidden and skip_hidden)
                            ]
                        )
                        column_lineage = self._get_table_column_lineage(
                            table_entity,  # pyright: ignore[reportArgumentType]  # one Table: fetch_multiple_entities is off
                            datamodel_entity,
                            table.name,
                            columns_list,
                        )
                        yield self._get_add_lineage_request(
                            to_entity=datamodel_entity,
                            from_entity=table_entity,
                            column_lineage=column_lineage,
                        )
        except Exception as exc:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name="DataModel Lineage for pbit files",
                    error=(
                        "Error to yield datamodel lineage details using pbit files for"
                        f"datamodel [{datamodel_entity.name}]: {exc}"
                    ),
                    stackTrace=traceback.format_exc(),
                )
            )

    def _get_table_column_lineage(
        self,
        table_entity: Table,
        datamodel_entity: DashboardDataModel,
        table_name: str | None,
        columns_list: list[str],
    ) -> list[ColumnLineage]:
        """
        Column lineage from a warehouse table into the data model table it loads: a column links
        only to the same-named column of that table, never to one of a sibling table
        """
        if not table_name:
            return []
        column_lineage = []
        for column in columns_list:
            from_column = get_column_fqn(table_entity=table_entity, column=column) or _renamed_column_fqn(
                table_entity, column
            )
            to_column = self._get_data_model_column_fqn(
                data_model_entity=datamodel_entity, column=column, table_name=table_name
            )
            if from_column and to_column:
                column_lineage.append(
                    ColumnLineage(
                        fromColumns=[FullyQualifiedEntityName(from_column)],
                        toColumn=FullyQualifiedEntityName(to_column),
                    )
                )
        return column_lineage

    def create_table_datamodel_lineage_from_files(
        self,
        db_service_prefix: str | None,
        datamodel_entity: DashboardDataModel | None,
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Method to create lineage between table and datamodels using pbit files
        """
        (prefix_service_name, *_) = self.parse_db_service_prefix(db_service_prefix)

        try:
            # check if the datamodel_file_mappings is populated or not
            # if not, then populate the datamodel_file_mappings and process the lineage
            if not self.datamodel_file_mappings:
                self.datamodel_file_mappings = self.client.file_client.get_data_model_schema_mappings()

            # search which file contains the datamodel and for the given datamodel_entity
            datamodel_file_list = []
            for datamodel_schema in self.datamodel_file_mappings or []:
                for connections in datamodel_schema.connectionFile.RemoteArtifacts or []:
                    if connections.DatasetId == model_str(datamodel_entity.name):
                        datamodel_file_list.append(datamodel_schema)  # noqa: PERF401

            for datamodel_schema_file in datamodel_file_list:
                for table in datamodel_schema_file.tables or []:
                    yield from self._get_table_and_datamodel_lineage(
                        db_service_prefix=db_service_prefix,
                        table=table,
                        datamodel_entity=datamodel_entity,
                    )
        except Exception as exc:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name="DataModel Lineage",
                    error=(
                        f"Error to yield datamodel lineage details for DB service name [{prefix_service_name}]: {exc}"
                    ),
                    stackTrace=traceback.format_exc(),
                )
            )

    def _emit_om_target_lineage(
        self,
        *,
        to_entity: DashboardDataModel | Dashboard,
        target_ids: Iterable[str | None],
        target: LineageTargetSpec,
        error_name: str,
        column_lineage_builder: Callable[..., list[ColumnLineage] | None] | None = None,
    ) -> Iterable[Either[AddLineageRequest]]:
        """Resolve target entities in OM and yield lineage from each into `to_entity`.

        Silent skip on falsy or missing target; failures surface as `Either.left`.
        """
        service_name = self.context.get().dashboard_service  # pyright: ignore[reportAttributeAccessIssue]
        for target_id in target_ids:
            if not target_id:
                logger.debug(
                    "Skipping %s with no target id (to=%s)",
                    error_name,
                    to_entity.name.root,
                )
                continue
            try:
                target_fqn = fqn.build(
                    self.metadata,
                    entity_type=target.entity_type,
                    service_name=service_name,
                    **{target.fqn_kwarg: target_id},
                )
                if not target_fqn:
                    logger.warning(
                        "Cannot build %s FQN for %s: target_id=%s to=%s",
                        target.entity_type.__name__,
                        error_name,
                        target_id,
                        to_entity.name.root,
                    )
                    continue
                target_entity = self.metadata.get_by_name(
                    entity=target.entity_type,
                    fqn=target_fqn,
                )
                if not target_entity:
                    logger.debug(
                        "No %s entity with id=%s found for [%s]",
                        target.entity_type.__name__,
                        target_id,
                        to_entity.name.root,
                    )
                    continue
                column_lineage = column_lineage_builder(to_entity, target_entity) if column_lineage_builder else None
                lineage_request = self._get_add_lineage_request(
                    from_entity=target_entity,
                    to_entity=to_entity,
                    column_lineage=column_lineage,  # pyright: ignore[reportArgumentType]
                )
                if lineage_request is None:
                    logger.debug(
                        "No lineage request built for %s: target=%s to=%s",
                        error_name,
                        target_entity.name.root,
                        to_entity.name.root,
                    )
                    continue
                yield lineage_request
            except Exception as exc:  # pylint: disable=broad-except
                yield Either(
                    left=StackTraceError(
                        name=error_name,
                        error=(f"Error to yield {error_name} between [{to_entity.name.root}, {target_id!s}]: {exc}"),
                        stackTrace=traceback.format_exc(),
                    ),
                    right=None,
                )

    def create_dataset_upstream_dataflow_lineage(
        self,
        datamodel: Dataset,
        datamodel_entity: DashboardDataModel,
    ) -> Iterable[Either[AddLineageRequest]]:
        """Create lineage between dataset and upstreamDataflow."""
        yield from self._emit_om_target_lineage(
            to_entity=datamodel_entity,
            # A Dataflow Gen2 with CI/CD is linked only as an item relation, not in upstreamDataflows
            target_ids=dict.fromkeys(
                [u.targetDataflowId for u in datamodel.upstreamDataflows or []]
                + [r.dependentOnArtifactId for r in datamodel.relations or [] if r.relationType == "Association"]
            ),
            target=DATAMODEL_TARGET,
            error_name="Dataset and UpstreamDataflow Lineage",
        )

    def _get_downstream_data_model_column_fqn(
        self, data_model_entity: DashboardDataModel, table_name: str, column: str
    ) -> str | None:
        """
        Get the FQN of the column if it exists in the
        downstream data model entity's table and column.
        """
        try:
            if not data_model_entity:
                return None
            for table in data_model_entity.columns:
                if table.name.root != table_name:
                    continue
                for child_column in table.children or []:
                    if column.lower() == child_column.name.root.lower():
                        return child_column.fullyQualifiedName.root
        except Exception as exc:
            logger.error(
                f"Error to get downstream data_model_column_fqn for data_model_entity="
                f"{data_model_entity.name.root}, table_name={table_name}, column={column}: {exc}"
            )
            logger.debug(traceback.format_exc())
        return None

    def _create_dataset_upstream_dataset_column_lineage(
        self,
        datamodel_entity: DashboardDataModel,
        upstream_dataset_entity: DashboardDataModel,
    ) -> list[ColumnLineage] | None:
        """
        Create column lineage between powerbi dataset/datamodel and
        its upstream dataset/datamodel
        """
        try:
            target_tables = [table.name.root for table in datamodel_entity.columns]
            if not target_tables:
                return []
            column_lineage = []
            for table in upstream_dataset_entity.columns:
                if table.name.root not in target_tables:
                    continue
                for column in table.children or []:
                    source_column = column.fullyQualifiedName.root
                    target_column = self._get_downstream_data_model_column_fqn(
                        data_model_entity=datamodel_entity,
                        table_name=table.name.root,
                        column=column.name.root,
                    )
                    if source_column and target_column:
                        column_lineage.append(ColumnLineage(fromColumns=[source_column], toColumn=target_column))
            return column_lineage  # noqa: TRY300
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(
                "Error while creating column lineage between dataset = "
                f"{datamodel_entity.name.root} and upstream dataset = "
                f"{upstream_dataset_entity.name.root}: {exc}"
            )
        return []

    def create_dataset_upstream_dataset_lineage(
        self,
        datamodel: Dataset,
        datamodel_entity: DashboardDataModel,
    ) -> Iterable[Either[AddLineageRequest]]:
        """Create lineage between dataset and upstreamDataset (with column lineage)."""
        yield from self._emit_om_target_lineage(
            to_entity=datamodel_entity,
            target_ids=(u.targetDatasetId for u in datamodel.upstreamDatasets or []),
            target=DATAMODEL_TARGET,
            error_name="Dataset and UpstreamDataset Lineage",
            column_lineage_builder=self._create_dataset_upstream_dataset_column_lineage,
        )

    def _parse_dataflow_m_document(self, dataflow_export: DataflowExportResponse) -> list[dict]:
        """
        Parse Power Query M expressions from the dataflow export document
        to extract table references for each entity/query in the dataflow.

        Returns a list of dicts: [{"entity_name": str, "tables": [{"database": str, "schema": str, "table": str}], "sql": str|None}]
        """
        results = []
        mashup = dataflow_export.mashup
        if not mashup or not mashup.document:
            return results

        # Drop M comments so a commented-out source step is never parsed as the live one
        document = re.sub(
            M_TEXT_LITERAL_OR_COMMENT_PATTERN, lambda match: match.group(1) or "", mashup.document, flags=re.DOTALL
        )
        queries_metadata = mashup.queriesMetadata or {}

        # Split the document into individual shared expressions
        # Pattern: shared <name> = let ... in ... ;
        shared_blocks = re.split(r"(?:^|\r?\n)shared\s+", document)
        parameters = self._get_dataflow_parameters(shared_blocks)

        for block in shared_blocks:
            if not block.strip():
                continue

            # Extract the entity name (handles quoted names like #"Channel Categories")
            name_match = re.match(r'(?:#"([^"]+)"|(\S+))\s*=\s*let\b', block, re.DOTALL)
            if not name_match:
                continue
            entity_name = name_match.group(1) or name_match.group(2)

            # Only process entities that have loadEnabled=true in queriesMetadata
            query_meta = queries_metadata.get(entity_name, {})
            if isinstance(query_meta, dict) and not query_meta.get("loadEnabled", False):
                continue

            table_info_list = self._parse_sql_source(block)
            if not table_info_list and SNOWFLAKE_QUERY_EXPRESSION_KW in re.sub(r"\s+", "", block):
                table_info_list = self._parse_snowflake_query_source(block, parameters.get)
            if table_info_list:
                sql_query = None
                for table_info in table_info_list:
                    if table_info.get("sql"):
                        sql_query = table_info.pop("sql")
                results.append(
                    {
                        "entity_name": entity_name,
                        "tables": table_info_list,
                        "sql": sql_query,
                    }
                )
        return results

    @staticmethod
    def _get_dataflow_parameters(shared_blocks: list[str]) -> dict[str, str]:
        """Text parameters of a dataflow (`<name> = "VALUE" meta [IsParameterQuery=true, ...]`) by name"""
        parameters = {}
        for block in shared_blocks:
            param_match = re.match(r'(?:#"([^"]+)"|(\S+))\s*=\s*"([^"]*)"\s+meta\b', block)
            if param_match:
                parameters[param_match.group(1) or param_match.group(2)] = param_match.group(3)
        return parameters

    @staticmethod
    def _split_m_arguments(arguments: str) -> list[str]:
        """Split an M argument list on top-level commas, respecting text literals and nesting"""
        parts, depth, in_text, start, index = [], 0, False, 0, 0
        while index < len(arguments):
            char = arguments[index]
            if in_text:
                if char == '"':
                    if arguments[index + 1 : index + 2] == '"':
                        index += 1
                    else:
                        in_text = False
            elif char == '"':
                in_text = True
            elif char in "([{":
                depth += 1
            elif char in ")]}":
                depth -= 1
            elif char == "," and depth == 0:
                parts.append(arguments[start:index])
                start = index + 1
            index += 1
        parts.append(arguments[start:])
        return parts

    @staticmethod
    def _m_text_literal(argument: str) -> str | None:
        """The value of an M argument that is exactly one text literal, else None.

        A parameter or a computed value such as ``"dw" & Suffix`` is not a
        known name: returning its first literal would send lineage to a
        database or schema the expression never named.
        """
        match = re.fullmatch(r'\s*"((?:[^"]|"")*)"\s*', argument, re.DOTALL)
        return match.group(1).replace('""', '"') if match else None

    @classmethod
    def _m_call_arguments(cls, expression: str, open_paren: int) -> tuple[list[str], int] | None:
        """Top-level arguments of the M call whose ``(`` is at ``open_paren``, and its end offset"""
        depth, in_text, index = 0, False, open_paren
        while index < len(expression):
            char = expression[index]
            if in_text:
                if char == '"':
                    if expression[index + 1 : index + 2] == '"':
                        index += 1
                    else:
                        in_text = False
            elif char == '"':
                in_text = True
            elif char in "([{":
                depth += 1
            elif char in ")]}":
                depth -= 1
                if depth == 0:
                    return cls._split_m_arguments(expression[open_paren + 1 : index]), index + 1
            index += 1
        return None

    @staticmethod
    def _m_sql_literal(argument: str) -> str | None:
        """The SQL text of an M argument, or its leading literal when concatenated.

        ``"SELECT ... " & WhereClause`` is a common shape and the
        leading literal still names the source tables, unlike a
        computed server or database where the first literal is only
        part of a name.
        """
        match = re.match(r'\s*"((?:[^"]|"")*)"\s*(?:&.*)?$', argument, re.DOTALL)
        return match.group(1).replace('""', '"') if match else None

    @classmethod
    def _m_record_field_literal(cls, record: str, field: str, terminators: str) -> str | None:
        """A record field's text literal, located outside any text literal.

        The field name is matched on the literal-blanked record (offsets
        preserved) so ``Query = "..."`` inside another field's text
        cannot pose as the field; the value is read from the original.
        """
        blanked = cls._blank_m_text_literals(record)
        # Only a field of this record counts, not one nested in a
        # sub-record such as [Options = [Query = "..."], Query = "..."]
        field_depth = 1 if record.lstrip().startswith("[") else 0
        match = None
        for candidate in re.finditer(rf'(?<![\w"]){field}\s*=\s*"', blanked):
            depth = sum(1 if char in "([{" else -1 for char in blanked[: candidate.start()] if char in "()[]{}")
            if depth == field_depth:
                match = candidate
                break
        if not match:
            return None
        literal = re.match(r'"((?:[^"]|"")*)"', record[match.end() - 1 :], re.DOTALL)
        if not literal:
            return None
        rest = blanked[match.end() - 1 + literal.end() :]
        if not re.match(rf"\s*[{terminators}]", rest):
            return None
        return literal.group(1).replace('""', '"')

    @classmethod
    def _m_record_text_field(cls, record: str, field: str) -> str | None:
        """A record field whose value is exactly one text literal, else None"""
        return cls._m_record_field_literal(record, field, r",\]")

    @classmethod
    def _m_record_sql_field(cls, record: str, field: str) -> str | None:
        """A record SQL field, keeping its leading literal when concatenated"""
        return cls._m_record_field_literal(record, field, r",\]&")

    @classmethod
    def _find_sql_connector_calls(cls, expression: str) -> list[dict]:
        """Every Sql/PostgreSQL/MySQL.Database call in an M expression, with its own arguments"""
        calls = []
        # Match on the literal-blanked expression so a connector call
        # inside a text literal is not registered as a real call;
        # offsets are preserved, arguments are read from the original
        blanked = cls._blank_m_text_literals(expression)
        for match in re.finditer(r"(?<![\w.])(Sql|PostgreSQL|MySQL|MySql)\.Database\(", blanked):
            parsed = cls._m_call_arguments(expression, match.end() - 1)
            if not parsed:
                continue
            arguments, end = parsed
            dialect = {
                "Sql": Dialect.TSQL,
                "PostgreSQL": Dialect.POSTGRES,
                "MySQL": Dialect.MYSQL,
                "MySql": Dialect.MYSQL,
            }[match.group(1)]
            # Each argument stands on its own: a computed server does not
            # discard a literal database, and a computed database is
            # unknown rather than its first literal.
            server = cls._m_text_literal(arguments[0]) if arguments else None
            database = cls._m_text_literal(arguments[1]) if len(arguments) > 1 else None
            default_schema = None
            if dialect == Dialect.MYSQL:
                # A MySQL database is an OpenMetadata schema under a
                # synthetic database, so matching on it as the database
                # would never resolve. Keep it as the default schema
                # for unqualified tables and match on schema.table.
                default_schema, database = database, None
            query = None
            for argument in arguments[2:]:
                if argument.strip().startswith("["):
                    query = cls._m_record_sql_field(argument, "Query")
                    if query:
                        break
            calls.append(
                {
                    "start": match.start(),
                    "end": end,
                    "dialect": dialect,
                    "server": server,
                    "database": database,
                    "default_schema": default_schema,
                    "query": query,
                }
            )
        return calls

    @staticmethod
    def _m_step_name(step: str) -> str:
        return step[2:-1].replace('""', '"') if step.startswith('#"') else step

    @staticmethod
    def _blank_m_text_literals(expression: str) -> str:
        """The expression with text-literal contents blanked, offsets preserved.

        Step scans then cannot register ``, total = x`` inside SQL text
        as a step, and connector scans cannot register a call inside a
        text literal. Quoted step names (``#"Removed Columns"``) stay
        whole: their closing quote must not open a text literal.
        """
        chars = list(expression)
        index = 0
        while index < len(expression):
            if expression[index : index + 2] == '#"':
                index += 2
                while index < len(expression):
                    if expression[index] == '"':
                        if expression[index + 1 : index + 2] == '"':
                            index += 2
                            continue
                        index += 1
                        break
                    index += 1
            elif expression[index] == '"':
                index += 1
                while index < len(expression):
                    if expression[index] == '"':
                        if expression[index + 1 : index + 2] == '"':
                            chars[index] = chars[index + 1] = " "
                            index += 2
                            continue
                        index += 1
                        break
                    chars[index] = " "
                    index += 1
            else:
                index += 1
        return "".join(chars)

    @classmethod
    def _m_steps(cls, expression: str) -> list[tuple[str, int, int]]:
        """Steps of an M let expression as (name, step start, value start), in order"""
        step_pattern = re.compile(r'(?m)(?:^|(?<=\blet)\s+|[,;]\s*)(#"(?:[^"]|"")*"|[A-Za-z_]\w*)\s*=\s*')
        return [
            (cls._m_step_name(match.group(1)), match.start(), match.end())
            for match in step_pattern.finditer(expression)
        ]

    @staticmethod
    def _m_scan_text(expression: str) -> str:
        """The blanked expression with quoted step-name contents blanked too.

        A step named ``#"let"`` or ``#"a[b]"`` then cannot pose as a
        keyword or skew bracket depth in let/in scans. Offsets preserved.
        """
        return re.sub(
            r'#"(?:[^"]|"")*"',
            lambda match: '#"' + " " * (len(match.group(0)) - 3) + '"',
            expression,
        )

    @classmethod
    def _m_let_separator(cls, expression: str) -> tuple[int, int, int] | None:
        """The outer let/in separator as (start, end, bracket depth), or None.

        The separator is the ``in`` that closes the first ``let`` at its
        own bracket depth, counting nested lets at that depth. A later
        ``in`` in the result expression (a nested let, or ``each [x] in
        ...``) is not the separator: taking the last ``in`` truncated
        the result and revived unused-step lineage.
        """
        scan = cls._m_scan_text(expression)
        depth = 0
        base_depth = None
        let_count = 0
        for match in re.finditer(r"\b(let|in)\b|[()\[\]{}]", scan):
            token = match.group(0)
            if token in "([{":
                depth += 1
            elif token in ")]}":
                depth -= 1
            elif token == "let":
                if base_depth is None:
                    base_depth = depth
                if depth == base_depth:
                    let_count += 1
            elif base_depth is not None and depth == base_depth and let_count:
                let_count -= 1
                if let_count == 0:
                    return match.start(), match.end(), base_depth
        return None

    @classmethod
    def _m_outer_steps(
        cls, expression: str, steps: list[tuple[str, int, int]]
    ) -> tuple[list[tuple[str, int, int]], tuple[int, int, int] | None]:
        """Steps assigned at the outer let level, and the let/in separator.

        Steps inside a nested let or a record (``Item = ...``) belong to
        the outer step whose value contains them, so reachability and
        candidate ownership are judged on the outer steps only.
        """
        separator = cls._m_let_separator(expression)
        if separator is None:
            return steps, None
        scan = cls._m_scan_text(expression)
        outer = []
        for name, start, value_start in steps:
            if start >= separator[0]:
                continue
            depth = 0
            let_count = 0
            for match in re.finditer(r"\b(let|in)\b|[()\[\]{}]", scan[:start]):
                token = match.group(0)
                if token in "([{":
                    depth += 1
                elif token in ")]}":
                    depth -= 1
                elif token == "let" and depth == separator[2]:
                    let_count += 1
                elif token == "in" and depth == separator[2] and let_count:
                    let_count -= 1
            if depth == separator[2] and let_count == 1:
                outer.append((name, start, value_start))
        return outer, separator

    @classmethod
    def _m_reachable_steps(cls, expression: str, steps: list[tuple[str, int, int]]) -> set[str]:
        """Steps the expression's result reaches, so an unused step cannot claim the lineage"""
        reachable = set()
        outer, separator = cls._m_outer_steps(expression, steps)
        if separator is None:
            return reachable
        step_values = {}
        for index, (name, _, value_start) in enumerate(outer):
            value_end = outer[index + 1][1] if index + 1 < len(outer) else separator[0]
            step_values[name] = expression[value_start:value_end]
        result_expression = expression[separator[1] :]
        queue = [
            name
            for name in step_values
            if re.search(rf'(?<![\w"]){re.escape(name)}(?![\w"])', result_expression)
            or f'#"{name}"' in result_expression
        ]
        while queue:
            name = queue.pop()
            if name in reachable or name not in step_values:
                continue
            reachable.add(name)
            # A field access such as [OldQ] does not reference a step
            value = re.sub(r"\[[A-Za-z_]\w*\]", "", step_values[name])
            queue.extend(
                referenced
                for referenced in step_values
                if referenced not in reachable
                and (re.search(rf'(?<![\w"]){re.escape(referenced)}(?![\w"])', value) or f'#"{referenced}"' in value)
            )
        return reachable

    @classmethod
    def _sql_source_candidates(cls, expression: str, calls: list[dict], step_calls: dict) -> list[tuple]:
        """Inline-query, native-query and catalog-navigation candidates, each with its own call"""
        calls_by_start = {call["start"]: call for call in calls}

        def resolve_step(step: str | None) -> dict | None:
            if step in step_calls:
                return step_calls[step]
            # A step name the block does not assign (for example a
            # renamed source step) can only be the one connector call
            # present; with several, it stays unknown rather than
            # borrowing the first call's database
            return calls[0] if len(calls) == 1 else None

        candidates: list[tuple[int, int, str, dict | None, str | tuple[str, str]]] = [
            (0, call["start"], "sql", call, call["query"]) for call in calls if call["query"]
        ]
        # Scan the literal-blanked expression so a NativeQuery or
        # navigation shape inside a text literal is not a candidate;
        # offsets are preserved and values are read from the original
        blanked = cls._blank_m_text_literals(expression)
        for match in re.finditer(r"(?<![\w.])Value\.NativeQuery\(", blanked):
            parsed = cls._m_call_arguments(expression, match.end() - 1)
            if not parsed or len(parsed[0]) < 2:
                continue
            arguments = parsed[0]
            sql = cls._m_sql_literal(arguments[1])
            if not sql:
                continue
            source = arguments[0].strip()
            source_offset = match.end() + (len(arguments[0]) - len(arguments[0].lstrip()))
            if source_offset in calls_by_start:
                call = calls_by_start[source_offset]
            elif re.fullmatch(r'#"(?:[^"]|"")*"|[A-Za-z_]\w*', source):
                call = resolve_step(cls._m_step_name(source))
            else:
                call = resolve_step(None)
            candidates.append((1, match.start(), "sql", call, sql))
        navigation_pattern = re.compile(r'(#"(?:[^"]|"")*"|[A-Za-z_]\w*)\s*\{?\s*(\[[^\]]*\])\s*\}?\s*\[Data\]')
        for match in navigation_pattern.finditer(blanked):
            record = expression[match.start(2) : match.end(2)]
            schema = cls._m_record_text_field(record, "Schema")
            table = cls._m_record_text_field(record, "Item")
            if schema and table:
                call = resolve_step(cls._m_step_name(match.group(1)))
                candidates.append((2, match.start(), "catalog", call, (schema, table)))
        for match in re.finditer(r"\)\s*\{?\s*(\[[^\]]*\])\s*\}?\s*\[Data\]", blanked):
            record = expression[match.start(1) : match.end(1)]
            schema = cls._m_record_text_field(record, "Schema")
            table = cls._m_record_text_field(record, "Item")
            call = next((c for c in calls if c["end"] == match.start() + 1), None)
            if schema and table and call:
                candidates.append((2, match.start(), "catalog", call, (schema, table)))
        return candidates

    def _parse_sql_source(self, m_expression: str) -> list[dict] | None:
        """
        Parse a Power Query M expression block to extract database table
        references. Handles Sql.Database (SQL Server / Azure SQL),
        PostgreSQL.Database and MySQL.Database (also spelled
        MySql.Database) sources:
        1. <Connector>.Database("server", "db", [Query="SQL"]) - inline SQL query
        2. Value.NativeQuery(Source, "SQL") - NativeQuery pattern
        3. <Connector>.Database("server", "db") then
           Source{[Schema="x", Item="y"]}[Data] - catalog access

        The connector, dialect and database come from the call the query
        or navigation step actually uses, never from an earlier or
        commented-out mention. Server and database may be parameters or
        computed instead of literals; each is then unknown on its own.
        """
        try:
            # Drop M comments so a commented-out source step is never
            # parsed as the live one (dataflow documents are already
            # stripped; data model source expressions are not)
            expression = re.sub(
                M_TEXT_LITERAL_OR_COMMENT_PATTERN,
                lambda match: match.group(1) or "",
                m_expression,
                flags=re.DOTALL,
            )
            calls = self._find_sql_connector_calls(expression)
            if not calls:
                return None
            calls_by_start = {call["start"]: call for call in calls}
            steps = self._m_steps(self._blank_m_text_literals(expression))
            step_calls = {
                name: calls_by_start[value_start] for name, _, value_start in steps if value_start in calls_by_start
            }
            blanked = self._blank_m_text_literals(expression)
            for index, (name, _, value_start) in enumerate(steps):
                value_end = steps[index + 1][1] if index + 1 < len(steps) else len(blanked)
                alias = re.fullmatch(r'\s*(#"(?:[^"]|"")*"|[A-Za-z_]\w*)\s*,?\s*', blanked[value_start:value_end])
                if alias and self._m_step_name(alias.group(1)) in step_calls:
                    step_calls[name] = step_calls[self._m_step_name(alias.group(1))]
            reachable = self._m_reachable_steps(blanked, steps)
            outer_steps, separator = self._m_outer_steps(blanked, steps)

            def candidate_reachable(position: int) -> bool:
                # A candidate in the result expression itself is reached
                # by construction; one inside a nested let belongs to
                # the outer step whose value contains it
                if separator is not None and position >= separator[1]:
                    return True
                owner = None
                for name, start, _ in outer_steps:
                    if start <= position:
                        owner = name
                return owner in reachable

            # Candidates in the order they were historically preferred:
            # inline query, native query, catalog navigation. A
            # candidate in a step the result reaches wins over all.
            candidates = self._sql_source_candidates(expression, calls, step_calls)
            if not candidates:
                return None
            candidates.sort(
                key=lambda candidate: (
                    not candidate_reachable(candidate[1]) if separator is not None else False,
                    candidate[0],
                    candidate[1],
                )
            )
            _, _, kind, call, payload = candidates[0]

            if kind == "catalog":
                schema, table = payload
                table_info = {
                    "database": call["database"] if call else None,
                    "schema": schema,
                    "table": table,
                }
                if table_info["database"] is None:
                    # No database to match on (parameterised, computed,
                    # unresolved, or a MySQL database held as the
                    # schema): only link when the schema.table match
                    # is unique
                    table_info["unique_match"] = True
                return [table_info]
            return self._extract_tables_from_sql(
                payload,
                call["database"] if call else None,
                call["server"] if call else None,
                dialect=call["dialect"] if call else Dialect.TSQL,
                default_schema=call["default_schema"] if call else None,
            )
        except Exception as exc:
            logger.debug("Error parsing SQL source: %s", exc)
            logger.debug(traceback.format_exc())
        return None

    @staticmethod
    def _sql_quote_end(sql: str, index: int) -> int:
        """End offset of the single- or double-quoted token at ``index``"""
        quote = sql[index]
        # An E'...' string also escapes with backslashes
        escape_string = (
            quote == "'"
            and index > 0
            and sql[index - 1] in "eE"
            and (index < 2 or not (sql[index - 2].isalnum() or sql[index - 2] == "_"))
        )
        end = index + 1
        while end < len(sql):
            if escape_string and sql[end] == "\\":
                end += 2
            elif sql[end] == quote:
                if sql[end + 1 : end + 2] == quote:
                    end += 2
                else:
                    return end + 1
            else:
                end += 1
        return end

    @classmethod
    def _sql_quoted_token_end(cls, sql: str, index: int) -> int | None:
        """End offset of the comment or quoted token at ``index``, or None.

        Covers line and block comments, single-quoted strings (including
        ``E'...'`` backslash escapes), dollar-quoted strings and
        double-quoted identifiers, so scans never mistake their
        contents for syntax.
        """
        if sql.startswith("--", index):
            end = sql.find("\n", index)
            return len(sql) if end == -1 else end
        if sql.startswith("/*", index):
            depth = 1
            end = index + 2
            while end < len(sql) and depth:
                if sql.startswith("/*", end):
                    depth += 1
                    end += 2
                elif sql.startswith("*/", end):
                    depth -= 1
                    end += 2
                else:
                    end += 1
            return end
        if sql[index] in "'\"":
            return cls._sql_quote_end(sql, index)
        if (
            sql[index] == "$"
            and (index == 0 or not (sql[index - 1].isalnum() or sql[index - 1] in "_$"))
            and (match := re.match(r"\$[A-Za-z_][\w]*\$|\$\$", sql[index:]))
        ):
            tag = match.group(0)
            end = sql.find(tag, index + len(tag))
            return len(sql) if end == -1 else end + len(tag)
        return None

    @classmethod
    def _protect_quoted_dotted_identifiers(cls, sql: str) -> tuple[str, str | None]:
        """Hide dots inside quoted identifiers from the lineage parser.

        The parser reports ``"sales.eu".orders`` and
        ``sales.eu.customers`` with the same dotted schema string, so
        quoting cannot be decided per table afterwards (a whole-query
        substring search gives both references the same treatment).
        Replacing the dot inside each quoted identifier, and only
        there, keeps the two apart; the caller restores it in the
        parsed names. String literals and comments are left alone.
        """
        placeholder = "__om_quoted_dot__"
        while placeholder in sql:
            placeholder += "_"
        out = []
        index = 0
        changed = False
        while index < len(sql):
            end = cls._sql_quoted_token_end(sql, index)
            if end is None:
                out.append(sql[index])
                index += 1
                continue
            token = sql[index:end]
            if sql[index] == '"' and "." in token:
                changed = True
                token = token.replace(".", placeholder)
            out.append(token)
            index = end
        return "".join(out), placeholder if changed else None

    def _extract_tables_from_sql(
        self,
        sql_query: str,
        database: str | None,
        server: str | None,
        dialect: Dialect = Dialect.TSQL,
        default_schema: str | None = None,
    ) -> list[dict] | None:
        """
        Extract table references from a SQL query found in an M expression
        sourced from a Power Query database connector (Sql.Database for
        SQL Server / Azure SQL, PostgreSQL.Database, MySQL.Database). The
        dialect follows the connector so T-SQL bracket-quoted identifiers
        like [Column Name] and PostgreSQL syntax each parse correctly.
        """
        try:
            # Clean PowerBI special characters
            cleaned_sql = sql_query.replace("#(lf)", "\n")
            cleaned_sql = cleaned_sql.replace("#(tab)", "\t")
            cleaned_sql = cleaned_sql.replace('""', '"')
            # Line breaks are kept so that a -- comment ends at its line
            cleaned_sql = cleaned_sql.strip()

            if not cleaned_sql:
                return None

            # A quoted "sales.eu" schema is one schema; an unquoted
            # sales.eu qualifier is catalog.schema. Protect the quoted
            # dots so each reference is judged on its own quoting
            parser_sql, quoted_dot = (
                self._protect_quoted_dotted_identifiers(cleaned_sql)
                if dialect == Dialect.POSTGRES
                else (cleaned_sql, None)
            )
            try:
                parser = LineageParser(
                    parser_sql,
                    dialect=dialect,
                    timeout_seconds=30,
                    parser_type=self.get_query_parser_type(),
                )
            except Exception as parser_exc:
                logger.debug(f"LineageParser failed for dataflow SQL: {parser_exc}")
                return None

            if not parser.source_tables:
                logger.debug("No source tables found in Power Query M SQL")
                return None

            lineage_tables = []
            for source_table in parser.source_tables:
                table_name = source_table.raw_name
                schema_name = None
                database_name = database

                if hasattr(source_table, "schema") and source_table.schema:
                    schema_str = (
                        source_table.schema.raw_name
                        if hasattr(source_table.schema, "raw_name")
                        else str(source_table.schema)
                    )
                    if "." in schema_str:
                        parts = schema_str.split(".")
                        if len(parts) == 2 and dialect == Dialect.TSQL:
                            database_name = parts[0] if parts[0] else database
                            schema_name = parts[1]
                        elif len(parts) == 2 and dialect == Dialect.POSTGRES:
                            # catalog.schema.table: an unquoted dotted
                            # qualifier names the catalog and schema,
                            # even when the catalog is not the
                            # connector's database. A quoted "sales.eu"
                            # schema has its dot protected above and
                            # stays whole.
                            # Keep the connector's casing when the
                            # catalog is the connector's database
                            database_name = (
                                database if database is not None and parts[0].lower() == database.lower() else parts[0]
                            )
                            schema_name = parts[1]
                        elif len(parts) == 2 and dialect == Dialect.MYSQL:
                            schema_name = parts[1]
                        else:
                            schema_name = schema_str
                    else:
                        schema_name = schema_str

                if not schema_name or schema_name == "<default>":
                    schema_name = default_schema

                if quoted_dot:
                    table_name = table_name.replace(quoted_dot, ".") if table_name else table_name
                    schema_name = schema_name.replace(quoted_dot, ".") if schema_name else schema_name
                    database_name = database_name.replace(quoted_dot, ".") if database_name else database_name

                if table_name:
                    table_info = {
                        "database": database_name,
                        "schema": schema_name,
                        "table": table_name,
                        "sql": cleaned_sql,
                    }
                    if database_name is None or (dialect == Dialect.POSTGRES and schema_name is None):
                        # An unqualified PostgreSQL table names no
                        # schema, so the same table can exist in
                        # several schemas of the database: only link
                        # when exactly one matches, never the first
                        table_info["unique_match"] = True
                    lineage_tables.append(table_info)
            return lineage_tables if lineage_tables else None  # noqa: TRY300
        except Exception as exc:
            logger.debug(f"Error extracting tables from dataflow SQL: {exc}")
            logger.debug(traceback.format_exc())
        return None

    def create_dataflow_table_lineage(
        self,
        datamodel: Dataflow,
        datamodel_entity: DashboardDataModel,
        dataflow_export: DataflowExportResponse,
        db_service_prefix: str | None,
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Create lineage between dataflow entities and database tables
        by parsing the Power Query M document from the dataflow export.
        Also creates column-level lineage where column names match.
        """
        (
            prefix_service_name,
            prefix_database_name,
            prefix_schema_name,
            prefix_table_name,
        ) = self.parse_db_service_prefix(db_service_prefix)

        try:
            parsed_entities = self._parse_dataflow_m_document(dataflow_export)
            if not parsed_entities:
                logger.debug(f"No table references found in dataflow [{datamodel.name}] M document")
                return

            # Build a map of entity_name -> entity attributes for column lineage.
            # Skip nameless entities/attributes since both are now Optional and a
            # None entity name can never match a parsed M-document reference,
            # while None attribute names break the List[str] contract of
            # _get_dataflow_column_lineage and produce noisy failed lookups.
            entity_attributes_map = {}
            for entity in dataflow_export.entities or []:
                if not entity.name:
                    logger.debug(
                        "Skipping nameless dataflow entity while building attributes map for dataflow [%s]",
                        datamodel.name,
                    )
                    continue
                entity_attributes_map[entity.name] = [attr.name for attr in entity.attributes or [] if attr.name]

            for parsed_entity in parsed_entities:
                entity_name = parsed_entity["entity_name"]
                sql_query = parsed_entity.get("sql")

                for table_info in parsed_entity.get("tables", []):
                    table_name = table_info.get("table")
                    schema_name = table_info.get("schema")
                    database_name = table_info.get("database")

                    if not table_name:
                        continue

                    if prefix_table_name and table_name and prefix_table_name.lower() != table_name.lower():
                        continue

                    if prefix_schema_name and schema_name and prefix_schema_name.lower() != schema_name.lower():
                        continue

                    if prefix_database_name and database_name and prefix_database_name.lower() != database_name.lower():
                        continue
                    try:
                        fqn_search_string = build_es_fqn_search_string(
                            service_name=prefix_service_name or "*",
                            table_name=prefix_table_name or table_name,
                            schema_name=prefix_schema_name or schema_name,
                            database_name=prefix_database_name or database_name,
                        )
                    except ValueError:
                        logger.debug(f"Skipping table '{table_name}' with invalid FQN characters")
                        continue
                    table_entity = self.metadata.search_in_any_service(
                        entity_type=Table,
                        fqn_search_string=fqn_search_string,
                        fetch_multiple_entities=table_info.get("unique_match") is True,
                    )
                    if isinstance(table_entity, list):
                        if len(table_entity) > 1:
                            logger.debug(
                                "Skipping lineage for %s: %d tables match", fqn_search_string, len(table_entity)
                            )
                            continue
                        table_entity = table_entity[0]
                    if table_entity and datamodel_entity:
                        column_lineage = self._get_dataflow_column_lineage(
                            table_entity=table_entity,
                            datamodel_entity=datamodel_entity,
                            entity_name=entity_name,
                            entity_attributes=entity_attributes_map.get(entity_name, []),
                        )
                        yield self._get_add_lineage_request(
                            to_entity=datamodel_entity,
                            from_entity=table_entity,
                            column_lineage=column_lineage,
                            sql=sql_query,
                        )
        except Exception as exc:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name="Dataflow Table Lineage",
                    error=(f"Error to yield dataflow table lineage for dataflow [{datamodel.name}]: {exc}"),
                    stackTrace=traceback.format_exc(),
                )
            )

    def _get_dataflow_column_lineage(
        self,
        table_entity: Table,
        datamodel_entity: DashboardDataModel,
        entity_name: str,
        entity_attributes: list[str],
    ) -> list[ColumnLineage]:
        """
        Get column-level lineage between a database table and a dataflow entity.
        Matches columns from the database table to the dataflow entity's attributes
        within the datamodel.
        """
        try:
            column_lineage = []
            for attr_name in entity_attributes:
                from_column = get_column_fqn(table_entity=table_entity, column=attr_name)
                to_column = self._get_downstream_data_model_column_fqn(
                    data_model_entity=datamodel_entity,
                    table_name=entity_name,
                    column=attr_name,
                )
                if from_column and to_column:
                    column_lineage.append(ColumnLineage(fromColumns=[from_column], toColumn=to_column))
            return column_lineage  # noqa: TRY300
        except Exception as exc:
            logger.debug(f"Error getting dataflow column lineage: {exc}")
            logger.debug(traceback.format_exc())
        return []

    def create_dataflow_upstream_dataflow_lineage(
        self,
        datamodel: Dataflow,
        datamodel_entity: DashboardDataModel,
    ) -> Iterable[Either[AddLineageRequest]]:
        """Create lineage between dataflow and upstreamDataflow."""
        yield from self._emit_om_target_lineage(
            to_entity=datamodel_entity,
            target_ids=(u.targetDataflowId for u in datamodel.upstreamDataflows or []),
            target=DATAMODEL_TARGET,
            error_name="Dataflow and UpstreamDataflow Lineage",
        )

    def create_datamart_upstream_datamart_lineage(
        self,
        datamodel: Datamart,
        datamodel_entity: DashboardDataModel,
    ) -> Iterable[Either[AddLineageRequest]]:
        """Create lineage between datamart and its upstream datamarts."""
        yield from self._emit_om_target_lineage(
            to_entity=datamodel_entity,
            target_ids=(
                u.targetDatamartId
                for u in datamodel.upstreamDatamarts or []
                if u.targetDatamartId and u.targetDatamartId != datamodel.id
            ),
            target=DATAMODEL_TARGET,
            error_name="Datamart and UpstreamDatamart Lineage",
        )

    def yield_dashboard_lineage_details(
        self,
        dashboard_details: Group,
        db_service_prefix: str | None = None,
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        We will build the logic to build the logic as below
        tables - datamodel - report - dashboard
        """
        (prefix_service_name, *_) = self.parse_db_service_prefix(db_service_prefix)

        for dashboard in self.state.filtered_dashboards:
            dashboard_details = self.get_dashboard_details(dashboard)
            try:
                if isinstance(dashboard_details, PowerBIReport):
                    yield from self.create_datamodel_report_lineage(
                        db_service_prefix=db_service_prefix,
                        dashboard_details=dashboard_details,
                    )
                if isinstance(dashboard_details, PowerBIDashboard):
                    yield from self.create_report_dashboard_lineage(dashboard_details=dashboard_details)
            except Exception as exc:  # pylint: disable=broad-except
                yield Either(
                    left=StackTraceError(
                        name="Dashboard Lineage",
                        error=f"Error to yield dashboard lineage details for DB service name [{str(prefix_service_name)}]: {exc}",  # noqa: RUF010
                        stackTrace=traceback.format_exc(),
                    )
                )
        """
        Iterate loop for filtered datamodels so datamodels which are not connected to
        any report but have tables would be eligible for a dataset-db_table lineage.
        Also create below lineages:
        1. dataset-db_table
        2. dataset-upstreamDataflow
        3. dataset-upstreamDataset
        4. dataset-db_table (from pbit files)
        5. dataflow-db_table (from M document parsing)
        6. dataflow-upstreamDataflow
        7. datamart-upstreamDatamart
        """
        for datamodel in self._filtered_datamodels():
            try:
                datamodel_fqn = fqn.build(
                    self.metadata,
                    entity_type=DashboardDataModel,
                    service_name=self.context.get().dashboard_service,  # pyright: ignore[reportAttributeAccessIssue]
                    data_model_name=datamodel.id,
                )
                datamodel_entity = self.metadata.get_by_name(
                    entity=DashboardDataModel,
                    fqn=datamodel_fqn,
                )
                if not datamodel_entity:
                    logger.debug("Data model %s not found in OpenMetadata, skipping its lineage", datamodel_fqn)
                if datamodel_entity:
                    if isinstance(datamodel, Dataset):
                        # 1. datamodel-db_table lineage
                        yield from self._get_dataset_tables_lineage(datamodel, datamodel_entity, db_service_prefix)
                        # 2. dataset-upstreamDataflow lineage
                        yield from self.create_dataset_upstream_dataflow_lineage(datamodel, datamodel_entity)
                        # 3. dataset-upstreamDataset lineage
                        yield from self.create_dataset_upstream_dataset_lineage(datamodel, datamodel_entity)
                        # create the lineage between table and datamodel using the pbit files
                        if self.client.file_client:
                            yield from self.create_table_datamodel_lineage_from_files(
                                db_service_prefix=db_service_prefix,
                                datamodel_entity=datamodel_entity,
                            )
                    elif isinstance(datamodel, Dataflow):
                        # 5. dataflow-db_table lineage via M document parsing
                        dataflow_export = self.state.get_dataflow_export(datamodel.id)
                        if dataflow_export:
                            yield from self.create_dataflow_table_lineage(
                                datamodel=datamodel,
                                datamodel_entity=datamodel_entity,
                                dataflow_export=dataflow_export,
                                db_service_prefix=db_service_prefix,
                            )
                        # 6. dataflow-upstreamDataflow lineage
                        yield from self.create_dataflow_upstream_dataflow_lineage(datamodel, datamodel_entity)
                    elif isinstance(datamodel, Datamart):
                        # 7. datamart-upstreamDatamart lineage
                        yield from self.create_datamart_upstream_datamart_lineage(datamodel, datamodel_entity)
                    else:
                        logger.warning(f"Unknown datamodel type: {type(datamodel)}, name: {datamodel.name}")
            except Exception as exc:  # pylint: disable=broad-except
                yield Either(
                    left=StackTraceError(
                        name="Datamodel Lineage",
                        error=f"Error to yield datamodel lineage details for DB service name [{str(prefix_service_name)}]: {exc}",  # noqa: RUF010
                        stackTrace=traceback.format_exc(),
                    )
                )

    def yield_dashboard_lineage(
        self,
        dashboard_details: Any,
    ) -> Iterable[Either]:
        """Flush the sink before lineage resolution so that target lookups in
        super().yield_dashboard_lineage see this workspace's just-flushed entities.
        """
        ws_id = self.context.get().workspace.id  # pyright: ignore[reportAttributeAccessIssue]
        yield Either(right=Barrier(reason=f"powerbi_ws:{ws_id}"))  # pyright: ignore[reportCallIssue]
        yield from super().yield_dashboard_lineage(dashboard_details)
        # Metrics come last: the Barriers above have persisted the data models they reference.
        if self.source_config.includeMetrics and self.source_config.includeDataModels:
            yield from self.yield_datamodel_metrics()

    def yield_datamodel_metrics(self) -> Iterable[Either]:
        """One Metric per visible measure of the workspace's datasets, plus its lineage."""
        service = self.context.get().dashboard_service  # pyright: ignore[reportAttributeAccessIssue]
        for datamodel in self._filtered_datamodels():
            if not isinstance(datamodel, Dataset):
                continue
            dataset = datamodel
            if not self.service_connection.includeHiddenFields:
                # Measures of a hidden table can be visible themselves; keep Metrics to the
                # tables the data model has.
                dataset = datamodel.model_copy(
                    update={"tables": [table for table in datamodel.tables or [] if not table.isHidden]}
                )
            measures = metric_measures_parents_first(dataset)
            if not measures:
                continue
            datamodel_fqn = fqn.build(
                self.metadata,
                entity_type=DashboardDataModel,
                service_name=service,
                data_model_name=dataset.id,
            )
            data_model_entity = (
                self.metadata.get_by_name(entity=DashboardDataModel, fqn=datamodel_fqn) if datamodel_fqn else None
            )
            if not data_model_entity:
                continue
            asset = EntityReference(id=data_model_entity.id, type="dashboardDataModel")
            emitted: set[str] = set()
            for table, measure in measures:
                try:
                    related = [
                        name
                        for name in (
                            powerbi_metric_name(service, dataset.id, parent.name)  # pyright: ignore[reportArgumentType]
                            for parent in related_measures(dataset, measure)
                        )
                        if name in emitted
                    ]
                    metric_request = build_metric_request(
                        service,
                        dataset,
                        measure,
                        measure_dimensions(dataset, table, measure),
                        asset=asset,
                        related_metrics=related,
                    )
                    yield Either(right=metric_request)  # pyright: ignore[reportCallIssue]
                    metric_name = model_str(metric_request.name)
                    emitted.add(metric_name)
                    for edge in self._yield_metric_lineage(
                        data_model_entity, dataset, table, measure, metric_name, related
                    ):
                        yield from self.yield_lineage_request(edge)
                except Exception as err:
                    yield Either(  # pyright: ignore[reportCallIssue]
                        left=StackTraceError(
                            name=measure.name or dataset.id,
                            error=f"Error yielding Metric for PowerBI measure [{measure.name}]: {err}",
                            stackTrace=traceback.format_exc(),
                        )
                    )

    @staticmethod
    def _yield_metric_lineage(
        data_model_entity: DashboardDataModel,
        dataset: Dataset,
        table: PowerBiTable,
        measure: PowerBiMeasures,
        metric_name: str,
        related: list[str],
    ) -> Iterable[Either[OMetaFQNLineageRequest]]:
        """Metric -> Metric and DataModel -> Metric edges, addressed by FQN (a Metric's FQN is its name).

        Column lineage starts at the model columns the DAX reads, which the Table -> DataModel
        lineage already feeds, so the path continues to the warehouse. A measure reading only
        other measures falls back to its own column in the model.
        """
        for parent_name in related:
            yield Either(  # pyright: ignore[reportCallIssue]
                right=OMetaFQNLineageRequest(
                    from_entity_fqn=parent_name,
                    from_entity_type="metric",
                    to_entity_fqn=metric_name,
                    to_entity_type="metric",
                    lineage_details=LineageDetails(source=LineageSource.DashboardLineage),  # pyright: ignore[reportCallIssue]
                )
            )

        column_fqns = {
            (model_str(table_column.name).lower(), model_str(child.name).lower()): model_str(child.fullyQualifiedName)
            for table_column in data_model_entity.columns or []
            for child in table_column.children or []
        }
        sources = referenced_columns(dataset, measure) or [(table.name, measure.name)]
        from_columns = [
            FullyQualifiedEntityName(column_fqns[key])
            for key in (
                (truncate_column_name(table_name).lower(), truncate_column_name(column_name).lower())  # pyright: ignore[reportArgumentType]
                for table_name, column_name in sources
            )
            if key in column_fqns
        ]
        yield Either(  # pyright: ignore[reportCallIssue]
            right=OMetaFQNLineageRequest(
                from_entity_fqn=model_str(data_model_entity.fullyQualifiedName),
                from_entity_type="dashboardDataModel",
                to_entity_fqn=metric_name,
                to_entity_type="metric",
                lineage_details=LineageDetails(  # pyright: ignore[reportCallIssue]
                    source=LineageSource.DashboardLineage,
                    columnsLineage=[
                        ColumnLineage(fromColumns=from_columns, toColumn=FullyQualifiedEntityName(metric_name))  # pyright: ignore[reportCallIssue]
                    ]
                    if from_columns
                    else None,
                ),
            )
        )

    def yield_datamodel_dashboard_lineage(
        self,
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Returns:
            Lineage request between Data Models and Dashboards
        """
        """
            We're implementing this differently inside `yield_dashboard_lineage_details`
            since we have report and dashboard both as dashboard.
        """

    def get_project_name(self, dashboard_details: Any) -> str | None:
        """
        Get the project / workspace / folder / collection name of the dashboard
        """
        try:
            return str(self.context.get().workspace.name)  # pyright: ignore[reportAttributeAccessIssue]
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching project name for {dashboard_details.id}: {exc}")
        return None

    def get_owner_ref(  # pylint: disable=unused-argument, useless-return  # noqa: C901
        self, dashboard_details: Any
    ) -> EntityReferenceList | None:
        """
        Method to process the dashboard owners
        """
        try:
            if not self.source_config.includeOwners:
                logger.debug(f"Skipping owner processing for {dashboard_details.id} as includeOwners is False")
                return None
            owner_ref_list = []  # to assign multiple owners to entity if they exist
            for owner in dashboard_details.users or []:
                owner_ref = None
                # put filtering conditions
                if isinstance(dashboard_details, Dataset):
                    access_right = owner.datasetUserAccessRight
                elif isinstance(dashboard_details, Dataflow):
                    access_right = owner.dataflowUserAccessRight or owner.artifactUserAccessRight
                elif isinstance(dashboard_details, Datamart):
                    access_right = owner.datamartUserAccessRight
                elif isinstance(dashboard_details, PowerBIReport):
                    access_right = owner.reportUserAccessRight
                elif isinstance(dashboard_details, PowerBIDashboard):
                    access_right = owner.dashboardUserAccessRight

                if owner.userType != "Member":
                    logger.debug(
                        f"User is not a member of {dashboard_details.id}: ({owner.displayName}, {owner.email})"
                    )
                    continue
                if access_right and any(keyword in access_right.lower() for keyword in OWNER_ACCESS_RIGHTS_KEYWORDS):
                    if owner.email:
                        try:
                            owner_email = EmailStr._validate(owner.email)
                        except PydanticCustomError:
                            logger.debug(f"Invalid email for owner: {owner.email}")
                            owner_email = None
                        if owner_email:
                            try:
                                owner_ref = self.metadata.get_reference_by_email(owner_email.lower())
                            except Exception as err:
                                logger.debug(
                                    f"Could not process owner data with email"
                                    f" {owner.email} in {dashboard_details.id}: {err}"
                                )
                    elif owner.displayName:
                        try:
                            owner_ref = self.metadata.get_reference_by_name(name=owner.displayName)
                        except Exception as err:
                            logger.debug(
                                f"Could not process owner data with name"
                                f" {owner.displayName} in {dashboard_details.id}: {err}"
                            )
                    if owner_ref:
                        owner_ref_list.append(owner_ref.root[0])
                else:
                    logger.debug(
                        f"User does not have owner, admin or write access to"
                        f" {dashboard_details.id}: ({owner.displayName}, {owner.email})"
                    )
            # check for last modified, configuredBy user
            current_active_user = None
            if isinstance(dashboard_details, Dataset):
                current_active_user = dashboard_details.configuredBy
            elif isinstance(dashboard_details, (Dataflow, PowerBIReport, Datamart)):
                current_active_user = dashboard_details.modifiedBy
            if current_active_user:
                try:
                    owner_ref = self.metadata.get_reference_by_email(current_active_user.lower())
                    if owner_ref and owner_ref.root[0] not in owner_ref_list:
                        owner_ref_list.append(owner_ref.root[0])
                except Exception as err:
                    logger.debug(f"Could not fetch current active user due to {err}")
            if len(owner_ref_list) > 0:
                logger.debug(f"Successfully fetched owners data for {dashboard_details.id}")
                return EntityReferenceList(root=owner_ref_list)
            return None  # noqa: TRY300
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.warning(f"Could not fetch owner data due to {err}")
        return None
