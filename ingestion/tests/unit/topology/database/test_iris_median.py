#  Copyright 2025 OpenMetadata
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
The IRIS dialect in the profiler registry and the IRIS form of MedianFn. IRIS has no
percentile function, so median and quartiles use a window over the schema-qualified table. No IRIS.
"""

import pytest
from sqlalchemy import Column, Integer, MetaData, Numeric, Table, column, create_engine, insert, select
from sqlalchemy.dialects import registry
from sqlalchemy.exc import CompileError

from metadata.ingestion.source.database.iris import compiles  # noqa: F401  registers the IRIS median
from metadata.profiler.orm.functions.median import MedianFn
from metadata.profiler.orm.registry import Dialects

DIALECT = registry.load("iris")()


def _table(schema: str, name: str) -> Table:
    return Table(name, MetaData(), Column("Id", Integer), Column("Weight", Numeric(5, 2)), schema=schema)


def _sql(selectable, percentile: float, table_name: str = "Patient") -> str:
    statement = select(MedianFn(column("Weight", Numeric(5, 2)), table_name, percentile)).select_from(selectable)
    return str(statement.compile(dialect=DIALECT, compile_kwargs={"literal_binds": True}))


def test_iris_is_a_registered_dialect():
    assert Dialects.Iris == "iris"


@pytest.mark.parametrize("percentile", [0.25, 0.5, 0.75])
def test_window_form_on_the_qualified_table(percentile):
    sql = _sql(_table("Clinic", "Patient"), percentile)
    assert "percentile_cont" not in sql.lower()
    assert f"ROUND({percentile} * " in sql and ", 0)" in sql
    assert "Clinic.Patient" in sql.replace('"', "")
    assert "AS median_value" in sql and "temp.median_value" in sql
    assert "IS NOT NULL" in sql


def test_same_table_name_in_another_schema():
    sql = _sql(_table("Billing", "Patient"), 0.5).replace('"', "")
    assert "Billing.Patient" in sql
    assert "Clinic" not in sql


def test_a_sample_is_read_from_the_sample():
    sample = select(_table("Clinic", "Patient")).cte("s01122a97dca927210827560cb7d76af8_rnd")
    sql = _sql(sample, 0.5)
    assert "FROM s01122a97dca927210827560cb7d76af8_rnd WHERE" in sql
    assert "Clinic.Patient" not in sql.split("WITH", 1)[-1].split(")", 1)[-1].replace('"', "")


def test_the_dimensional_form_is_refused_with_a_reason():
    statement = select(MedianFn(column("Weight"), "Patient", 0.5, "Id")).select_from(_table("Clinic", "Patient"))
    with pytest.raises(CompileError, match="IRIS"):
        statement.compile(dialect=DIALECT)


def test_the_target_row_is_clamped_to_the_first_row():
    sql = _sql(_table("Clinic", "Patient"), 0.25)
    assert "CASE WHEN ROUND(0.25 * temp.total_count, 0) < 1 THEN 1 ELSE ROUND(0.25 * temp.total_count, 0) END" in sql


# The value at position ROUND(p * n, 0) of n sorted rows, counting from 1 and not below 1 (ROUND rounds half away from
# zero, in SQLite as on IRIS). The first quartile of one row is the row itself.
EXPECTED = {
    (1, 0.25): 10,
    (1, 0.5): 10,
    (1, 0.75): 10,
    (2, 0.25): 10,
    (2, 0.5): 10,
    (2, 0.75): 20,
    (3, 0.25): 10,
    (3, 0.5): 20,
    (3, 0.75): 20,
    (4, 0.25): 10,
    (4, 0.5): 20,
    (4, 0.75): 30,
}


@pytest.mark.parametrize(("rows", "percentile"), sorted(EXPECTED))
def test_the_expression_returns_the_expected_row_for_one_to_four_rows(rows, percentile):
    """Executed on SQLite, which has the window functions and the two-argument ROUND the expression uses."""
    patient = Table("Patient", MetaData(), Column("Weight", Numeric(5, 2)))
    sql = _sql(patient, percentile)
    engine = create_engine("sqlite://")
    patient.create(engine)
    with engine.begin() as connection:
        connection.execute(insert(patient), [{"Weight": 10 * (n + 1)} for n in range(rows)])
        value = connection.exec_driver_sql(sql).scalar()
    assert value == EXPECTED[(rows, percentile)]
