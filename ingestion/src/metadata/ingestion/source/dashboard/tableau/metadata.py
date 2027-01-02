#  Copyright 2021 Collate
#  Licensed under the Apache License, Version 2.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  http://www.apache.org/licenses/LICENSE-2.0
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""
Tableau source module
"""

# pylint: disable=too-many-lines
import traceback
from collections import defaultdict
from collections.abc import Iterable
from datetime import datetime
from typing import Any

from requests.utils import urlparse  # pyright: ignore[reportPrivateImportUsage]

from metadata.domain.table_reference import TableReference
from metadata.entity_resolution.table_binding import TableLookup, load_table_binding_resolution
from metadata.entity_resolution.table_search import get_table_fqn_from_query_name
from metadata.generated.schema.api.data.createChart import CreateChartRequest
from metadata.generated.schema.api.data.createDashboard import CreateDashboardRequest
from metadata.generated.schema.api.data.createDashboardDataModel import (
    CreateDashboardDataModelRequest,
)
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.chart import Chart
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import (
    DashboardDataModel,
    DataModelType,
)
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.connections.dashboard.tableauConnection import (
    TableauConnection,
)
from metadata.generated.schema.entity.services.connections.database.bigQueryConnection import (
    BigQueryConnection,
)
from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import (
    OpenMetadataConnection,
)
from metadata.generated.schema.entity.services.dashboardService import (
    DashboardServiceType,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseService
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
    SqlFunction,
)
from metadata.generated.schema.type.entityLineage import ColumnLineage, LineageDetails
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.usageRequest import UsageRequest
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.step import WorkflowFatalError
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.lineage.models import ConnectionTypeDialectMapper, Dialect
from metadata.ingestion.lineage.parser import LineageParser
from metadata.ingestion.lineage.sql_lineage import get_column_fqn
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.ometa_lineage import OMetaFQNLineageRequest
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.progress.modes import ProgressMode
from metadata.ingestion.source.dashboard.dashboard_service import (
    DashboardServiceSource,
    DashboardUsage,
)
from metadata.ingestion.source.dashboard.tableau.client import (
    BACKFILL_RUNNING,
    TableauClient,
)
from metadata.ingestion.source.dashboard.tableau.metrics import (
    build_metric_request,
    datasource_dimensions,
    metric_fields_parents_first,
    related_metric_names,
)
from metadata.ingestion.source.dashboard.tableau.models import (
    ChartUrl,
    DataSource,
    DatasourceField,
    TableAndQuery,
    TableauDashboard,
    UpstreamColumn,
    UpstreamTable,
)
from metadata.ingestion.source.database.column_helpers import truncate_column_name
from metadata.ingestion.source.database.column_type_parser import ColumnTypeParser
from metadata.utils import fqn
from metadata.utils.filters import (
    filter_by_chart,
    filter_by_datamodel,
    filter_pattern_enabled,
)
from metadata.utils.fqn import build_es_fqn_search_string
from metadata.utils.helpers import (
    clean_uri,
    get_database_name_for_lineage,
    get_standard_chart_type,
    normalize_column_name,
)
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

TABLEAU_TAG_CATEGORY = "TableauTags"
TABLEAU_FIELD_TYPE_DISPLAY = "Tableau Field"
METADATA_API_STATUS = "Tableau Metadata API"
# The server rejects char/varchar/binary/varbinary columns with a null dataLength.
# Tableau's metadata API never reports a column length for any type, so there is no
# real value to report here - this placeholder only exists to satisfy that constraint.
# `ColumnTypeParser.get_column_type` returns the plain string value (e.g. "BINARY"),
# not the `DataType` enum member, so this set must compare against those raw strings.
LENGTH_REQUIRED_DATA_TYPES = {
    DataType.CHAR.value,
    DataType.VARCHAR.value,
    DataType.BINARY.value,
    DataType.VARBINARY.value,
}
# 0, not 1 - a length of 1 renders as e.g. varchar(1) in the UI, implying a real
# limit that doesn't exist. 0 still satisfies the server's non-null check and
# matches what Superset reports for the same unknown-length case.
DEFAULT_DATA_LENGTH = 0


class TableauSource(DashboardServiceSource):
    """
    Tableau Source Class
    """

    config: WorkflowSource
    metadata_config: OpenMetadataConnection
    client: TableauClient
    progress_mode = ProgressMode.MANUAL

    def __init__(
        self,
        config: WorkflowSource,
        metadata: OpenMetadata,
    ):
        super().__init__(config, metadata)
        self.today = datetime.now().strftime("%Y-%m-%d")
        if self.source_config.includeMetrics and not self.source_config.includeDataModels:
            logger.warning(
                "includeMetrics is enabled but includeDataModels is disabled: calculated measures "
                "are read off the data models, so no Metric will be ingested. "
                "Enable includeDataModels to ingest metrics."
            )

    @classmethod
    def create(
        cls,
        config_dict: dict,
        metadata: OpenMetadata,
        pipeline_name: str | None = None,
    ):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: TableauConnection = config.serviceConnection.root.config
        if not isinstance(connection, TableauConnection):
            raise InvalidSourceException(f"Expected TableauConnection, but got {connection}")
        return cls(config, metadata)

    def _iter(self) -> Iterable[Either]:
        """
        Fail a run that stopped for a Metadata API backfill, whatever the success threshold:
        every record it sent succeeded. It is raised once the topology is done because the
        runner only records a producer's exception, then reconciles anyway.
        """
        yield from super()._iter()
        if self._stops_for_backfill():
            message = (
                f"Tableau's Metadata API is still building its store ({BACKFILL_RUNNING}), so its "
                "results may be incomplete. The run stopped there and marked nothing as deleted: with "
                "markDeletedDataModels on, it would soft-delete data models that still exist in Tableau. "
                "Re-run once the backfill completes. To ingest meanwhile, turn off markDeletedDataModels; "
                "dashboards then lose their links to the data models the store has not reached, until a "
                "run after the backfill."
            )
            self.status.failed(StackTraceError(name=METADATA_API_STATUS, error=message))
            raise WorkflowFatalError(message)
        if self.client.metadata_api_backfill_running:
            self.status.warning(
                METADATA_API_STATUS,
                f"Tableau's Metadata API is still building its store ({BACKFILL_RUNNING}), so data models, "
                "their links to dashboards and lineage ingested in this run may be incomplete. Re-run once "
                "the backfill completes.",
            )

    def _stops_for_backfill(self) -> bool:
        """
        Data models are read only from the Metadata API. While Tableau backfills it, a run that
        reconciles data models would delete the ones the store has not reached yet, so it stops.
        Without that reconciliation, the partial results are ingested as they are.
        See ADR:2026-10-22-tableau-runs-stop-without-deleting-while-the-metadata-api-backfills.
        """
        return self.client.metadata_api_backfill_running and bool(
            self.source_config.includeDataModels and self.source_config.markDeletedDataModels
        )

    def get_dashboard(self) -> Iterable[TableauDashboard]:
        """
        Stop at the first dashboard read once the run stops for a backfill: it would be sent
        without the data models the store left out, unlinking them.
        """
        for dashboard_details in super().get_dashboard():
            if self._stops_for_backfill():
                return
            yield dashboard_details

    # A run that stopped for a backfill has not listed every dashboard, chart or data model.
    def mark_dashboards_as_deleted(self) -> Iterable[Either[DeleteEntity]]:
        if not self._stops_for_backfill():
            yield from super().mark_dashboards_as_deleted()

    def mark_datamodels_as_deleted(self) -> Iterable[Either[DeleteEntity]]:
        if not self._stops_for_backfill():
            yield from super().mark_datamodels_as_deleted()

    def mark_charts_as_deleted(self) -> Iterable[Either[DeleteEntity]]:
        if not self._stops_for_backfill():
            yield from super().mark_charts_as_deleted()

    def get_dashboards_list(self) -> Iterable[TableauDashboard]:
        if not self.source_config.includeOwners:
            logger.debug("Skipping owner information as includeOwners is False")
        self._declare_dashboard_progress_total()
        yield from self.client.get_workbooks(
            include_owners=bool(self.source_config.includeOwners),
            dashboard_filter_pattern=self.source_config.dashboardFilterPattern,
            project_filter_pattern=self.source_config.projectFilterPattern,
            on_filtered=self.status.filter,
        )

    def _declare_dashboard_progress_total(self) -> None:
        """Declare the Dashboard progress total. ``get_workbook_count`` is a
        server-side pre-filter count, so when a dashboard or project filter is
        active the tracked (post-filter) count can never reach it — fall back to
        a reconcilable running count instead of a bar stuck below 100%."""
        manual = self.progress_tracking.manual
        patterns = (
            self.source_config.dashboardFilterPattern,
            self.source_config.projectFilterPattern,
        )
        if any(filter_pattern_enabled(pattern) for pattern in patterns):
            manual.mark_reconcilable(Dashboard.__name__)
        else:
            try:
                manual.set_total(Dashboard.__name__, self.client.get_workbook_count())
            except Exception as exc:
                logger.warning("Could not prefetch Tableau workbook count for progress: %s", exc)
                manual.mark_reconcilable(Dashboard.__name__)

    def get_dashboard_name(self, dashboard: TableauDashboard) -> str:
        return dashboard.name

    def get_dashboard_details(self, dashboard: TableauDashboard) -> TableauDashboard:
        """
        Get Dashboard Details including the dashboard charts and datamodels
        """
        dashboard.dataModels = self.client.get_datasources(dashboard.id)
        return dashboard

    def get_owner_ref(self, dashboard_details: TableauDashboard) -> EntityReferenceList | None:
        """
        Get dashboard owner from email
        """
        try:
            if not self.source_config.includeOwners:
                return None
            if dashboard_details.owner and dashboard_details.owner.email:
                return self.metadata.get_reference_by_email(dashboard_details.owner.email)
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.warning(f"Could not fetch owner data due to {err}")
        return None

    @staticmethod
    def _get_data_models_tags(data_models: list[DataSource]) -> set[str]:
        """
        Get the tags from the data model in the upstreamDatasources
        """
        tags = set()
        try:
            for data_model in data_models:
                # tags seems to be available for upstreamDatasources only, not for dataModels
                for upstream_source in data_model.upstreamDatasources or []:
                    for tag in upstream_source.tags:
                        tags.add(tag.name)
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching tags from data models: {exc}")

        return tags

    def yield_tags(self, dashboard_details: TableauDashboard) -> Iterable[Either[OMetaTagAndClassification]]:
        """
        Method to yield tags related to specific dashboards
        """
        if self.source_config.includeTags:
            tags: set = set()
            for container in [[dashboard_details], dashboard_details.charts or []]:
                for elem in container:
                    tags.update(elem.tags)
            # retrieve tags from data models
            _data_models_tags = self._get_data_models_tags(dashboard_details.dataModels)

            _all_tags = tags.union(_data_models_tags)

            yield from self.yield_tag_definitions(
                tags=list(_all_tags),
                classification_name=TABLEAU_TAG_CATEGORY,
                tag_description="Tableau Tag",
                classification_description="Tags associated with tableau entities",
            )

    def _get_datamodel_sql_query(self, data_model: DataSource) -> str | None:
        """
        Method to fetch the custom sql query from the tableau datamodels
        """
        try:
            sql_queries = set()
            for table in data_model.upstreamTables or []:
                for referenced_query in table.referencedByQueries or []:
                    sql_queries.add(referenced_query.query)
            if not sql_queries:  # noqa: SIM102
                if query := self.client.get_custom_sql_table_queries(data_model.id):
                    sql_queries.update(query)
            return "\n\n".join(sql_queries) or None
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error processing queries for datamodel [{data_model.id}]: {exc}")
        return None

    def _create_datamodel_request(
        self,
        data_model: DataSource,
        dashboard_details: TableauDashboard,
        data_model_type: DataModelType = DataModelType.TableauDataModel,
    ) -> Iterable[Either[CreateDashboardDataModelRequest]]:
        """
        Method to prepare the CreateDashboardDataModelRequest
        """
        data_model_name = data_model.name if data_model.name else data_model.id
        if filter_by_datamodel(self.source_config.dataModelFilterPattern, data_model_name):
            self.status.filter(data_model_name, "Data model filtered out.")
            return
        try:
            data_model_tags = data_model.tags or []
            data_model_request = CreateDashboardDataModelRequest(
                name=EntityName(data_model.id),
                displayName=data_model_name,
                description=(Markdown(data_model.description) if data_model.description else None),
                service=FullyQualifiedEntityName(self.context.get().dashboard_service),
                dataModelType=data_model_type.value,
                serviceType=DashboardServiceType.Tableau.value,
                columns=self.get_column_info(data_model),
                tags=self.get_tag_labels(
                    entity_fqn=fqn._build(vars(self.context.get())["dashboard_service"], "model", data_model.id),
                    tags=[tag.name for tag in data_model_tags],
                    classification_name=TABLEAU_TAG_CATEGORY,
                ),
                sql=self._get_datamodel_sql_query(data_model=data_model),
                owners=self.get_owner_ref(dashboard_details=dashboard_details),
                project=data_model.projectName or self.get_project_name(dashboard_details=dashboard_details),
            )
            yield Either(right=data_model_request)
            self.register_record_datamodel(datamodel_request=data_model_request)

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=data_model_name,
                    error=f"Error yielding Data Model [{data_model_name}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def yield_datamodel(self, dashboard_details: TableauDashboard) -> Iterable[Either[CreateDashboardDataModelRequest]]:
        """
        Method to ingest the Datasources(Published and Embedded) as DataModels from tableau
        """
        if self.source_config.includeDataModels:
            for data_model in dashboard_details.dataModels or []:
                yield from self._create_datamodel_request(
                    data_model=data_model,
                    dashboard_details=dashboard_details,
                    data_model_type=DataModelType.TableauEmbeddedDatasource,
                )
                for upstream_data_model in data_model.upstreamDatasources or []:
                    yield from self._create_datamodel_request(
                        data_model=upstream_data_model,
                        dashboard_details=dashboard_details,
                        data_model_type=DataModelType.TableauPublishedDatasource,
                    )

    def yield_dashboard(self, dashboard_details: TableauDashboard) -> Iterable[Either[CreateDashboardRequest]]:
        """
        Method to Get Dashboard Entity
        In OM a Dashboard will be a Workbook.
        The Charts of the Dashboard will all the Views associated to it.
        The Data Models of the Dashboard will be all the Sheet associated to its.

        'self.context.dataModels' and 'self.context.charts' are created due to the 'cache_all' option defined in the
        topology. And they are cleared after processing each Dashboard because of the 'clear_cache' option.
        """
        try:
            base_url = self.get_base_url()
            dashboard_url = f"{clean_uri(str(base_url))}/#{urlparse(dashboard_details.webpageUrl).fragment}/views"
            dashboard_request = CreateDashboardRequest(
                name=EntityName(dashboard_details.id),
                displayName=dashboard_details.name,
                description=(Markdown(dashboard_details.description) if dashboard_details.description else None),
                project=self.get_project_name(dashboard_details=dashboard_details),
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
                dataModels=[
                    FullyQualifiedEntityName(
                        fqn.build(
                            self.metadata,
                            entity_type=DashboardDataModel,
                            service_name=self.context.get().dashboard_service,
                            data_model_name=data_model,
                        )
                    )
                    for data_model in self.context.get().dataModels or []
                ],
                tags=self.get_tag_labels(
                    entity_fqn=fqn._build(vars(self.context.get())["dashboard_service"], dashboard_details.id),
                    tags=list(dashboard_details.tags),
                    classification_name=TABLEAU_TAG_CATEGORY,
                ),
                sourceUrl=SourceUrl(dashboard_url),
                service=self.context.get().dashboard_service,
                owners=self.get_owner_ref(dashboard_details=dashboard_details),
            )
            yield Either(right=dashboard_request)
            self.progress_tracking.manual.track(Dashboard.__name__)
            self.register_record(dashboard_request=dashboard_request)
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=dashboard_details.id,
                    error=f"Error to yield dashboard for {dashboard_details}: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    @staticmethod
    def _build_upstream_column_map(data_model: DataSource) -> dict[str, set[str]]:
        """
        Map each physical upstream column id to the data model column names (Tableau field ids)
        that consume it.
        """
        upstream_column_map = defaultdict(set)
        for field in data_model.fields or []:
            for column in field.upstreamColumns or []:
                if column:
                    upstream_column_map[column.id].add(truncate_column_name(field.id))
        return upstream_column_map

    @staticmethod
    def _get_data_model_column_fqn(
        data_model_entity: DashboardDataModel,
        column_id: str,
        field_names: set[str],
    ) -> list[str]:
        """
        Resolve a physical upstream column to the data model columns that consume it.

        A field mirroring a single same-named column carries no child, so it is matched by its own
        name. A field fanning out to several columns keeps children named after the upstream column
        ids. Resolving per consuming field yields exactly one target for each of them, so a column
        is never linked to both a field and that same field's child.

        Child names are stored truncated (``get_child_columns``), so the incoming id is truncated
        the same way before matching. Comparing the raw id would miss every child built from an id
        over the limit and silently fall back to the parent column.
        """
        columns = []
        if data_model_entity:
            child_column_name = truncate_column_name(column_id)
            for data_model_column in data_model_entity.columns or []:
                if model_str(data_model_column.name) not in field_names:
                    continue
                child_column_fqns = [
                    model_str(child_column.fullyQualifiedName)
                    for child_column in data_model_column.children or []
                    if child_column_name.casefold() == model_str(child_column.name).casefold()
                ]
                columns.extend(child_column_fqns or [model_str(data_model_column.fullyQualifiedName)])
        return columns

    # pylint: disable=arguments-differ
    def _get_column_lineage(
        self,
        upstream_table: UpstreamTable,
        table_entity: Table,
        data_model_entity: DashboardDataModel,
        upstream_column_map: dict[str, set[str]],
    ) -> list[ColumnLineage]:
        """
        Get the column lineage from the fields
        """
        column_lineage = []
        try:
            for column in upstream_table.columns or []:
                field_names = upstream_column_map.get(column.id)
                if not field_names or not column.name:
                    continue
                from_column = get_column_fqn(table_entity=table_entity, column=column.name)
                to_columns = self._get_data_model_column_fqn(
                    data_model_entity=data_model_entity,
                    column_id=column.id,
                    field_names=field_names,
                )
                for to_column in to_columns:
                    if from_column and to_column:
                        column_lineage.append(  # noqa: PERF401
                            ColumnLineage(
                                fromColumns=[FullyQualifiedEntityName(from_column)],
                                toColumn=FullyQualifiedEntityName(to_column),
                            )
                        )
            return column_lineage  # noqa: TRY300
        except Exception as exc:
            logger.debug(f"Error to get column lineage: {exc}")
            logger.debug(traceback.format_exc())
        return column_lineage or None

    def yield_datamodel_dashboard_lineage(
        self,
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Returns:
            Lineage request between Data Models and Dashboards
        """
        # The dashboard failed in yield_dashboard: there is no edge to draw
        if not getattr(self.context.get(), "dashboard", None):
            return
        if hasattr(self.context.get(), "dataModels") and self.context.get().dataModels:
            for datamodel in self.context.get().dataModels:
                try:
                    datamodel_fqn = fqn.build(
                        metadata=self.metadata,
                        entity_type=DashboardDataModel,
                        service_name=self.context.get().dashboard_service,
                        data_model_name=datamodel,
                    )
                    datamodel_entity = self.metadata.get_by_name(entity=DashboardDataModel, fqn=datamodel_fqn)
                    if not datamodel_entity:
                        logger.debug(f"Datamodel entity not found for lineage: {str(datamodel)}")  # noqa: RUF010
                        continue
                    # TableauPublishedDatasource will be skipped here and their lineage will be processed later
                    if datamodel_entity.dataModelType == DataModelType.TableauPublishedDatasource:
                        continue

                    dashboard_fqn = fqn.build(
                        self.metadata,
                        entity_type=Dashboard,
                        service_name=self.context.get().dashboard_service,
                        dashboard_name=self.context.get().dashboard,
                    )
                    dashboard_entity = self.metadata.get_by_name(entity=Dashboard, fqn=dashboard_fqn)
                    yield self._get_add_lineage_request(to_entity=dashboard_entity, from_entity=datamodel_entity)
                except Exception as err:
                    logger.debug(traceback.format_exc())
                    logger.error(
                        f"Error to yield dashboard lineage details for data model name [{str(datamodel)}]: {err}"  # noqa: RUF010
                    )

    def _get_table_datamodel_lineage(
        self,
        upstream_data_model: DataSource,
        datamodel: DataSource,
        db_service_prefix: str | None,
        upstream_data_model_entity: DashboardDataModel,
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Method to create the lineage between table and datamodels in tableau
        """
        try:
            upstream_column_map = self._build_upstream_column_map(data_model=upstream_data_model)
            for table in datamodel.upstreamTables or []:
                om_tables = self._get_database_tables(db_service_prefix, table)
                if not om_tables and not table.name:
                    # Tableau withholds table and database names from accounts without
                    # Catalog permissions and leaves only the identifiers, so there is
                    # nothing left to look the table up by. The GetSourceTables check
                    # runs at the start of every ingestion as well as from Test Connection,
                    # and reports the cause once per run, so this only records which data
                    # models lost their upstream.
                    logger.debug(
                        "Could not build lineage for data model [%s]. Tableau did not return a "
                        "name for its source table [%s].",
                        model_str(upstream_data_model_entity.fullyQualifiedName),
                        table.luid or table.id,
                    )
                for om_table_and_query in om_tables or []:
                    column_lineage = self._get_column_lineage(
                        table,
                        om_table_and_query.table,
                        upstream_data_model_entity,
                        upstream_column_map,
                    )
                    yield self._get_add_lineage_request(
                        to_entity=upstream_data_model_entity,
                        from_entity=om_table_and_query.table,
                        column_lineage=column_lineage,
                        sql=om_table_and_query.query,
                    )
        except Exception as err:
            yield Either(
                left=StackTraceError(
                    name="Lineage",
                    error=(
                        f"Error to yield table datamodel lineage details for data model name [{str(datamodel)}]: {err}"  # noqa: RUF010
                    ),
                    stackTrace=traceback.format_exc(),
                )
            )

    def _get_datamodel_child_col_lineage(
        self,
        data_model_col: Column,
        upstream_data_model_col: Column,
    ) -> list[ColumnLineage] | None:
        """
        Get the lineage between children columns of the datamodels
        """
        datamodel_child_column_lineage = []
        try:
            for datamodel_child_col in data_model_col.children or []:
                for upstream_data_model_child_col in upstream_data_model_col.children or []:
                    if datamodel_child_col.displayName == upstream_data_model_child_col.displayName:
                        from_child_column = upstream_data_model_child_col.fullyQualifiedName.root
                        to_child_column = datamodel_child_col.fullyQualifiedName.root
                        datamodel_child_column_lineage.append(
                            ColumnLineage(
                                fromColumns=[from_child_column],
                                toColumn=to_child_column,
                            )
                        )
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error to get datamodel child column lineage: {exc}")
        return datamodel_child_column_lineage or None

    @staticmethod
    def _get_field_formulas(data_source: DataSource) -> dict[str, str]:
        """Formula of each calculated field of a datasource, keyed by the field's display name."""
        return {field.name: field.formula for field in data_source.fields or [] if field.name and field.formula}

    def _get_datamodel_col_lineage(
        self,
        data_model_entity: DashboardDataModel,
        upstream_data_model_entity: DashboardDataModel,
        upstream_formulas: dict[str, str] | None = None,
    ) -> list[ColumnLineage] | None:
        """
        Method to get the ColumnLineage list for the datamodels lineage

        A calculated field of the published datasource carries its formula as the column edge's
        ``function``, so selecting that edge in the lineage view shows how the field is computed.
        """
        datamodel_column_lineage: list[ColumnLineage] = []
        formulas = upstream_formulas or {}
        try:
            for data_model_col in data_model_entity.columns or []:
                for upstream_data_model_col in upstream_data_model_entity.columns or []:
                    if data_model_col.displayName == upstream_data_model_col.displayName:
                        from_column = upstream_data_model_col.fullyQualifiedName
                        to_column = data_model_col.fullyQualifiedName
                        formula = formulas.get(upstream_data_model_col.displayName or "")
                        if from_column and to_column:
                            datamodel_column_lineage.append(
                                ColumnLineage(
                                    fromColumns=[from_column],
                                    toColumn=to_column,
                                    function=SqlFunction(formula) if formula else None,
                                )
                            )
                        datamodel_child_col_lineage = self._get_datamodel_child_col_lineage(
                            data_model_col=data_model_col,
                            upstream_data_model_col=upstream_data_model_col,
                        )
                        if datamodel_child_col_lineage:
                            datamodel_column_lineage.extend(datamodel_child_col_lineage)

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error to get datamodel column lineage: {exc}")

        return datamodel_column_lineage or None

    # pylint: disable=too-many-locals,too-many-nested-blocks
    def _get_datamodel_table_lineage(
        self,
        datamodel: DataSource,
        data_model_entity: DashboardDataModel,
        db_service_prefix: str | None,
    ) -> Iterable[Either[AddLineageRequest]]:
        """ "
        Method to create lineage between tables<->published datasource<->embedded datasource
        """
        (
            db_service_name,
            prefix_database_name,
            prefix_schema_name,
            prefix_table_name,
        ) = self.parse_db_service_prefix(db_service_prefix)
        for upstream_data_model in datamodel.upstreamDatasources or []:
            try:
                upstream_data_model_entity = self._get_datamodel(datamodel=upstream_data_model)
                if upstream_data_model_entity:
                    # Create [Published Datasource<->Embedded Datasource] lineage
                    column_lineage = self._get_datamodel_col_lineage(
                        data_model_entity=data_model_entity,
                        upstream_data_model_entity=upstream_data_model_entity,
                        upstream_formulas=self._get_field_formulas(upstream_data_model),
                    )
                    yield self._get_add_lineage_request(  # pyright: ignore[reportReturnType]
                        to_entity=data_model_entity,
                        from_entity=upstream_data_model_entity,
                        column_lineage=column_lineage,  # pyright: ignore[reportArgumentType]
                    )
                    # Create [Table<->Published Datasource] lineage
                    # Iterate the published datasource's own upstream tables, not the embedded
                    # datasource's full list: the embedded list is a superset that also holds
                    # tables the embedded datasource reads directly and tables other published
                    # upstreams read, so feeding it here would link every table to every
                    # published upstream. Fall back to the embedded list only when the published
                    # datasource's own upstreamTables are unavailable (e.g. a server that does
                    # not return the full shape for published datasources), to avoid dropping
                    # lineage on servers where the fuller query is unavailable.
                    table_source = upstream_data_model if upstream_data_model.upstreamTables else datamodel
                    yield from self._get_table_datamodel_lineage(
                        upstream_data_model=upstream_data_model,
                        datamodel=table_source,
                        db_service_prefix=db_service_prefix,
                        upstream_data_model_entity=upstream_data_model_entity,
                    )

                    # Process custom SQL queries if available
                    custom_sql_queries = self.client.get_custom_sql_table_queries(datasource_id=upstream_data_model.id)
                    if custom_sql_queries:
                        for query in custom_sql_queries or []:
                            db_service_entity = None
                            if db_service_name:
                                db_service_entity = self.metadata.get_by_name(
                                    entity=DatabaseService, fqn=db_service_name
                                )
                            lineage_parser = LineageParser(
                                query,
                                (
                                    ConnectionTypeDialectMapper.dialect_of(db_service_entity.serviceType.value)
                                    if db_service_entity
                                    else Dialect.ANSI
                                ),
                                parser_type=self.get_query_parser_type(),
                            )
                            query_hash = lineage_parser.query_hash
                            for source_table in lineage_parser.source_tables or []:
                                database_schema_table = fqn.split_table_name(str(source_table))
                                database_name = database_schema_table.get("database")
                                if db_service_entity:
                                    if isinstance(
                                        db_service_entity.connection.config,
                                        BigQueryConnection,
                                    ):
                                        database_name = None
                                    database_name = get_database_name_for_lineage(db_service_entity, database_name)
                                schema_name = self.check_database_schema_name(
                                    database_schema_table.get("database_schema")
                                )
                                table_name = database_schema_table.get("table")

                                if (
                                    prefix_database_name
                                    and database_name
                                    and prefix_database_name.lower() != database_name.lower()
                                ):
                                    logger.debug(
                                        f"[{query_hash}] Database {database_name} does not match"
                                        f" prefix {prefix_database_name}"
                                    )
                                    continue

                                if (
                                    prefix_schema_name
                                    and schema_name
                                    and prefix_schema_name.lower() != schema_name.lower()
                                ):
                                    logger.debug(
                                        f"[{query_hash}] Schema {schema_name} does not match"
                                        f" prefix {prefix_schema_name}"
                                    )
                                    continue

                                if prefix_table_name and table_name and prefix_table_name.lower() != table_name.lower():
                                    logger.debug(
                                        f"[{query_hash}] Table {table_name} does not match prefix {prefix_table_name}"
                                    )
                                    continue

                                fqn_search_string = build_es_fqn_search_string(
                                    database_name=prefix_database_name or database_name,
                                    schema_name=prefix_schema_name or schema_name,
                                    service_name=db_service_name or "*",
                                    table_name=prefix_table_name or table_name,
                                )
                                from_entities = self.metadata.search_in_any_service(
                                    entity_type=Table,
                                    fqn_search_string=fqn_search_string,
                                    fetch_multiple_entities=True,
                                )
                                if not from_entities:
                                    logger.debug(
                                        f"[{query_hash}] No table entities found for custom SQL lineage."
                                        f"fqn_search_string={fqn_search_string}, table_name={table_name}, query={query}"
                                    )
                                for table_entity in from_entities or []:
                                    yield self._get_add_lineage_request(
                                        to_entity=upstream_data_model_entity,
                                        from_entity=table_entity,
                                        sql=query,
                                    )

            except Exception as err:
                yield Either(
                    left=StackTraceError(
                        name="Lineage",
                        error=(
                            "Error to yield datamodel table lineage details for DB "
                            f"service name [{db_service_name}]: {err}"
                        ),
                        stackTrace=traceback.format_exc(),
                    )
                )

    def _direct_upstream_tables(self, datamodel: DataSource) -> list[UpstreamTable]:
        """Tables an embedded datasource reads itself, not through one of its ingested published datasources.

        The Metadata API also lists every table a published upstream datasource reads among the
        embedded datasource's upstream tables. Those are linked Table -> Published Datasource ->
        Embedded Datasource already; linking them to the embedded datasource as well would add a
        Table -> Embedded Datasource shortcut beside that path. A published datasource that is not in
        OpenMetadata (filtered out, or its creation failed) builds no such path, so its tables keep
        the direct edge.
        """
        through_published = {
            table.id
            for upstream in datamodel.upstreamDatasources or []
            if self._get_datamodel(datamodel=upstream)
            for table in upstream.upstreamTables or []
        }
        return [table for table in datamodel.upstreamTables or [] if table.id not in through_published]

    def yield_dashboard_lineage_details(
        self,
        dashboard_details: TableauDashboard,
        db_service_prefix: str | None = None,
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        This method creates the lineage between tables and datamodels

        Args:
            dashboard_details: Tableau Dashboard
            db_service_name: database service where look up for lineage

        Returns:
            Lineage request between Data Models and Database tables
        """
        for datamodel in dashboard_details.dataModels or []:
            try:
                data_model_entity = self._get_datamodel(datamodel=datamodel)
                if data_model_entity:
                    if datamodel.upstreamDatasources:
                        # if we have upstreamDatasources(Published Datasources), create lineage in below format
                        # Table<->Published Datasource<->Embedded Datasource
                        yield from self._get_datamodel_table_lineage(
                            datamodel=datamodel,
                            data_model_entity=data_model_entity,
                            db_service_prefix=db_service_prefix,
                        )
                    direct_tables = self._direct_upstream_tables(datamodel)
                    if direct_tables:
                        # create lineage using Embedded Datasources in below format
                        # Table<->Embedded Datasource
                        yield from self._get_table_datamodel_lineage(
                            upstream_data_model=datamodel,
                            datamodel=datamodel.model_copy(update={"upstreamTables": direct_tables}),
                            db_service_prefix=db_service_prefix,
                            upstream_data_model_entity=data_model_entity,
                        )

            except Exception as err:
                yield Either(
                    left=StackTraceError(
                        name="Lineage",
                        error=(
                            "Error to yield dashboard lineage details for DB "
                            f"service prefix [{db_service_prefix}]: {err}"
                        ),
                        stackTrace=traceback.format_exc(),
                    )
                )

    def yield_dashboard_lineage(self, dashboard_details: TableauDashboard) -> Iterable[Either]:
        """Lineage, then the workbook's calculated measures as Metrics.

        Metrics come last: the base stage's Barrier has persisted the data models they
        reference as `assets` and draw their lineage from.
        """
        yield from super().yield_dashboard_lineage(dashboard_details)
        if self.source_config.includeMetrics and self.source_config.includeDataModels:
            yield from self.yield_datamodel_metrics(dashboard_details)

    def yield_datamodel_metrics(self, dashboard_details: TableauDashboard) -> Iterable[Either]:
        """One Metric per calculated measure of the workbook's datasources, plus its lineage."""
        service = self.context.get().dashboard_service  # pyright: ignore[reportAttributeAccessIssue]
        datasources = {
            datasource.id: datasource
            for data_model in dashboard_details.dataModels or []
            for datasource in (data_model, *(data_model.upstreamDatasources or []))
        }
        # ponytail: a published datasource shared by N workbooks re-PUTs its metrics N times;
        # the writes are idempotent, track emitted names across workbooks if that cost shows up.
        for datasource in datasources.values():
            metric_fields = metric_fields_parents_first(datasource)
            if not metric_fields:
                continue
            # Measures follow their data model. Check the filter here: a model excluded now
            # may still exist on the server from an earlier run.
            if filter_by_datamodel(self.source_config.dataModelFilterPattern, datasource.name or datasource.id):
                continue
            data_model_entity = self._get_datamodel(datasource)
            if not data_model_entity:
                continue
            asset = EntityReference(id=data_model_entity.id, type="dashboardDataModel")
            dimensions = datasource_dimensions(datasource)
            emitted: set[str] = set()
            for field in metric_fields:
                try:
                    related = [name for name in related_metric_names(service, datasource, field) if name in emitted]
                    metric_request = build_metric_request(
                        service, datasource, field, dimensions, asset=asset, related_metrics=related
                    )
                    yield Either(right=metric_request)  # pyright: ignore[reportCallIssue]
                    metric_name = model_str(metric_request.name)
                    emitted.add(metric_name)
                    for edge in self._yield_metric_lineage(data_model_entity, field, metric_name, related):
                        yield from self.yield_lineage_request(edge)
                except Exception as err:
                    yield Either(  # pyright: ignore[reportCallIssue]
                        left=StackTraceError(
                            name=field.name or field.id,
                            error=f"Error yielding Metric for Tableau field [{field.name or field.id}]: {err}",
                            stackTrace=traceback.format_exc(),
                        )
                    )

    def _yield_metric_lineage(
        self,
        data_model_entity: DashboardDataModel,
        field: DatasourceField,
        metric_name: str,
        related: list[str],
    ) -> Iterable[Either[OMetaFQNLineageRequest]]:
        """Metric -> Metric and DataModel -> Metric edges, addressed by FQN (a Metric's FQN is its name).

        A calculated measure is a field of its datasource, computed from the datasource's fields,
        never from the warehouse directly: the model is its source, and the model's own
        Table -> DataModel lineage carries the path on to the physical columns.
        """
        for parent_name in related:
            yield Either(  # pyright: ignore[reportCallIssue]
                right=OMetaFQNLineageRequest(
                    from_entity_fqn=parent_name,
                    from_entity_type="metric",
                    to_entity_fqn=metric_name,
                    to_entity_type="metric",
                    lineage_details=LineageDetails(source=LineageSource.DashboardLineage),
                )
            )

        # The measure is itself a column of the model (`get_column_info`), fed by the table columns
        # its formula reads. The server accepts exactly one column endpoint on a Metric: its own FQN.
        column_name = truncate_column_name(field.id)
        from_columns = [
            FullyQualifiedEntityName(model_str(column.fullyQualifiedName))
            for column in data_model_entity.columns or []
            if model_str(column.name) == column_name
        ]
        yield Either(  # pyright: ignore[reportCallIssue]
            right=OMetaFQNLineageRequest(
                from_entity_fqn=model_str(data_model_entity.fullyQualifiedName),
                from_entity_type="dashboardDataModel",
                to_entity_fqn=metric_name,
                to_entity_type="metric",
                lineage_details=LineageDetails(
                    source=LineageSource.DashboardLineage,
                    columnsLineage=[
                        ColumnLineage(fromColumns=from_columns, toColumn=FullyQualifiedEntityName(metric_name))
                    ]
                    if from_columns
                    else None,
                ),
            )
        )

    def yield_dashboard_chart(self, dashboard_details: TableauDashboard) -> Iterable[Either[CreateChartRequest]]:
        """
        Method to fetch charts linked to dashboard
        """
        for chart in dashboard_details.charts or []:
            try:
                if filter_by_chart(self.source_config.chartFilterPattern, chart.name):
                    self.status.filter(chart.name, "Chart Pattern not allowed")
                    continue
                site_url = f"/site/{self.service_connection.siteName}/" if self.service_connection.siteName else ""
                workbook_chart_name = ChartUrl(chart.contentUrl)

                base_url = self.get_base_url()
                chart_url = (
                    f"{clean_uri(str(base_url))}"
                    f"#{site_url}"
                    f"views/{workbook_chart_name.workbook_name}"
                    f"/{workbook_chart_name.chart_url_name}"
                )

                chart_request = CreateChartRequest(
                    name=EntityName(chart.id),
                    displayName=chart.name,
                    chartType=get_standard_chart_type(chart.sheetType),
                    sourceUrl=SourceUrl(chart_url),
                    tags=self.get_tag_labels(
                        entity_fqn=fqn._build(vars(self.context.get())["dashboard_service"], chart.id),
                        tags=list(chart.tags),
                        classification_name=TABLEAU_TAG_CATEGORY,
                    ),
                    service=FullyQualifiedEntityName(self.context.get().dashboard_service),
                )
                yield Either(right=chart_request)
                self.register_record_chart(chart_request=chart_request)
            except Exception as exc:
                yield Either(
                    left=StackTraceError(
                        name="Chart",
                        error=f"Error to yield dashboard chart [{chart}]: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    def close(self):
        """
        Close the connection for tableau
        """
        self.metadata.compute_percentile(Dashboard, self.today)
        super().close()

    def _get_table_entities_from_api(
        self,
        db_service_prefix: str | None,
        table: UpstreamTable,
    ) -> list[TableAndQuery] | None:
        """
        In case we get the table details from the Graphql APIs we process them
        """
        try:
            (
                db_service_name,
                prefix_database_name,
                prefix_schema_name,
                prefix_table_name,
            ) = self.parse_db_service_prefix(db_service_prefix)

            database_schema_table = fqn.split_table_name(table.name)
            database_name = (
                table.database.name if table.database and table.database.name else database_schema_table.get("database")
            )

            db_service_entity = None
            if db_service_name:
                db_service_entity = self.metadata.get_by_name(entity=DatabaseService, fqn=db_service_name)
                if db_service_entity:
                    if isinstance(db_service_entity.connection.config, BigQueryConnection):
                        database_name = None
                    database_name = get_database_name_for_lineage(db_service_entity, database_name)
                else:
                    logger.warning(
                        f"Database service '{db_service_name}' not found for table '{table.name}'. "
                        f"Please ensure the database service exists in OpenMetadata."
                    )

            schema_name = table.schema_ if table.schema_ else database_schema_table.get("database_schema")
            table_name = database_schema_table.get("table")

            if prefix_database_name and database_name and prefix_database_name.lower() != database_name.lower():
                logger.debug(f"Database {database_name} does not match prefix {prefix_database_name}")
                return None
            if prefix_schema_name and schema_name and prefix_schema_name.lower() != schema_name.lower():
                logger.debug(f"Schema {schema_name} does not match prefix {prefix_schema_name}")
                return None
            if prefix_table_name and table_name and prefix_table_name.lower() != table_name.lower():
                logger.debug(f"Table {table_name} does not match prefix {prefix_table_name}")
                return None

            resolution = load_table_binding_resolution(
                db_service_entity.serviceType.value if db_service_entity else None, self.metadata
            )
            resolved_name = prefix_table_name or table_name
            if not resolved_name:
                return None
            reference = TableReference(
                prefix_database_name or database_name, prefix_schema_name or schema_name, resolved_name
            )
            matches = resolution.resolve(reference, service_name=db_service_name, lookup=TableLookup.FIRST_MATCH)
            if matches:
                return [TableAndQuery(table=match) for match in matches]
            fqn_search_string = build_es_fqn_search_string(
                reference.database, reference.schema, db_service_name or "*", reference.table
            )

            # fallback to fullName if schema name is not appropriate
            # TODO: We should make this a primary approach for lineage instead
            # using this strategy as a fallback.
            if not table.fullName:
                logger.debug(
                    "No table entity found for lineage using GraphQL APIs."
                    f"fqn_search_string={fqn_search_string}, table_name={table_name}"
                )
                return None
            # fullname is in the format of [database].[schema].[table] or [database].[table] or [table]
            database_query, schema_query, table_query = get_table_fqn_from_query_name(
                table.fullName.replace("[", "").replace("]", "")
            )
            # The database was matched above, after its lineage mapping; the raw fullName is not mapped
            if prefix_schema_name and schema_query and prefix_schema_name.lower() != schema_query.lower():
                logger.debug("Schema %s does not match prefix %s", schema_query, prefix_schema_name)
                return None
            if prefix_table_name and table_query and prefix_table_name.lower() != table_query.lower():
                logger.debug("Table %s does not match prefix %s", table_query, prefix_table_name)
                return None
            if table_query:
                fqn_search_string = build_es_fqn_search_string(
                    database_name=database_query,
                    schema_name=schema_query,
                    service_name=db_service_name or "*",
                    table_name=table_query,
                )
                matches = resolution.resolve(
                    TableReference(
                        prefix_database_name or database_name or database_query,
                        prefix_schema_name or schema_query,
                        prefix_table_name or table_query,
                    ),
                    service_name=db_service_name,
                    lookup=TableLookup.FIRST_MATCH,
                )
                if matches:
                    return [TableAndQuery(table=match) for match in matches]
            logger.debug(
                "No table entity found for lineage using GraphQL APIs."
                f"fqn_search_string={fqn_search_string}, table_name={table_name}"
            )
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error to get tables for lineage using GraphQL Apis: {exc}")
        return None

    def _get_table_entities_from_query(
        self,
        db_service_prefix: str | None,
        table: UpstreamTable,
    ) -> list[TableAndQuery] | None:
        """
        In case we get the table details from the Graphql APIs we process them
        """
        tables_list = []
        try:
            (
                db_service_name,
                prefix_database_name,
                prefix_schema_name,
                prefix_table_name,
            ) = self.parse_db_service_prefix(db_service_prefix)

            for custom_sql_table in table.referencedByQueries or []:
                db_service_entity = None
                if db_service_name:
                    db_service_entity = self.metadata.get_by_name(entity=DatabaseService, fqn=db_service_name)
                lineage_parser = LineageParser(
                    custom_sql_table.query,
                    (
                        ConnectionTypeDialectMapper.dialect_of(db_service_entity.serviceType.value)
                        if db_service_entity
                        else Dialect.ANSI
                    ),
                    parser_type=self.get_query_parser_type(),
                )
                query_hash = lineage_parser.query_hash
                for source_table in lineage_parser.source_tables or []:
                    database_schema_table = fqn.split_table_name(str(source_table))
                    database_name = database_schema_table.get("database")
                    if db_service_entity:
                        if isinstance(db_service_entity.connection.config, BigQueryConnection):
                            database_name = None
                        database_name = get_database_name_for_lineage(db_service_entity, database_name)
                    schema_name = self.check_database_schema_name(database_schema_table.get("database_schema"))
                    table_name = database_schema_table.get("table")

                    if prefix_database_name and database_name and prefix_database_name.lower() != database_name.lower():
                        logger.debug(
                            f"[{query_hash}] Database {database_name} does not match prefix {prefix_database_name}"
                        )
                        continue
                    if prefix_schema_name and schema_name and prefix_schema_name.lower() != schema_name.lower():
                        logger.debug(f"[{query_hash}] Schema {schema_name} does not match prefix {prefix_schema_name}")
                        continue
                    if prefix_table_name and table_name and prefix_table_name.lower() != table_name.lower():
                        logger.debug(f"[{query_hash}] Table {table_name} does not match prefix {prefix_table_name}")
                        continue

                    fqn_search_string = build_es_fqn_search_string(
                        database_name=prefix_database_name or database_name,
                        schema_name=prefix_schema_name or schema_name,
                        service_name=db_service_name or "*",
                        table_name=prefix_table_name or table_name,
                    )
                    from_entities = self.metadata.search_in_any_service(
                        entity_type=Table,
                        fqn_search_string=fqn_search_string,
                        fetch_multiple_entities=True,
                    )
                    if not from_entities:
                        logger.debug(
                            f"[{query_hash}] No table entities found for lineage using SQL Queries."
                            f"fqn_search_string={fqn_search_string}, "
                            f"table_name={table_name}, query={custom_sql_table.query}"
                        )
                    tables_list.extend(
                        [
                            TableAndQuery(table=table, query=custom_sql_table.query)
                            for table in from_entities
                            if table is not None
                        ]
                    )

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error to get tables for lineage using SQL Queries: {exc}")
        return tables_list or []

    def _get_database_tables(
        self,
        db_service_prefix: str | None,
        table: UpstreamTable,
    ) -> list[TableAndQuery] | None:
        """
        Get the table entities for lineage
        """
        # If we get the table details from the Graphql APIs we process them directly
        if table.name:
            return self._get_table_entities_from_api(db_service_prefix=db_service_prefix, table=table)
        # Else we get the table details from the SQL queries and process them using SQL lineage parser
        if table.referencedByQueries:
            return self._get_table_entities_from_query(db_service_prefix=db_service_prefix, table=table)
        return None

    def _get_datamodel(self, datamodel: DataSource) -> DashboardDataModel | None:
        """
        Get the datamodel entity for lineage
        """
        datamodel_fqn = fqn.build(
            self.metadata,
            entity_type=DashboardDataModel,
            service_name=self.context.get().dashboard_service,
            data_model_name=datamodel.id,
        )
        if datamodel_fqn:
            return self.metadata.get_by_name(
                entity=DashboardDataModel,
                fqn=datamodel_fqn,
            )
        return None

    @staticmethod
    def _get_data_length(data_type: str) -> int | None:
        """
        char/varchar/binary/varbinary columns must have a non-null dataLength
        """
        return DEFAULT_DATA_LENGTH if data_type in LENGTH_REQUIRED_DATA_TYPES else None

    def get_child_columns(self, field: DatasourceField) -> list[Column]:
        """
        Extract the child columns from the fields
        """
        columns = []
        for column in field.upstreamColumns or []:
            try:
                if column:
                    data_type = ColumnTypeParser.get_column_type(column.remoteType if column.remoteType else None)
                    parsed_column = {
                        "dataTypeDisplay": (column.remoteType if column.remoteType else DataType.UNKNOWN.value),
                        "dataType": data_type,
                        "dataLength": self._get_data_length(data_type),
                        "name": truncate_column_name(column.id),
                        "displayName": column.name if column.name else column.id,
                    }
                    if column.remoteType and column.remoteType == DataType.ARRAY.value:
                        parsed_column["arrayDataType"] = DataType.UNKNOWN
                    columns.append(Column(**parsed_column))
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Error to process datamodel nested column: {exc}")
        return columns

    @staticmethod
    def _get_mirrored_upstream_column(field: DatasourceField) -> UpstreamColumn | None:
        """
        A plain Tableau ColumnField wraps exactly one physical column and keeps its name, so
        nesting that column renders an identical-looking duplicate row in the data model. Return
        the mirrored column so the field can absorb its type instead of nesting it.

        A CalculatedField is never a mirror even when it happens to reference a single same-named
        column: its value is a transformation, so the physical column stays visible as a child and
        its ``remoteType`` must not be reported as the field's own type. ``formula`` is only
        populated by the ``... on CalculatedField`` fragment, which makes it the field-type marker.

        Names are compared normalized: Tableau titles database column names when it builds the
        field, so a Databricks column ``order_date`` surfaces as a field named ``Order Date``.
        Those are still the same column, and comparing them raw would leave the mirror nested.
        """
        mirrored_column = None
        upstream_columns = [column for column in field.upstreamColumns or [] if column]
        if not field.formula and len(upstream_columns) == 1:
            upstream_column = upstream_columns[0]
            field_name = normalize_column_name(field.name or field.id)
            upstream_column_name = normalize_column_name(upstream_column.name or upstream_column.id)
            if field_name and field_name == upstream_column_name:
                mirrored_column = upstream_column
        return mirrored_column

    def get_column_info(self, data_source: DataSource) -> list[Column] | None:
        """
        Args:
            data_source: DataSource
        Returns:
            Columns details for Data Model
        """
        datasource_columns = []
        # An embedded datasource reports a field it reads from a published datasource as a bare
        # field with no formula, so the formula is taken from the published definition.
        inherited_formulas: dict[str, str] = {}
        for upstream in data_source.upstreamDatasources or []:
            inherited_formulas.update(self._get_field_formulas(upstream))
        for field in data_source.fields or []:
            try:
                description = field.description or ""
                formula = field.formula or inherited_formulas.get(field.name or "")
                if formula:
                    formula_text = f"**Formula:** `{formula}`"
                    description = f"{description}\n\n{formula_text}" if description else formula_text
                parsed_fields = {
                    "dataTypeDisplay": TABLEAU_FIELD_TYPE_DISPLAY,
                    "dataType": DataType.RECORD,
                    "name": truncate_column_name(field.id),
                    "displayName": field.name if field.name else field.id,
                    "description": description or None,
                    # Always set explicitly, even when empty: the patch path merges each column
                    # onto the stored one and only overlays fields present in `model_fields_set`,
                    # so leaving `children` unset would resurrect children ingested previously.
                    "children": [],
                }
                mirrored_column = self._get_mirrored_upstream_column(field=field)
                if mirrored_column:
                    mirrored_data_type = ColumnTypeParser.get_column_type(mirrored_column.remoteType)
                    parsed_fields["dataTypeDisplay"] = mirrored_column.remoteType or DataType.UNKNOWN.value
                    parsed_fields["dataType"] = mirrored_data_type
                    parsed_fields["dataLength"] = self._get_data_length(mirrored_data_type)
                    if mirrored_column.remoteType == DataType.ARRAY.value:
                        parsed_fields["arrayDataType"] = DataType.UNKNOWN
                else:
                    parsed_fields["children"] = self.get_child_columns(field=field)
                datasource_columns.append(Column(**parsed_fields))
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Error to yield datamodel column: {exc}")
        return datasource_columns

    def get_project_name(self, dashboard_details: Any) -> str | None:
        """
        Get the project / workspace / folder / collection name of the dashboard
        """
        try:
            return dashboard_details.project.name
        except Exception as exc:
            logger.info(f"Cannot parse project name for dashboard:{dashboard_details.id} from Tableau server")
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching project name for {dashboard_details.id}: {exc}")
        return None

    def get_project_names(self, dashboard_details: Any) -> str | None:
        """
        Get the project / workspace / folder / collection names of the dashboard
        """
        try:
            return self.client.get_project_parents_by_id(dashboard_details.project.id)
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error fetching project names for {dashboard_details.id}: {exc}")
        return None

    def yield_dashboard_usage(self, dashboard_details: TableauDashboard) -> Iterable[Either[DashboardUsage]]:
        """
        Yield the usage of the dashboard
        """
        if not self.source_config.includeUsage:
            return
        try:
            dashboard_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Dashboard,
                service_name=self.context.get().dashboard_service,
                dashboard_name=dashboard_details.id,
            )

            dashboard: Dashboard = self.metadata.get_by_name(
                entity=Dashboard,
                fqn=dashboard_fqn,
                fields=["usageSummary"],
            )

            if not dashboard:
                logger.debug(f"Dashboard {dashboard_fqn} not found, skipping usage")
                return

            current_views = dashboard_details.user_views

            if not current_views:
                logger.debug(f"No usage to report for {dashboard_details.name}")

            if not dashboard.usageSummary:
                logger.info(f"Yielding fresh usage for {dashboard.fullyQualifiedName.root}")
                yield Either(
                    right=DashboardUsage(
                        dashboard=dashboard,
                        usage=UsageRequest(date=self.today, count=current_views),
                    )
                )

            elif str(dashboard.usageSummary.date.root) != self.today or not dashboard.usageSummary.dailyStats.count:
                latest_usage = dashboard.usageSummary.dailyStats.count

                new_usage = current_views - latest_usage
                if new_usage < 0:
                    logger.warning(
                        f"Wrong computation of usage difference for {dashboard.fullyQualifiedName.root}."
                        f" Got new_usage={new_usage}."
                    )
                    return

                logger.info(f"Yielding new usage for {dashboard.fullyQualifiedName.root}")
                yield Either(
                    right=DashboardUsage(
                        dashboard=dashboard,
                        usage=UsageRequest(date=self.today, count=current_views - latest_usage),
                    )
                )

            else:
                logger.debug(f"Latest usage {dashboard.usageSummary} vs. today {self.today}. Nothing to compute.")
                logger.info(f"Usage already informed for {dashboard.fullyQualifiedName.root}")

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=f"{dashboard_details.name} Usage",
                    error=f"Exception computing dashboard usage for {dashboard_details.name}: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def get_base_url(self) -> str:
        """
        Get the proxy url for the tableau server
        """
        service_connection = getattr(self.config, "serviceConnection", None)
        service_config = getattr(getattr(service_connection, "root", None), "config", None)
        host_port_field = "hostPort"
        proxy_url = getattr(service_config, "proxyURL", None)
        if proxy_url:
            return str(proxy_url)
        return str(getattr(service_config, host_port_field))
