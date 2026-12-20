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
"""Model scoping edge cases: extends-only parents, `${view.SQL_TABLE_NAME}`, shared model names."""

import uuid
from contextlib import ExitStack
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import pytest
from cachetools import LRUCache
from looker_sdk.sdk.api40.models import LookmlModelExplore, LookmlModelExploreFieldset

from metadata.generated.schema.api.data.createDashboardDataModel import (
    CreateDashboardDataModelRequest,
)
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.dashboardDataModel import (
    DashboardDataModel,
    DataModelType,
)
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.lineage.models import Dialect
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.source.dashboard.looker.bulk_parser import BulkLkmlParser
from metadata.ingestion.source.dashboard.looker.metadata import (
    DATAMODEL_LINEAGE_SENTINEL,
    VIEWS_CACHE_MAXSIZE,
    LookerSource,
)
from metadata.ingestion.source.dashboard.looker.models import LookMlView
from metadata.readers.file.local import LocalReader
from metadata.utils.singleton import Singleton

MOCK_LOOKER_CONFIG = {
    "source": {
        "type": "looker",
        "serviceName": "test_looker",
        "serviceConnection": {
            "config": {
                "type": "Looker",
                "clientId": "test",
                "clientSecret": "test",
                "hostPort": "https://my-looker.com",
            }
        },
        "sourceConfig": {"config": {"type": "DashboardMetadata"}},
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


@pytest.fixture(autouse=True)
def clear_singleton():
    Singleton.clear_all()
    yield
    Singleton.clear_all()


@pytest.fixture
def looker():
    with patch(
        "metadata.ingestion.source.dashboard.dashboard_service.DashboardServiceSource.test_connection",
        return_value=False,
    ):
        config = OpenMetadataWorkflowConfig.model_validate(MOCK_LOOKER_CONFIG)
        source = LookerSource.create(
            MOCK_LOOKER_CONFIG["source"],
            config.workflowConfig.openMetadataServerConfig,
        )
    source.context.get().__dict__["dashboard_service"] = "test_looker"
    source._repo_credentials = True
    return source


def write_files(tmp_path: Path, files: dict[str, str]) -> None:
    for name, content in files.items():
        path = tmp_path / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)


def parse(tmp_path: Path, files: dict[str, str]) -> BulkLkmlParser:
    write_files(tmp_path, files)
    return BulkLkmlParser(reader=LocalReader(base_path=tmp_path))


def data_model(name: str) -> DashboardDataModel:
    return DashboardDataModel(
        id=uuid.uuid4(),
        name=name,
        displayName=name,
        service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
        dataModelType=DataModelType.LookMlView,
        columns=[],
    )


def rights(records, of_type):
    return [either.right for either in records if either.right is not None and isinstance(either.right, of_type)]


def explore(name: str, model_name: str, view_name: str) -> LookmlModelExplore:
    return LookmlModelExplore(
        name=name,
        model_name=model_name,
        project_name="my_project",
        view_name=view_name,
        joins=[],
        fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
    )


# ---------------------------------------------------------------------------
# `extends` parents only reachable through `extends`
# ---------------------------------------------------------------------------


def test_extends_parent_explored_only_by_another_model_is_created_and_linked(looker, tmp_path):
    """`main` explores only the child; `sandbox` explores `orders` directly.

    The parent still has to be created for `main` with `main`'s refinement, and the
    `main_orders_view -> main_child_view` edge has to be emitted after the Barrier.
    """
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": """
view: orders {
  sql_table_name: raw.orders ;;
  dimension: id { type: number sql: ${TABLE}.id ;; }
}
""",
            "views/child.view.lkml": """
view: child {
  extends: [orders]
  dimension: child_id { type: number sql: ${TABLE}.child_id ;; }
}
""",
            "refinements/main_orders.lkml": """
view: +orders {
  dimension: vat_id { type: string sql: ${TABLE}.vat_id ;; }
}
""",
            "refinements/sandbox_orders.lkml": """
view: +orders {
  sql_table_name: sandbox.orders ;;
  dimension: sales_tax { type: number sql: ${TABLE}.sales_tax ;; }
}
""",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/child.view.lkml"
include: "/refinements/main_orders.lkml"
explore: child {}
""",
            "models/sandbox.model.lkml": """
include: "/views/orders.view.lkml"
include: "/refinements/sandbox_orders.lkml"
explore: orders {}
""",
        },
    )

    looker._project_parsers = {"my_project": parser}
    looker._all_lookml_models = [
        SimpleNamespace(name="main", explores=[SimpleNamespace(name="child")]),
        SimpleNamespace(name="sandbox", explores=[SimpleNamespace(name="orders")]),
    ]

    records = []
    flushed = False

    def build_data_model(name):
        return data_model(name) if flushed else None

    with (
        patch.object(LookerSource, "register_record_datamodel", return_value=None),
        patch.object(LookerSource, "_get_explore_sql", return_value=None),
        patch.object(LookerSource, "_build_data_model", side_effect=build_data_model),
        patch.object(LookerSource, "get_db_service_prefixes", return_value=[]),
    ):
        for node_entity in (
            explore("child", "main", "child"),
            explore("orders", "sandbox", "orders"),
            DATAMODEL_LINEAGE_SENTINEL,
        ):
            for either in looker.yield_bulk_datamodel(node_entity):
                records.append(either)
                if either.right is not None and isinstance(either.right, Barrier):
                    flushed = True

    barrier_index = next(index for index, either in enumerate(records) if isinstance(either.right, Barrier))
    creates = rights(records, CreateDashboardDataModelRequest)
    created = {request.name.root: request for request in creates}

    assert "main_orders_view" in created, f"created data models: {sorted(created)}"
    assert creates.index(created["main_orders_view"]) < barrier_index
    # `_processed_view_names` is bare-view-name state read only by `yield_standalone_datamodels`,
    # never by `_process_view`: the extends parent is recorded, yet `sandbox`'s own explore of
    # `orders` still emits its model-scoped data model.
    assert "orders" in looker._processed_view_names
    assert "sandbox_orders_view" in created, f"created data models: {sorted(created)}"

    main_orders_columns = {column.name.root for column in created["main_orders_view"].columns}
    assert "vat_id" in main_orders_columns, "the main model's refinement must be applied"
    assert "sales_tax" not in main_orders_columns, "the sandbox model's refinement must not leak"

    parent = looker._views_cache["main_orders_view"]
    child = looker._views_cache["main_child_view"]
    edges = [
        request
        for request in rights(records, AddLineageRequest)
        if request.edge.fromEntity.id.root == parent.id.root and request.edge.toEntity.id.root == child.id.root
    ]
    assert edges, "main_orders_view -> main_child_view lineage should be emitted"


# ---------------------------------------------------------------------------
# `${view.SQL_TABLE_NAME}` references
# ---------------------------------------------------------------------------


def test_view_reference_resolves_the_parent_of_its_own_model(looker, tmp_path):
    """A view in `main` reading `${orders.SQL_TABLE_NAME}` resolves to `main`'s refined orders."""
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": "view: orders { sql_table_name: raw.orders ;; }",
            "refinements/main_orders.lkml": "view: +orders { sql_table_name: main.orders_clean ;; }",
            "refinements/sandbox_orders.lkml": "view: +orders { sql_table_name: sandbox.orders_clean ;; }",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/refinements/main_orders.lkml"
""",
            "models/sandbox.model.lkml": """
include: "/views/orders.view.lkml"
include: "/refinements/sandbox_orders.lkml"
""",
        },
    )
    looker._project_parsers = {"my_project": parser}

    resolved = looker._resolve_view_reference("child", "${orders.SQL_TABLE_NAME}", "my_project", "main")

    assert resolved == ("main.orders_clean", None)


def test_view_reference_resolves_derived_sql_of_its_own_model(looker, tmp_path):
    """The derived-SQL branch of the same reference is model-scoped too."""
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": "view: orders { derived_table: { sql: SELECT 1 ;; } }",
            "refinements/main_orders.lkml": "view: +orders { derived_table: { sql: SELECT id FROM main.raw.orders ;; } }",
            "refinements/sandbox_orders.lkml": "view: +orders { derived_table: { sql: SELECT id FROM sandbox.raw.orders ;; } }",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/refinements/main_orders.lkml"
""",
            "models/sandbox.model.lkml": """
include: "/views/orders.view.lkml"
include: "/refinements/sandbox_orders.lkml"
""",
        },
    )
    looker._project_parsers = {"my_project": parser}

    table_name, derived_sql = looker._resolve_view_reference("child", "${orders.SQL_TABLE_NAME}", "my_project", "main")

    assert table_name is None
    assert derived_sql == "SELECT id FROM main.raw.orders"


# ---------------------------------------------------------------------------
# Same model filename across repositories
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("primary_first", [True, False])
def test_same_model_filename_uses_the_active_repository(tmp_path, primary_first):
    """Both repositories define `main.model.lkml`; the active (primary) project wins."""
    primary = tmp_path / ("a_primary" if primary_first else "z_primary")
    other = tmp_path / ("z_other" if primary_first else "a_other")

    write_files(
        tmp_path,
        {
            f"{primary.name}/main.model.lkml": 'include: "/orders.view.lkml"\nexplore: orders {}\n',
            f"{primary.name}/orders.view.lkml": f"view: orders {{ sql_table_name: {primary.name}.orders ;; }}",
            f"{other.name}/main.model.lkml": 'include: "/orders.view.lkml"\nexplore: orders {}\n',
            f"{other.name}/orders.view.lkml": f"view: orders {{ sql_table_name: {other.name}.orders ;; }}",
        },
    )

    parser = BulkLkmlParser(
        reader=LocalReader(base_path=primary),
        additional_readers=[LocalReader(base_path=other)],
    )

    assert parser.find_view("orders", model_name="main").sql_table_name == f"{primary.name}.orders"


def test_model_file_falls_back_to_an_additional_repository(tmp_path):
    """A model defined only in an additional repository still resolves."""
    write_files(
        tmp_path,
        {
            "primary/views/orders.view.lkml": "view: orders { sql_table_name: raw.orders ;; }",
            "other/main.model.lkml": 'include: "/views/orders.view.lkml"\nexplore: orders {}\n',
        },
    )

    parser = BulkLkmlParser(
        reader=LocalReader(base_path=tmp_path / "primary"),
        additional_readers=[LocalReader(base_path=tmp_path / "other")],
    )

    assert parser.find_view("orders", model_name="main").sql_table_name == "raw.orders"


# ---------------------------------------------------------------------------
# View name colliding with the parent data model name
# ---------------------------------------------------------------------------


def test_extends_lineage_ignores_other_model_view_named_like_the_parent_datamodel(looker):
    """`sandbox` declares a view literally named `main_orders_view`.

    Its data model is cached under that bare view name, but the `main` child's edge must
    still point at the catalog entity for `main.orders`.
    """
    main_parent = data_model("main_orders_view")
    sandbox_view = data_model("sandbox_main_orders_view_view")
    child = data_model("main_child_view")

    # What `_resolve_pending_datamodels` leaves behind when the sandbox view is resolved last.
    looker._views_cache["sandbox_main_orders_view_view"] = sandbox_view
    looker._views_cache["main_orders_view"] = sandbox_view
    looker._view_data_model = child

    explore_ref = SimpleNamespace(model_name="main", name="child", project_name="my_project")
    view = LookMlView(name="child", extends__all=[["orders"]], measures=[], dimensions=[])

    with (
        patch.object(LookerSource, "get_db_service_prefixes", return_value=[]),
        patch.object(LookerSource, "_build_data_model", return_value=main_parent),
    ):
        results = list(looker.add_view_lineage(view, explore_ref))

    lineage = [result.right for result in results if isinstance(result.right, AddLineageRequest)]
    assert len(lineage) == 1
    assert lineage[0].edge.fromEntity.id.root == main_parent.id.root
    assert lineage[0].edge.toEntity.id.root == child.id.root


# ---------------------------------------------------------------------------
# The standalone pass must not re-emit an `extends` parent the explore pass created
# ---------------------------------------------------------------------------


def test_extends_only_parent_is_emitted_once_across_explores_and_standalone_pass(looker, tmp_path):
    """`_processed_view_names` (bare view names) only gates `yield_standalone_datamodels`.

    `main` explores only `child`, so `orders` is emitted as `main_orders_view` by
    `_yield_extends_parent_datamodels`. Recording the bare view name is what keeps the
    standalone pass, which runs at the data-model lineage sentinel, from yielding a second
    `main_orders_view` for the same view.
    """
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": "view: orders { sql_table_name: raw.orders ;; }",
            "views/child.view.lkml": "view: child { extends: [orders] }",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/child.view.lkml"
explore: child {}
""",
        },
    )

    looker._project_parsers = {"my_project": parser}
    looker._all_lookml_models = [SimpleNamespace(name="main", explores=[SimpleNamespace(name="child")])]
    # The parse above populates the parser's view cache, as it would after the Barrier flush.
    assert parser.find_view("orders", model_name="main") is not None

    records = []
    flushed = False

    def build_data_model(name):
        return data_model(name) if flushed else None

    with (
        patch.object(LookerSource, "register_record_datamodel", return_value=None),
        patch.object(LookerSource, "_get_explore_sql", return_value=None),
        patch.object(LookerSource, "_build_data_model", side_effect=build_data_model),
        patch.object(LookerSource, "get_db_service_prefixes", return_value=[]),
    ):
        for node_entity in (explore("child", "main", "child"), DATAMODEL_LINEAGE_SENTINEL):
            for either in looker.yield_bulk_datamodel(node_entity):
                records.append(either)
                if either.right is not None and isinstance(either.right, Barrier):
                    flushed = True

    created_names = [request.name.root for request in rights(records, CreateDashboardDataModelRequest)]

    assert "orders" in looker._processed_view_names
    assert created_names.count("main_orders_view") == 1, f"created data models: {created_names}"
    assert created_names.count("main_child_view") == 1, f"created data models: {created_names}"


def _extends_only_project(tmp_path):
    return parse(
        tmp_path,
        {
            "views/orders.view.lkml": "view: orders { sql_table_name: raw.orders ;; }",
            "views/child.view.lkml": "view: child { extends: [orders] }",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/child.view.lkml"
explore: child {}
""",
        },
    )


def _sweep_explore_and_lineage(looker, parser, extra_patches=()):
    looker._project_parsers = {"my_project": parser}
    looker._all_lookml_models = [SimpleNamespace(name="main", explores=[SimpleNamespace(name="child")])]
    assert parser.find_view("orders", model_name="main") is not None

    records = []
    flushed = False

    def build_data_model(name):
        return data_model(name) if flushed else None

    with (
        ExitStack() as stack,
        patch.object(LookerSource, "register_record_datamodel", return_value=None),
        patch.object(LookerSource, "_get_explore_sql", return_value=None),
        patch.object(LookerSource, "_build_data_model", side_effect=build_data_model),
        patch.object(LookerSource, "get_db_service_prefixes", return_value=[]),
    ):
        for extra in extra_patches:
            stack.enter_context(extra)
        for node_entity in (explore("child", "main", "child"), DATAMODEL_LINEAGE_SENTINEL):
            for either in looker.yield_bulk_datamodel(node_entity):
                records.append(either)
                if either.right is not None and isinstance(either.right, Barrier):
                    flushed = True
    return records


def test_extends_parent_is_queued_for_standalone_lineage(looker, tmp_path):
    """An `extends`-only parent keeps its table/`extends` lineage even though the standalone
    pass no longer emits its data model."""
    queued = []
    original = LookerSource._add_standalone_view_lineage

    def spy(self, view, project_name, model_name):
        queued.append((view.name, model_name))
        yield from original(self, view, project_name, model_name)

    table = Table(
        id=uuid.uuid4(),
        name="orders",
        databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema"),
        columns=[Column(name="id", dataType=DataType.BIGINT)],
    )

    parser = _extends_only_project(tmp_path)
    records = _sweep_explore_and_lineage(
        looker,
        parser,
        extra_patches=(
            patch.object(LookerSource, "_add_standalone_view_lineage", spy),
            patch.object(LookerSource, "get_db_service_prefixes", return_value=["svc.db"]),
            patch.object(LookerSource, "_get_db_dialect", return_value=Dialect.ANSI),
            patch.object(LookerSource, "_resolve_source_tables", return_value=[table]),
        ),
    )

    assert ("orders", "main") in queued
    parent = looker._views_cache["main_orders_view"]
    lineage = rights(records, AddLineageRequest)
    assert any(
        request.edge.fromEntity.id.root == table.id.root and request.edge.toEntity.id.root == parent.id.root
        for request in lineage
    ), f"emitted lineage: {lineage}"


def test_extends_parent_honours_data_model_filter_pattern(looker, tmp_path):
    """A filtered-out parent view must not be published through the `extends` path."""
    looker.source_config.dataModelFilterPattern = FilterPattern(excludes=["^orders$"])

    records = _sweep_explore_and_lineage(looker, _extends_only_project(tmp_path))
    created_names = [request.name.root for request in rights(records, CreateDashboardDataModelRequest)]

    assert "main_orders_view" not in created_names, f"created data models: {created_names}"
    assert "main_child_view" in created_names, f"created data models: {created_names}"


def test_views_cache_is_bounded(looker):
    """`_views_cache` must be an LRU cache with an explicit cap (AGENTS.md: no uncapped dict caches).

    Model-scoped view data models are cached per (model, view) pair, so the dict grew with the
    size of the Looker instance instead of evicting old entries.
    """
    assert isinstance(looker._views_cache, LRUCache)
    assert looker._views_cache.maxsize == VIEWS_CACHE_MAXSIZE

    model = data_model("main_orders_view")
    for index in range(VIEWS_CACHE_MAXSIZE + 10):
        looker._views_cache[f"model_{index}_orders_view"] = model

    assert len(looker._views_cache) == VIEWS_CACHE_MAXSIZE
    assert "model_0_orders_view" not in looker._views_cache
    assert "model_10_orders_view" in looker._views_cache
