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
Superset source module
"""

import traceback
from collections.abc import Iterable

from metadata.generated.schema.api.data.createChart import CreateChartRequest
from metadata.generated.schema.api.data.createDashboard import CreateDashboardRequest
from metadata.generated.schema.api.data.createDashboardDataModel import (
    CreateDashboardDataModelRequest,
)
from metadata.generated.schema.entity.data.chart import Chart
from metadata.generated.schema.entity.data.dashboardDataModel import DataModelType
from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.type.basic import (
    EntityName,
    FullyQualifiedEntityName,
    Markdown,
    SourceUrl,
    SqlQuery,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.source.dashboard.superset.mixin import SupersetSourceMixin
from metadata.ingestion.source.dashboard.superset.models import (
    ChartResult,
    DashboardResult,
    FetchChart,
    SupersetDatasource,
)
from metadata.utils import fqn
from metadata.utils.filters import filter_by_datamodel
from metadata.utils.fqn import build_es_fqn_search_string
from metadata.utils.helpers import (
    clean_uri,
    get_database_name_for_lineage,
    get_standard_chart_type,
)
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


class SupersetAPISource(SupersetSourceMixin):
    """
    Superset API Source Class
    """

    # A chart page failed: the charts on it are not ingested, yet the seen-set holds the others
    _charts_partial = False

    def prepare(self):
        """
        Fetching all charts available in superset
        this step is done because fetch_total_charts api fetches all
        the required information which is not available in fetch_charts_with_id api
        """
        current_page = 0
        page_size = 25
        total_charts = self.client.fetch_total_charts()
        while current_page * page_size <= total_charts:
            try:
                charts = self.client.fetch_charts(current_page, page_size)
            except Exception as exc:
                self._charts_partial = True
                self._report_failed_listing("charts", exc)
                break
            current_page += 1

            for index, chart_result in enumerate(charts.result):
                self.all_charts[charts.ids[index]] = chart_result

    def _report_failed_listing(self, what: str, exc: Exception) -> None:
        logger.debug(traceback.format_exc())
        self.status.failed(
            StackTraceError(
                name=f"Superset {what}",
                error=f"Failed to list Superset {what}; none is deleted in this run: {exc}",
                stackTrace=traceback.format_exc(),
            )
        )

    def mark_charts_as_deleted(self) -> Iterable[Either[DeleteEntity]]:
        # The seen-set holds the charts of the pages that were read, and the server deletes
        # whatever a non-empty seen-set leaves out
        if self._charts_partial:
            logger.warning("Skipping the deletion of stale charts: a Superset chart page failed in this run")
            return
        yield from super().mark_charts_as_deleted()

    def get_dashboards_list(self) -> Iterable[DashboardResult]:
        """
        Get List of all dashboards
        """
        if not self.source_config.includeOwners:
            logger.debug("Skipping owner information as includeOwners is False")
        current_page = 0
        page_size = 25
        total_dashboards = self.client.fetch_total_dashboards()
        # Read every page before yielding: a dashboard yielded before a failed page makes the
        # seen-set non-empty, and the server deletes whatever it leaves out
        listed = []
        while current_page * page_size <= total_dashboards:
            try:
                dashboards = self.client.fetch_dashboards(current_page, page_size)
            except Exception as exc:
                self.dashboard_listing.mark_failed()
                self._report_failed_listing("dashboards", exc)
                return
            current_page += 1
            listed.extend(dashboards.result or [])
        for dashboard in listed:
            if not self.source_config.includeDraftDashboard and not dashboard.published:
                continue
            yield dashboard

    def yield_dashboard(self, dashboard_details: DashboardResult) -> Iterable[Either[CreateDashboardRequest]]:
        """
        Method to Get Dashboard Entity
        """
        try:
            dashboard_request = CreateDashboardRequest(
                name=EntityName(str(dashboard_details.id)),
                displayName=dashboard_details.dashboard_title,
                # Superset 7+ returns description on the dashboard API;
                # older versions omit it and ingest without one.
                description=Markdown(dashboard_details.description) if dashboard_details.description else None,
                sourceUrl=SourceUrl(f"{clean_uri(self.service_connection.hostPort)}{dashboard_details.url}"),
                charts=[
                    FullyQualifiedEntityName(
                        fqn.build(
                            self.metadata,
                            entity_type=Chart,
                            service_name=self.context.get().dashboard_service,
                            chart_name=chart,
                        )
                    )
                    for chart in self.context.get().charts or []
                ],
                service=FullyQualifiedEntityName(self.context.get().dashboard_service),
                owners=self.get_owner_ref(dashboard_details=dashboard_details),
            )
            yield Either(right=dashboard_request)
            self.register_record(dashboard_request=dashboard_request)
        except Exception as exc:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name=str(dashboard_details.id) or "Dashboard",
                    error=f"Error creating dashboard [{dashboard_details.dashboard_title}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _get_datasource_fqn_for_lineage(self, chart_json: FetchChart | ChartResult, db_service_prefix: str | None):
        # A SQL-parsed source table carries a table_name; a raw chart carries only a datasource_id.
        if getattr(chart_json, "table_name", None):
            return self._get_source_table_fqn(chart_json, db_service_prefix)  # pyright: ignore[reportArgumentType]
        return (
            self._get_datasource_fqn(chart_json.datasource_id, db_service_prefix) if chart_json.datasource_id else None
        )

    def _get_input_tables(self, chart: FetchChart | ChartResult):
        # Virtual (SQL) datasets: parse the dataset SQL to reach real source tables.
        datasource_id = getattr(chart, "datasource_id", None)
        datasource = self.client.fetch_datasource(datasource_id) if datasource_id else None
        result = datasource.result if datasource else None
        if result and result.sql:
            enriched = FetchChart(
                sql=result.sql,
                schema=result.table_schema,
                datasource_id=datasource_id,
            )
            input_tables = self._parse_lineage_from_dataset_sql(enriched)
        else:
            input_tables = super()._get_input_tables(chart)  # pyright: ignore[reportArgumentType]
        return input_tables

    def _resolve_lineage_database_name(
        self, datasource_json: SupersetDatasource, db_service_name: str | None
    ) -> str | None:
        database = datasource_json.result.database if datasource_json.result else None
        database_id = database.id if database else None
        default_database_name = None
        if database_id is not None:
            database_json = self.client.fetch_database(database_id)
            default_database_name = (
                database_json.result.parameters.database if database_json.result.parameters else None
            )
        db_service_entity = (
            self.metadata.get_by_name(entity=DatabaseService, fqn=db_service_name) if db_service_name else None
        )
        if db_service_entity is None:
            return default_database_name
        return get_database_name_for_lineage(db_service_entity, default_database_name)

    def _get_source_table_fqn(self, chart_json: FetchChart, db_service_prefix: str | None) -> str | None:
        try:
            (
                db_service_name,
                prefix_database_name,
                prefix_schema_name,
                prefix_table_name,
            ) = self.parse_db_service_prefix(db_service_prefix)
            database_name = None
            if db_service_name and chart_json.datasource_id:
                datasource_json = self.client.fetch_datasource(chart_json.datasource_id)
                database_name = self._resolve_lineage_database_name(datasource_json, db_service_name)
            return build_es_fqn_search_string(
                database_name=prefix_database_name or database_name or "*",
                schema_name=prefix_schema_name or chart_json.table_schema,
                service_name=db_service_name or "*",
                table_name=prefix_table_name or chart_json.table_name,
            )
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed to build source table fqn for [{getattr(chart_json, 'table_name', None)}]: {err}")
        return None

    def yield_dashboard_chart(self, dashboard_details: DashboardResult) -> Iterable[Either[CreateChartRequest]]:
        """Method to fetch charts linked to dashboard"""
        for chart_id in self._get_charts_of_dashboard(dashboard_details):
            try:
                chart_json = self.all_charts.get(chart_id)
                if not chart_json:
                    logger.warning(f"chart details for id: {chart_id} not found, skipped")
                    continue
                chart_request = CreateChartRequest(
                    name=EntityName(str(chart_json.id)),
                    displayName=chart_json.slice_name,
                    description=(Markdown(chart_json.description) if chart_json.description else None),
                    chartType=get_standard_chart_type(chart_json.viz_type),
                    sourceUrl=SourceUrl(f"{clean_uri(self.service_connection.hostPort)}{chart_json.url}"),
                    service=self.context.get().dashboard_service,
                )
                yield Either(right=chart_request)
                self.register_record_chart(chart_request=chart_request)
            except Exception as exc:  # pylint: disable=broad-except
                yield Either(
                    left=StackTraceError(
                        name=str(chart_json.id),
                        error=f"Error creating chart [{chart_json.id} - {chart_json.slice_name}]: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    def _get_datasource_fqn(self, datasource_id: str, db_service_prefix: str | None) -> str | None:
        (
            db_service_name,
            prefix_database_name,
            prefix_schema_name,
            prefix_table_name,
        ) = self.parse_db_service_prefix(db_service_prefix)
        try:
            datasource_json = self.client.fetch_datasource(datasource_id)
            if datasource_json:
                database_name = None
                if db_service_prefix:
                    database_name = self._resolve_lineage_database_name(datasource_json, db_service_name)

                    if prefix_database_name and database_name and prefix_database_name.lower() != database_name.lower():
                        logger.debug(f"Database {database_name} does not match prefix {prefix_database_name}")
                        return None

                    if (
                        prefix_schema_name
                        and datasource_json.result.table_schema
                        and prefix_schema_name.lower() != datasource_json.result.table_schema.lower()
                    ):
                        logger.debug(
                            f"Schema {datasource_json.result.table_schema} does not match prefix {prefix_schema_name}"
                        )
                        return None

                    if (
                        prefix_table_name
                        and datasource_json.result.table_name
                        and prefix_table_name.lower() != datasource_json.result.table_name.lower()
                    ):
                        logger.debug(
                            f"Table {datasource_json.result.table_name} does not match prefix {prefix_table_name}"
                        )
                        return None

                return build_es_fqn_search_string(
                    database_name=prefix_database_name or database_name,
                    schema_name=prefix_schema_name or datasource_json.result.table_schema,
                    service_name=db_service_name or "*",
                    table_name=prefix_table_name or datasource_json.result.table_name,
                )
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed to fetch Datasource with id [{datasource_id}]: {err}")

        return None

    def yield_datamodel(self, dashboard_details: DashboardResult) -> Iterable[Either[CreateDashboardDataModelRequest]]:
        if self.source_config.includeDataModels:
            for chart_id in self._get_charts_of_dashboard(dashboard_details):
                try:
                    chart_json = self.all_charts.get(chart_id)
                    if not chart_json or not chart_json.datasource_id:
                        logger.warning(f"chart details for id: {chart_id} not found, skipped")
                        continue
                    datasource_json = self.client.fetch_datasource(chart_json.datasource_id)
                    if filter_by_datamodel(
                        self.source_config.dataModelFilterPattern,
                        datasource_json.result.table_name,
                    ):
                        self.status.filter(
                            datasource_json.result.table_name,
                            "Data model filtered out.",
                        )
                    result = datasource_json.result
                    data_model_request = CreateDashboardDataModelRequest(  # pyright: ignore[reportCallIssue]
                        name=EntityName(str(datasource_json.id)),
                        displayName=result.table_name,
                        description=Markdown(result.description) if result.description else None,
                        sql=SqlQuery(result.sql) if result.sql else None,
                        sourceUrl=(
                            SourceUrl(f"{clean_uri(str(self.service_connection.hostPort))}{result.url}")
                            if result.url
                            else None
                        ),
                        service=FullyQualifiedEntityName(self.context.get().dashboard_service),
                        columns=self.get_column_info(result.columns) or [],
                        dataModelType=DataModelType.SupersetDataModel.value,
                    )
                    yield Either(right=data_model_request)
                    self.register_record_datamodel(datamodel_request=data_model_request)
                except Exception as exc:
                    yield Either(
                        left=StackTraceError(
                            name=f"{dashboard_details.id} DataModel",
                            error=f"Error yielding Data Model [{dashboard_details.id}]: {exc}",
                            stackTrace=traceback.format_exc(),
                        )
                    )

    def _get_columns_list_for_lineage(self, chart_json: FetchChart) -> list[str]:
        """
        Args:
            chart_json: FetchChart
        Returns:
            List of columns as str to generate column lineage
        """
        datasource_json = self.client.fetch_datasource(chart_json.datasource_id)
        datasource_columns = self.get_column_info(datasource_json.result.columns)
        return [col.displayName for col in datasource_columns]
