#  Copyright 2026 Collate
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
Integration tests for MySQL median/percentile functions against a real MySQL container.

Validates that MedianFn (MySQL dialect compile) returns deterministic, correct
percentile-discrete values for both non-correlated (whole-table) and correlated
(dimension_col) modes. Regression sentinel for the pre-2026-04-29 bug where
ROW_NUMBER() OVER () lacked a window ORDER BY and the @counter user-variable
side-effect ordering was undefined — both producing non-deterministic results.

Note on expected values: MySQL's MedianFn uses percentile-discrete via
ROUND(percentile * COUNT(*)), picking a single existing row at the sorted
position. MariaDB's PERCENTILE_CONT interpolates. Same seed data → different
expected values across the two dialects.
"""

import pytest
from sqlalchemy import Column, Float, Integer, MetaData, String, Table, column, create_engine, select, text
from sqlalchemy.orm import DeclarativeBase, Session

from _openmetadata_testutils.helpers.database_images import mysql_source_image
from metadata.profiler.orm.functions.median import MedianFn

try:
    from testcontainers.core.waiting_utils import wait_for_logs
    from testcontainers.mysql import MySqlContainer
except ImportError:
    pytest.skip("testcontainers not installed", allow_module_level=True)


class ReadyMySqlContainer(MySqlContainer):
    def _connect(self):
        # Wait for the main server on the TCP port, since startup can exceed
        # the default wait and the temporary server may log readiness first.
        wait_for_logs(self, r"ready for connections.*port: 3306\b", timeout=120)


class Base(DeclarativeBase):
    pass


class MedianTestData(Base):
    __tablename__ = "test_data"
    id = Column(Integer, primary_key=True)
    value = Column(Float)
    category = Column(String(50), nullable=False)


# Test data: 10 non-null values, 2 categories of 5, plus NULLs.
# Whole table sorted: [10, 20, 30, 40, 50, 100, 200, 300, 400, 500]
#   p=0.50 → ROUND(5.00)=5 → 5th =  50
#   p=0.25 → ROUND(2.50)=3 → 3rd =  30
#   p=0.75 → ROUND(7.50)=8 → 8th = 300
# Per-dimension (5 rows each):
#   cat "a" [10, 20, 30, 40, 50]:    p=0.50 → 3rd =  30, p=0.25 → 1st =  10, p=0.75 → 4th =  40
#   cat "b" [100,200,300,400,500]:   p=0.50 → 3rd = 300, p=0.25 → 1st = 100, p=0.75 → 4th = 400
TEST_ROWS = [
    (1, 10.0, "a"),
    (2, 20.0, "a"),
    (3, 30.0, "a"),
    (4, 40.0, "a"),
    (5, 50.0, "a"),
    (6, 100.0, "b"),
    (7, 200.0, "b"),
    (8, 300.0, "b"),
    (9, 400.0, "b"),
    (10, 500.0, "b"),
    (11, None, "a"),
    (12, None, "a"),
    (13, None, "a"),
    (14, None, "b"),
    (15, None, "b"),
    (16, None, "b"),
    (17, None, "c"),
]


def _compile_median_fn(session, col_name, table_name, percentile, dimension_col=None):
    """Compile a MedianFn to SQL string using the session's MySQL dialect."""
    args = (column(col_name), table_name, percentile)
    if dimension_col is not None:
        args = args + (dimension_col,)
    fn = MedianFn(*args)
    return fn.compile(
        dialect=session.get_bind().dialect,
        compile_kwargs={"literal_binds": True},
    )


@pytest.fixture(scope="module")
def mysql_engine():
    container = ReadyMySqlContainer(image=mysql_source_image(), dbname="test_db")
    with container as container:
        url = container.get_connection_url()
        if url.startswith("mysql://"):
            url = "mysql+pymysql://" + url[len("mysql://") :]
        engine = create_engine(url)
        with engine.connect() as conn:
            conn.execute(
                text("CREATE TABLE test_data (id INTEGER PRIMARY KEY, value DOUBLE, category VARCHAR(50) NOT NULL)")
            )
            conn.execute(
                text("INSERT INTO test_data (id, value, category) VALUES (:id, :value, :category)"),
                [{"id": row_id, "value": value, "category": category} for row_id, value, category in TEST_ROWS],
            )
            conn.commit()
        yield engine
        engine.dispose()


@pytest.fixture(scope="module")
def session(mysql_engine):
    with Session(mysql_engine) as session:
        yield session


class TestMySQLMedianFn:
    def test_median_non_correlated(self, session):
        """p=0.5 over 10 non-null values picks the 5th sorted element (50)."""
        compiled = _compile_median_fn(session, "value", "test_data", 0.50)
        result = session.execute(text(f"SELECT {compiled} AS median_val FROM test_data LIMIT 1")).scalar()
        assert result == pytest.approx(50.0)

    def test_first_quartile_non_correlated(self, session):
        """p=0.25 over 10 non-null values picks the 3rd sorted element (30)."""
        compiled = _compile_median_fn(session, "value", "test_data", 0.25)
        result = session.execute(text(f"SELECT {compiled} AS q1_val FROM test_data LIMIT 1")).scalar()
        assert result == pytest.approx(30.0)

    def test_third_quartile_non_correlated(self, session):
        """p=0.75 over 10 non-null values picks the 8th sorted element (300)."""
        compiled = _compile_median_fn(session, "value", "test_data", 0.75)
        result = session.execute(text(f"SELECT {compiled} AS q3_val FROM test_data LIMIT 1")).scalar()
        assert result == pytest.approx(300.0)

    def test_median_with_dimension_col(self, session):
        """Per-group median: 3rd element of each group with 5 non-null values."""
        compiled = _compile_median_fn(session, "value", "test_data", 0.50, "category")
        results = session.execute(
            text(f"SELECT DISTINCT category, {compiled} AS median_val FROM test_data ORDER BY category")
        ).fetchall()
        medians = {row[0]: row[1] for row in results}
        assert medians["a"] == pytest.approx(30.0)
        assert medians["b"] == pytest.approx(300.0)
        assert medians["c"] is None

    def test_first_quartile_with_dimension_col(self, session):
        """Per-group Q1: 1st element of each group with 5 non-null values."""
        compiled = _compile_median_fn(session, "value", "test_data", 0.25, "category")
        results = session.execute(
            text(f"SELECT DISTINCT category, {compiled} AS q1_val FROM test_data ORDER BY category")
        ).fetchall()
        q1s = {row[0]: row[1] for row in results}
        assert q1s["a"] == pytest.approx(10.0)
        assert q1s["b"] == pytest.approx(100.0)
        assert q1s["c"] is None

    def test_third_quartile_with_dimension_col(self, session):
        """Per-group Q3: 4th element of each group with 5 non-null values."""
        compiled = _compile_median_fn(session, "value", "test_data", 0.75, "category")
        results = session.execute(
            text(f"SELECT DISTINCT category, {compiled} AS q3_val FROM test_data ORDER BY category")
        ).fetchall()
        q3s = {row[0]: row[1] for row in results}
        assert q3s["a"] == pytest.approx(40.0)
        assert q3s["b"] == pytest.approx(400.0)
        assert q3s["c"] is None

    def test_compiled_sql_uses_window_order_by(self, session):
        """Regression sentinel: ROW_NUMBER() OVER must include ORDER BY {col}.

        Without the ORDER BY in the window spec, row numbers are assigned in
        implementation-defined storage order, making the percentile pick
        non-deterministic. This was the original bug from #10962.
        """
        compiled = str(_compile_median_fn(session, "value", "test_data", 0.50))
        assert "ROW_NUMBER() OVER (ORDER BY" in compiled
        assert "ROW_NUMBER() OVER ()" not in compiled

    def test_compiled_sql_avoids_user_variable_counter(self, session):
        """Regression sentinel: must not use @counter user-variable.

        MySQL leaves the evaluation order of expressions involving user
        variables undefined. The original impl used `(SELECT @counter := COUNT(*)
        FROM tbl) t_count` cross-joined with the data table, then read @counter
        in the outer WHERE — making the result depend on optimizer choices.
        """
        compiled = str(_compile_median_fn(session, "value", "test_data", 0.50))
        assert "@counter" not in compiled
        assert "COUNT(*) OVER ()" in compiled

    def test_median_non_correlated_deterministic_across_runs(self, session):
        """Same query 10x must return the same value — pre-fix this flipped."""
        compiled = _compile_median_fn(session, "value", "test_data", 0.50)
        results = {
            session.execute(text(f"SELECT {compiled} AS median_val FROM test_data LIMIT 1")).scalar() for _ in range(10)
        }
        assert len(results) == 1, f"non-deterministic: got {results}"

    @pytest.mark.parametrize(("percentile", "expected"), [(0.25, 30.0), (0.50, 50.0), (0.75, 300.0)])
    def test_percentile_of_a_column_bound_to_a_schema_qualified_table(self, session, percentile, expected):
        """The profiler's column is bound to the schema-qualified table, so it rendered as
        `test_db.test_data.value` inside the derived table. That name is not in the derived
        table's FROM, so MySQL resolved it to the outer row and returned its value instead."""
        table = Table("test_data", MetaData(schema="test_db"), Column("value", Float), Column("category", String(50)))
        query = select(MedianFn(table.c.value, "test_data", percentile)).select_from(table).limit(1)
        assert session.execute(query).scalar() == pytest.approx(expected)

    def test_dimension_percentile_of_a_column_bound_to_a_schema_qualified_table(self, session):
        """In the correlated branch the qualified column pointed at the outer table instead of
        `median_inner`, so each group got its own row's value rather than its median."""
        table = Table("test_data", MetaData(schema="test_db"), Column("value", Float), Column("category", String(50)))
        query = (
            select(table.c.category, MedianFn(table.c.value, "test_data", 0.50, "category"))
            .select_from(table)
            .distinct()
            .order_by(table.c.category)
        )
        assert dict(session.execute(query).fetchall()) == {
            "a": pytest.approx(30.0),
            "b": pytest.approx(300.0),
            "c": None,
        }
