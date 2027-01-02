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

import networkx as nx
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


def explore(name: str, model_name: str, view_name: str, project_name: str = "my_project") -> LookmlModelExplore:
    return LookmlModelExplore(
        name=name,
        model_name=model_name,
        project_name=project_name,
        view_name=view_name,
        joins=[],
        fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
    )


def table(fqn_name: str) -> Table:
    return Table(
        id=uuid.uuid4(),
        name=fqn_name.rsplit(".", 1)[-1],
        databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema"),
        columns=[Column(name="id", dataType=DataType.BIGINT)],
    )


def sweep(looker, parser, explores, tables=None, dialect=Dialect.ANSI, other_projects=None):
    """Drive the bulk data-model stage the way the workflow does: explores, then the sentinel.

    Data models only become readable once the Barrier has been yielded, as in the sink. Returns the
    yielded records, the index of the Barrier among them, and the catalog of data models by name.
    `tables` maps the source table names the lineage parser can find to their Table entities.
    An explore is `(model, explore, view)`, or `(model, explore, view, project)` for a project in
    `other_projects`, which a view of `my_project` can't read from.
    """
    looker._project_parsers = {"my_project": parser, **(other_projects or {})}
    looker._all_lookml_models = [
        SimpleNamespace(name=model_name, explores=[SimpleNamespace(name=name)]) for model_name, name, *_ in explores
    ]
    catalog: dict[str, DashboardDataModel] = {}
    flushed = False

    def build_data_model(name):
        return catalog.setdefault(name, data_model(name)) if flushed else None

    def resolve_source_tables(source, _prefix):
        return [tables[source]] if tables and source in tables else []

    records = []
    barrier_index = None
    with (
        patch.object(LookerSource, "register_record_datamodel", return_value=None),
        patch.object(LookerSource, "_get_explore_sql", return_value=None),
        patch.object(LookerSource, "_build_data_model", side_effect=build_data_model),
        patch.object(LookerSource, "get_db_service_prefixes", return_value=["svc.db"] if tables else []),
        patch.object(LookerSource, "_get_db_dialect", return_value=dialect),
        patch.object(LookerSource, "_resolve_source_tables", side_effect=resolve_source_tables),
    ):
        for node_entity in (
            *(explore(name, model_name, view_name, *project) for model_name, name, view_name, *project in explores),
            DATAMODEL_LINEAGE_SENTINEL,
        ):
            for either in looker.yield_bulk_datamodel(node_entity):
                if either.right is not None and isinstance(either.right, Barrier):
                    flushed = True
                    barrier_index = len(records)
                records.append(either)

    return records, barrier_index, catalog


def edges(records) -> set[tuple[uuid.UUID, uuid.UUID]]:
    return {
        (request.edge.fromEntity.id.root, request.edge.toEntity.id.root)
        for request in rights(records, AddLineageRequest)
    }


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


def test_extends_chain_explored_only_by_another_model_creates_every_view_and_both_edges(looker, tmp_path):
    """`main` explores only `child`, which extends `middle`, which extends `orders`.

    `sandbox` explores `orders` directly. All three views must still be created for `main`
    (with `main`'s refinement of `orders`) before the Barrier, and both same-model `extends`
    edges, `orders -> middle` and `middle -> child`, must be emitted after it.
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
            "views/middle.view.lkml": """
view: middle {
  extends: [orders]
  dimension: middle_id { type: number sql: ${TABLE}.middle_id ;; }
}
""",
            "views/child.view.lkml": """
view: child {
  extends: [middle]
  dimension: child_id { type: number sql: ${TABLE}.child_id ;; }
}
""",
            "refinements/main_orders.lkml": "view: +orders { dimension: vat_id { type: string sql: ${TABLE}.vat_id ;; } }",
            "refinements/sandbox_orders.lkml": """
view: +orders {
  sql_table_name: sandbox.orders ;;
  dimension: sales_tax { type: number sql: ${TABLE}.sales_tax ;; }
}
""",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/middle.view.lkml"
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

    records, barrier_index, catalog = sweep(
        looker, parser, [("main", "child", "child"), ("sandbox", "orders", "orders")]
    )

    creates = rights(records, CreateDashboardDataModelRequest)
    created = {request.name.root: request for request in creates}
    for name in ("main_orders_view", "main_middle_view", "main_child_view", "sandbox_orders_view"):
        assert name in created, f"created data models: {sorted(created)}"
        assert creates.index(created[name]) < barrier_index, f"{name} must be written before the Barrier"
    assert [request.name.root for request in creates].count("main_orders_view") == 1

    main_orders_columns = {column.name.root for column in created["main_orders_view"].columns}
    assert "vat_id" in main_orders_columns, "the main model's refinement must be applied"
    assert "sales_tax" not in main_orders_columns, "the sandbox model's refinement must not leak"

    emitted = edges(records)
    assert (catalog["main_orders_view"].id.root, catalog["main_middle_view"].id.root) in emitted
    assert (catalog["main_middle_view"].id.root, catalog["main_child_view"].id.root) in emitted
    assert (catalog["sandbox_orders_view"].id.root, catalog["main_middle_view"].id.root) not in emitted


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


ORDERS_REFINEMENTS = {
    # What `orders` reads in each model, and the table the lineage parser finds behind it.
    "table": {
        "base": "view: orders { sql_table_name: raw.orders ;; }",
        "main": "view: +orders { sql_table_name: main.orders_clean ;; }",
        "sandbox": "view: +orders { sql_table_name: sandbox.orders_clean ;; }",
        "tables": {"main": "main.orders_clean", "sandbox": "sandbox.orders_clean"},
    },
    "derived": {
        "base": "view: orders { derived_table: { sql: SELECT id FROM raw.orders ;; } }",
        "main": "view: +orders { derived_table: { sql: SELECT id FROM main.orders_raw ;; } }",
        "sandbox": "view: +orders { derived_table: { sql: SELECT id FROM sandbox.orders_raw ;; } }",
        "tables": {"main": "main.orders_raw", "sandbox": "sandbox.orders_raw"},
    },
}

CHILD_VIEWS = {
    # `sql_table_name` is the whole reference; `derived_table.sql` embeds it in the child's own SQL.
    "sql_table_name": "view: child { sql_table_name: ${orders.SQL_TABLE_NAME} ;; }",
    "derived_table_sql": "view: child { derived_table: { sql: SELECT id FROM ${orders.SQL_TABLE_NAME} ;; } }",
}


@pytest.mark.parametrize("child_kind", CHILD_VIEWS)
@pytest.mark.parametrize("orders_kind", ORDERS_REFINEMENTS)
def test_view_reference_lineage_points_to_the_table_of_its_own_model(looker, tmp_path, orders_kind, child_kind):
    """Both models refine `orders` and `sandbox`, which explores it, is processed last.

    `main.child` reads `${orders.SQL_TABLE_NAME}` either as its whole `sql_table_name` or inside
    its own `derived_table.sql`. Either way its lineage must come from `main`'s `orders` and never
    from the table `sandbox` refines it to, whatever the sandbox pass leaves behind.
    """
    orders = ORDERS_REFINEMENTS[orders_kind]
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": orders["base"],
            "views/child.view.lkml": CHILD_VIEWS[child_kind],
            "refinements/main_orders.lkml": orders["main"],
            "refinements/sandbox_orders.lkml": orders["sandbox"],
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
    tables = {name: table(name) for name in orders["tables"].values()}
    main_table, sandbox_table = (tables[orders["tables"][model]] for model in ("main", "sandbox"))

    records, _, catalog = sweep(
        looker, parser, [("main", "child", "child"), ("sandbox", "orders", "orders")], tables=tables
    )

    emitted = edges(records)
    # The sandbox pass ran, and read the sandbox refinement of `orders`
    assert (sandbox_table.id.root, catalog["sandbox_orders_view"].id.root) in emitted
    assert (main_table.id.root, catalog["main_child_view"].id.root) in emitted, f"emitted lineage: {emitted}"
    assert (sandbox_table.id.root, catalog["main_child_view"].id.root) not in emitted


def test_view_reference_in_derived_sql_reads_a_quoted_table_of_its_own_model(looker, tmp_path):
    """The quoted BigQuery table `main` refines `orders` to is what the child's own SQL reads."""
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": "view: orders { sql_table_name: `raw.orders` ;; }",
            "views/child.view.lkml": "view: child { derived_table: { sql: SELECT id FROM ${orders.SQL_TABLE_NAME} ;; } }",
            "refinements/main_orders.lkml": "view: +orders { sql_table_name: `proj.main.orders` ;; }",
            "refinements/sandbox_orders.lkml": "view: +orders { sql_table_name: `proj.sandbox.orders` ;; }",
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
    tables = {name: table(name) for name in ("proj.main.orders", "proj.sandbox.orders")}

    records, _, catalog = sweep(
        looker,
        parser,
        [("main", "child", "child"), ("sandbox", "orders", "orders")],
        tables=tables,
        dialect=Dialect.BIGQUERY,
    )

    emitted = edges(records)
    assert (tables["proj.sandbox.orders"].id.root, catalog["sandbox_orders_view"].id.root) in emitted
    assert (tables["proj.sandbox.orders"].id.root, catalog["main_child_view"].id.root) not in emitted
    assert (tables["proj.main.orders"].id.root, catalog["main_child_view"].id.root) in emitted, f"emitted: {emitted}"


@pytest.mark.parametrize("sandbox_explores_mid", [False, True])
def test_view_reference_through_an_intermediate_view_reads_the_table_of_its_own_model(
    looker, tmp_path, sandbox_explores_mid
):
    """`main.child` reads `mid`, which reads `orders`; `sandbox`, processed last, refines `orders`.

    The reference inside `mid`'s SQL is read from `main` too, whether or not `sandbox` also explores
    `mid`, which is what leaves `mid` behind in the views parsed so far.
    """
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": "view: orders { sql_table_name: raw.orders ;; }",
            "views/mid.view.lkml": "view: mid { derived_table: { sql: SELECT id FROM ${orders.SQL_TABLE_NAME} ;; } }",
            "views/child.view.lkml": "view: child { derived_table: { sql: SELECT id FROM ${mid.SQL_TABLE_NAME} ;; } }",
            "refinements/main_orders.lkml": "view: +orders { sql_table_name: main.orders_clean ;; }",
            "refinements/sandbox_orders.lkml": "view: +orders { sql_table_name: sandbox.orders_clean ;; }",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/mid.view.lkml"
include: "/views/child.view.lkml"
include: "/refinements/main_orders.lkml"
explore: child {}
""",
            "models/sandbox.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/mid.view.lkml"
include: "/refinements/sandbox_orders.lkml"
explore: orders {}
explore: mid {}
""",
        },
    )
    tables = {name: table(name) for name in ("main.orders_clean", "sandbox.orders_clean")}
    explores = [("main", "child", "child"), ("sandbox", "orders", "orders")]
    if sandbox_explores_mid:
        explores.append(("sandbox", "mid", "mid"))

    records, _, catalog = sweep(looker, parser, explores, tables=tables)

    emitted = edges(records)
    assert (tables["sandbox.orders_clean"].id.root, catalog["sandbox_orders_view"].id.root) in emitted
    assert (tables["sandbox.orders_clean"].id.root, catalog["main_child_view"].id.root) not in emitted
    assert (tables["main.orders_clean"].id.root, catalog["main_child_view"].id.root) in emitted, f"emitted: {emitted}"


def test_derived_references_that_loop_are_left_unresolved(looker, tmp_path):
    """`a` and `b` read each other: the reference is not expanded forever, and stays as written."""
    looker._project_parsers = {
        "my_project": parse(
            tmp_path,
            {
                "views/a.view.lkml": "view: a { derived_table: { sql: SELECT 1 FROM ${b.SQL_TABLE_NAME} ;; } }",
                "views/b.view.lkml": "view: b { derived_table: { sql: SELECT 1 FROM ${a.SQL_TABLE_NAME} ;; } }",
                "models/main.model.lkml": 'include: "/views/*.view.lkml"\nexplore: a {}\n',
            },
        )
    }
    sql = "SELECT id FROM ${a.SQL_TABLE_NAME}"

    with patch.object(
        LookerSource, "_resolve_view_reference", autospec=True, side_effect=LookerSource._resolve_view_reference
    ) as resolve:
        replaced = looker.replace_derived_references(sql, "child", "my_project", "main")

    assert replaced == sql
    assert resolve.call_count == 2, "each view of the loop is expanded once"


@pytest.mark.parametrize("view_name", ["child", "a"], ids=["loop", "self_reference"])
def test_references_to_a_view_the_model_defines_but_cannot_expand_ignore_the_views_parsed_so_far(
    looker, tmp_path, view_name
):
    """`a` and `b` read each other, so `${a.SQL_TABLE_NAME}` has no SQL in `main`, whoever reads it.

    Another model parsed its own `a`; that is not what `main` reads, so the reference stays as written.
    """
    looker._project_parsers = {
        "my_project": parse(
            tmp_path,
            {
                "views/a.view.lkml": "view: a { derived_table: { sql: SELECT 1 FROM ${b.SQL_TABLE_NAME} ;; } }",
                "views/b.view.lkml": "view: b { derived_table: { sql: SELECT 1 FROM ${a.SQL_TABLE_NAME} ;; } }",
                "models/main.model.lkml": 'include: "/views/*.view.lkml"\nexplore: a {}\n',
            },
        )
    }
    looker._parsed_views["a"] = "SELECT 1 FROM sandbox.a_table"
    sql = "SELECT id FROM ${a.SQL_TABLE_NAME}"

    assert looker.replace_derived_references(sql, view_name, "my_project", "main") == sql


def test_reference_to_a_view_the_model_does_not_define_reads_the_views_parsed_so_far(looker, tmp_path):
    """A view of an imported project that isn't configured can't be read from `main`: it waits for its parse."""
    looker._project_parsers = {
        "my_project": parse(
            tmp_path,
            {
                "views/child.view.lkml": "view: child { derived_table: { sql: SELECT 1 FROM ${imported.SQL_TABLE_NAME} ;; } }",
                "models/main.model.lkml": 'include: "/views/*.view.lkml"\nexplore: child {}\n',
            },
        )
    }
    looker._parsed_views["imported"] = "raw.imported"

    replaced = looker.replace_derived_references(
        "SELECT id FROM ${imported.SQL_TABLE_NAME}", "child", "my_project", "main"
    )

    assert replaced == "SELECT id FROM (raw.imported)"


def test_view_waiting_in_two_models_is_built_from_its_own_models_sql(looker, tmp_path):
    """`child` reads `orders`, which each model refines, and `late`, a view of another project.

    It waits for `late` once per model, with the SQL it read in that model: when `late` is parsed,
    each data model gets the table of its own model's `orders`, not the last one's.
    """
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": "view: orders { sql_table_name: raw.orders ;; }",
            "views/child.view.lkml": "view: child { derived_table: { sql: SELECT id FROM ${orders.SQL_TABLE_NAME} JOIN ${late.SQL_TABLE_NAME} USING (id) ;; } }",
            "refinements/main_orders.lkml": "view: +orders { sql_table_name: main.orders_clean ;; }",
            "refinements/sandbox_orders.lkml": "view: +orders { sql_table_name: sandbox.orders_clean ;; }",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/child.view.lkml"
include: "/refinements/main_orders.lkml"
explore: child {}
""",
            "models/sandbox.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/child.view.lkml"
include: "/refinements/sandbox_orders.lkml"
explore: child {}
""",
        },
    )
    Singleton.clear_all()  # one parser per project
    other_parser = parse(
        tmp_path / "other_project",
        {
            "views/late.view.lkml": "view: late { sql_table_name: raw.late ;; }",
            "models/other.model.lkml": 'include: "/views/late.view.lkml"\nexplore: late {}\n',
        },
    )
    tables = {name: table(name) for name in ("main.orders_clean", "sandbox.orders_clean", "raw.late")}

    records, _, catalog = sweep(
        looker,
        parser,
        [("main", "child", "child"), ("sandbox", "child", "child"), ("other", "late", "late", "other_project")],
        tables=tables,
        other_projects={"other_project": other_parser},
    )

    emitted = edges(records)
    main_child, sandbox_child = (catalog[f"{model}_child_view"].id.root for model in ("main", "sandbox"))
    assert (tables["main.orders_clean"].id.root, main_child) in emitted, f"emitted lineage: {emitted}"
    assert (tables["sandbox.orders_clean"].id.root, sandbox_child) in emitted, f"emitted lineage: {emitted}"
    assert (tables["sandbox.orders_clean"].id.root, main_child) not in emitted
    assert (tables["main.orders_clean"].id.root, sandbox_child) not in emitted
    assert looker._unparsed_views == {}


def test_view_waiting_in_two_models_is_retried_for_the_model_still_waiting(looker, tmp_path):
    """`child` reads `orders`, which `main` refines to read `late_a` and `sandbox` to read `late_b`.

    Both views are of another project, parsed one after the other: `child` is built for `main` when
    `late_a` is parsed, and for `sandbox`, which is still waiting then, when `late_b` is.
    """
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": "view: orders { derived_table: { sql: SELECT 1 ;; } }",
            "views/child.view.lkml": "view: child { derived_table: { sql: SELECT id FROM ${orders.SQL_TABLE_NAME} ;; } }",
            "refinements/main_orders.lkml": "view: +orders { derived_table: { sql: SELECT id FROM ${late_a.SQL_TABLE_NAME} ;; } }",
            "refinements/sandbox_orders.lkml": "view: +orders { derived_table: { sql: SELECT id FROM ${late_b.SQL_TABLE_NAME} ;; } }",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/child.view.lkml"
include: "/refinements/main_orders.lkml"
explore: child {}
""",
            "models/sandbox.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/child.view.lkml"
include: "/refinements/sandbox_orders.lkml"
explore: child {}
""",
        },
    )
    Singleton.clear_all()  # one parser per project
    other_parser = parse(
        tmp_path / "other_project",
        {
            "views/late_a.view.lkml": "view: late_a { sql_table_name: raw.late_a ;; }",
            "views/late_b.view.lkml": "view: late_b { sql_table_name: raw.late_b ;; }",
            "models/other.model.lkml": 'include: "/views/*.view.lkml"\nexplore: late_a {}\nexplore: late_b {}\n',
        },
    )
    tables = {name: table(name) for name in ("raw.late_a", "raw.late_b")}

    records, _, catalog = sweep(
        looker,
        parser,
        [
            ("main", "child", "child"),
            ("sandbox", "child", "child"),
            ("other", "late_a", "late_a", "other_project"),
            ("other", "late_b", "late_b", "other_project"),
        ],
        tables=tables,
        other_projects={"other_project": other_parser},
    )

    emitted = edges(records)
    assert (tables["raw.late_a"].id.root, catalog["main_child_view"].id.root) in emitted, f"emitted: {emitted}"
    assert (tables["raw.late_b"].id.root, catalog["sandbox_child_view"].id.root) in emitted, f"emitted: {emitted}"
    assert (tables["raw.late_b"].id.root, catalog["main_child_view"].id.root) not in emitted
    assert (tables["raw.late_a"].id.root, catalog["sandbox_child_view"].id.root) not in emitted
    assert looker._unparsed_views == {}


def test_view_reading_a_view_that_waits_on_another_project_gets_its_lineage_once_it_is_parsed(looker, tmp_path):
    """`main.child` reads `mid`, which reads `late`, a view of another project.

    `mid` has nothing to read until `late` is parsed. That is not a reason to read another model's `mid`
    (see above), but `child` must not lose its lineage either: the retry reads `mid` again from `main`.
    """
    parser = parse(
        tmp_path,
        {
            "views/mid.view.lkml": "view: mid { derived_table: { sql: SELECT id FROM ${late.SQL_TABLE_NAME} ;; } }",
            "views/child.view.lkml": "view: child { derived_table: { sql: SELECT id FROM ${mid.SQL_TABLE_NAME} ;; } }",
            "models/main.model.lkml": """
include: "/views/mid.view.lkml"
include: "/views/child.view.lkml"
explore: child {}
""",
        },
    )
    Singleton.clear_all()  # one parser per project
    other_parser = parse(
        tmp_path / "other_project",
        {
            "views/late.view.lkml": "view: late { sql_table_name: raw.late ;; }",
            "models/other.model.lkml": 'include: "/views/late.view.lkml"\nexplore: late {}\n',
        },
    )
    late_table = table("raw.late")

    records, _, catalog = sweep(
        looker,
        parser,
        [("main", "child", "child"), ("other", "late", "late", "other_project")],
        tables={"raw.late": late_table},
        other_projects={"other_project": other_parser},
    )

    assert (late_table.id.root, catalog["main_child_view"].id.root) in edges(records)
    assert looker._unparsed_views == {}


@pytest.mark.parametrize("sandbox_first", [False, True], ids=["main_first", "sandbox_first"])
def test_views_waiting_on_each_other_in_opposite_directions_in_two_models_stay_acyclic(looker, tmp_path, sandbox_first):
    """`main.a` waits on `main.b`, and `sandbox.b` waits on `sandbox.a`.

    The two chains are independent, but `a` and `b` are the same bare names in both models. A dependency
    graph keyed by view name alone reads them as the loop `a -> b -> a`, which cannot be sorted, so no
    view of either model would get its lineage. Each chain ends in a view of another project, parsed
    after both, and then builds for its own model only.
    """
    parser = parse(
        tmp_path,
        {
            "views/a.view.lkml": "view: a { derived_table: { sql: SELECT 1 ;; } }",
            "views/b.view.lkml": "view: b { derived_table: { sql: SELECT 1 ;; } }",
            "refinements/main.lkml": """
view: +a { derived_table: { sql: SELECT id FROM ${b.SQL_TABLE_NAME} ;; } }
view: +b { derived_table: { sql: SELECT id FROM ${late_main.SQL_TABLE_NAME} ;; } }
""",
            "refinements/sandbox.lkml": """
view: +b { derived_table: { sql: SELECT id FROM ${a.SQL_TABLE_NAME} ;; } }
view: +a { derived_table: { sql: SELECT id FROM ${late_sandbox.SQL_TABLE_NAME} ;; } }
""",
            "models/main.model.lkml": """
include: "/views/*.view.lkml"
include: "/refinements/main.lkml"
explore: a {}
explore: b {}
""",
            "models/sandbox.model.lkml": """
include: "/views/*.view.lkml"
include: "/refinements/sandbox.lkml"
explore: a {}
explore: b {}
""",
        },
    )
    Singleton.clear_all()  # one parser per project
    other_parser = parse(
        tmp_path / "other_project",
        {
            "views/late_main.view.lkml": "view: late_main { sql_table_name: raw.late_main ;; }",
            "views/late_sandbox.view.lkml": "view: late_sandbox { sql_table_name: raw.late_sandbox ;; }",
            "models/other.model.lkml": 'include: "/views/*.view.lkml"\nexplore: late_main {}\nexplore: late_sandbox {}\n',
        },
    )
    tables = {name: table(name) for name in ("raw.late_main", "raw.late_sandbox")}
    models = ["sandbox", "main"] if sandbox_first else ["main", "sandbox"]

    records, _, catalog = sweep(
        looker,
        parser,
        [(model, view, view) for model in models for view in ("a", "b")]
        + [
            ("other", "late_main", "late_main", "other_project"),
            ("other", "late_sandbox", "late_sandbox", "other_project"),
        ],
        tables=tables,
        other_projects={"other_project": other_parser},
    )

    errors = [either.left.error for either in records if either.left is not None]
    assert not errors, errors
    emitted = edges(records)
    for model, other_model in (("main", "sandbox"), ("sandbox", "main")):
        for view in ("a", "b"):
            data_model_id = catalog[f"{model}_{view}_view"].id.root
            assert (tables[f"raw.late_{model}"].id.root, data_model_id) in emitted, f"{model}.{view}: {emitted}"
            assert (tables[f"raw.late_{other_model}"].id.root, data_model_id) not in emitted, (
                f"{model}.{view}: {emitted}"
            )
    assert looker._unparsed_views == {}
    assert nx.is_directed_acyclic_graph(looker._derived_dependencies)


def test_views_reading_each_other_in_a_loop_do_not_stop_another_models_chain(looker, tmp_path):
    """`main.a` and `main.b` read each other, so neither can ever be built. `sandbox.c`, which waits on a view
    of another project, is no part of that loop, and still gets its lineage once that view is parsed."""
    parser = parse(
        tmp_path,
        {
            "views/a.view.lkml": "view: a { derived_table: { sql: SELECT 1 ;; } }",
            "views/b.view.lkml": "view: b { derived_table: { sql: SELECT 1 ;; } }",
            "views/c.view.lkml": "view: c { derived_table: { sql: SELECT 1 ;; } }",
            "refinements/main.lkml": """
view: +a { derived_table: { sql: SELECT id FROM ${b.SQL_TABLE_NAME} ;; } }
view: +b { derived_table: { sql: SELECT id FROM ${a.SQL_TABLE_NAME} ;; } }
""",
            "refinements/sandbox.lkml": "view: +c { derived_table: { sql: SELECT id FROM ${late.SQL_TABLE_NAME} ;; } }",
            "models/main.model.lkml": """
include: "/views/*.view.lkml"
include: "/refinements/main.lkml"
explore: a {}
explore: b {}
""",
            "models/sandbox.model.lkml": """
include: "/views/*.view.lkml"
include: "/refinements/sandbox.lkml"
explore: c {}
""",
        },
    )
    Singleton.clear_all()  # one parser per project
    other_parser = parse(
        tmp_path / "other_project",
        {
            "views/late.view.lkml": "view: late { sql_table_name: raw.late ;; }",
            "models/other.model.lkml": 'include: "/views/late.view.lkml"\nexplore: late {}\n',
        },
    )
    late_table = table("raw.late")

    records, _, catalog = sweep(
        looker,
        parser,
        [("main", "a", "a"), ("main", "b", "b"), ("sandbox", "c", "c"), ("other", "late", "late", "other_project")],
        tables={"raw.late": late_table},
        other_projects={"other_project": other_parser},
    )

    errors = [either.left.error for either in records if either.left is not None]
    assert not errors, errors
    assert (late_table.id.root, catalog["sandbox_c_view"].id.root) in edges(records)
    assert set(looker._unparsed_views) == {("main", "a"), ("main", "b")}


@pytest.mark.parametrize("sandbox_first", [True, False], ids=["sandbox_first", "main_first"])
def test_reference_to_a_view_the_model_cannot_read_never_takes_another_models_view(looker, tmp_path, sandbox_first):
    """`main.orders` reads a view defined nowhere, so `main.child` has nothing to read from it.

    `sandbox` refines `orders` to a SQL of its own, which leaves `orders` in the views parsed so far.
    `child` must not read that one: `main` includes `orders`, so it is `main`'s `orders` that counts,
    whether `child` is processed after `sandbox` (the reference is read at once) or before it (the
    view waits, and is retried once `sandbox` has parsed `orders`).
    """
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": "view: orders { derived_table: { sql: SELECT id FROM ${missing.SQL_TABLE_NAME} ;; } }",
            "views/child.view.lkml": "view: child { derived_table: { sql: SELECT id FROM ${orders.SQL_TABLE_NAME} ;; } }",
            "refinements/sandbox_orders.lkml": "view: +orders { derived_table: { sql: SELECT id FROM sandbox.orders_raw ;; } }",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/child.view.lkml"
explore: child {}
""",
            "models/sandbox.model.lkml": """
include: "/views/orders.view.lkml"
include: "/refinements/sandbox_orders.lkml"
explore: orders {}
""",
        },
    )
    sandbox_table = table("sandbox.orders_raw")
    explores = [("main", "child", "child"), ("sandbox", "orders", "orders")]
    if sandbox_first:
        explores.reverse()

    records, _, catalog = sweep(looker, parser, explores, tables={"sandbox.orders_raw": sandbox_table})

    emitted = edges(records)
    # The sandbox pass ran, and read its own refinement of `orders`
    assert (sandbox_table.id.root, catalog["sandbox_orders_view"].id.root) in emitted
    assert (sandbox_table.id.root, catalog["main_child_view"].id.root) not in emitted, f"emitted lineage: {emitted}"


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


def test_extends_does_not_link_another_models_data_model_named_like_the_extended_view(looker):
    """`sandbox.child` extends a view literally named `main_orders_view`, which `sandbox` never resolved.

    `main`'s `orders` data model has that very name and sits under that bare key, but it belongs
    to another model: no edge is better than one from `main`'s `orders`.
    """
    main_parent = data_model("main_orders_view")
    child = data_model("sandbox_child_view")
    looker._views_cache["main_orders_view"] = main_parent
    looker._view_data_model = child

    explore_ref = SimpleNamespace(model_name="sandbox", name="child", project_name="my_project")
    view = LookMlView(name="child", extends__all=[["main_orders_view"]], measures=[], dimensions=[])

    with (
        patch.object(LookerSource, "get_db_service_prefixes", return_value=[]),
        patch.object(LookerSource, "_build_data_model", return_value=None),
    ):
        results = list(looker.add_view_lineage(view, explore_ref))

    assert [result.right for result in results if isinstance(result.right, AddLineageRequest)] == []


def test_extends_edge_points_to_the_catalog_parent_when_another_model_view_is_named_like_it(looker, tmp_path):
    """End to end: `sandbox` has a LookML view literally named `main_orders_view` and is resolved last.

    `_views_cache` ends up with the sandbox view under `main_orders_view`, the key of `main`'s own
    `orders` data model. `main.child extends orders` must still be linked to `main_orders_view`.
    """
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": "view: orders { sql_table_name: raw.orders ;; }",
            "views/child.view.lkml": "view: child { extends: [orders] }",
            "views/main_orders_view.view.lkml": "view: main_orders_view { sql_table_name: sandbox.lookalike ;; }",
            "models/main.model.lkml": """
include: "/views/orders.view.lkml"
include: "/views/child.view.lkml"
explore: child {}
""",
            "models/sandbox.model.lkml": """
include: "/views/main_orders_view.view.lkml"
explore: main_orders_view {}
""",
        },
    )

    records, _, catalog = sweep(
        looker, parser, [("main", "child", "child"), ("sandbox", "main_orders_view", "main_orders_view")]
    )

    created = {request.name.root for request in rights(records, CreateDashboardDataModelRequest)}
    assert {"main_orders_view", "sandbox_main_orders_view_view"} <= created, f"created data models: {sorted(created)}"

    emitted = edges(records)
    assert (catalog["main_orders_view"].id.root, catalog["main_child_view"].id.root) in emitted
    assert (catalog["sandbox_main_orders_view_view"].id.root, catalog["main_child_view"].id.root) not in emitted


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

    def spy(self, view, project_name, model_name, explore_name=None):
        queued.append((view.name, model_name, explore_name))
        yield from original(self, view, project_name, model_name, explore_name)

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

    # Read in the explore of the child that reaches it
    assert ("orders", "main", "child") in queued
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


EXPLORE_BRANCHING_PARENT = """
view: orders {
  sql_table_name:
    {% if _explore._name == 'orders' %} raw.{{ _model._name }}_orders_direct
    {% elsif _explore._name == 'child' %} raw.{{ _model._name }}_orders_via_child
    {% else %} raw.{{ _model._name }}_orders_default
    {% endif %} ;;
}
"""


@pytest.mark.parametrize(
    "order",
    [
        [("main", "orders"), ("main", "child"), ("sandbox", "orders"), ("sandbox", "child")],
        [("main", "child"), ("main", "orders"), ("sandbox", "child"), ("sandbox", "orders")],
        [("sandbox", "child"), ("sandbox", "orders"), ("main", "orders"), ("main", "child")],
        [("sandbox", "orders"), ("main", "child"), ("sandbox", "child"), ("main", "orders")],
    ],
    ids=["parent_first", "child_first", "sandbox_first", "interleaved"],
)
def test_parent_emits_the_same_upstream_edges_whatever_order_its_explores_are_processed_in(looker, tmp_path, order):
    """The parent's `sql_table_name` branches on `_explore._name`, and `orders` is explored directly and
    reached by `child` through `extends`, in two models.

    A view's data model gets the tables of every explore using it, so the parent reads the table of its
    own explore and the table of the child's: the same two, whichever is processed first. The table
    of no explore at all (`_default`) is never one of them.
    """
    parser = parse(
        tmp_path,
        {
            "views/orders.view.lkml": EXPLORE_BRANCHING_PARENT,
            "views/child.view.lkml": "view: child { extends: [orders] }",
            "models/main.model.lkml": 'include: "/views/*.view.lkml"\nexplore: orders {}\nexplore: child {}\n',
            "models/sandbox.model.lkml": 'include: "/views/*.view.lkml"\nexplore: orders {}\nexplore: child {}\n',
        },
    )
    tables = {
        f"raw.{model}_orders_{branch}": table(f"raw.{model}_orders_{branch}")
        for model in ("main", "sandbox")
        for branch in ("direct", "via_child", "default")
    }

    records, _, catalog = sweep(looker, parser, [(model, name, name) for model, name in order], tables=tables)

    errors = [either.left.error for either in records if either.left is not None]
    assert not errors, errors
    emitted = edges(records)
    for model in ("main", "sandbox"):
        parent_id = catalog[f"{model}_orders_view"].id.root
        upstream = {name for name, source in tables.items() if (source.id.root, parent_id) in emitted}
        assert upstream == {f"raw.{model}_orders_direct", f"raw.{model}_orders_via_child"}


@pytest.mark.parametrize("child_first", [False, True], ids=["parent_first", "child_first"])
def test_waiting_parent_is_retried_in_the_explore_each_use_was_read_in(looker, tmp_path, child_first):
    """`orders` reads `base`, whose table branches on `_explore._name`, and `late`, a view of another
    project parsed after both explores, so `orders` waits.

    It waits once for its own explore and once for the child's, and each use keeps the table of `base`
    it read, so `orders` reads the same tables whichever explore is processed first.
    """
    parser = parse(
        tmp_path,
        {
            "views/base.view.lkml": """
view: base {
  sql_table_name:
    {% if _explore._name == 'orders' %} raw.base_direct
    {% elsif _explore._name == 'child' %} raw.base_via_child
    {% else %} raw.base_default
    {% endif %} ;;
}
""",
            "views/orders.view.lkml": "view: orders { derived_table: { sql: SELECT id FROM ${base.SQL_TABLE_NAME} JOIN ${late.SQL_TABLE_NAME} USING (id) ;; } }",
            "views/child.view.lkml": "view: child { extends: [orders] }",
            "models/main.model.lkml": 'include: "/views/*.view.lkml"\nexplore: orders {}\nexplore: child {}\n',
        },
    )
    Singleton.clear_all()  # one parser per project
    other_parser = parse(
        tmp_path / "other_project",
        {
            "views/late.view.lkml": "view: late { sql_table_name: raw.late ;; }",
            "models/other.model.lkml": 'include: "/views/late.view.lkml"\nexplore: late {}\n',
        },
    )
    tables = {name: table(name) for name in ("raw.base_direct", "raw.base_via_child", "raw.base_default", "raw.late")}
    explores = [("main", "child", "child"), ("main", "orders", "orders")]

    records, _, catalog = sweep(
        looker,
        parser,
        (explores if child_first else explores[::-1]) + [("other", "late", "late", "other_project")],
        tables=tables,
        other_projects={"other_project": other_parser},
    )

    errors = [either.left.error for either in records if either.left is not None]
    assert not errors, errors
    emitted = edges(records)
    parent_id = catalog["main_orders_view"].id.root
    upstream = {name for name, source in tables.items() if (source.id.root, parent_id) in emitted}
    assert upstream == {"raw.base_direct", "raw.base_via_child", "raw.late"}
    assert looker._unparsed_views == {}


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
