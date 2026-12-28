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
Tests for CommonDbSourceService._prepare_foreign_constraints
"""

import gc
import uuid
import weakref
from unittest.mock import MagicMock, patch

import pytest
from sqlalchemy import create_engine, text
from sqlalchemy.engine import Engine
from sqlalchemy.inspection import inspect
from sqlalchemy.pool import QueuePool

from metadata.generated.schema.entity.data.table import (
    Column,
    Constraint,
    ConstraintType,
    DataType,
    RelationshipType,
    Table,
    TableConstraint,
)
from metadata.ingestion.connections.session import create_and_bind_thread_safe_session
from metadata.ingestion.models.patch_request import (
    ALLOWED_COMMON_PATCH_FIELDS,
    ARRAY_ENTITY_FIELDS,
    RESTRICT_UPDATE_LIST,
    build_patch,
)
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.common_db_source import (
    ColumnAndReferredColumn,
    CommonDbSourceService,
)
from metadata.ingestion.source.database.database_service import DatabaseServiceSource
from metadata.ingestion.source.database.multi_db_source import MultiDBSource


@pytest.fixture
def source():
    """Create a mock CommonDbSourceService with the minimal context needed."""
    mock_source = MagicMock()
    mock_source._prepare_foreign_constraints = CommonDbSourceService._prepare_foreign_constraints.__get__(mock_source)

    context = MagicMock()
    context.database_service = "test_service"
    context.database = "test_db"
    context.foreign_tables = []
    mock_source.context.get.return_value = context
    mock_source.context.get_global.return_value = context

    return mock_source


MOCK_COLUMNS = [
    Column(name="id", dataType=DataType.INT),
    Column(name="order_id", dataType=DataType.INT),
]


class TestPrepareForeignConstraintsReferredSchema:
    """Test referred_schema resolution in _prepare_foreign_constraints."""

    def test_explicit_referred_schema_used_for_cross_schema_fk(self, source):
        """When referred_schema is explicitly set (cross-schema FK),
        it should be used instead of the current schema."""
        mock_referred_table = MagicMock(spec=Table)
        mock_referred_table.columns = MOCK_COLUMNS
        mock_referred_table.tableConstraints = []
        source.metadata.get_by_name.return_value = mock_referred_table

        with (
            patch(
                "metadata.ingestion.source.database.common_db_source.fqn._build",
                return_value="test_service.test_db.other_schema.orders.order_id",
            ),
            patch(
                "metadata.ingestion.source.database.common_db_source.get_relationship_type",
                return_value=None,
            ),
        ):
            result = source._prepare_foreign_constraints(
                supports_database=False,
                column={
                    "referred_schema": "other_schema",
                    "referred_table": "orders",
                    "referred_columns": ["order_id"],
                    "constrained_columns": ["order_id"],
                },
                table_name="line_items",
                schema_name="current_schema",
                db_name="test_db",
                columns=MOCK_COLUMNS,
            )

        source.metadata.get_by_name.assert_called_once_with(
            entity=Table,
            fqn="test_service.test_db.other_schema.orders",
            fields=["tableConstraints"],
        )
        assert result is not None
        assert result.constraintType == ConstraintType.FOREIGN_KEY

    def test_schema_name_fallback_when_referred_schema_is_none(self, source):
        """When referred_schema is None (same-schema FK, e.g. Snowflake),
        it should fall back to schema_name."""
        mock_referred_table = MagicMock(spec=Table)
        mock_referred_table.columns = MOCK_COLUMNS
        mock_referred_table.tableConstraints = []
        source.metadata.get_by_name.return_value = mock_referred_table

        with (
            patch(
                "metadata.ingestion.source.database.common_db_source.fqn._build",
                return_value="test_service.test_db.public.orders.order_id",
            ),
            patch(
                "metadata.ingestion.source.database.common_db_source.get_relationship_type",
                return_value=None,
            ),
        ):
            result = source._prepare_foreign_constraints(
                supports_database=False,
                column={
                    "referred_schema": None,
                    "referred_table": "orders",
                    "referred_columns": ["order_id"],
                    "constrained_columns": ["order_id"],
                },
                table_name="line_items",
                schema_name="public",
                db_name="test_db",
                columns=MOCK_COLUMNS,
            )

        source.metadata.get_by_name.assert_called_once_with(
            entity=Table,
            fqn="test_service.test_db.public.orders",
            fields=["tableConstraints"],
        )
        assert result is not None
        assert result.constraintType == ConstraintType.FOREIGN_KEY

    def test_schema_name_fallback_when_referred_schema_is_empty_string(self, source):
        """When referred_schema is an empty string, it should fall back
        to schema_name."""
        mock_referred_table = MagicMock(spec=Table)
        mock_referred_table.columns = MOCK_COLUMNS
        mock_referred_table.tableConstraints = []
        source.metadata.get_by_name.return_value = mock_referred_table

        with (
            patch(
                "metadata.ingestion.source.database.common_db_source.fqn._build",
                return_value="test_service.test_db.public.orders.order_id",
            ),
            patch(
                "metadata.ingestion.source.database.common_db_source.get_relationship_type",
                return_value=None,
            ),
        ):
            result = source._prepare_foreign_constraints(
                supports_database=False,
                column={
                    "referred_schema": "",
                    "referred_table": "orders",
                    "referred_columns": ["order_id"],
                    "constrained_columns": ["order_id"],
                },
                table_name="line_items",
                schema_name="public",
                db_name="test_db",
                columns=MOCK_COLUMNS,
            )

        source.metadata.get_by_name.assert_called_once_with(
            entity=Table,
            fqn="test_service.test_db.public.orders",
            fields=["tableConstraints"],
        )
        assert result is not None

    def test_supports_database_uses_referred_database(self, source):
        """When supports_database is True, the referred_database from
        the column dict should be used instead of the context database."""
        mock_referred_table = MagicMock(spec=Table)
        mock_referred_table.columns = MOCK_COLUMNS
        mock_referred_table.tableConstraints = []
        source.metadata.get_by_name.return_value = mock_referred_table

        with (
            patch(
                "metadata.ingestion.source.database.common_db_source.fqn._build",
                return_value="test_service.other_db.public.orders.order_id",
            ),
            patch(
                "metadata.ingestion.source.database.common_db_source.get_relationship_type",
                return_value=None,
            ),
        ):
            result = source._prepare_foreign_constraints(
                supports_database=True,
                column={
                    "referred_schema": "public",
                    "referred_database": "other_db",
                    "referred_table": "orders",
                    "referred_columns": ["order_id"],
                    "constrained_columns": ["order_id"],
                },
                table_name="line_items",
                schema_name="public",
                db_name="test_db",
                columns=MOCK_COLUMNS,
            )

        source.metadata.get_by_name.assert_called_once_with(
            entity=Table,
            fqn="test_service.other_db.public.orders",
            fields=["tableConstraints"],
        )
        assert result is not None

    @pytest.mark.parametrize("referred_database", [None, ""])
    def test_supports_database_without_referred_database_uses_context_database(self, source, referred_database):
        """Connectors whose FK reflection has no referred_database (BigQuery, Trino, Databricks, ...)
        must resolve the referred table in the current database, not in `None`."""
        mock_referred_table = MagicMock(spec=Table)
        mock_referred_table.columns = MOCK_COLUMNS
        mock_referred_table.tableConstraints = []
        source.metadata.get_by_name.return_value = mock_referred_table

        with patch(
            "metadata.ingestion.source.database.common_db_source.get_relationship_type",
            return_value=None,
        ):
            result = source._prepare_foreign_constraints(
                supports_database=True,
                column={
                    "referred_schema": "public",
                    "referred_database": referred_database,
                    "referred_table": "orders",
                    "referred_columns": ["order_id"],
                    "constrained_columns": ["order_id"],
                },
                table_name="line_items",
                schema_name="public",
                db_name="test_db",
                columns=MOCK_COLUMNS,
            )

        source.metadata.get_by_name.assert_called_once_with(
            entity=Table, fqn="test_service.test_db.public.orders", fields=["tableConstraints"]
        )
        assert [model_str(column) for column in result.referredColumns] == [
            "test_service.test_db.public.orders.order_id"
        ]

    def test_referred_table_not_found_appends_to_global_foreign_tables(self, source):
        """When the referred table is not found in metadata, the FK should
        be added to global foreign_tables for deferred resolution."""
        source.metadata.get_by_name.return_value = None

        result = source._prepare_foreign_constraints(
            supports_database=False,
            column={
                "referred_schema": None,
                "referred_table": "orders",
                "referred_columns": ["order_id"],
                "constrained_columns": ["order_id"],
            },
            table_name="line_items",
            schema_name="public",
            db_name="test_db",
            columns=MOCK_COLUMNS,
        )

        assert result is None
        assert len(source.context.get_global.return_value.foreign_tables) == 1

    @pytest.mark.parametrize(
        ("referred_table", "catalog_table_segment"),
        [
            ("my.parent", '"my.parent"'),
            ('a"b', "a__reserved__quote__b"),
            ('a."b"', '"a.__reserved__quote__b__reserved__quote__"'),
        ],
        ids=["dot", "quote", "dot-and-quotes"],
    )
    def test_foreign_key_resolves_catalog_table_name(self, source, referred_table, catalog_table_segment):
        catalog_fqn = f"test_service.test_db.public.{catalog_table_segment}"
        mock_referred_table = MagicMock(spec=Table)
        mock_referred_table.columns = [Column(name="id", dataType=DataType.INT)]
        mock_referred_table.tableConstraints = []
        catalog = {catalog_fqn: mock_referred_table}
        source.metadata.get_by_name.side_effect = lambda **kwargs: catalog.get(kwargs["fqn"])

        result = source._prepare_foreign_constraints(
            supports_database=False,
            column={
                "referred_schema": "public",
                "referred_table": referred_table,
                "referred_columns": ["id"],
                "constrained_columns": ["id"],
            },
            table_name="child",
            schema_name="public",
            db_name="test_db",
            columns=MOCK_COLUMNS,
        )

        assert result is not None
        assert [model_str(column) for column in result.referredColumns] == [f"{catalog_fqn}.id"]


LIMITS_COLUMNS = [
    Column(name="Id", dataType=DataType.BIGINT, constraint=Constraint.PRIMARY_KEY),
    Column(name="Reason", dataType=DataType.TINYINT, constraint=Constraint.NOT_NULL),
    Column(name="RegionRef", dataType=DataType.VARCHAR, dataLength=10),
]
REFERRED_TABLE_FQN = "test_service.test_db.risk.limitadjustmentreasons"


def _referred_table(*columns: Column) -> Table:
    return Table(
        id=uuid.uuid4(),
        name="limitadjustmentreasons",
        fullyQualifiedName=REFERRED_TABLE_FQN,
        columns=list(columns),
    )


class TestPrepareForeignConstraintsReferredColumnCase:
    """MySQL can keep a foreign key's referenced column as written (`id`) while the parent column
    is `Id`. The server matches referred columns case-sensitively and rejects the whole table."""

    @staticmethod
    def _prepare(source, referred_columns, constrained_columns=("Reason",), add_to_global=True):
        return source._prepare_foreign_constraints(
            supports_database=False,
            column={
                "referred_schema": "risk",
                "referred_table": "limitadjustmentreasons",
                "referred_columns": referred_columns,
                "constrained_columns": list(constrained_columns),
            },
            table_name="limits",
            schema_name="risk",
            db_name="test_db",
            columns=LIMITS_COLUMNS,
            add_to_global=add_to_global,
        )

    @pytest.mark.parametrize("add_to_global", [True, False], ids=["inline", "deferred-pass"])
    def test_referred_column_differing_in_case_uses_stored_name(self, source, add_to_global):
        source.metadata.get_by_name.return_value = _referred_table(
            Column(name="Id", dataType=DataType.TINYINT, constraint=Constraint.PRIMARY_KEY),
            Column(name="Name", dataType=DataType.VARCHAR, dataLength=100),
        )

        result = self._prepare(source, ["id"], add_to_global=add_to_global)

        assert [model_str(column) for column in result.referredColumns] == [f"{REFERRED_TABLE_FQN}.Id"]

    def test_relationship_type_sees_referred_primary_key_despite_case(self, source):
        source.metadata.get_by_name.return_value = _referred_table(
            Column(name="Id", dataType=DataType.TINYINT, constraint=Constraint.PRIMARY_KEY),
        )

        result = self._prepare(source, ["id"])

        assert result.relationshipType == RelationshipType.MANY_TO_ONE

    def test_composite_foreign_key_resolves_each_referred_column(self, source):
        source.metadata.get_by_name.return_value = _referred_table(
            Column(name="Region", dataType=DataType.VARCHAR, dataLength=10),
            Column(name="Code", dataType=DataType.TINYINT),
        )

        result = self._prepare(source, ["region", "Code"], constrained_columns=("RegionRef", "Reason"))

        assert [model_str(column) for column in result.referredColumns] == [
            f"{REFERRED_TABLE_FQN}.Region",
            f"{REFERRED_TABLE_FQN}.Code",
        ]

    def test_exact_match_wins_over_case_insensitive_match(self, source):
        """Case-sensitive sources (e.g. quoted identifiers in Postgres) can hold both `id` and `ID`."""
        source.metadata.get_by_name.return_value = _referred_table(
            Column(name="id", dataType=DataType.INT),
            Column(name="ID", dataType=DataType.INT),
        )

        result = self._prepare(source, ["ID"])

        assert [model_str(column) for column in result.referredColumns] == [f"{REFERRED_TABLE_FQN}.ID"]

    @pytest.mark.parametrize("referred_column", ["missing", "Id"], ids=["no-match", "ambiguous-match"])
    def test_unresolvable_referred_column_is_deferred(self, source, referred_column):
        """The parent may still gain the column later in the run, so retry once all tables are in."""
        source.metadata.get_by_name.return_value = _referred_table(
            Column(name="id", dataType=DataType.INT),
            Column(name="ID", dataType=DataType.INT),
        )

        result = self._prepare(source, [referred_column])

        assert result is None
        assert len(source.context.get_global.return_value.foreign_tables) == 1

    def test_unresolvable_referred_column_is_dropped_on_deferred_pass(self, source):
        """Sending it would get the whole table rejected by the server."""
        source.metadata.get_by_name.return_value = _referred_table(
            Column(name="Id", dataType=DataType.TINYINT, constraint=Constraint.PRIMARY_KEY),
        )

        result = self._prepare(source, ["missing"], add_to_global=False)

        assert result is None
        assert source.context.get_global.return_value.foreign_tables == []


class TestPrepareForeignConstraintsReferredTableCase:
    """SQLite (and other case-insensitive dialects) can keep a foreign key's referenced
    table name as written (`REFERENCES country(id)`) while the parent table is `Country`.
    OpenMetadata hashes FQNs case-sensitively, so exact lookup misses unless resolved
    against the schema's stored tables on the deferred pass."""

    @staticmethod
    def _table(name: str, columns: list[Column], schema: str = "main") -> Table:
        return Table(
            id=uuid.uuid4(),
            name=name,
            fullyQualifiedName=f"test_service.test_db.{schema}.{name}",
            columns=columns,
        )

    def test_inline_pass_defers_without_listing_schema_tables(self, source):
        source.metadata.get_by_name.return_value = None

        result = source._prepare_foreign_constraints(
            supports_database=False,
            column={
                "referred_schema": "main",
                "referred_table": "country",
                "referred_columns": ["id"],
                "constrained_columns": ["country_id"],
            },
            table_name="League",
            schema_name="main",
            db_name="test_db",
            columns=[Column(name="country_id", dataType=DataType.INT)],
            add_to_global=True,
        )

        assert result is None
        assert len(source.context.get_global.return_value.foreign_tables) == 1
        source.metadata.list_all_entities.assert_not_called()

    def test_deferred_pass_resolves_referred_table_and_column_case(self, source):
        country = self._table(
            "Country",
            [Column(name="id", dataType=DataType.INT, constraint=Constraint.PRIMARY_KEY)],
        )
        tables_by_fqn = {model_str(country.fullyQualifiedName): country}
        source.metadata.get_by_name.side_effect = lambda entity, fqn, **_: tables_by_fqn.get(fqn)
        source.metadata.list_all_entities.return_value = [country]

        result = source._prepare_foreign_constraints(
            supports_database=False,
            column={
                "referred_schema": "main",
                "referred_table": "country",
                "referred_columns": ["ID"],
                "constrained_columns": ["country_id"],
            },
            table_name="League",
            schema_name="main",
            db_name="test_db",
            columns=[Column(name="country_id", dataType=DataType.INT)],
            add_to_global=False,
        )

        assert result is not None
        assert result.constraintType == ConstraintType.FOREIGN_KEY
        assert [model_str(col) for col in result.referredColumns] == ["test_service.test_db.main.Country.id"]
        assert result.relationshipType == RelationshipType.MANY_TO_ONE

    def test_deferred_pass_drops_ambiguous_case_insensitive_table_match(self, source):
        """If two tables in the schema differ only by case, do not guess which one is referenced."""
        country_title = self._table("Country", [Column(name="id", dataType=DataType.INT)])
        country_upper = self._table("COUNTRY", [Column(name="id", dataType=DataType.INT)])
        source.metadata.get_by_name.return_value = None
        source.metadata.list_all_entities.return_value = [country_title, country_upper]

        result = source._prepare_foreign_constraints(
            supports_database=False,
            column={
                "referred_schema": "main",
                "referred_table": "country",
                "referred_columns": ["id"],
                "constrained_columns": ["country_id"],
            },
            table_name="League",
            schema_name="main",
            db_name="test_db",
            columns=[Column(name="country_id", dataType=DataType.INT)],
            add_to_global=False,
        )

        assert result is None

    def test_yield_table_constraints_caches_schema_lookup_and_patches_sqlite_fk(self):
        """End-to-end reflection with SQLite `REFERENCES country(id)` targeting `Country`."""
        engine = create_engine("sqlite:///:memory:")
        with engine.begin() as conn:
            conn.execute(text("CREATE TABLE Country (id INTEGER PRIMARY KEY, name TEXT)"))
            conn.execute(
                text(
                    "CREATE TABLE League ("
                    "id INTEGER PRIMARY KEY, "
                    "country_id INTEGER, "
                    "FOREIGN KEY (country_id) REFERENCES country(id))"
                )
            )
            conn.execute(
                text(
                    "CREATE TABLE Match ("
                    "id INTEGER PRIMARY KEY, "
                    "country_id INTEGER, "
                    "FOREIGN KEY (country_id) REFERENCES country(id))"
                )
            )

        inspector = inspect(engine)
        league_fks = inspector.get_foreign_keys("League")
        match_fks = inspector.get_foreign_keys("Match")
        assert league_fks[0]["referred_table"] == "country"
        engine.dispose()

        country = self._table(
            "Country",
            [
                Column(name="id", dataType=DataType.INT, constraint=Constraint.PRIMARY_KEY),
                Column(name="name", dataType=DataType.TEXT),
            ],
        )
        league = self._table(
            "League",
            [
                Column(name="id", dataType=DataType.INT, constraint=Constraint.PRIMARY_KEY),
                Column(name="country_id", dataType=DataType.INT),
            ],
        )
        match = self._table(
            "Match",
            [
                Column(name="id", dataType=DataType.INT, constraint=Constraint.PRIMARY_KEY),
                Column(name="country_id", dataType=DataType.INT),
            ],
        )
        tables_by_fqn = {model_str(t.fullyQualifiedName): t for t in (country, league, match)}

        mock_source = MagicMock()
        mock_source._prepare_foreign_constraints = CommonDbSourceService._prepare_foreign_constraints.__get__(
            mock_source
        )
        mock_source.yield_table_constraints = CommonDbSourceService.yield_table_constraints.__get__(mock_source)
        mock_source.service_connection = MagicMock(spec=[])
        context = MagicMock()
        context.database_service = "test_service"
        context.database = "test_db"
        context.foreign_tables = [
            ColumnAndReferredColumn(table_name="League", schema_name="main", db_name="test_db", column=league_fks[0]),
            ColumnAndReferredColumn(table_name="Match", schema_name="main", db_name="test_db", column=match_fks[0]),
        ]
        mock_source.context.get.return_value = context
        mock_source.context.get_global.return_value = context
        mock_source.metadata.get_by_name.side_effect = lambda entity, fqn, **_: tables_by_fqn.get(fqn)
        mock_source.metadata.list_all_entities.return_value = [country, league, match]

        with patch(
            "metadata.ingestion.source.database.common_db_source.fqn.build",
            side_effect=lambda **kwargs: (
                f"{kwargs['service_name']}.{kwargs['database_name']}.{kwargs['schema_name']}.{kwargs['table_name']}"
            ),
        ):
            results = list(mock_source.yield_table_constraints())

        assert len(results) == 2
        for result in results:
            patch_request = result.right
            assert patch_request is not None
            assert len(patch_request.new_entity.tableConstraints) == 1
            fk = patch_request.new_entity.tableConstraints[0]
            assert [model_str(col) for col in fk.referredColumns] == ["test_service.test_db.main.Country.id"]
            assert fk.relationshipType == RelationshipType.MANY_TO_ONE
        mock_source.metadata.list_all_entities.assert_called_once_with(
            entity=Table, params={"databaseSchema": "test_service.test_db.main"}
        )


class TestNormalizeTableConstraints:
    """Test DatabaseServiceSource.normalize_table_constraints."""

    def test_case_mismatch_is_normalized(self):
        """Constraint column names with different casing should be
        normalized to match actual column definitions."""
        columns = [
            Column(name="Entity_ID", dataType=DataType.INT),
            Column(name="Entity_Type", dataType=DataType.INT),
        ]
        constraints = [
            TableConstraint(
                constraintType=ConstraintType.CLUSTER_KEY,
                columns=["Entity_id", "Entity_Type"],
            )
        ]
        result = DatabaseServiceSource.normalize_table_constraints(constraints, columns)
        assert result[0].columns == ["Entity_ID", "Entity_Type"]

    def test_all_lowercase_constraint_columns(self):
        """Fully lowercase constraint columns should resolve to actual casing."""
        columns = [
            Column(name="OrderID", dataType=DataType.INT),
            Column(name="CustomerName", dataType=DataType.STRING),
        ]
        constraints = [
            TableConstraint(
                constraintType=ConstraintType.PRIMARY_KEY,
                columns=["orderid", "customername"],
            )
        ]
        result = DatabaseServiceSource.normalize_table_constraints(constraints, columns)
        assert result[0].columns == ["OrderID", "CustomerName"]

    def test_already_matching_columns_unchanged(self):
        """Columns that already match should pass through unchanged."""
        columns = [
            Column(name="id", dataType=DataType.INT),
            Column(name="name", dataType=DataType.STRING),
        ]
        constraints = [
            TableConstraint(
                constraintType=ConstraintType.UNIQUE,
                columns=["id", "name"],
            )
        ]
        result = DatabaseServiceSource.normalize_table_constraints(constraints, columns)
        assert result[0].columns == ["id", "name"]

    def test_unmatched_columns_preserved(self):
        """Constraint columns not found in column definitions should be
        kept as-is (fallback)."""
        columns = [
            Column(name="id", dataType=DataType.INT),
        ]
        constraints = [
            TableConstraint(
                constraintType=ConstraintType.CLUSTER_KEY,
                columns=["id", "missing_col"],
            )
        ]
        result = DatabaseServiceSource.normalize_table_constraints(constraints, columns)
        assert result[0].columns == ["id", "missing_col"]

    def test_empty_constraints_returns_empty(self):
        """Empty or None constraints should return an empty list."""
        columns = [Column(name="id", dataType=DataType.INT)]
        assert DatabaseServiceSource.normalize_table_constraints([], columns) == []
        assert DatabaseServiceSource.normalize_table_constraints(None, columns) == []

    def test_empty_columns_returns_constraints_unchanged(self):
        """Empty columns list should return constraints as-is."""
        constraints = [
            TableConstraint(
                constraintType=ConstraintType.PRIMARY_KEY,
                columns=["id"],
            )
        ]
        result = DatabaseServiceSource.normalize_table_constraints(constraints, [])
        assert result[0].columns == ["id"]

    def test_multiple_constraints_normalized(self):
        """All constraints in the list should be normalized."""
        columns = [
            Column(name="Entity_ID", dataType=DataType.INT),
            Column(name="Created_At", dataType=DataType.DATETIME),
        ]
        constraints = [
            TableConstraint(
                constraintType=ConstraintType.CLUSTER_KEY,
                columns=["entity_id"],
            ),
            TableConstraint(
                constraintType=ConstraintType.PRIMARY_KEY,
                columns=["ENTITY_ID"],
            ),
        ]
        result = DatabaseServiceSource.normalize_table_constraints(constraints, columns)
        assert result[0].columns == ["Entity_ID"]
        assert result[1].columns == ["Entity_ID"]

    def test_constraint_with_none_columns_skipped(self):
        """Constraints with None columns field should not cause errors."""
        columns = [Column(name="id", dataType=DataType.INT)]
        constraints = [
            TableConstraint(
                constraintType=ConstraintType.CLUSTER_KEY,
                columns=None,
            ),
            TableConstraint(
                constraintType=ConstraintType.PRIMARY_KEY,
                columns=["ID"],
            ),
        ]
        result = DatabaseServiceSource.normalize_table_constraints(constraints, columns)
        assert result[0].columns is None
        assert result[1].columns == ["id"]


class _ReleaseOnlySurrogate(CommonDbSourceService):
    """
    Minimal concrete subclass that bypasses CommonDbSourceService.__init__
    (which needs a full workflow config) so we can drive _release_engine /
    close against a real SQLAlchemy engine in isolation.
    """

    def __init__(self, engine=None):  # pylint: disable=super-init-not-called
        self.engine = engine
        self.connection_obj = engine
        self._connection_map = {}
        self._inspector_map = {}
        self.session = None
        self.ssl_manager = None

    def create(self, *args, **kwargs):  # satisfy abstract method contract
        raise NotImplementedError


def _make_release_surrogate(engine=None):
    """
    Build a minimal stand-in for CommonDbSourceService that has just the
    attributes _release_engine touches, bypassing the heavy __init__ that
    requires a full workflow config.
    """
    return _ReleaseOnlySurrogate(engine=engine)


@pytest.fixture
def sqlite_engine():
    """Real, in-memory SQLite engine with an explicit QueuePool."""
    engine = create_engine("sqlite:///:memory:", poolclass=QueuePool)
    yield engine
    try:  # noqa: SIM105
        engine.dispose()
    except Exception:
        pass


@pytest.fixture
def surrogate(sqlite_engine):
    """Minimal CommonDbSourceService with a real engine attached."""
    return _make_release_surrogate(sqlite_engine)


class TestReleaseEngine:
    """Option B: _release_engine closes all pooled connections, clears
    inspector/session state, and disposes the engine regardless of
    which thread called it."""

    def test_closes_every_connection_map_entry(self, surrogate):
        conn_a = surrogate.engine.connect()
        conn_b = surrogate.engine.connect()
        surrogate._connection_map[111] = conn_a
        surrogate._connection_map[222] = conn_b

        surrogate._release_engine()

        assert conn_a.closed is True
        assert conn_b.closed is True
        assert surrogate._connection_map == {}

    def test_clears_inspector_map(self, surrogate):
        surrogate._connection_map[999] = surrogate.engine.connect()
        surrogate._inspector_map[999] = inspect(surrogate._connection_map[999])
        assert len(surrogate._inspector_map) == 1

        surrogate._release_engine()

        assert surrogate._inspector_map == {}

    def test_disposes_pool_and_clears_engine_ref(self, surrogate):
        captured_engine = surrogate.engine
        original_pool = captured_engine.pool
        assert isinstance(original_pool, QueuePool)
        connection = surrogate.engine.connect()
        surrogate._connection_map[1] = connection

        surrogate._release_engine()

        assert surrogate.engine is None
        assert connection.closed is True
        assert original_pool.checkedout() == 0

    def test_removes_session(self, surrogate):
        surrogate.session = create_and_bind_thread_safe_session(surrogate.engine)
        assert surrogate.session is not None

        surrogate._release_engine()

        assert surrogate.session is None

    def test_idempotent_when_engine_is_none(self):
        surrogate = _make_release_surrogate(engine=None)
        surrogate._release_engine()
        assert surrogate.engine is None
        assert surrogate._connection_map == {}
        assert surrogate._inspector_map == {}

    def test_tolerates_already_closed_connection(self, surrogate):
        healthy = surrogate.engine.connect()
        already_closed = surrogate.engine.connect()
        already_closed.close()
        surrogate._connection_map[1] = healthy
        surrogate._connection_map[2] = already_closed

        surrogate._release_engine()

        assert healthy.closed is True
        assert surrogate._connection_map == {}

    def test_clears_connection_obj_alongside_engine(self, surrogate):
        # connection_obj is set in __init__ to the initial engine and used by
        # test_connection(); without clearing it on release, it pins the
        # original Engine alive for the source's lifetime even after dispose.
        assert surrogate.connection_obj is surrogate.engine

        surrogate._release_engine()

        assert surrogate.connection_obj is None

    def test_closes_connections_from_arbitrary_thread_ids(self, surrogate):
        """Key property of Option B: close-all, not detach-current-thread.
        Every fairy in _connection_map must close regardless of the caller's
        thread id."""
        conns = {
            111: surrogate.engine.connect(),
            222: surrogate.engine.connect(),
            333: surrogate.engine.connect(),
        }
        surrogate._connection_map.update(conns)

        surrogate._release_engine()

        for conn in conns.values():
            assert conn.closed is True
        assert surrogate._connection_map == {}


class TestEngineGcReclamation:
    """Acceptance test for the memory leak fix: after _release_engine and
    dropping the strong reference, the old Engine must be garbage-collectable.
    The previous kill_active_connections path left _ConnectionRecord fairies
    pinning the engine, which is what this test guards against."""

    def test_old_engine_becomes_gc_eligible_after_release(self):
        engine = create_engine("sqlite:///:memory:", poolclass=QueuePool)
        surrogate = _make_release_surrogate(engine)
        surrogate._connection_map[12345] = surrogate.engine.connect()

        old_engine_ref = weakref.ref(surrogate.engine)

        surrogate._release_engine()
        surrogate.engine = None
        engine = None  # drop local strong ref too

        gc.collect()

        assert old_engine_ref() is None


class _FakeSource(MultiDBSource):
    """Minimal MultiDBSource that exposes a real SQLAlchemy connection so we
    can exercise _execute_database_query against a live cursor."""

    def __init__(self, engine: Engine):
        self._engine = engine
        self._conn = engine.connect()

    @property
    def connection(self):
        return self._conn

    def close(self):
        try:  # noqa: SIM105
            self._conn.close()
        except Exception:
            pass

    def get_configured_database(self):
        return None

    def get_database_names_raw(self):
        return self._execute_database_query("SELECT name FROM dbs ORDER BY id")


class TestExecuteDatabaseQueryEagerFetch:
    """Option B Part 2: _execute_database_query must eagerly .fetchall()
    so that _release_engine closing the connection in _connection_map
    (the original regression pattern from set_inspector) does not
    invalidate the cursor the generator is iterating."""

    @pytest.fixture
    def seeded_engine(self):
        engine = create_engine("sqlite:///:memory:", poolclass=QueuePool)
        with engine.connect() as conn:
            conn.execute(text("CREATE TABLE dbs (id INTEGER PRIMARY KEY, name TEXT)"))
            conn.execute(text("INSERT INTO dbs(id, name) VALUES (1, 'alpha'), (2, 'beta'), (3, 'gamma')"))
            conn.commit()
        yield engine
        try:  # noqa: SIM105
            engine.dispose()
        except Exception:
            pass

    @pytest.fixture
    def fake_source(self, seeded_engine):
        source = _FakeSource(seeded_engine)
        yield source
        source.close()

    def test_generator_survives_connection_close_mid_iteration(self, fake_source):
        # Simulates what _release_engine actually does: it close()s every
        # connection in _connection_map BEFORE disposing the engine. Without
        # .fetchall() the cursor would die at that close() and the next
        # yield would raise; with .fetchall() the rows are already buffered.
        generator = fake_source.get_database_names_raw()

        first = next(generator)
        assert first == "alpha"

        fake_source._conn.close()

        remaining = list(generator)
        assert remaining == ["beta", "gamma"]

    def test_returns_all_rows_in_order(self, fake_source):
        results = list(fake_source.get_database_names_raw())

        assert results == ["alpha", "beta", "gamma"]


class TestYieldTableConstraintsGrouping:
    """Regression tests for #34057: multiple deferred FKs for the same table must
    be applied in a single PATCH, not one-at-a-time (which would overwrite earlier
    FKs because the PATCH diff is computed against the pre-patch table state)."""

    @pytest.fixture
    def grouping_source(self):
        mock_source = MagicMock(spec=CommonDbSourceService)
        mock_source.yield_table_constraints = CommonDbSourceService.yield_table_constraints.__get__(mock_source)
        mock_source.service_connection = MagicMock(spec=[])  # no supportsDatabase attr
        mock_source.metadata = MagicMock()

        context = MagicMock()
        context.database_service = "svc"
        mock_source.context.get.return_value = context

        return mock_source

    def _make_table(self, name: str, column_names: list[str], constraints=None) -> Table:
        return Table(
            id=uuid.uuid4(),
            name=name,
            fullyQualifiedName=f"svc.mydb.public.{name}",
            columns=[Column(name=col, dataType=DataType.INT) for col in column_names],
            tableConstraints=constraints,
        )

    def _make_fk_entry(self, col_name: str) -> ColumnAndReferredColumn:
        return ColumnAndReferredColumn(
            table_name="child",
            schema_name="public",
            db_name="mydb",
            column={
                "constrained_columns": [col_name],
                "referred_table": col_name.replace("_id", ""),
                "referred_schema": "public",
                "referred_columns": ["id"],
            },
        )

    def test_multiple_deferred_fks_produce_one_patch_per_table(self, grouping_source):
        """Three deferred FKs for the same table must yield exactly one patch
        containing all three constraints (not three separate one-FK patches)."""
        fk_entries = [
            self._make_fk_entry("a_id"),
            self._make_fk_entry("b_id"),
            self._make_fk_entry("c_id"),
        ]
        global_ctx = MagicMock()
        global_ctx.foreign_tables = fk_entries
        grouping_source.context.get_global.return_value = global_ctx

        mock_table = self._make_table("child", ["id", "a_id", "b_id", "c_id"])

        def _fqn_build(**kwargs):
            return f"svc.mydb.public.{kwargs['table_name']}"

        with patch(
            "metadata.ingestion.source.database.common_db_source.fqn.build",
            side_effect=_fqn_build,
        ):
            grouping_source.metadata.get_by_name.return_value = mock_table

            tc_a = TableConstraint(constraintType=ConstraintType.FOREIGN_KEY, columns=["a_id"])
            tc_b = TableConstraint(constraintType=ConstraintType.FOREIGN_KEY, columns=["b_id"])
            tc_c = TableConstraint(constraintType=ConstraintType.FOREIGN_KEY, columns=["c_id"])
            grouping_source._prepare_foreign_constraints.side_effect = [tc_a, tc_b, tc_c]

            results = list(grouping_source.yield_table_constraints())

        assert len(results) == 1, (
            "Expected exactly one patch for all three FKs on the same table; "
            f"got {len(results)} — likely the old one-at-a-time path is active"
        )
        patch_request = results[0].right
        assert patch_request is not None
        assert len(patch_request.new_entity.tableConstraints) == 3

    def test_deferred_fks_for_different_tables_produce_separate_patches(self, grouping_source):
        """Deferred FKs targeting different tables must still produce one patch each."""
        fk_alpha = ColumnAndReferredColumn(
            table_name="alpha",
            schema_name="public",
            db_name="mydb",
            column={
                "constrained_columns": ["x_id"],
                "referred_table": "x",
                "referred_schema": "public",
                "referred_columns": ["id"],
            },
        )
        fk_bravo = ColumnAndReferredColumn(
            table_name="bravo",
            schema_name="public",
            db_name="mydb",
            column={
                "constrained_columns": ["y_id"],
                "referred_table": "y",
                "referred_schema": "public",
                "referred_columns": ["id"],
            },
        )
        global_ctx = MagicMock()
        global_ctx.foreign_tables = [fk_alpha, fk_bravo]
        grouping_source.context.get_global.return_value = global_ctx

        mock_alpha = self._make_table("alpha", ["x_id"])
        mock_bravo = self._make_table("bravo", ["y_id"])

        def _fqn_build(**kwargs):
            return f"svc.mydb.public.{kwargs['table_name']}"

        with patch(
            "metadata.ingestion.source.database.common_db_source.fqn.build",
            side_effect=_fqn_build,
        ):
            grouping_source.metadata.get_by_name.side_effect = [mock_alpha, mock_bravo]

            tc_x = TableConstraint(constraintType=ConstraintType.FOREIGN_KEY, columns=["x_id"])
            tc_y = TableConstraint(constraintType=ConstraintType.FOREIGN_KEY, columns=["y_id"])
            grouping_source._prepare_foreign_constraints.side_effect = [tc_x, tc_y]

            results = list(grouping_source.yield_table_constraints())

        assert len(results) == 2
        tables_patched = {r.right.new_entity.tableConstraints[0].columns[0] for r in results}
        assert tables_patched == {"x_id", "y_id"}

    def test_deferred_fks_are_appended_to_existing_constraints(self, grouping_source):
        """The server omits tableConstraints unless requested. If the table is fetched
        without it, the patch replaces the whole array and wipes the PK and the FK that
        was already resolved when the table was created."""
        existing = [
            TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=["id", "tenant"]),
            TableConstraint(
                constraintType=ConstraintType.FOREIGN_KEY,
                columns=["cur"],
                referredColumns=["svc.mydb.public.currencies.id"],
            ),
        ]
        stored = self._make_table("child", ["id", "tenant", "cur", "a_id", "b_id"], existing)

        def _get_by_name(entity, fqn, fields=None, **_):
            if fields and "tableConstraints" in fields:
                return stored
            return stored.model_copy(update={"tableConstraints": None})

        global_ctx = MagicMock()
        global_ctx.foreign_tables = [self._make_fk_entry("a_id"), self._make_fk_entry("b_id")]
        grouping_source.context.get_global.return_value = global_ctx
        grouping_source.metadata.get_by_name.side_effect = _get_by_name
        grouping_source._prepare_foreign_constraints.side_effect = [
            TableConstraint(
                constraintType=ConstraintType.FOREIGN_KEY,
                columns=["a_id"],
                referredColumns=["svc.mydb.public.a.id"],
            ),
            TableConstraint(
                constraintType=ConstraintType.FOREIGN_KEY,
                columns=["b_id"],
                referredColumns=["svc.mydb.public.b.id"],
            ),
        ]

        with patch(
            "metadata.ingestion.source.database.common_db_source.fqn.build",
            return_value="svc.mydb.public.child",
        ):
            results = list(grouping_source.yield_table_constraints())

        assert len(results) == 1
        patch_request = results[0].right
        json_patch = build_patch(
            source=patch_request.original_entity,
            destination=patch_request.new_entity,
            allowed_fields=ALLOWED_COMMON_PATCH_FIELDS,
            restrict_update_fields=RESTRICT_UPDATE_LIST,
            array_entity_fields=ARRAY_ENTITY_FIELDS,
            override_metadata=patch_request.override_metadata,
        )
        constraint_ops = [op for op in json_patch.patch if op["path"].startswith("/tableConstraints")]
        assert [(op["op"], op["path"]) for op in constraint_ops] == [
            ("add", "/tableConstraints/2"),
            ("add", "/tableConstraints/3"),
        ]
        assert [c.columns for c in patch_request.new_entity.tableConstraints] == [
            ["id", "tenant"],
            ["cur"],
            ["a_id"],
            ["b_id"],
        ]


@pytest.mark.parametrize(
    "foreign_constraint, expected",
    [
        (Constraint.NOT_NULL_UNIQUE, RelationshipType.ONE_TO_ONE),
        (Constraint.UNIQUE, RelationshipType.ONE_TO_ONE),
        (Constraint.NOT_NULL, RelationshipType.MANY_TO_ONE),
    ],
)
def test_non_null_unique_foreign_key_is_one_to_one(foreign_constraint, expected):
    """A UNIQUE+NOT NULL FK remains one-to-one when the target is a primary key."""
    from metadata.utils.constraints import get_relationship_type

    fk = {"constrained_columns": ["target_id"], "referred_columns": ["id"]}
    source_columns = [Column(name="target_id", dataType=DataType.INT, constraint=foreign_constraint)]
    target_columns = [Column(name="id", dataType=DataType.INT, constraint=Constraint.PRIMARY_KEY)]

    assert get_relationship_type(fk, target_columns, source_columns) == expected


def _cols(*specs):
    return [Column(name=name, dataType=DataType.INT, constraint=constraint) for name, constraint in specs]


@pytest.mark.parametrize(
    "fk, target_columns, source_columns, referred_constraints, source_constraints, expected",
    [
        # Composite FK to a composite PK: many-to-one, not many-to-many.
        (
            {"constrained_columns": ["tenant_id", "parent_id"], "referred_columns": ["tenant_id", "id"]},
            _cols(("tenant_id", None), ("id", None)),
            _cols(("tenant_id", Constraint.NOT_NULL), ("parent_id", Constraint.NOT_NULL)),
            [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=["tenant_id", "id"])],
            None,
            RelationshipType.MANY_TO_ONE,
        ),
        # FK columns are themselves the composite PK: one-to-one.
        (
            {"constrained_columns": ["tenant_id", "parent_id"], "referred_columns": ["tenant_id", "id"]},
            _cols(("tenant_id", None), ("id", None)),
            _cols(("tenant_id", None), ("parent_id", None)),
            [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=["tenant_id", "id"])],
            [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=["tenant_id", "parent_id"])],
            RelationshipType.ONE_TO_ONE,
        ),
        # Proper subset of a composite unique key is not unique.
        (
            {"constrained_columns": ["tenant_id"], "referred_columns": ["tenant_id"]},
            _cols(("tenant_id", None), ("id", None)),
            _cols(("tenant_id", Constraint.NOT_NULL)),
            [TableConstraint(constraintType=ConstraintType.UNIQUE, columns=["tenant_id", "id"])],
            None,
            RelationshipType.MANY_TO_MANY,
        ),
        # FK covering a unique key plus an extra column is still unique.
        (
            {"constrained_columns": ["tenant_id", "parent_id", "extra"], "referred_columns": ["tenant_id", "id", "x"]},
            _cols(("tenant_id", None), ("id", None), ("x", None)),
            _cols(("tenant_id", None), ("parent_id", None), ("extra", None)),
            [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=["tenant_id", "id"])],
            None,
            RelationshipType.MANY_TO_ONE,
        ),
        # Composite PK carried as column-level PRIMARY_KEY markers, fully covered.
        (
            {"constrained_columns": ["tenant_id", "parent_id"], "referred_columns": ["tenant_id", "id"]},
            _cols(("tenant_id", Constraint.PRIMARY_KEY), ("id", Constraint.PRIMARY_KEY)),
            _cols(("tenant_id", None), ("parent_id", None)),
            None,
            None,
            RelationshipType.MANY_TO_ONE,
        ),
        # Proper subset of a column-marker composite PK is not unique.
        (
            {"constrained_columns": ["tenant_id"], "referred_columns": ["tenant_id"]},
            _cols(("tenant_id", Constraint.PRIMARY_KEY), ("id", Constraint.PRIMARY_KEY)),
            _cols(("tenant_id", None)),
            None,
            None,
            RelationshipType.MANY_TO_MANY,
        ),
        # Unique second FK column makes the FK unique.
        (
            {"constrained_columns": ["tenant_id", "parent_id"], "referred_columns": ["tenant_id", "id"]},
            _cols(("tenant_id", Constraint.PRIMARY_KEY), ("id", None)),
            _cols(("tenant_id", None), ("parent_id", Constraint.NOT_NULL_UNIQUE)),
            None,
            None,
            RelationshipType.ONE_TO_ONE,
        ),
        # Case-drifted names still match the stored columns and constraints.
        (
            {"constrained_columns": ["TENANT_ID", "Parent_Id"], "referred_columns": ["tenant_id", "id"]},
            _cols(("tenant_id", None), ("id", None)),
            _cols(("tenant_id", None), ("parent_id", None)),
            [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=["Tenant_Id", "ID"])],
            [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=["TENANT_ID", "parent_id"])],
            RelationshipType.ONE_TO_ONE,
        ),
        # Empty constraint columns claim nothing.
        (
            {"constrained_columns": ["tenant_id"], "referred_columns": ["tenant_id"]},
            _cols(("tenant_id", None)),
            _cols(("tenant_id", None)),
            [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=[])],
            [TableConstraint(constraintType=ConstraintType.UNIQUE, columns=None)],
            RelationshipType.MANY_TO_MANY,
        ),
        # An unresolvable table-level PRIMARY_KEY does not suppress column PK markers.
        (
            {"constrained_columns": ["parent_id"], "referred_columns": ["id"]},
            _cols(("id", Constraint.PRIMARY_KEY)),
            _cols(("parent_id", None)),
            [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=["missing"])],
            None,
            RelationshipType.MANY_TO_ONE,
        ),
        # An empty table-level PRIMARY_KEY does not suppress column PK markers either.
        (
            {"constrained_columns": ["parent_id"], "referred_columns": ["id"]},
            _cols(("id", Constraint.PRIMARY_KEY)),
            _cols(("parent_id", None)),
            [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=[])],
            None,
            RelationshipType.MANY_TO_ONE,
        ),
        # A partly resolvable table-level PRIMARY_KEY still states the PK, so a
        # single member marker is not unique on its own.
        (
            {"constrained_columns": ["parent_id"], "referred_columns": ["id"]},
            _cols(("id", Constraint.PRIMARY_KEY), ("tenant_id", None)),
            _cols(("parent_id", None)),
            [TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=["id", "missing"])],
            None,
            RelationshipType.MANY_TO_MANY,
        ),
    ],
)
def test_composite_foreign_key_relationship_type(
    fk, target_columns, source_columns, referred_constraints, source_constraints, expected
):
    from metadata.utils.constraints import get_relationship_type

    assert (
        get_relationship_type(
            fk,
            target_columns,
            source_columns,
            referred_table_constraints=referred_constraints,
            table_constraints=source_constraints,
        )
        == expected
    )


def test_prepare_foreign_constraints_composite_pk_is_many_to_one(source):
    """End to end: composite FK to a composite PK referred table is MANY_TO_ONE."""
    mock_referred_table = MagicMock(spec=Table)
    mock_referred_table.columns = _cols(("tenant_id", None), ("id", None))
    mock_referred_table.tableConstraints = [
        TableConstraint(constraintType=ConstraintType.PRIMARY_KEY, columns=["tenant_id", "id"])
    ]
    source.metadata.get_by_name.return_value = mock_referred_table

    result = source._prepare_foreign_constraints(
        supports_database=False,
        column={
            "referred_schema": "public",
            "referred_table": "parent",
            "referred_columns": ["tenant_id", "id"],
            "constrained_columns": ["tenant_id", "parent_id"],
        },
        table_name="child",
        schema_name="public",
        db_name="test_db",
        columns=_cols(("tenant_id", Constraint.NOT_NULL), ("parent_id", Constraint.NOT_NULL)),
        table_constraints=[],
    )

    source.metadata.get_by_name.assert_called_once_with(
        entity=Table, fqn="test_service.test_db.public.parent", fields=["tableConstraints"]
    )
    assert result.relationshipType == RelationshipType.MANY_TO_ONE
