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
Metric emission through the real Looker bulk data-model stage.

``test_looker_measures`` covers the LookML -> Metric mapping in isolation. This exercises the
wiring: when metrics are emitted relative to the Barrier, what ends up in ``assets``, and that
one measure surfaced by several paths is still one entity.
"""

import logging
import uuid
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest
from looker_sdk.sdk.api40.models import (
    LookmlModelExplore,
    LookmlModelExploreField,
    LookmlModelExploreFieldset,
    LookmlModelExploreJoins,
)

from metadata.generated.schema.api.data.createDashboardDataModel import CreateDashboardDataModelRequest
from metadata.generated.schema.api.data.createMetric import CreateMetricRequest
from metadata.generated.schema.entity.data.dashboardDataModel import (
    DashboardDataModel,
    DataModelType,
)
from metadata.generated.schema.entity.data.metric import Metric
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.tagLabel import LabelType, TagSource
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.models.ometa_lineage import OMetaFQNLineageRequest, OMetaLineageRequest
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.dashboard.looker.columns import get_columns_from_model
from metadata.ingestion.source.dashboard.looker.measures import candidates_from_view, looker_metric_name
from metadata.ingestion.source.dashboard.looker.metadata import (
    DATAMODEL_LINEAGE_SENTINEL,
    LookerSource,
)
from metadata.ingestion.source.dashboard.looker.models import LookMlField, LookMlView
from metadata.utils import fqn

SERVICE = "test_looker"
PROJECT = "my_project"


def _config(**source_config) -> dict:
    return {
        "source": {
            "type": "looker",
            "serviceName": SERVICE,
            "serviceConnection": {
                "config": {
                    "type": "Looker",
                    "clientId": "test",
                    "clientSecret": "test",
                    "hostPort": "https://my-looker.com",
                }
            },
            "sourceConfig": {"config": {"type": "DashboardMetadata", **source_config}},
        },
        "sink": {"type": "metadata-rest", "config": {}},
        "workflowConfig": {
            "openMetadataServerConfig": {
                "hostPort": "http://localhost:8585/api",
                "authProvider": "openmetadata",
                "securityConfig": {"jwtToken": "token"},
            }
        },
    }


def _data_model(name: str, view: LookMlView | None = None) -> DashboardDataModel:
    """A view's data model carries one column per dimension and measure, as the stage writes it."""
    model_fqn = f"{SERVICE}.model.{name}"
    return DashboardDataModel(
        id=uuid.uuid4(),
        name=name,
        displayName=name,
        fullyQualifiedName=model_fqn,
        service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
        dataModelType=DataModelType.LookMlView,
        columns=[
            column.model_copy(update={"fullyQualifiedName": f"{model_fqn}.{model_str(column.name)}"})
            for column in (get_columns_from_model(view) if view else [])
        ],
    )


def _view_model_fqn(view_name: str) -> str:
    return f"{SERVICE}.model.my_model_{view_name}_view"


def _source_table() -> Table:
    return Table(
        id=uuid.uuid4(),
        name="my_table",
        fullyQualifiedName="trino.db.schema.my_table",
        columns=[
            Column(name="amount", dataType=DataType.NUMBER, fullyQualifiedName="trino.db.schema.my_table.amount"),
            Column(name="id", dataType=DataType.NUMBER, fullyQualifiedName="trino.db.schema.my_table.id"),
        ],
    )


def _measure(name: str, **kwargs) -> LookMlField:
    return LookMlField(name=name, **kwargs)


def _views() -> dict[str, LookMlView]:
    return {
        "my_view": LookMlView(
            name="my_view",
            sql_table_name="db.schema.my_table",
            dimensions=[_measure("id", type="number", sql="${TABLE}.id")],
            measures=[
                _measure("total_revenue", type="sum", sql="${TABLE}.amount", label="Total Revenue"),
                _measure("avg_revenue", type="number", sql="${total_revenue} / 2"),
            ],
        ),
        "joined_view": LookMlView(
            name="joined_view",
            sql_table_name="db.schema.joined_table",
            measures=[_measure("joined_count", type="count")],
        ),
        # Referenced by no explore, so it only reaches us down the standalone path.
        "orphan_view": LookMlView(
            name="orphan_view",
            measures=[_measure("orphan_total", type="sum", sql="${TABLE}.amount")],
        ),
    }


def _explore() -> LookmlModelExplore:
    """An explore exposing `my_view`'s measures the way the Looker API reports them.

    The field list is alphabetical, as the API returns it -- which is what puts the derived
    `avg_revenue` ahead of the `total_revenue` it is computed from.
    """
    return LookmlModelExplore(
        name="my_explore",
        model_name="my_model",
        project_name=PROJECT,
        view_name="my_view",
        joins=[LookmlModelExploreJoins(name="joined_view")],
        fields=LookmlModelExploreFieldset(
            dimensions=[],
            measures=[
                LookmlModelExploreField(
                    name="my_view.api_only_measure",
                    view="my_view",
                    project_name=PROJECT,
                    measure=True,
                    type="count",
                ),
                LookmlModelExploreField(
                    name="my_view.avg_revenue",
                    view="my_view",
                    project_name=PROJECT,
                    measure=True,
                    type="number",
                ),
                LookmlModelExploreField(
                    name="my_view.total_revenue",
                    view="my_view",
                    project_name=PROJECT,
                    measure=True,
                    type="sum",
                    label="Total Revenue",
                ),
            ],
        ),
    )


def _looker_source(**source_config) -> LookerSource:
    with patch(
        "metadata.ingestion.source.dashboard.dashboard_service.DashboardServiceSource.test_connection",
        return_value=False,
    ):
        config_dict = _config(**source_config)
        config = OpenMetadataWorkflowConfig.model_validate(config_dict)
        return LookerSource.create(config_dict["source"], config.workflowConfig.openMetadataServerConfig)


def _run_bulk_stage(
    source_config: dict,
    db_service_prefixes: list[str] | None = None,
    views: dict[str, LookMlView] | None = None,
    explores: list[LookmlModelExplore] | None = None,
    metadata: OpenMetadata | None = None,
):
    """Drive the bulk data-model stage the way the workflow does.

    The sink commits its buffer on a Barrier, so `_build_data_model` only returns an entity
    once one has gone past -- the same ordering the real run has.
    """
    looker = _looker_source(**source_config)
    looker.context.get().__dict__["dashboard_service"] = SERVICE
    if metadata is not None:
        looker.metadata = metadata

    views = views if views is not None else _views()

    def find_view(view_name, model_name=None):
        """`_process_view` calls this by keyword, so `views.get` cannot stand in."""
        return views.get(view_name)

    parser = MagicMock()
    parser._views_cache = views
    parser.parsed_files = {}
    parser.find_view.side_effect = find_view

    looker._repo_credentials = True
    looker._project_parsers = {PROJECT: parser}
    looker._all_lookml_models = [MagicMock(name="my_model")]
    looker._all_lookml_models[0].name = "my_model"

    records = []
    flushed = False

    def build_data_model(data_model_name):
        if not flushed:
            return None
        view = next((view for name, view in views.items() if data_model_name == f"my_model_{name}_view"), None)
        return _data_model(data_model_name, view)

    with (
        patch.object(LookerSource, "register_record_datamodel", return_value=None),
        patch.object(LookerSource, "_get_explore_sql", return_value=None),
        patch.object(LookerSource, "_build_data_model", side_effect=build_data_model),
        patch.object(LookerSource, "get_db_service_prefixes", return_value=db_service_prefixes or []),
        patch.object(LookerSource, "parse_db_service_prefix", side_effect=lambda prefix: (prefix, None, None, None)),
        patch.object(LookerSource, "_get_db_dialect", return_value=None),
        patch.object(LookerSource, "_clean_table_name", side_effect=lambda name, dialect=None: name),
        patch.object(LookerSource, "_resolve_source_table", return_value=_source_table()),
    ):
        for node_entity in (*(explores if explores is not None else [_explore()]), DATAMODEL_LINEAGE_SENTINEL):
            for either in looker.yield_bulk_datamodel(node_entity):
                records.append(either)
                if either.right is not None and isinstance(either.right, Barrier):
                    flushed = True

    return records


def _metrics(records) -> list[CreateMetricRequest]:
    return [r.right for r in records if isinstance(r.right, CreateMetricRequest)]


def _metric_lineage_requests(records) -> list[OMetaLineageRequest]:
    return [
        r.right
        for r in records
        if isinstance(r.right, OMetaLineageRequest)
        and isinstance(r.right.lineage_request, OMetaFQNLineageRequest)
        and r.right.lineage_request.to_entity_type == "metric"
    ]


def _metric_lineage(records) -> list[OMetaFQNLineageRequest]:
    return [request.lineage_request for request in _metric_lineage_requests(records)]


def test_metric_lineage_honors_override_lineage():
    """The sink caches the delete per target, so every edge into a metric survives the override."""
    requests = _metric_lineage_requests(_run_bulk_stage({"includeMetrics": True, "overrideLineage": True}))

    assert requests
    assert all(request.override_lineage for request in requests)


@pytest.fixture(name="records")
def records_fixture():
    return _run_bulk_stage({"includeMetrics": True})


@pytest.fixture(name="by_display_name")
def by_display_name_fixture(records):
    return {metric.displayName: metric for metric in _metrics(records)}


# --------------------------------------------------------------------------------------
# The gate
# --------------------------------------------------------------------------------------


def test_metrics_are_off_by_default():
    """`includeMetrics` defaults to false: the Metric namespace is global, so an existing
    pipeline must not start filling it after an upgrade."""
    assert _metrics(_run_bulk_stage({})) == []


def test_no_metric_lineage_when_metrics_are_off():
    assert _metric_lineage(_run_bulk_stage({}, db_service_prefixes=["trino"])) == []


def test_metrics_without_data_models_warns_instead_of_silently_ingesting_nothing(caplog):
    """Measures are read off the explores and views the data-model stage walks.

    With `includeDataModels` off that stage yields nothing, so the combination can only ever
    produce zero metrics. A run that reports success and writes nothing is the failure mode
    worth avoiding, so it is said out loud.
    """
    with caplog.at_level(logging.WARNING):
        _looker_source(includeMetrics=True, includeDataModels=False)

    assert "includeDataModels" in caplog.text


# --------------------------------------------------------------------------------------
# Emission
# --------------------------------------------------------------------------------------


def test_measures_from_views_explores_and_standalone_views_are_all_emitted(by_display_name):
    assert set(by_display_name) == {
        "Total Revenue",  # declared in my_view, also surfaced by the explore
        "avg_revenue",  # declared in my_view only
        "api_only_measure",  # only the explore's field list knows about it
        "joined_count",  # a view joined into the explore
        "orphan_total",  # a view no explore references
    }


def test_a_measure_seen_through_both_sources_is_one_metric(by_display_name):
    """`total_revenue` arrives from the explore API *and* from the LookML file."""
    assert len([m for m in by_display_name.values() if m.measures[0].name == "total_revenue"]) == 1


def test_the_lookml_definition_wins_over_the_api(by_display_name):
    """The API field carries no `sql`; the LookML one does, and that is what must survive."""
    assert by_display_name["Total Revenue"].metricExpression.code == "${TABLE}.amount"


def test_metrics_are_emitted_after_the_barrier(records):
    """`assets` needs ids, which only exist once the data models have been written."""
    barrier_index = next(index for index, r in enumerate(records) if isinstance(r.right, Barrier))
    metric_indexes = [index for index, r in enumerate(records) if isinstance(r.right, CreateMetricRequest)]

    assert metric_indexes, "the stage emitted no metrics"
    assert min(metric_indexes) > barrier_index


def test_assets_point_at_resolved_data_models(by_display_name):
    assets = by_display_name["Total Revenue"].assets.root

    assert [asset.type for asset in assets] == ["dashboardDataModel", "dashboardDataModel"]
    assert all(asset.id is not None for asset in assets)


def test_the_defining_view_is_the_first_asset(by_display_name):
    assets = by_display_name["Total Revenue"].assets.root

    assert model_str(assets[0].name) == "my_model_my_view_view"
    assert model_str(assets[1].name) == "my_model_my_explore"


def test_a_standalone_views_measure_has_its_view_as_an_asset(by_display_name):
    assets = by_display_name["orphan_total"].assets.root

    assert [model_str(asset.name) for asset in assets] == ["my_model_orphan_view_view"]


def test_metric_names_are_stable_across_runs():
    """Repeated ingestion PUTs the same entities; nothing is duplicated or churned."""
    first = {model_str(metric.name) for metric in _metrics(_run_bulk_stage({"includeMetrics": True}))}
    second = {model_str(metric.name) for metric in _metrics(_run_bulk_stage({"includeMetrics": True}))}

    assert first == second
    assert len(first) == 5


def test_project_order_follows_the_models_rather_than_set_iteration():
    """`yield_standalone_datamodels` attributes every standalone view to the first project,
    and that project is part of the hashed Metric name. Collecting the projects into a `set`
    reorders them between processes -- string hashing is randomised -- which would mint a new
    Metric for every standalone measure on each run. Enough projects are used here that a
    reintroduced `set` cannot pass by coincidence.
    """
    projects = ("zeta", "alpha", "zeta", "mu", "ecommerce", "sales", "ops", "finance", "core")

    looker = _looker_source()
    looker._repo_credentials = True
    looker._reader_class = MagicMock()
    looker._main_lookml_repos = [MagicMock(path="/tmp/repo")]

    with patch("metadata.ingestion.source.dashboard.looker.metadata.BulkLkmlParser", return_value=MagicMock()):
        looker.parser = [MagicMock(project_name=name) for name in projects]

    assert list(looker._project_parsers) == list(dict.fromkeys(projects))


# --------------------------------------------------------------------------------------
# Lineage
# --------------------------------------------------------------------------------------


def test_metric_to_metric_lineage_follows_a_measure_reference(records):
    """`avg_revenue` is computed from `${total_revenue}`."""
    parent = looker_metric_name(SERVICE, PROJECT, "my_view", "total_revenue")
    child = looker_metric_name(SERVICE, PROJECT, "my_view", "avg_revenue")

    edges = [
        edge for edge in _metric_lineage(records) if edge.from_entity_type == "metric" and edge.to_entity_fqn == child
    ]

    assert [edge.from_entity_fqn for edge in edges] == [parent]


def test_related_metrics_records_the_same_dependency(by_display_name):
    parent = looker_metric_name(SERVICE, PROJECT, "my_view", "total_revenue")

    assert [model_str(related) for related in by_display_name["avg_revenue"].relatedMetrics] == [parent]


def test_a_derived_measure_is_emitted_after_the_parent_it_references(records):
    """The server resolves `relatedMetrics` at create time, so the parent has to exist first.

    The explore lists its fields alphabetically, so collection order alone puts `avg_revenue`
    ahead of `${total_revenue}` and the create would be rejected.
    """
    names = [model_str(metric.name) for metric in _metrics(records)]

    parent = names.index(looker_metric_name(SERVICE, PROJECT, "my_view", "total_revenue"))
    child = names.index(looker_metric_name(SERVICE, PROJECT, "my_view", "avg_revenue"))

    assert parent < child


def _view_edge(records, measure: str) -> OMetaFQNLineageRequest:
    metric_name = looker_metric_name(SERVICE, PROJECT, "my_view", measure)
    (edge,) = [
        edge
        for edge in _metric_lineage(records)
        if edge.from_entity_type == "dashboardDataModel" and edge.to_entity_fqn == metric_name
    ]
    return edge


def test_a_metric_is_fed_by_the_view_that_declares_it(records):
    """The measure is a field of its view; the view's Table -> View lineage reaches the warehouse."""
    edge = _view_edge(records, "total_revenue")

    assert edge.from_entity_fqn == _view_model_fqn("my_view")
    assert [
        ([model_str(column) for column in c.fromColumns], model_str(c.toColumn))
        for c in edge.lineage_details.columnsLineage
    ] == [([f"{_view_model_fqn('my_view')}.total_revenue"], edge.to_entity_fqn)]


def test_metric_lineage_never_skips_the_view_to_reach_a_table():
    records = _run_bulk_stage({"includeMetrics": True}, db_service_prefixes=["trino"])

    assert {edge.from_entity_type for edge in _metric_lineage(records)} == {"dashboardDataModel", "metric"}


def test_the_column_lineage_target_is_the_metric_itself(records):
    """A Metric has `measures`, not columns, so its own FQN is its only column endpoint.

    `LineageRepository.getChildrenNames` answers `{metricFqn}` for a metric, and
    `validateLineageDetails` silently drops any `toColumn` outside that set -- the request comes
    back 200 having stored nothing. Addressing the measure as `<metric>.measure.<name>` is
    exactly that silent drop, so the target is pinned here.
    """
    targets = [
        (model_str(column_lineage.toColumn), edge.to_entity_fqn)
        for edge in _metric_lineage(records)
        if edge.from_entity_type == "dashboardDataModel"
        for column_lineage in edge.lineage_details.columnsLineage or []
    ]

    assert targets
    assert all(to_column == metric_fqn for to_column, metric_fqn in targets)


def test_a_measure_missing_from_the_view_file_still_links_to_its_view(records):
    """`api_only_measure` is reported by the API but absent from the LookML, so the view has
    no column for it: the edge stands at entity level rather than inventing a column."""
    edge = _view_edge(records, "api_only_measure")

    assert edge.from_entity_fqn == _view_model_fqn("my_view")
    assert edge.lineage_details.columnsLineage is None


def test_same_view_name_in_two_projects_keeps_each_metric_on_its_own_data_model():
    """Two projects both declaring an `orders` view must not share one resolved data model."""
    looker = _looker_source(includeMetrics=True)
    view = LookMlView(name="orders", measures=[_measure("total", type="sum", sql="${TABLE}.amount")])
    looker._pending_views = [
        ("sales", "orders", "sales_model_orders_view"),
        ("ops", "orders", "ops_model_orders_view"),
    ]
    with patch.object(LookerSource, "_build_data_model", side_effect=lambda name: _data_model(name, view)):
        looker._resolve_pending_datamodels()

    for project in ("sales", "ops"):
        (candidate,) = candidates_from_view(view, project)
        edges = [
            either.right
            for either in looker._yield_metric_lineage(
                candidate, looker_metric_name(SERVICE, project, "orders", "total"), []
            )
        ]

        assert [edge.from_entity_fqn for edge in edges] == [f"{SERVICE}.model.{project}_model_orders_view"]
        assert model_str(looker._metric_assets(candidate)[0].name) == f"{project}_model_orders_view"


@pytest.mark.parametrize(("override", "view_tier"), [(False, []), (True, ["Tier.Tier1"])])
def test_view_and_measure_tiers_go_through_their_own_stored_tier(override, view_tier):
    """Both call sites read the stored Tier of their own asset. Only the data model, written by the bulk
    API, lets overrideMetadata replace it; a Metric's single PUT always merges, so its stored Tier stays."""
    views = _views()
    my_view = views["my_view"]
    views["my_view"] = my_view.model_copy(
        update={
            "tags": ["Tier.Tier1"],
            "measures": [
                measure.model_copy(update={"tags": ["Tier.Tier2"]}) if measure.name == "total_revenue" else measure
                for measure in my_view.measures
            ],
        }
    )
    stored = {
        _view_model_fqn("my_view"): "Tier.Tier3",
        fqn.quote_name(looker_metric_name(SERVICE, PROJECT, "my_view", "total_revenue")): "Tier.Tier3",
    }

    def read(entity, fqn, include=None, **_):
        if entity in (DashboardDataModel, Metric):
            tier = stored.get(fqn) if include == "all" else None
            label = SimpleNamespace(
                tagFQN=SimpleNamespace(root=tier), labelType=LabelType.Manual, source=TagSource.Classification
            )
            return SimpleNamespace(tags=[label]) if tier else None
        return MagicMock() if fqn.startswith("Tier.") else None

    metadata = MagicMock(spec=OpenMetadata)
    metadata.get_by_name.side_effect = read
    records = _run_bulk_stage({"includeMetrics": True, "overrideMetadata": override}, views=views, metadata=metadata)

    view_request = next(
        r.right
        for r in records
        if isinstance(r.right, CreateDashboardDataModelRequest) and model_str(r.right.name) == "my_model_my_view_view"
    )
    metric = next(metric for metric in _metrics(records) if metric.displayName == "Total Revenue")
    assert [model_str(label.tagFQN) for label in view_request.tags or []] == view_tier
    assert [model_str(label.tagFQN) for label in metric.tags or []] == []
