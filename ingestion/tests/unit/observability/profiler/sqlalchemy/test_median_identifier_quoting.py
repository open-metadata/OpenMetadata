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

"""Test identifier escaping in the MySQL and SQLite median compilers."""

import pytest
from sqlalchemy import column
from sqlalchemy.dialects import mysql, sqlite

from metadata.profiler.orm.functions.median import MedianFn

DIALECTS = [
    pytest.param(mysql.dialect(), "`", id="mysql"),
    pytest.param(sqlite.dialect(), '"', id="sqlite"),
]


@pytest.mark.parametrize(("dialect", "delimiter"), DIALECTS)
def test_median_quotes_table_identifier(dialect, delimiter):
    table = f"Signal{delimiter} WHERE 1=1 -- "
    quoted_table = f"{delimiter}Signal{delimiter * 2} WHERE 1=1 -- {delimiter}"

    sql = str(MedianFn(column("value"), table, 0.5).compile(dialect=dialect))

    table_references = 2 if dialect.name == "sqlite" else 1
    assert sql.count(f"FROM {quoted_table}\n") == table_references


@pytest.mark.parametrize(("dialect", "delimiter"), DIALECTS)
def test_dimensional_median_quotes_table_and_dimension_identifiers(dialect, delimiter):
    table = f"Signal{delimiter} WHERE 1=1 -- "
    dimension = f"region{delimiter} OR 1=1 -- "
    quoted_table = f"{delimiter}Signal{delimiter * 2} WHERE 1=1 -- {delimiter}"
    quoted_dimension = f"{delimiter}region{delimiter * 2} OR 1=1 -- {delimiter}"

    sql = str(MedianFn(column("value"), table, 0.5, dimension).compile(dialect=dialect))

    assert f"FROM {quoted_table} AS median_inner" in sql
    assert f"WHERE median_inner.{quoted_dimension} = {quoted_table}.{quoted_dimension}" in sql
