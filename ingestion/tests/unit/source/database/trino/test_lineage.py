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
"""Regression tests for Trino cross-database lineage (Issues #27419, #34279 and #41937)."""

from unittest.mock import MagicMock, patch

import pytest

from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.source.database.trino.lineage import TrinoLineageSource


class TrinoLineageSourceTestDouble(TrinoLineageSource):
    """Minimal Trino lineage source for unit testing."""

    def __init__(self, metadata):
        self.metadata = metadata
        self.config = MagicMock()
        self.config.serviceName = "repro_trino"
        self.source_config = MagicMock()
        self.source_config.crossDatabaseServiceNames = ["repro_postgres"]


def _mock_column(column_name):
    column = MagicMock()
    column.name.root = column_name
    column.children = None
    return column


def test_check_same_table_is_case_insensitive_for_names_and_columns():
    """Issue #27419: table and column comparisons should ignore case."""
    metadata = MagicMock()
    lineage_source = TrinoLineageSourceTestDouble(metadata)

    source_table = MagicMock()
    source_table.name.root = "CUSTOMER"
    source_table.columns = [_mock_column("ID"), _mock_column("NAME")]

    target_table = MagicMock()
    target_table.name.root = "customer"
    target_table.columns = [_mock_column("id"), _mock_column("name")]

    assert lineage_source.check_same_table(source_table, target_table)


@pytest.mark.parametrize("mismatch_first", [True, False], ids=["mismatch-first", "match-first"])
def test_yield_cross_database_lineage_finds_uppercase_source_table(mismatch_first):
    """Resolve the uppercase source only for the catalog with matching columns, in either order."""
    metadata = MagicMock()

    trino_database = MagicMock()
    trino_database.fullyQualifiedName.root = "repro_trino.postgres"

    other_database = MagicMock()
    other_database.fullyQualifiedName.root = "repro_trino.other"
    other_table = MagicMock()
    other_table.fullyQualifiedName.root = "repro_trino.other.source_schema.customer"
    other_table.name.root = "customer"
    other_table.databaseSchema.name = "source_schema"
    other_table.columns = [_mock_column("id")]

    source_database = MagicMock()
    source_database.fullyQualifiedName.root = "repro_postgres.source_db"

    source_schema = MagicMock()
    source_schema.name.root = "SOURCE_SCHEMA"
    source_schema.fullyQualifiedName.root = "repro_postgres.source_db.SOURCE_SCHEMA"

    trino_table = MagicMock()
    trino_table.id.root = "11111111-1111-1111-1111-111111111111"
    trino_table.fullyQualifiedName.root = "repro_trino.postgres.source_schema.customer"
    trino_table.name.root = "customer"
    trino_table.databaseSchema.name = "source_schema"
    trino_table.databaseSchema.fullyQualifiedName.root = "repro_trino.postgres.source_schema"
    trino_table.columns = [_mock_column("id"), _mock_column("name")]

    source_table = MagicMock()
    source_table.id.root = "22222222-2222-2222-2222-222222222222"
    source_table.fullyQualifiedName.root = "repro_postgres.source_db.SOURCE_SCHEMA.CUSTOMER"
    source_table.name.root = "CUSTOMER"
    source_table.databaseSchema.name.root = "SOURCE_SCHEMA"
    source_table.databaseSchema.fullyQualifiedName.root = "repro_postgres.source_db.SOURCE_SCHEMA"
    source_table.columns = [_mock_column("id"), _mock_column("name")]

    for table in (source_table, trino_table, other_table):
        for column in table.columns:
            column.fullyQualifiedName.root = f"{table.fullyQualifiedName.root}.{column.name.root}"

    def list_all_entities_side_effect(entity, params=None, **_kwargs):
        if entity is Database and params == {"service": "repro_trino"}:
            return [other_database, trino_database] if mismatch_first else [trino_database, other_database]
        if entity is Table and params == {"database": "repro_trino.other"}:
            return [other_table]
        if entity is Database and params == {"service": "repro_postgres"}:
            return [source_database]
        if entity is Table and params == {"database": "repro_trino.postgres"}:
            return [trino_table]
        return []

    metadata.list_all_entities.side_effect = list_all_entities_side_effect
    metadata.get_by_name.return_value = None

    lineage_source = TrinoLineageSourceTestDouble(metadata)

    with (
        patch(
            "metadata.ingestion.source.database.trino.lineage.fqn.search_database_schema_from_es",
            return_value=[source_schema],
        ) as mock_search_database_schema,
        patch(
            "metadata.ingestion.source.database.trino.lineage.fqn.search_table_from_es",
            return_value=[source_table],
        ) as mock_search_table,
    ):
        result = list(lineage_source.yield_cross_database_lineage())

    assert len(result) == 1
    edge = result[0].right.edge
    assert str(edge.fromEntity.id.root) == source_table.id.root
    assert str(edge.toEntity.id.root) == trino_table.id.root
    assert [str(item.toColumn.root) for item in edge.lineageDetails.columnsLineage] == [
        "repro_trino.postgres.source_schema.customer.id",
        "repro_trino.postgres.source_schema.customer.name",
    ]
    metadata.get_by_name.assert_called_once_with(Table, fqn="repro_postgres.source_db.source_schema.customer")
    mock_search_database_schema.assert_called_once_with(
        metadata=metadata,
        database_name="source_db",
        schema_name="source_schema",
        service_name="repro_postgres",
        fetch_multiple_entities=True,
        fields="fullyQualifiedName,name",
    )
    mock_search_table.assert_called_once_with(
        metadata=metadata,
        database_name="source_db",
        schema_name="SOURCE_SCHEMA",
        service_name="repro_postgres",
        table_name="customer",
        fetch_multiple_entities=True,
        fields="fullyQualifiedName,name,columns,databaseSchema",
    )


def test_get_cross_database_schema_fqn_parses_quoted_schema_from_fqn():
    """Issue #27419: parse quoted schema names with dots from table FQNs."""
    metadata = MagicMock()

    trino_table = MagicMock()
    trino_table.databaseSchema = None
    trino_table.fullyQualifiedName.root = 'repro_trino.postgres."source.schema".customer'

    lineage_source = TrinoLineageSourceTestDouble(metadata)

    with patch(
        "metadata.ingestion.source.database.trino.lineage.fqn.search_database_schema_from_es",
        return_value=None,
    ):
        result = lineage_source._get_cross_database_schema_fqn(
            "repro_postgres.source_db",
            trino_table,
            {},
        )

    assert result == 'repro_postgres.source_db."source.schema"'


def _table_stub(schema_name: str | None):
    ref = EntityReference(id="00000000-0000-0000-0000-000000000001", type="databaseSchema", name=schema_name)
    table = MagicMock()
    table.databaseSchema = ref
    table.fullyQualifiedName = None
    return table


@pytest.mark.parametrize("schema_name", ["public", "my_schema", "Purchases"])
def test_plain_str_name_does_not_raise(schema_name):
    """Issue #34279: databaseSchema.name is a plain str and must not raise AttributeError."""
    lineage_source = TrinoLineageSourceTestDouble(MagicMock())
    table = _table_stub(schema_name)
    with patch(
        "metadata.ingestion.source.database.trino.lineage.fqn.search_database_schema_from_es",
        return_value=[],
    ):
        result = lineage_source._get_cross_database_schema_fqn("svc2.db", table, {})
    # Falls back to constructing an FQN, so the schema name must appear in it
    assert result is not None
    assert schema_name.lower() in result.lower()


def test_mapping_entry_returned_verbatim():
    """When the schema name is found in the pre-populated mapping, return its FQN as-is."""
    lineage_source = TrinoLineageSourceTestDouble(MagicMock())
    table = _table_stub("public")
    mapping = {"svc2.db": {"public": "svc2.db.PUBLIC"}}
    with patch(
        "metadata.ingestion.source.database.trino.lineage.fqn.search_database_schema_from_es",
        return_value=[],
    ):
        result = lineage_source._get_cross_database_schema_fqn("svc2.db", table, mapping)
    assert result == "svc2.db.PUBLIC"


def test_none_schema_name_no_fqn_returns_none():
    """When both databaseSchema.name and fullyQualifiedName are absent, return None."""
    lineage_source = TrinoLineageSourceTestDouble(MagicMock())
    table = MagicMock()
    table.databaseSchema = None
    table.fullyQualifiedName = None
    with patch(
        "metadata.ingestion.source.database.trino.lineage.fqn.search_database_schema_from_es",
        return_value=[],
    ):
        result = lineage_source._get_cross_database_schema_fqn("svc2.db", table, {})
    assert result is None


def test_cross_database_lineage_reuses_misses_and_resolves_matches_after_cache_fills(monkeypatch):
    """A cached miss must not prevent a later match in either catalog."""
    monkeypatch.setattr("metadata.ingestion.source.database.trino.lineage.LRU_CACHE_SIZE", 1)
    metadata = MagicMock()
    source = TrinoLineageSourceTestDouble(metadata)
    databases = []
    for name in ("trino.a", "trino.b", "pg.db"):
        database = MagicMock()
        database.fullyQualifiedName.root = name
        databases.append(database)

    target_ids = {
        "trino.a": "11111111-1111-1111-1111-111111111111",
        "trino.b": "22222222-2222-2222-2222-222222222222",
    }

    def list_entities(entity, params):
        if entity is Database:
            return databases[:2] if params["service"] == "repro_trino" else databases[2:]
        tables = []
        for name in ("first", "second"):
            table = MagicMock()
            table.fullyQualifiedName.root = f"{params['database']}.sales.{name}"
            table.databaseSchema.name = "sales"
            table.name.root = name
            table.id.root = target_ids[params["database"]]
            table.columns = []
            tables.append(table)
        return tables

    metadata.list_all_entities.side_effect = list_entities
    source_table = MagicMock()
    source_table.id.root = "33333333-3333-3333-3333-333333333333"
    source_table.name.root = "second"
    source_table.columns = []
    metadata.get_by_name.side_effect = lambda entity, fqn: source_table if fqn == "pg.db.sales.second" else None
    metadata.es_search_from_fqn.return_value = []

    edges = [result.right.edge for result in source.yield_cross_database_lineage()]
    assert [(str(edge.fromEntity.id.root), str(edge.toEntity.id.root)) for edge in edges] == [
        (source_table.id.root, target_id) for target_id in target_ids.values()
    ]
    assert metadata.get_by_name.call_count == 3


@pytest.mark.parametrize(("budget", "lookups"), [(5, 2), (4, 3), (2, 3), (1, 4)])
def test_cross_database_lineage_counts_all_candidate_columns_without_losing_matches(monkeypatch, budget, lookups):
    """Count nested columns and nonmatching candidates. Never cache a partial result."""
    monkeypatch.setattr("metadata.ingestion.source.database.trino.lineage.MAX_CACHED_COLUMNS", budget)
    metadata = MagicMock()
    source = TrinoLineageSourceTestDouble(metadata)
    databases = []
    for name in ("trino.a", "trino.b"):
        database = MagicMock()
        database.fullyQualifiedName.root = name
        databases.append(database)

    def table(database, name, columns):
        item = MagicMock()
        item.name.root = name
        item.fullyQualifiedName.root = f"{database}.sales.{name}"
        item.columns = [_mock_column(column) for column in columns]
        return item

    def list_entities(entity, params):
        if entity is Database:
            return databases
        return [table(params["database"], "orders", ["id"]), table(params["database"], "items", ["id", "sku"])]

    other = table("pg.db", "ORDERS", ["details"])
    other.columns[0].children = [_mock_column("amount")]
    orders = table("pg.db", "Orders", ["id"])
    items = table("pg.db", "Items", ["id", "sku"])
    metadata.list_all_entities.side_effect = list_entities
    with (
        patch.object(source, "get_cross_database_fqn_from_service_names", return_value=["pg.db"]),
        patch.object(
            source,
            "_get_cross_database_table_candidates",
            side_effect=lambda fqn, *_: [other, orders] if fqn.endswith(".orders") else [items],
        ) as lookup,
        patch.object(
            source, "get_cross_database_lineage", side_effect=lambda src, dst: (src, dst.fullyQualifiedName.root)
        ),
    ):
        assert list(source.yield_cross_database_lineage()) == [
            (orders, "trino.a.sales.orders"),
            (items, "trino.a.sales.items"),
            (orders, "trino.b.sales.orders"),
            (items, "trino.b.sales.items"),
        ]
    assert lookup.call_count == lookups


@pytest.mark.parametrize("reverse_hits", [False, True])
def test_cross_database_lineage_skips_ambiguous_matches_in_either_search_order(reverse_hits):
    """Two compatible case variants cannot identify a source, even with another database configured."""
    metadata = MagicMock()
    source = TrinoLineageSourceTestDouble(metadata)
    database = MagicMock()
    database.fullyQualifiedName.root = "trino.b"

    def table(name, table_id):
        return Table(
            id=table_id,
            name=name,
            fullyQualifiedName=f"trino.b.sales.{name}" if name == "orders" else f"pg.db.SALES.{name}",
            columns=[{"name": "id", "dataType": "BIGINT"}],
        )

    target = table("orders", "11111111-1111-1111-1111-111111111111")
    hits = [
        table("Orders", "22222222-2222-2222-2222-222222222222"),
        table("ORDERS", "33333333-3333-3333-3333-333333333333"),
    ]
    metadata.list_all_entities.side_effect = [[database], [target]]
    metadata.get_by_name.return_value = None
    with (
        patch.object(source, "get_cross_database_fqn_from_service_names", return_value=["pg.db", "pg.other"]),
        patch("metadata.ingestion.source.database.trino.lineage.fqn.search_database_schema_from_es", return_value=[]),
        patch(
            "metadata.ingestion.source.database.trino.lineage.fqn.search_table_from_es",
            return_value=hits[::-1] if reverse_hits else hits,
        ) as search,
    ):
        assert list(source.yield_cross_database_lineage()) == []
    metadata.get_by_name.assert_called_once_with(Table, fqn="pg.db.sales.orders")
    search.assert_called_once()
