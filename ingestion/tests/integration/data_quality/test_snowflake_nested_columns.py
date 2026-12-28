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

"""Run against a named Snowflake connection with an active warehouse."""

import os

import pytest
from sqlalchemy import column, create_engine, select, text

from metadata.data_quality.interface.sqlalchemy.snowflake.test_suite_interface import SnowflakeTestSuiteInterface
from metadata.generated.schema.entity.data.table import Column, DataType


@pytest.mark.dataquality
def test_snowflake_structured_leaf_value():
    connection_name = os.getenv("E2E_SNOWFLAKE_CONNECTION_NAME")
    if not connection_name:
        pytest.skip("Set E2E_SNOWFLAKE_CONNECTION_NAME to a profile in connections.toml")

    source = (
        text(
            """SELECT OBJECT_CONSTRUCT('Mixed.Case', OBJECT_CONSTRUCT('select', 42))
                  ::OBJECT("Mixed.Case" OBJECT("select" NUMBER(9,0))) AS "Root" """
        )
        .columns(column("Root"))
        .subquery()
    )
    interface = SnowflakeTestSuiteInterface.__new__(SnowflakeTestSuiteInterface)
    leaf = Column(name='Root."Mixed.Case".select', dataType=DataType.DECIMAL)
    dataset, alias = interface._with_nested_column(source, leaf)
    engine = create_engine("snowflake://", connect_args={"connection_name": connection_name})
    try:
        with engine.connect() as connection:
            assert connection.scalar(select(dataset.c[alias])) == 42
    finally:
        engine.dispose()
