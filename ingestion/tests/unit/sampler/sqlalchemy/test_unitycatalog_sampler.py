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
Test Unity Catalog sampler functionality
"""

from unittest import TestCase
from unittest.mock import patch
from uuid import uuid4

import pytest
from sqlalchemy import Column, Integer, String, create_engine
from sqlalchemy.exc import StatementError
from sqlalchemy.orm import DeclarativeBase

from metadata.generated.schema.entity.data.table import Column as EntityColumn
from metadata.generated.schema.entity.data.table import ColumnName, DataType, Table
from metadata.generated.schema.entity.services.connections.database.databricks.personalAccessToken import (
    PersonalAccessToken,
)
from metadata.generated.schema.entity.services.connections.database.unityCatalogConnection import (
    UnityCatalogConnection,
)
from metadata.profiler.orm.types.custom_array import CustomArray
from metadata.sampler.models import SampleConfig
from metadata.sampler.sqlalchemy.databricks.sampler import DatabricksSamplerInterface
from metadata.sampler.sqlalchemy.sampler import DEFAULT_MAX_ARRAY_ELEMENTS
from metadata.sampler.sqlalchemy.unitycatalog.sampler import (
    UnityCatalogSamplerInterface,
)


class Base(DeclarativeBase):
    pass


class _TestTableModel(Base):
    __tablename__ = "test_table"
    id = Column(Integer, primary_key=True)
    name = Column(String(256))
    array_col = Column(CustomArray(String))


class UnityCatalogSamplerTest(TestCase):
    """Test Unity Catalog sampler functionality"""

    def setUp(self):
        """Set up test fixtures"""
        self.table_entity = Table(
            id=uuid4(),
            name="test_table",
            columns=[
                EntityColumn(
                    name=ColumnName("id"),
                    dataType=DataType.INT,
                ),
                EntityColumn(
                    name=ColumnName("name"),
                    dataType=DataType.STRING,
                ),
                EntityColumn(
                    name=ColumnName("array_col"),
                    dataType=DataType.ARRAY,
                ),
            ],
        )

        self.unity_catalog_conn = UnityCatalogConnection(
            hostPort="localhost:443",
            authType=PersonalAccessToken(token="test_token"),
            httpPath="/sql/1.0/warehouses/test",
            catalog="test_catalog",
        )

    @patch("metadata.sampler.sqlalchemy.databricks.sampler.databricks_get_connection")
    @patch("metadata.sampler.sqlalchemy.unitycatalog.sampler.UnityCatalogSamplerInterface.build_table_orm")
    def test_handle_array_column(self, mock_build_table_orm, mock_get_connection):
        """Test array column detection"""
        mock_build_table_orm.return_value = _TestTableModel
        mock_get_connection.return_value = create_engine("sqlite://")

        sampler = UnityCatalogSamplerInterface(
            service_connection_config=self.unity_catalog_conn,
            ometa_client=None,
            entity=self.table_entity,
            sample_config=SampleConfig(),
        )

        # Test with array column
        array_col = _TestTableModel.__table__.c.array_col
        self.assertTrue(sampler._handle_array_column(array_col))

        # Test with non-array column
        name_col = _TestTableModel.__table__.c.name
        self.assertFalse(sampler._handle_array_column(name_col))

    def test_get_max_array_elements_default(self):
        """Test default max array elements from base class"""
        # Create a minimal sampler instance to test the method
        sampler = UnityCatalogSamplerInterface.__new__(UnityCatalogSamplerInterface)
        sampler.sample_config = SampleConfig()

        # Test that it returns the default value from the base class
        self.assertEqual(sampler._get_max_array_elements(), DEFAULT_MAX_ARRAY_ELEMENTS)

    def test_get_slice_expression(self):
        """Test slice expression generation for array columns"""
        # Create a minimal sampler instance to test the method
        sampler = UnityCatalogSamplerInterface.__new__(UnityCatalogSamplerInterface)
        sampler.sample_config = SampleConfig()

        # Create a mock column
        array_col = _TestTableModel.__table__.c.array_col

        # Test the slice expression generation
        expression = sampler._get_slice_expression(array_col)

        # Check that it returns a text() object with the expected SQL
        self.assertIsNotNone(expression)
        # The expression should contain the expected SQL pattern
        sql_str = str(expression.compile(compile_kwargs={"literal_binds": True}))
        self.assertIn("CASE", sql_str)
        self.assertIn("slice", sql_str)
        self.assertIn("array_col", sql_str)


@pytest.mark.parametrize(
    "sampler_class",
    [
        pytest.param(DatabricksSamplerInterface, id="databricks"),
        pytest.param(UnityCatalogSamplerInterface, id="unity-catalog"),
    ],
)
@pytest.mark.parametrize(
    "error",
    [
        pytest.param(RuntimeError("[UC_DEPENDENCY_DOES_NOT_EXIST] dependency is missing"), id="bracketed-token"),
        pytest.param(
            StatementError(
                "query failed: uc_dependency_does_not_exist",
                "SELECT * FROM view",
                {},
                RuntimeError("driver failure"),
            ),
            id="wrapped-driver-error",
        ),
    ],
)
def test_databricks_samplers_skip_only_missing_unity_catalog_dependencies(sampler_class, error):
    assert sampler_class.is_skippable_sampling_error(error)


@pytest.mark.parametrize(
    "sampler_class",
    [
        pytest.param(DatabricksSamplerInterface, id="databricks"),
        pytest.param(UnityCatalogSamplerInterface, id="unity-catalog"),
    ],
)
@pytest.mark.parametrize(
    "error",
    [
        pytest.param(RuntimeError("TABLE_OR_VIEW_NOT_FOUND"), id="table-or-view-not-found"),
        pytest.param(RuntimeError("42P01"), id="sql-state-only"),
        pytest.param(RuntimeError("missing dependency object"), id="generic-missing-object"),
        pytest.param(RuntimeError("boom"), id="unexpected-error"),
    ],
)
def test_databricks_samplers_do_not_skip_unrelated_errors(sampler_class, error):
    assert not sampler_class.is_skippable_sampling_error(error)
