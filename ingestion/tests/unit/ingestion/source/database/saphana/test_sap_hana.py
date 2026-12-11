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
Test SAP Hana source
"""

import datetime
import uuid
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import MagicMock, Mock, create_autospec, patch

import pytest
from sqlalchemy.exc import DBAPIError, ProgrammingError
from sqlalchemy_hana.dialect import HANAHDBCLIDialect

from metadata.generated.schema.api.data.createStoredProcedure import (
    CreateStoredProcedureRequest,
)
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.storedProcedure import (
    StoredProcedure,
    StoredProcedureType,
)
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.connections.database.sapHana.sapHanaSQLConnection import (
    SapHanaSQLConnection,
)
from metadata.generated.schema.entity.services.connections.database.sapHanaConnection import (
    SapHanaConnection,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseConnection
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
    DatabaseServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.databaseServiceQueryLineagePipeline import (
    DatabaseServiceQueryLineagePipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.metadataIngestion.workflow import SourceConfig
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.generated.schema.type.tableQuery import TableQuery
from metadata.ingestion.api.models import Either
from metadata.ingestion.lineage import sql_lineage
from metadata.ingestion.lineage.models import ConnectionTypeDialectMapper, Dialect
from metadata.ingestion.lineage.parser import LineageParser
from metadata.ingestion.models.ometa_lineage import (
    OMetaFQNLineageRequest,
    OMetaLineageRequest,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.lineage_source import LineageSource, TableView
from metadata.ingestion.source.database.saphana import lineage as saphana_lineage
from metadata.ingestion.source.database.saphana import metadata as saphana_metadata
from metadata.ingestion.source.database.saphana.cdata_parser import (
    ColumnMapping,
    DataSource,
    DataSourceMapping,
    ParentSource,
    ParsedLineage,
    ViewType,
    _parse_cv_data_sources,
    _traverse_ds_with_columns,
    parse_registry,
)
from metadata.ingestion.source.database.saphana.lineage import SaphanaLineageSource
from metadata.ingestion.source.database.saphana.models import SapHanaStoredProcedure
from metadata.ingestion.source.database.saphana.queries import (
    SAPHANA_QUERY_HISTORY_STATEMENT,
)
from metadata.ingestion.source.database.saphana.query_parser import (
    SapHanaQueryParserSource,
)

RESOURCES_DIR = Path(__file__).resolve().parents[4] / "resources" / "saphana"


def test_parse_analytic_view() -> None:
    """Read the resource and parse the file"""

    with open(RESOURCES_DIR / "cdata_analytic_view.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.ANALYTIC_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    ds = DataSource(name="SBOOK", location="SFLIGHT", source_type=ViewType.DATA_BASE_TABLE)

    assert parsed_lineage
    assert len(parsed_lineage.mappings) == 8  # 6 attributes + 2 measures
    assert parsed_lineage.sources == {ds}
    assert parsed_lineage.mappings[0] == ColumnMapping(
        data_source=ds,
        sources=["MANDT"],
        target="MANDT",
    )


def test_parse_attribute_view() -> None:
    """Read the resource and parse the file"""

    with open(RESOURCES_DIR / "cdata_attribute_view.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.ATTRIBUTE_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    ds = DataSource(name="SFLIGHT", location="SFLIGHT", source_type=ViewType.DATA_BASE_TABLE)

    assert parsed_lineage
    assert len(parsed_lineage.mappings) == 20  # 15 columns + 5 derived from formulas
    assert parsed_lineage.sources == {
        DataSource(name="SCARR", location="SFLIGHT", source_type=ViewType.DATA_BASE_TABLE),
        ds,
    }
    assert parsed_lineage.mappings[0] == ColumnMapping(
        data_source=ds,
        sources=["MANDT"],
        target="MANDT",
    )


def test_parse_cv_tab() -> None:
    """Read the resource and parse the file"""

    with open(RESOURCES_DIR / "cdata_calculation_view_tab.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.CALCULATION_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    ds = DataSource(name="SFLIGHT", location="SFLIGHT", source_type=ViewType.DATA_BASE_TABLE)

    assert parsed_lineage
    assert len(parsed_lineage.mappings) == 7  # 4 attributes, 3 measures
    assert parsed_lineage.sources == {ds}
    # Attribute
    assert parsed_lineage.mappings[0] == ColumnMapping(
        data_source=ds,
        sources=["MANDT"],
        target="MANDT",
    )
    # Measure
    assert parsed_lineage.mappings[-1] == ColumnMapping(
        data_source=ds,
        sources=["PAYMENTSUM"],
        target="PAYMENTSUM",
    )


def test_parse_cv_view() -> None:
    """Read the resource and parse the file"""
    with open(RESOURCES_DIR / "cdata_calculation_view_cv.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.CALCULATION_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    ds = DataSource(
        name="CV_SFLIGHT_SBOOK",
        location="/SFLIGHT.MODELING/calculationviews/CV_SFLIGHT_SBOOK",
        source_type=ViewType.CALCULATION_VIEW,
    )

    assert parsed_lineage
    assert len(parsed_lineage.mappings) == 5  # 4 attributes, 1 measure
    assert parsed_lineage.sources == {ds}
    # Attribute
    assert parsed_lineage.mappings[0] == ColumnMapping(
        data_source=ds,
        sources=["MANDT"],
        target="MANDT",
    )
    # Measure
    assert parsed_lineage.mappings[-1] == ColumnMapping(
        data_source=ds,
        sources=["USAGE_PCT"],
        target="USAGE_PCT",
    )


def test_parse_cv() -> None:
    """Read the resource and parse the file"""
    with open(RESOURCES_DIR / "cdata_calculation_view.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.CALCULATION_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    ds_sbook = DataSource(
        name="AN_SBOOK",
        location="/SFLIGHT.MODELING/analyticviews/AN_SBOOK",
        source_type=ViewType.ANALYTIC_VIEW,
    )
    ds_sflight = DataSource(
        name="AT_SFLIGHT",
        location="/SFLIGHT.MODELING/attributeviews/AT_SFLIGHT",
        source_type=ViewType.ATTRIBUTE_VIEW,
    )

    assert parsed_lineage
    # Even though we have 9 unique columns, some come from 2 tables, so we have two mappings
    # + 2 for the USAGE_PCT formula (SEATSOCC_ALL and SEATSMAX_ALL)
    assert len(parsed_lineage.mappings) == 15
    assert parsed_lineage.sources == {ds_sbook, ds_sflight}

    # We can validate that MANDT comes from 2 sources
    mandt_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.target == "MANDT"]
    assert len(mandt_mappings) == 2
    assert {mapping.data_source for mapping in mandt_mappings} == {ds_sbook, ds_sflight}


def test_schema_mapping_in_datasource():
    """Test that DataSource correctly handles schema mapping for DATA_BASE_TABLE type"""
    # Create a mock engine and connection
    mock_engine = MagicMock()
    mock_conn = MagicMock()
    mock_result = MagicMock()

    # Test case 1: Schema has a mapping
    mock_result.scalar.return_value = "PHYSICAL_SCHEMA_1"
    mock_conn.execute.return_value = mock_result
    mock_engine.connect.return_value.__enter__.return_value = mock_conn

    # Create a DataSource with DATA_BASE_TABLE type
    ds = DataSource(
        name="TEST_TABLE",
        location="AUTHORING_SCHEMA",
        source_type=ViewType.DATA_BASE_TABLE,
    )

    # Mock the metadata and service
    mock_metadata = MagicMock()
    mock_metadata.get_by_name.return_value = MagicMock()

    with patch("metadata.ingestion.source.database.saphana.cdata_parser._get_mapped_schema") as mock_get_mapped:
        mock_get_mapped.return_value = "PHYSICAL_SCHEMA_1"

        # Call get_entity which should use the mapped schema
        entity = ds.get_entity(metadata=mock_metadata, engine=mock_engine, service_name="test_service")

        # Verify _get_mapped_schema was called with the correct parameters
        mock_get_mapped.assert_called_once_with(engine=mock_engine, schema_name="AUTHORING_SCHEMA")
        assert entity is mock_metadata.get_by_name.return_value
        searched = mock_metadata.es_search_from_fqn.call_args.kwargs["fqn_search_string"]
        assert searched == "test_service.*.PHYSICAL_SCHEMA_1.TEST_TABLE"

    # Test case 2: Schema has no mapping (returns original)
    mock_result.scalar.return_value = None

    with patch("metadata.ingestion.source.database.saphana.cdata_parser._get_mapped_schema") as mock_get_mapped:
        mock_get_mapped.return_value = "AUTHORING_SCHEMA"  # Returns original when no mapping

        ds.get_entity(metadata=mock_metadata, engine=mock_engine, service_name="test_service")

        mock_get_mapped.assert_called_once()
        searched = mock_metadata.es_search_from_fqn.call_args.kwargs["fqn_search_string"]
        assert searched == "test_service.*.AUTHORING_SCHEMA.TEST_TABLE"


def test_parsed_lineage_with_schema_mapping():
    """Test that ParsedLineage.to_request passes engine parameter correctly"""

    # Create a simple parsed lineage
    ds = DataSource(
        name="TEST_TABLE",
        location="TEST_SCHEMA",
        source_type=ViewType.DATA_BASE_TABLE,
    )

    mapping = ColumnMapping(
        data_source=ds,
        sources=["COL1"],
        target="TARGET_COL",
    )

    parsed_lineage = ParsedLineage(mappings=[mapping], sources={ds})

    # Mock dependencies
    mock_metadata = MagicMock()
    mock_engine = MagicMock()
    mock_to_entity = MagicMock()

    # Mock the to_entity to return a table
    mock_table = Table(
        id=uuid.uuid4(),
        name="table",
        fullyQualifiedName="test.schema.table",
        columns=[Column(name="TARGET_COL", dataType=DataType.INT, fullyQualifiedName="test.schema.table.TARGET_COL")],
    )
    source_table = Table(
        id=uuid.uuid4(),
        name="TEST_TABLE",
        fullyQualifiedName="test.TEST_SCHEMA.TEST_TABLE",
        columns=[Column(name="COL1", dataType=DataType.INT, fullyQualifiedName="test.TEST_SCHEMA.TEST_TABLE.COL1")],
    )
    mock_to_entity.return_value = source_table

    with patch(
        "metadata.ingestion.source.database.saphana.cdata_parser.DataSource.get_entity",
        mock_to_entity,
    ):
        # Call to_request which should pass engine to get_entity
        requests = list(
            parsed_lineage.to_request(
                metadata=mock_metadata,
                engine=mock_engine,
                service_name="test_service",
                to_entity=mock_table,
            )
        )

        # Verify get_entity was called with engine parameter
        mock_to_entity.assert_called_with(metadata=mock_metadata, engine=mock_engine, service_name="test_service")

    assert [request.left for request in requests] == [None]
    edge = requests[0].right.edge
    assert (edge.fromEntity.id, edge.toEntity.id) == (source_table.id, mock_table.id)
    assert [(column.fromColumns[0].root, column.toColumn.root) for column in edge.lineageDetails.columnsLineage] == [
        ("test.TEST_SCHEMA.TEST_TABLE.COL1", "test.schema.table.TARGET_COL")
    ]


def test_join_view_duplicate_column_mapping() -> None:
    """Test that Join views correctly handle duplicate column mappings by keeping the first occurrence"""
    with open(RESOURCES_DIR / "custom" / "cdata_calculation_view_star_join.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.CALCULATION_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    ds_orders = DataSource(
        name="CV_ORDERS",
        location="/my-package/calculationviews/CV_ORDERS",
        source_type=ViewType.CALCULATION_VIEW,
    )
    ds_aggregated = DataSource(
        name="CV_AGGREGATED_ORDERS",
        location="/my-package/calculationviews/CV_AGGREGATED_ORDERS",
        source_type=ViewType.CALCULATION_VIEW,
    )

    assert parsed_lineage
    assert parsed_lineage.sources == {ds_orders, ds_aggregated}

    # Verify that when Join views have duplicate mappings (ORDER_ID mapped twice),
    # we keep the first mapping and ignore the duplicate
    # ORDER_ID_1 comes from first input (Projection_2 -> CV_AGGREGATED_ORDERS)
    order_id_1_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.target == "ORDER_ID_1"]
    assert len(order_id_1_mappings) == 1
    assert order_id_1_mappings[0].data_source == ds_aggregated
    assert order_id_1_mappings[0].sources == ["ORDER_ID"]

    # ORDER_ID_1_1 comes from second input (Projection_1 -> CV_ORDERS)
    order_id_1_1_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.target == "ORDER_ID_1_1"]
    assert len(order_id_1_1_mappings) == 1
    assert order_id_1_1_mappings[0].data_source == ds_orders
    assert order_id_1_1_mappings[0].sources == ["ORDER_ID"]

    # Verify renamed columns maintain correct source mapping
    quantity_1_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.target == "QUANTITY_1"]
    assert len(quantity_1_mappings) == 1
    assert quantity_1_mappings[0].data_source == ds_aggregated
    assert quantity_1_mappings[0].sources == ["QUANTITY"]

    # QUANTITY_1_1 maps to CV_ORDERS.QUANTITY (renamed in Join)
    quantity_1_1_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.target == "QUANTITY_1_1"]
    assert len(quantity_1_1_mappings) == 1
    assert quantity_1_1_mappings[0].data_source == ds_orders
    assert quantity_1_1_mappings[0].sources == ["QUANTITY"]


def test_union_view_with_multiple_projections() -> None:
    """Test parsing of calculation view with Union combining multiple Projection sources"""
    with open(RESOURCES_DIR / "custom" / "cdata_calculation_view_star_join_complex.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.CALCULATION_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    ds_orders = DataSource(
        name="CV_ORDERS",
        location="/my-package/calculationviews/CV_ORDERS",
        source_type=ViewType.CALCULATION_VIEW,
    )
    ds_aggregated = DataSource(
        name="CV_AGGREGATED_ORDERS",
        location="/my-package/calculationviews/CV_AGGREGATED_ORDERS",
        source_type=ViewType.CALCULATION_VIEW,
    )
    ds_sales = DataSource(
        name="CV_DEV_SALES",
        location="/my-package/calculationviews/CV_DEV_SALES",
        source_type=ViewType.CALCULATION_VIEW,
    )

    assert parsed_lineage
    assert parsed_lineage.sources == {ds_orders, ds_aggregated, ds_sales}

    # Verify Union view correctly combines sources from multiple projections
    # AMOUNT comes from CV_DEV_SALES through Projection_3
    amount_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.target == "AMOUNT"]
    assert len(amount_mappings) == 1
    assert amount_mappings[0].data_source == ds_sales
    assert amount_mappings[0].sources == ["AMOUNT"]

    # Test column name resolution through Union and Join layers
    # PRICE_1 maps to Join_1.PRICE which traces back through Union_1 to CV_ORDERS
    price_1_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.target == "PRICE_1"]
    assert len(price_1_mappings) == 1
    assert price_1_mappings[0].data_source == ds_orders
    assert price_1_mappings[0].sources == ["PRICE"]

    # PRICE_1_1 maps to Join_1.PRICE_1 which comes from Projection_2 (CV_AGGREGATED_ORDERS)
    price_1_1_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.target == "PRICE_1_1"]
    assert len(price_1_1_mappings) == 1
    assert price_1_1_mappings[0].data_source == ds_aggregated
    assert price_1_1_mappings[0].sources == ["PRICE"]


def test_analytic_view_formula_column_source_mapping() -> None:
    """Test that formula columns correctly map to their source table columns"""
    with open(RESOURCES_DIR / "custom" / "cdata_analytic_view_formula_column.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.ANALYTIC_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    ds_orders = DataSource(
        name="ORDERS",
        location="SOURCE_SCHEMA",
        source_type=ViewType.DATA_BASE_TABLE,
    )
    ds_customer = DataSource(
        name="CUSTOMER_DATA",
        location="SOURCE_SCHEMA",
        source_type=ViewType.DATA_BASE_TABLE,
    )

    assert parsed_lineage
    assert parsed_lineage.sources == {ds_orders, ds_customer}

    # Test that base columns from ORDERS table are mapped correctly
    orders_columns = ["ORDER_ID", "CUSTOMER_ID", "ORDER_DATE", "PRICE", "QUANTITY"]
    for col_name in orders_columns:
        col_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.target == col_name]
        assert len(col_mappings) == 1
        assert col_mappings[0].data_source == ds_orders
        assert col_mappings[0].sources == [col_name]

    # Test that columns from CUSTOMER_DATA table are mapped correctly
    customer_columns = ["CUSTOMER_ID_1", "NAME", "EMAIL", "IS_ACTIVE", "SIGNUP_DATE"]
    for col_name in customer_columns:
        col_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.target == col_name]
        assert len(col_mappings) == 1
        assert col_mappings[0].data_source == ds_customer
        # CUSTOMER_ID_1 maps from CUSTOMER_ID in CUSTOMER_DATA table
        expected_source = "CUSTOMER_ID" if col_name == "CUSTOMER_ID_1" else col_name
        assert col_mappings[0].sources == [expected_source]

    # Test that formula columns use actual source column names, not attribute IDs
    # This verifies the fix for formula columns that reference renamed attributes
    # For example, if formula has "CUSTOMER_ID_1" (attribute ID), the source should be
    # "CUSTOMER_ID" (actual column name from CUSTOMER_DATA table), not "CUSTOMER_ID_1"
    formula_mappings = [mapping for mapping in parsed_lineage.mappings if mapping.formula]
    for mapping in formula_mappings:
        # Verify that sources are actual table column names, not intermediate attribute IDs
        for source_col in mapping.sources:
            # Source columns should match columns in the source tables
            if mapping.data_source == ds_orders:
                assert source_col in orders_columns, (
                    f"Source column '{source_col}' should be an actual column from ORDERS table, not an attribute ID"
                )
            elif mapping.data_source == ds_customer:
                # Map back to actual source column names
                actual_customer_cols = ["CUSTOMER_ID" if c == "CUSTOMER_ID_1" else c for c in customer_columns]
                assert source_col in actual_customer_cols, (
                    f"Source column '{source_col}' should be an actual column from CUSTOMER_DATA table, "
                    f"not an attribute ID"
                )


def test_formula_columns_reference_correct_layer():
    """Test that formula columns reference the correct calculation view layer"""
    # Load the complex star join view XML
    with open(RESOURCES_DIR / "custom" / "cdata_calculation_view_star_join_complex.xml") as file:  # noqa: PTH123
        xml = file.read()

    ns = {
        "Calculation": "http://www.sap.com/ndb/BiModelCalculation.ecore",
        "xsi": "http://www.w3.org/2001/XMLSchema-instance",
    }

    tree = ET.fromstring(xml)
    datasource_map = _parse_cv_data_sources(tree=tree, ns=ns)

    # Test Join_1 calculated attributes
    join_1 = datasource_map.get("Join_1")
    assert join_1 is not None
    assert join_1.mapping is not None

    # TOTAL_JOIN_1 should reference PRICE and QUANTITY from Join_1 itself
    total_join_1 = join_1.mapping.get("TOTAL_JOIN_1")
    assert total_join_1 is not None
    assert len(total_join_1.parents) == 2

    # Check that both source columns come from Join_1
    for parent in total_join_1.parents:
        assert parent.parent == "Join_1"

    # Check the specific columns
    source_columns = {parent.source for parent in total_join_1.parents}
    assert source_columns == {"PRICE", "QUANTITY"}

    # TOTAL2_JOIN_1 should reference AMOUNT and PRODUCT from Join_1
    total2_join_1 = join_1.mapping.get("TOTAL2_JOIN_1")
    assert total2_join_1 is not None
    assert len(total2_join_1.parents) == 2

    for parent in total2_join_1.parents:
        assert parent.parent == "Join_1"

    source_columns = {parent.source for parent in total2_join_1.parents}
    assert source_columns == {"AMOUNT", "PRODUCT"}


def test_projection_formula_columns():
    """Test that projection view formula columns reference the correct layer"""
    with open(RESOURCES_DIR / "custom" / "cdata_calculation_view_star_join_complex.xml") as file:  # noqa: PTH123
        xml = file.read()

    ns = {
        "Calculation": "http://www.sap.com/ndb/BiModelCalculation.ecore",
        "xsi": "http://www.w3.org/2001/XMLSchema-instance",
    }

    tree = ET.fromstring(xml)
    datasource_map = _parse_cv_data_sources(tree=tree, ns=ns)

    # Test Projection_1 calculated attributes
    proj_1 = datasource_map.get("Projection_1")
    assert proj_1 is not None
    assert proj_1.mapping is not None

    total_proj_1 = proj_1.mapping.get("TOTAL_PROJ_1")
    assert total_proj_1 is not None
    assert len(total_proj_1.parents) == 2

    for parent in total_proj_1.parents:
        assert parent.parent == "Projection_1"

    source_columns = {parent.source for parent in total_proj_1.parents}
    assert source_columns == {"PRICE", "QUANTITY"}

    # Test Projection_3 with string concatenation formula
    proj_3 = datasource_map.get("Projection_3")
    assert proj_3 is not None
    assert proj_3.mapping is not None

    total_proj_3 = proj_3.mapping.get("TOTAL_PROJ_3")
    assert total_proj_3 is not None
    assert len(total_proj_3.parents) == 2

    for parent in total_proj_3.parents:
        assert parent.parent == "Projection_3"

    source_columns = {parent.source for parent in total_proj_3.parents}
    assert source_columns == {"AMOUNT", "PRODUCT"}


def test_formula_columns_in_final_lineage():
    """Test that formula columns are correctly resolved in the final lineage"""
    with open(RESOURCES_DIR / "custom" / "cdata_calculation_view_star_join_complex.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.CALCULATION_VIEW.value)
        parsed = parse_fn(cdata)

    # Test that formulas from multiple layers are preserved
    formula_tests = [
        ("TOTAL_JOIN_1", '"PRICE" * "QUANTITY"'),
        ("TOTAL2_JOIN_1", 'string("AMOUNT") + \' , \' + "PRODUCT"'),
        ("TOTAL_PROJ_1", '"PRICE" *  "QUANTITY"'),  # Note: extra space in original
        ("TOTAL_PROJ_2", '"PRICE" * "QUANTITY"'),
        (
            "TOTAL_PROJ_3",
            'string("AMOUNT") + \' , \' +  "PRODUCT"',
        ),  # Note: extra space
    ]

    for col_name, expected_formula in formula_tests:
        mappings = [m for m in parsed.mappings if m.target == col_name]
        assert len(mappings) > 0, f"{col_name} not found in star join mappings"

        # Verify formula is preserved through all layers
        has_formula = any(m.formula == expected_formula for m in mappings)
        assert has_formula, (
            f"Formula for {col_name} not preserved in star join. "
            f"Expected: {expected_formula}, Got: {[m.formula for m in mappings]}"
        )


def test_formula_parsing_comprehensive():
    """Comprehensive test for formula parsing covering all critical scenarios"""

    # Scenario 1: Logical model formulas (the original issue reported)
    logical_model_xml = """<?xml version="1.0" encoding="UTF-8"?>
<Calculation:scenario xmlns:Calculation="http://www.sap.com/ndb/BiModelCalculation.ecore" 
    schemaVersion="2.3" id="CV_BASIC" calculationScenarioType="TREE_BASED">
  <dataSources>
    <DataSource id="CV_BASE" type="CALCULATION_VIEW">
      <resourceUri>/my-package/calculationviews/CV_BASE</resourceUri>
    </DataSource>
  </dataSources>
  <calculationViews/>
  <logicalModel id="CV_BASE">
    <calculatedAttributes>
      <calculatedAttribute id="CALCULATED_PRICE">
        <keyCalculation datatype="DOUBLE">
          <formula>&quot;PRICE&quot;</formula>
        </keyCalculation>
      </calculatedAttribute>
    </calculatedAttributes>
    <baseMeasures>
      <measure id="PRICE" aggregationType="sum">
        <measureMapping columnObjectName="CV_BASE" columnName="PRICE"/>
      </measure>
      <measure id="QUANTITY" aggregationType="sum">
        <measureMapping columnObjectName="CV_BASE" columnName="QUANTITY"/>
      </measure>
    </baseMeasures>
    <calculatedMeasures>
      <measure id="TOTAL" aggregationType="sum">
        <formula>&quot;QUANTITY&quot; * &quot;PRICE&quot;</formula>
      </measure>
    </calculatedMeasures>
  </logicalModel>
</Calculation:scenario>"""  # noqa: W291

    parse_fn = parse_registry.registry.get(ViewType.CALCULATION_VIEW.value)
    parsed = parse_fn(logical_model_xml)

    # Test logical model calculated attribute
    calc_price = next((m for m in parsed.mappings if m.target == "CALCULATED_PRICE"), None)
    assert calc_price and calc_price.formula == '"PRICE"', "Logical model calculated attribute formula missing"

    # Test logical model calculated measure
    total = next((m for m in parsed.mappings if m.target == "TOTAL"), None)
    assert total and total.formula == '"QUANTITY" * "PRICE"', "Logical model calculated measure formula missing"

    # Scenario 2: Nested calculation view formulas (the deeper layer issue we found)
    nested_view_xml = """<?xml version="1.0" encoding="UTF-8"?>
<Calculation:scenario xmlns:Calculation="http://www.sap.com/ndb/BiModelCalculation.ecore"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    schemaVersion="2.3" id="TEST_CV" calculationScenarioType="TREE_BASED">
  <dataSources>
    <DataSource id="TEST_TABLE" type="DATA_BASE_TABLE">
      <columnObject columnObjectName="TEST_TABLE" schemaName="TEST_SCHEMA"/>
    </DataSource>
  </dataSources>
  <calculationViews>
    <calculationView xsi:type="Calculation:ProjectionView" id="Projection_1">
      <viewAttributes>
        <viewAttribute id="PRICE"/>
        <viewAttribute id="QUANTITY"/>
      </viewAttributes>
      <calculatedViewAttributes>
        <calculatedViewAttribute id="PROJ_TOTAL" datatype="DECIMAL">
          <formula>&quot;PRICE&quot; * &quot;QUANTITY&quot;</formula>
        </calculatedViewAttribute>
      </calculatedViewAttributes>
      <input node="#TEST_TABLE">
        <mapping xsi:type="Calculation:AttributeMapping" target="PRICE" source="PRICE"/>
        <mapping xsi:type="Calculation:AttributeMapping" target="QUANTITY" source="QUANTITY"/>
      </input>
    </calculationView>
  </calculationViews>
  <logicalModel id="Projection_1">
    <attributes>
      <attribute id="PROJ_TOTAL">
        <keyMapping columnObjectName="Projection_1" columnName="PROJ_TOTAL"/>
      </attribute>
    </attributes>
  </logicalModel>
</Calculation:scenario>"""

    parsed = parse_fn(nested_view_xml)

    # Critical test: Formula from calculation view must propagate through logical model
    proj_total = [m for m in parsed.mappings if m.target == "PROJ_TOTAL"]
    assert len(proj_total) > 0, "PROJ_TOTAL not found in mappings"
    assert any(m.formula == '"PRICE" * "QUANTITY"' for m in proj_total), (
        f"Nested calculation view formula not propagated. Got: {[(m.formula, m.sources) for m in proj_total]}"
    )

    # Scenario 3: Multiple formula types and edge cases
    edge_cases_xml = """<?xml version="1.0" encoding="UTF-8"?>
<Calculation:scenario xmlns:Calculation="http://www.sap.com/ndb/BiModelCalculation.ecore"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    schemaVersion="2.3" id="TEST_CV" calculationScenarioType="TREE_BASED">
  <dataSources>
    <DataSource id="TEST_TABLE" type="DATA_BASE_TABLE">
      <columnObject columnObjectName="TEST_TABLE" schemaName="TEST_SCHEMA"/>
    </DataSource>
  </dataSources>
  <calculationViews/>
  <logicalModel id="TEST_TABLE">
    <calculatedAttributes>
      <calculatedAttribute id="CONSTANT_ATTR">
        <keyCalculation datatype="INTEGER">
          <formula>1234</formula>
        </keyCalculation>
      </calculatedAttribute>
      <calculatedAttribute id="STRING_FORMULA">
        <keyCalculation datatype="NVARCHAR">
          <formula>string(&quot;PRICE&quot;) + ' USD'</formula>
        </keyCalculation>
      </calculatedAttribute>
    </calculatedAttributes>
    <baseMeasures>
      <measure id="PRICE" aggregationType="sum">
        <measureMapping columnObjectName="TEST_TABLE" columnName="PRICE"/>
      </measure>
    </baseMeasures>
    <calculatedMeasures>
      <measure id="COMPLEX_CALC" aggregationType="sum">
        <formula>&quot;PRICE&quot; * 1.1 + 10</formula>
      </measure>
    </calculatedMeasures>
  </logicalModel>
</Calculation:scenario>"""

    parsed = parse_fn(edge_cases_xml)

    # Test constant formulas don't create mappings
    targets = {m.target for m in parsed.mappings}
    assert "CONSTANT_ATTR" not in targets, "Constant formula should not create mapping"

    # Test string formulas work
    string_formula = next((m for m in parsed.mappings if m.target == "STRING_FORMULA"), None)
    assert string_formula and "string(" in string_formula.formula, "String formula not preserved"

    # Test complex formulas with constants
    complex_calc = next((m for m in parsed.mappings if m.target == "COMPLEX_CALC"), None)
    assert complex_calc and complex_calc.formula == '"PRICE" * 1.1 + 10', "Complex formula not preserved"


def test_circular_reference_prevention() -> None:
    """Test that we handle circular references without infinite recursion

    While SAP HANA doesn't actually create circular references in calculation views,
    this test ensures our visited tracking works properly. The same mechanism that
    prevents infinite loops here also prevents exponential processing in complex
    calculation view hierarchies.

    TODO: Add test for the actual exponential processing scenario
    """
    # Create a scenario with circular dependencies
    datasource_map = {
        "TestView": DataSource(
            name="TestView",
            location=None,
            source_type=ViewType.LOGICAL,
            mapping={
                "ColumnA": DataSourceMapping(
                    target="ColumnA",
                    parents=[ParentSource(source="ColumnB", parent="TestView")],
                    formula='"ColumnB" + 1',
                ),
                "ColumnB": DataSourceMapping(
                    target="ColumnB",
                    parents=[ParentSource(source="ColumnA", parent="TestView")],
                    formula='"ColumnA" - 1',
                ),
            },
        ),
    }

    # Track function calls
    call_count = 0
    original_traverse = _traverse_ds_with_columns

    def counting_traverse(*args, **kwargs):
        nonlocal call_count
        call_count += 1
        return original_traverse(*args, **kwargs)

    with patch(
        "metadata.ingestion.source.database.saphana.cdata_parser._traverse_ds_with_columns",
        side_effect=counting_traverse,
    ):
        ds_origin_list = []
        current_ds = datasource_map["TestView"]
        _traverse_ds_with_columns(
            current_column="ColumnA",
            ds_origin_list=ds_origin_list,
            current_ds=current_ds,
            datasource_map=datasource_map,
        )

        # With circular reference prevention, should visit each node only once
        # Without prevention, this would recurse infinitely
        assert call_count <= 3, f"Too many function calls: {call_count} (indicates circular recursion)"


def test_sap_hana_lineage_filter_pattern() -> None:
    """
    Test that SAP HANA lineage source filters views based on
    the full package_id/object_name format.
    """
    mock_metadata = create_autospec(OpenMetadata)
    mock_metadata.get_by_name = Mock(return_value=None)
    mock_config = WorkflowSource(
        type="saphana-lineage",
        serviceName="test_sap_hana",
        serviceConnection=DatabaseConnection(
            config=SapHanaConnection(
                connection=SapHanaSQLConnection(username="test", password="test", hostPort="localhost:39015")
            )
        ),
        sourceConfig=SourceConfig(
            config=DatabaseServiceMetadataPipeline(
                tableFilterPattern=FilterPattern(
                    includes=["com.example.package/CV_INCLUDE.*"],
                    excludes=[".*/CV_EXCLUDE.*"],
                )
            )
        ),
    )

    # The engine is built by QueryParserSource now that the source inherits the shared
    # lineage framework, so patch it where it is actually looked up.
    with (
        patch("metadata.ingestion.source.database.query_parser_source.get_ssl_connection") as mock_get_engine,
        patch.object(SaphanaLineageSource, "test_connection"),
    ):
        mock_engine = MagicMock()
        mock_connection = MagicMock()
        mock_get_engine.return_value = mock_engine
        mock_engine.connect.return_value.__enter__ = Mock(return_value=mock_connection)
        mock_engine.connect.return_value.__exit__ = Mock()

        mock_rows = [
            {
                "PACKAGE_ID": "com.example.package",
                "OBJECT_NAME": "CV_INCLUDE_VIEW",
                "OBJECT_SUFFIX": "calculationview",
                "CDATA": "<dummy/>",
            },
            {
                "PACKAGE_ID": "com.example.package",
                "OBJECT_NAME": "CV_EXCLUDE_VIEW",
                "OBJECT_SUFFIX": "calculationview",
                "CDATA": "<dummy/>",
            },
            {
                "PACKAGE_ID": "com.example.package",
                "OBJECT_NAME": "CV_OTHER_VIEW",
                "OBJECT_SUFFIX": "calculationview",
                "CDATA": "<dummy/>",
            },
            {
                "PACKAGE_ID": "com.example.package",
                "OBJECT_NAME": "CV_INCLUDE_ANOTHER",
                "OBJECT_SUFFIX": "calculationview",
                "CDATA": "<dummy/>",
            },
        ]

        mock_result = []
        for row_dict in mock_rows:

            class MockRow(dict):
                def __init__(self, data):
                    lowercase_data = {k.lower(): v for k, v in data.items()}
                    super().__init__(lowercase_data)
                    self._data = data

                def _asdict(self):
                    return {k.lower(): v for k, v in self._data.items()}

                def __getitem__(self, key):
                    if key in self._data:
                        return self._data[key]
                    return super().__getitem__(key.lower())

                def keys(self):
                    return [k.lower() for k in self._data.keys()]  # noqa: SIM118

                def get(self, key, default=None):
                    try:
                        return self[key]
                    except KeyError:
                        return default

            mock_result.append(MockRow(row_dict))

        mock_execution = MagicMock()
        mock_execution.__iter__ = Mock(return_value=iter(mock_result))
        mock_connection.execution_options.return_value.execute.return_value = mock_execution

        source = SaphanaLineageSource(config=mock_config, metadata=mock_metadata)

        processed_views = []

        def mock_parse_cdata(metadata, lineage_model):
            processed_views.append(lineage_model.object_name)
            return iter([])

        with patch.object(source, "parse_cdata", side_effect=mock_parse_cdata):
            # Exercise the repository pass directly. _iter now also runs the shared
            # SQL passes, which are covered by the framework's own tests.
            list(source.yield_cdata_lineage())

        assert "CV_INCLUDE_VIEW" in processed_views
        assert "CV_INCLUDE_ANOTHER" in processed_views
        assert "CV_EXCLUDE_VIEW" not in processed_views
        assert "CV_OTHER_VIEW" not in processed_views

        assert len(processed_views) == 2
        assert len(source.status.filtered) == 2


def test_renamed_attribute_in_calculated_column() -> None:
    """
    Test that calculated columns correctly use source column names when referencing renamed attributes.

    This is a regression test for the issue where:
    - An attribute has id="EMAIL_1" but maps to columnName="EMAIL"
    - A calculated attribute formula references "EMAIL_1"
    - The lineage should use "EMAIL" (actual source column) not "EMAIL_1" (attribute ID)

    Bug: Previously, when exploding formulas, we used the attribute ID from the formula
         directly as the source column name, causing lookup failures.
    Fix: Now we use mapping.sources from the base lineage, which contains the actual
         source column names after traversing datasources.
    """
    with open(RESOURCES_DIR / "custom" / "cdata_calculation_view_renamed_attribute.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.CALCULATION_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    # Find the calculated attribute EMAIL that references EMAIL_1 in its formula
    email_calc_mappings = [
        mapping for mapping in parsed_lineage.mappings if mapping.target == "EMAIL" and mapping.formula
    ]

    assert len(email_calc_mappings) > 0, "Should find calculated EMAIL attribute"

    # Verify the formula references EMAIL_1 (the attribute ID)
    email_mapping = email_calc_mappings[0]
    assert "EMAIL_1" in email_mapping.formula, "Formula should reference EMAIL_1 attribute ID"

    # CRITICAL: Verify that sources use actual column names from datasource, not attribute IDs
    # The source should be "EMAIL" (from CV_SALESOVERVIEW), not "EMAIL_1"
    # This is the core fix: _explode_formula now uses mapping.sources instead of formula references
    assert "EMAIL" in email_mapping.sources, (
        "Source should be 'EMAIL' (actual column from datasource), not 'EMAIL_1' (attribute ID). "
        "This verifies the fix where formulas now use mapping.sources which contains actual "
        "source column names after datasource traversal."
    )

    # Verify EMAIL_1 is NOT in sources (it's just the attribute ID, not a real column)
    assert "EMAIL_1" not in email_mapping.sources, (
        "Source should NOT contain 'EMAIL_1' - that's the attribute ID in the view, "
        "not the actual column name from the source table"
    )

    # Verify the datasource is correct (CV_SALESOVERVIEW_1 is an alias to CV_SALESOVERVIEW in the XML)
    ds_salesoverview_1 = DataSource(
        name="CV_SALESOVERVIEW_1",
        location="/my-package/calculationviews/CV_SALESOVERVIEW",
        source_type=ViewType.CALCULATION_VIEW,
    )
    assert email_mapping.data_source == ds_salesoverview_1, "Calculated EMAIL should trace back to CV_SALESOVERVIEW_1"


def test_calculation_view_end_to_end_lineage() -> None:
    """
    Comprehensive end-to-end test validating complete lineage for all columns in a calculation view.

    This test ensures that for every column in the final output:
    1. A lineage mapping exists
    2. Source columns are correctly identified
    3. Datasources are properly traced
    4. Formula columns reference actual source columns, not intermediate attribute IDs
    5. Constant mappings are handled correctly

    Uses cdata_calculation_view.xml which has:
    - AT_SFLIGHT (Attribute View) with columns from SFLIGHT table
    - AN_SBOOK (Analytic View) with columns from SBOOK table
    - Aggregation, Projection, and Union views with mappings
    - Formula column USAGE_PCT = SEATSOCC_ALL / SEATSMAX_ALL
    """
    with open(RESOURCES_DIR / "cdata_calculation_view.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.CALCULATION_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    # Expected datasources - lineage goes to the immediate source views
    ds_at_sflight = DataSource(
        name="AT_SFLIGHT",
        location="/SFLIGHT.MODELING/attributeviews/AT_SFLIGHT",
        source_type=ViewType.ATTRIBUTE_VIEW,
    )
    ds_an_sbook = DataSource(
        name="AN_SBOOK",
        location="/SFLIGHT.MODELING/analyticviews/AN_SBOOK",
        source_type=ViewType.ANALYTIC_VIEW,
    )

    # Expected final output columns from logicalModel
    expected_columns = {
        "MANDT",
        "CARRID",
        "CARRNAME",
        "FLDATE",
        "CONNID",
        "SEATSMAX_ALL",
        "SEATSOCC_ALL",
        "PAYMENTSUM",
        "RETURN_INDEX",
        "USAGE_PCT",  # Calculated measure
    }

    # Get all target columns from parsed lineage
    actual_targets = {mapping.target for mapping in parsed_lineage.mappings}

    # Verify all expected columns have lineage
    assert expected_columns == actual_targets, (
        f"Missing columns: {expected_columns - actual_targets}, Extra columns: {actual_targets - expected_columns}"
    )

    # Verify correct datasources are identified
    assert parsed_lineage.sources == {
        ds_at_sflight,
        ds_an_sbook,
    }, f"Expected sources: AT_SFLIGHT and AN_SBOOK, got: {parsed_lineage.sources}"

    # Test specific column mappings end-to-end

    # 1. MANDT - comes from both AT_SFLIGHT and AN_SBOOK
    mandt_mappings = [m for m in parsed_lineage.mappings if m.target == "MANDT"]
    mandt_sources = {m.data_source for m in mandt_mappings}
    assert ds_at_sflight in mandt_sources, "MANDT should come from AT_SFLIGHT"
    assert ds_an_sbook in mandt_sources, "MANDT should come from AN_SBOOK"
    assert all(m.sources == ["MANDT"] for m in mandt_mappings), "MANDT should map directly without renaming"

    # 2. CARRNAME - comes only from AT_SFLIGHT
    carrname_mappings = [m for m in parsed_lineage.mappings if m.target == "CARRNAME"]
    assert len(carrname_mappings) == 1, "CARRNAME should have exactly one source"
    assert carrname_mappings[0].data_source == ds_at_sflight
    assert carrname_mappings[0].sources == ["CARRNAME"]

    # 3. SEATSMAX_ALL - comes from AT_SFLIGHT
    seatsmax_mappings = [m for m in parsed_lineage.mappings if m.target == "SEATSMAX_ALL"]
    assert len(seatsmax_mappings) == 1
    assert seatsmax_mappings[0].data_source == ds_at_sflight
    assert seatsmax_mappings[0].sources == ["SEATSMAX_ALL"]

    # 4. USAGE_PCT - calculated formula column (CRITICAL TEST)
    usage_pct_mappings = [m for m in parsed_lineage.mappings if m.target == "USAGE_PCT"]

    # Should have mappings from AT_SFLIGHT (formula references SEATSOCC_ALL and SEATSMAX_ALL)
    usage_pct_at_sflight = [m for m in usage_pct_mappings if m.data_source == ds_at_sflight]
    assert len(usage_pct_at_sflight) >= 1, (
        f"USAGE_PCT should have at least one lineage from AT_SFLIGHT, got {len(usage_pct_at_sflight)}"
    )

    # CRITICAL: Verify formula mappings use actual source column names from AT_SFLIGHT
    # The formula references SEATSOCC_ALL and SEATSMAX_ALL
    formula_mappings = [m for m in usage_pct_at_sflight if m.formula is not None]
    assert len(formula_mappings) >= 1, "Should have at least one mapping with formula"

    # Collect all source columns from formula mappings
    all_formula_sources = set()
    for m in formula_mappings:
        all_formula_sources.update(m.sources)

    # The formula should reference both columns
    assert "SEATSOCC_ALL" in all_formula_sources, f"Formula should reference SEATSOCC_ALL, got: {all_formula_sources}"
    assert "SEATSMAX_ALL" in all_formula_sources, f"Formula should reference SEATSMAX_ALL, got: {all_formula_sources}"

    # Verify formula text is preserved in at least one mapping
    assert any('"SEATSOCC_ALL"' in m.formula and '"SEATSMAX_ALL"' in m.formula for m in formula_mappings), (
        "Formula text should be preserved with both column references"
    )

    # Verify no mappings reference intermediate calculation view names as sources
    # All sources should be actual table column names
    for mapping in parsed_lineage.mappings:
        for source_col in mapping.sources:
            # Source column names should not contain calculation view IDs
            assert not source_col.startswith("Aggregation_"), (
                f"Source should be table column, not calculation view: {source_col}"
            )
            assert not source_col.startswith("Projection_"), (
                f"Source should be table column, not calculation view: {source_col}"
            )
            assert not source_col.startswith("Union_"), (
                f"Source should be table column, not calculation view: {source_col}"
            )

    # Verify datasources are real tables or views, not logical intermediate views
    for source in parsed_lineage.sources:
        assert source.source_type in [
            ViewType.DATA_BASE_TABLE,
            ViewType.ATTRIBUTE_VIEW,
            ViewType.ANALYTIC_VIEW,
            ViewType.CALCULATION_VIEW,
        ], f"Datasource should be a real entity, not LOGICAL: {source}"
        assert source.source_type != ViewType.LOGICAL, f"Final lineage should not contain LOGICAL datasources: {source}"


# ---- Tests for TABLE_FUNCTION support (issue #24586) ----


def test_sap_hana_stored_procedure_model() -> None:
    """Verify SapHanaStoredProcedure model validates from lowercase keys returned by hdbcli _asdict()"""
    row_data = {
        "function_name": "my-package::TF_ORDERS",
        "schema_name": "SYSTEM",
        "definition": "FUNCTION my-package::TF_ORDERS() RETURNS TABLE ...",
    }
    sp = SapHanaStoredProcedure.model_validate(row_data)
    assert sp.name == "my-package::TF_ORDERS"
    assert sp.schema_name == "SYSTEM"
    assert sp.definition == "FUNCTION my-package::TF_ORDERS() RETURNS TABLE ..."


def test_sap_hana_stored_procedure_model_none_definition() -> None:
    """Verify SapHanaStoredProcedure handles None definition from SYS.FUNCTIONS"""
    row_data = {
        "function_name": "TF_SIMPLE",
        "schema_name": "SYSTEM",
        "definition": None,
    }
    sp = SapHanaStoredProcedure.model_validate(row_data)
    assert sp.name == "TF_SIMPLE"
    assert sp.definition is None


def test_parse_calculation_view_with_table_function() -> None:
    """Test parsing a real CDATA XML that references a TABLE_FUNCTION data source.

    Uses a real calculation view exported from HANA Studio where CV_TF_ORDERS
    references table function my-package::TF_ORDERS through a Projection view.
    This validates:
    - TABLE_FUNCTION is recognized as a valid ViewType from the XML
    - Column mappings are correctly traced through the Projection layer
    - The DataSource location preserves the package::name format
    """
    with open(RESOURCES_DIR / "custom" / "cdata_calculation_view_table_function.xml") as file:  # noqa: PTH123
        cdata = file.read()
        parse_fn = parse_registry.registry.get(ViewType.CALCULATION_VIEW.value)
        parsed_lineage: ParsedLineage = parse_fn(cdata)

    ds_tf = DataSource(
        name="TF_ORDERS",
        location="my-package::TF_ORDERS",
        source_type=ViewType.TABLE_FUNCTION,
    )

    assert parsed_lineage
    assert parsed_lineage.sources == {ds_tf}
    assert len(parsed_lineage.mappings) == 3

    targets = {m.target for m in parsed_lineage.mappings}
    assert targets == {"ORDER_ID", "QUANTITY", "PRICE"}

    for m in parsed_lineage.mappings:
        assert m.data_source == ds_tf
        assert m.sources == [m.target]
        assert m.formula is None


def test_get_entity_delegates_to_table_function_for_table_function_type() -> None:
    """Test that get_entity routes TABLE_FUNCTION sources to _get_table_function_entity,
    not to the regular Table FQN-based lookup.
    This follows the same pattern as test_schema_mapping_in_datasource.
    """
    ds = DataSource(
        name="TF_ORDERS",
        location="my-package::TF_ORDERS",
        source_type=ViewType.TABLE_FUNCTION,
    )

    mock_metadata = MagicMock()
    mock_engine = MagicMock()
    mock_sp = MagicMock()

    with patch.object(ds, "_get_table_function_entity", return_value=mock_sp) as mock_fn:
        result = ds.get_entity(metadata=mock_metadata, engine=mock_engine, service_name="test_service")
        mock_fn.assert_called_once_with(metadata=mock_metadata, service_name="test_service")
        assert result is mock_sp


def test_get_table_function_entity_encodes_fqn_and_searches_es() -> None:
    """Test _get_table_function_entity encodes :: separators and searches via ES.

    SAP HANA table function names use :: (e.g. my-package::TF_ORDERS),
    but OpenMetadata FQNs encode :: as __reserved__colon__. This test verifies
    the encoding is applied before the ES search.
    """
    ds = DataSource(
        name="TF_ORDERS",
        location="my-package::TF_ORDERS",
        source_type=ViewType.TABLE_FUNCTION,
    )

    mock_metadata = MagicMock()
    mock_sp = MagicMock()
    mock_metadata.es_search_from_fqn.return_value = [mock_sp]

    with patch(
        "metadata.ingestion.source.database.saphana.cdata_parser.get_entity_from_es_result",
        return_value=mock_sp,
    ) as mock_get_entity:
        result = ds._get_table_function_entity(metadata=mock_metadata, service_name="sap-hana-svc")

    call_args = mock_metadata.es_search_from_fqn.call_args
    assert call_args.kwargs["entity_type"] is StoredProcedure
    search_string = call_args.kwargs["fqn_search_string"]
    assert "my-package__reserved__colon__TF_ORDERS" in search_string
    assert "sap-hana-svc" in search_string
    assert "::" not in search_string

    mock_get_entity.assert_called_once()
    assert result is mock_sp


def test_get_table_function_entity_returns_none_when_not_found() -> None:
    """Test _get_table_function_entity returns None when the table function
    has not been ingested yet (ES returns no results)."""
    ds = DataSource(
        name="TF_MISSING",
        location="pkg::TF_MISSING",
        source_type=ViewType.TABLE_FUNCTION,
    )

    mock_metadata = MagicMock()
    mock_metadata.es_search_from_fqn.return_value = None

    with patch(
        "metadata.ingestion.source.database.saphana.cdata_parser.get_entity_from_es_result",
        return_value=None,
    ):
        result = ds._get_table_function_entity(metadata=mock_metadata, service_name="sap-hana-svc")

    assert result is None


def test_to_request_skips_source_when_entity_not_found() -> None:
    """Test that to_request gracefully skips sources whose entity cannot be resolved.
    This follows the same pattern as test_parsed_lineage_with_schema_mapping.
    """
    ds = DataSource(
        name="TF_MISSING",
        location="pkg::TF_MISSING",
        source_type=ViewType.TABLE_FUNCTION,
    )
    mapping = ColumnMapping(data_source=ds, sources=["COL"], target="COL")
    parsed = ParsedLineage(mappings=[mapping], sources={ds})

    mock_metadata = MagicMock()
    mock_engine = MagicMock()
    mock_to_entity = MagicMock()
    mock_to_entity.fullyQualifiedName.root = "svc.db.schema.cv"

    with patch(
        "metadata.ingestion.source.database.saphana.cdata_parser.DataSource.get_entity",
        return_value=None,
    ):
        results = list(
            parsed.to_request(
                metadata=mock_metadata,
                engine=mock_engine,
                service_name="test_service",
                to_entity=mock_to_entity,
            )
        )

    assert len(results) == 0


def test_get_stored_procedures_with_filter() -> None:
    """Test get_stored_procedures queries SYS.FUNCTIONS and applies name filter.
    Follows the same pattern as test_get_stored_procedures in test_mssql.py.
    """
    from metadata.ingestion.source.database.saphana.metadata import SaphanaSource

    mock_source = MagicMock(spec=SaphanaSource)
    mock_source.source_config = MagicMock()
    mock_source.source_config.includeStoredProcedures = True

    mock_context = MagicMock()
    mock_context.database_schema = "SYSTEM"
    mock_source.context = MagicMock()
    mock_source.context.get.return_value = mock_context

    class MockRow:
        """Simulates SQLAlchemy Row returned by hdbcli with lowercase keys"""

        def __init__(self, data):
            self._data = data

        def _asdict(self):
            return self._data

    mock_rows = [
        MockRow(
            {
                "function_name": "pkg::TF_INCLUDE",
                "schema_name": "SYSTEM",
                "definition": "...",
            }
        ),
        MockRow(
            {
                "function_name": "pkg::TF_EXCLUDE",
                "schema_name": "SYSTEM",
                "definition": "...",
            }
        ),
    ]

    mock_conn = MagicMock()
    mock_result = MagicMock()
    mock_result.all.return_value = mock_rows
    mock_conn.execute.return_value = mock_result

    mock_engine = MagicMock()
    mock_engine.connect.return_value.__enter__ = MagicMock(return_value=mock_conn)
    mock_engine.connect.return_value.__exit__ = MagicMock(return_value=False)
    mock_source.engine = mock_engine

    def mock_is_filtered(name):
        return "EXCLUDE" in name

    mock_source.is_stored_procedure_filtered = mock_is_filtered

    results = list(SaphanaSource.get_stored_procedures(mock_source))

    assert len(results) == 1
    assert results[0].name == "pkg::TF_INCLUDE"
    assert results[0].schema_name == "SYSTEM"


def test_get_stored_procedures_disabled() -> None:
    """Test get_stored_procedures is a no-op when includeStoredProcedures is False"""
    from metadata.ingestion.source.database.saphana.metadata import SaphanaSource

    mock_source = MagicMock(spec=SaphanaSource)
    mock_source.source_config = MagicMock()
    mock_source.source_config.includeStoredProcedures = False

    results = list(SaphanaSource.get_stored_procedures(mock_source))
    assert len(results) == 0


def test_get_stored_procedures_bad_row_does_not_abort() -> None:
    """A single unparseable row should not abort the generator.

    The try/except must be *inside* the for-loop so that remaining
    rows are still yielded and the failure is surfaced via status.failed().
    """
    from metadata.ingestion.source.database.saphana.metadata import SaphanaSource

    mock_source = MagicMock(spec=SaphanaSource)
    mock_source.source_config = MagicMock()
    mock_source.source_config.includeStoredProcedures = True

    mock_context = MagicMock()
    mock_context.database_schema = "SYSTEM"
    mock_source.context = MagicMock()
    mock_source.context.get.return_value = mock_context

    class MockRow:
        def __init__(self, data):
            self._data = data

        def _asdict(self):
            return self._data

    mock_rows = [
        MockRow(
            {
                "function_name": "TF_GOOD_1",
                "schema_name": "SYSTEM",
                "definition": "...",
            }
        ),
        # Bad row: missing required field 'function_name'
        MockRow({"schema_name": "SYSTEM", "definition": "..."}),
        MockRow(
            {
                "function_name": "TF_GOOD_2",
                "schema_name": "SYSTEM",
                "definition": "...",
            }
        ),
    ]

    mock_conn = MagicMock()
    mock_result = MagicMock()
    mock_result.all.return_value = mock_rows
    mock_conn.execute.return_value = mock_result

    mock_engine = MagicMock()
    mock_engine.connect.return_value.__enter__ = MagicMock(return_value=mock_conn)
    mock_engine.connect.return_value.__exit__ = MagicMock(return_value=False)
    mock_source.engine = mock_engine

    mock_source.is_stored_procedure_filtered = MagicMock(return_value=False)
    mock_source.status = MagicMock()

    results = list(SaphanaSource.get_stored_procedures(mock_source))

    # Both good rows should be yielded — the bad row must not abort the generator
    assert len(results) == 2
    assert results[0].name == "TF_GOOD_1"
    assert results[1].name == "TF_GOOD_2"

    # The failure should have been surfaced
    mock_source.status.failed.assert_called_once()


def test_yield_stored_procedure_creates_request() -> None:
    """Test yield_stored_procedure produces a valid CreateStoredProcedureRequest.
    Follows the same pattern as test_yield_stored_procedure in test_mariadb.py.
    """
    from metadata.ingestion.source.database.saphana.metadata import SaphanaSource

    stored_proc = SapHanaStoredProcedure.model_validate(
        {
            "function_name": "my-package::TF_ORDERS",
            "schema_name": "SYSTEM",
            "definition": "FUNCTION my-package::TF_ORDERS() RETURNS TABLE (ORDER_ID INT)",
        }
    )

    mock_source = MagicMock(spec=SaphanaSource)
    mock_source.metadata = MagicMock()
    mock_source.register_record_stored_proc_request = MagicMock()

    mock_context = MagicMock()
    mock_context.database_service = "sap-hana-svc"
    mock_context.database = "SYSTEMDB"
    mock_context.database_schema = "SYSTEM"
    mock_source.context = MagicMock()
    mock_source.context.get.return_value = mock_context

    with patch(
        "metadata.ingestion.source.database.saphana.metadata.fqn.build",
        return_value="sap-hana-svc.SYSTEMDB.SYSTEM",
    ):
        results = list(SaphanaSource.yield_stored_procedure(mock_source, stored_proc))

    assert len(results) == 1
    assert results[0].right is not None
    request = results[0].right
    assert isinstance(request, CreateStoredProcedureRequest)
    # EntityName encodes :: as __reserved__colon__ via replace_separators
    assert "TF_ORDERS" in str(request.name.root)
    assert request.storedProcedureType == StoredProcedureType.Function
    assert request.storedProcedureCode.code == "FUNCTION my-package::TF_ORDERS() RETURNS TABLE (ORDER_ID INT)"
    mock_source.register_record_stored_proc_request.assert_called_once_with(request)


def test_yield_stored_procedure_empty_definition() -> None:
    """Test yield_stored_procedure uses empty string when definition is None"""
    from metadata.ingestion.source.database.saphana.metadata import SaphanaSource

    stored_proc = SapHanaStoredProcedure.model_validate(
        {
            "function_name": "TF_SIMPLE",
            "schema_name": "SYSTEM",
            "definition": None,
        }
    )

    mock_source = MagicMock(spec=SaphanaSource)
    mock_source.metadata = MagicMock()
    mock_source.register_record_stored_proc_request = MagicMock()

    mock_context = MagicMock()
    mock_context.database_service = "sap-hana-svc"
    mock_context.database = "SYSTEMDB"
    mock_context.database_schema = "SYSTEM"
    mock_source.context = MagicMock()
    mock_source.context.get.return_value = mock_context

    with patch(
        "metadata.ingestion.source.database.saphana.metadata.fqn.build",
        return_value="sap-hana-svc.SYSTEMDB.SYSTEM",
    ):
        results = list(SaphanaSource.yield_stored_procedure(mock_source, stored_proc))

    assert len(results) == 1
    request = results[0].right
    assert request.storedProcedureCode.code == ""


# ---------------------------------------------------------------------------
# SQL-based lineage via the shared LineageSource (issue #24764)
#
# SAP HANA Cloud has no _SYS_REPO, so the CDATA pass yields nothing there and
# these SQL paths carry the entire result.
# ---------------------------------------------------------------------------


def test_lineage_source_uses_the_shared_framework() -> None:
    """The source must inherit LineageSource, or Cloud gets no lineage at all.

    The CDATA pass only reads _SYS_REPO, which does not exist on HANA Cloud.
    """
    assert issubclass(SaphanaLineageSource, LineageSource)
    assert issubclass(SaphanaLineageSource, SapHanaQueryParserSource)
    # QueryParserSource requires both to build the query-history statement.
    assert SaphanaLineageSource.sql_stmt
    assert SaphanaLineageSource.filters


def test_query_history_statement_formats_into_valid_sql() -> None:
    """The statement must survive .format() with the values the framework passes."""
    sql = SAPHANA_QUERY_HISTORY_STATEMENT.format(
        filters=SaphanaLineageSource.filters,
        start_time="2026-09-09 00:00:00",
        end_time="2026-09-10 00:00:00",
        result_limit=100,
    )

    # The framework maps these aliases onto TableQuery, so all of them must survive.
    for column in (
        "user_name",
        "database_name",
        "schema_name",
        "aborted",
        "query_text",
        "start_time",
        "duration",
        "end_time",
    ):
        assert f"AS {column}" in sql

    # database_name has to resolve to the real database rather than being selected as
    # NULL, because it becomes the database level of every FQN the parsed lineage
    # resolves against. Nulled, the edges have nowhere to land.
    assert "(SELECT DATABASE_NAME FROM SYS.M_DATABASE) AS database_name" in sql
    assert "NULL AS database_name" not in sql

    assert "SYS.M_SQL_PLAN_CACHE" in sql
    assert "LIMIT 100" in sql
    # Escaped literal braces must not leak through as format placeholders.
    assert '{"app": "OpenMetadata"' in sql


def test_query_filters_select_only_data_movement() -> None:
    """The filter must catch statements that move data and ignore plain reads.

    HANA's plan cache holds no DDL at all, so CREATE TABLE AS SELECT is absent by
    construction and is deliberately not matched here.
    """
    filters = SaphanaLineageSource.filters

    assert "INSERT%INTO%SELECT%" in filters
    assert "MERGE%INTO%" in filters
    # A plain SELECT moves nothing and would only add noise.
    assert "'SELECT%'" not in filters


def _lineage_source_with(source_config: DatabaseServiceQueryLineagePipeline) -> SaphanaLineageSource:
    """Build the source without touching a real engine"""
    with (
        patch.object(SaphanaLineageSource, "test_connection"),
        patch("metadata.ingestion.source.database.query_parser_source.get_ssl_connection"),
    ):
        return SaphanaLineageSource(
            config=WorkflowSource(
                type="saphana-lineage",
                serviceName="test_sap_hana",
                serviceConnection=DatabaseConnection(
                    config=SapHanaConnection(
                        connection=SapHanaSQLConnection(username="test", password="test", hostPort="localhost:39015")
                    )
                ),
                sourceConfig=SourceConfig(config=source_config),
            ),
            metadata=create_autospec(OpenMetadata),
        )


def test_query_history_failure_is_contained() -> None:
    """An unreadable plan cache must not stop the other passes.

    yield_table_query does not guard its own execute, so a restricted
    SYS.M_SQL_PLAN_CACHE raises. Only that pass is guarded, so view lineage still runs.
    """
    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline())

    def explode(*_, **__):
        # What a restricted read actually raises, and the only family the guard catches.
        raise ProgrammingError("SELECT 1", None, Exception("insufficient privilege: SYS.M_SQL_PLAN_CACHE"))

    with patch.object(LineageSource, "yield_query_lineage", side_effect=explode):
        results = list(source.yield_query_lineage())

    # Surfaced on the workflow status rather than swallowed, so the run is not
    # reported as a clean success that happened to produce nothing.
    assert len(results) == 1
    assert results[0].right is None
    assert "CATALOG READ" in results[0].left.error


def test_iter_reaches_the_repository_pass_after_a_query_failure() -> None:
    """The failure must be contained inside _iter, not just inside the one method.

    Asserting on yield_query_lineage alone would stay green if _iter stopped before
    the repository pass, which is the regression that actually costs lineage.
    """
    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline())

    def explode(*_, **__):
        # What a restricted read actually raises, and the only family the guard catches.
        raise ProgrammingError("SELECT 1", None, Exception("insufficient privilege: SYS.M_SQL_PLAN_CACHE"))

    # A sentinel rather than a call recorder, so the repository pass has to reach _iter's
    # output and not merely be invoked and discarded.
    repository_edge = Either(
        right=OMetaFQNLineageRequest(
            from_entity_fqn="test_sap_hana.H00.GE370603.LT_CUSTOMER",
            from_entity_type="table",
            to_entity_fqn="test_sap_hana.H00._sys_bic.my-package/CV",
            to_entity_type="table",
        )
    )

    with (
        patch.object(LineageSource, "yield_query_lineage", side_effect=explode),
        patch.object(LineageSource, "yield_view_lineage", return_value=iter([])),
        patch.object(SaphanaLineageSource, "yield_cdata_lineage", return_value=iter([repository_edge])),
    ):
        results = list(source._iter())

    assert repository_edge in results
    assert any(either.left is not None for either in results)


def test_view_pass_failure_still_surfaces() -> None:
    """A view-pass failure must not be swallowed.

    On SAP HANA Cloud the view pass is the entire result, so hiding its failure would
    report success while producing no lineage at all.
    """
    source = _lineage_source_with(
        DatabaseServiceQueryLineagePipeline(processQueryLineage=False, processStoredProcedureLineage=False)
    )

    def explode(*_, **__):
        raise RuntimeError("view definition parsing blew up")

    # The real LineageSource._iter runs, so this also proves the view pass is reached at
    # all. Patching _iter itself would stay green if the pass were skipped entirely.
    with (
        patch.object(LineageSource, "yield_view_lineage", side_effect=explode),
        pytest.raises(RuntimeError, match="view definition parsing blew up"),
    ):
        list(source._iter())


def test_query_filters_match_real_statement_shapes() -> None:
    """The DML filter must survive what the plan cache actually stores.

    Statements keep the whitespace they were submitted with, and tools routinely prefix
    DML with a comment, so a filter anchored at character one silently drops real DML.
    A leading wildcard is not the answer either, because it matches a SELECT that merely
    quotes the keyword.
    """
    filters = SaphanaLineageSource.filters

    # Leading comments and whitespace are stripped before the keyword is matched.
    assert "REPLACE_REGEXPR" in filters
    assert "LTRIM(" in filters
    # Still anchored afterwards, so a quoted keyword mid-statement does not match.
    assert "LIKE 'INSERT%INTO%SELECT%'" in filters
    assert "LIKE '%INSERT" not in filters


def test_real_plan_cache_statement_resolves_to_lineage() -> None:
    """The statements this connector selects must actually resolve under its dialect.

    SAP HANA has no dialect of its own in the parser, so it runs as ANSI. This pins
    that pairing against a statement taken verbatim from a live HANA plan cache,
    which is what the filters above are written to select.
    """
    statement = 'INSERT INTO "LT_ORDER_ARCHIVE" SELECT ORDER_ID, CUSTOMER_ID, AMOUNT FROM "LT_ORDER"'

    parser = LineageParser(statement, dialect=Dialect.ANSI)

    assert parser.query_parsing_failure_reason is None
    assert {str(table).split(".")[-1].lower() for table in parser.source_tables} == {"lt_order"}
    assert {str(table).split(".")[-1].lower() for table in parser.target_tables} == {"lt_order_archive"}
    assert len(parser.column_lineage) == 3


def test_saphana_maps_to_the_ansi_dialect() -> None:
    """The parser has no HANA dialect, so the connector depends on the ANSI fallback.

    If that mapping ever changed, every assertion above would still pass while real
    lineage silently stopped resolving.
    """
    assert ConnectionTypeDialectMapper.dialect_of("SapHana") == Dialect.ANSI


def test_cdata_pass_honours_process_view_lineage() -> None:
    """Disabling view lineage must disable the repository pass too.

    Calculation, Analytic and Attribute Views are views, so leaving this pass on
    would keep emitting view edges for a user who turned view lineage off.
    """
    # Both shared passes off, so the real base _iter runs and has nothing to do. Patching
    # it out instead would hide a regression in the gating this test exists to protect.
    source = _lineage_source_with(
        DatabaseServiceQueryLineagePipeline(processViewLineage=False, processQueryLineage=False)
    )
    repository_edge = Either(
        right=OMetaFQNLineageRequest(
            from_entity_fqn="test_sap_hana.H00.GE370603.LT_CUSTOMER",
            from_entity_type="table",
            to_entity_fqn="test_sap_hana.H00._sys_bic.my-package/CV",
            to_entity_type="table",
        )
    )

    with patch.object(SaphanaLineageSource, "yield_cdata_lineage", return_value=iter([repository_edge])) as cdata:
        results = list(source._iter())

    cdata.assert_not_called()
    assert repository_edge not in results


def test_plan_cache_row_becomes_a_table_query() -> None:
    """Run a real plan-cache row through the connector's own SQL path.

    Covers the wiring the other tests mock out: the column aliases the query selects,
    the row-to-TableQuery mapping, and the dialect the parser is handed. A regression
    in any of those would otherwise pass every assertion in this file.
    """
    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline())

    statement = 'INSERT INTO "LT_ORDER_ARCHIVE" SELECT ORDER_ID, CUSTOMER_ID, AMOUNT FROM "LT_ORDER"'

    class Row(dict):
        def _asdict(self):
            return dict(self)

    # The aliases here are exactly the ones SAPHANA_QUERY_HISTORY_STATEMENT selects.
    # database_name carries what M_DATABASE reports, which becomes the database level of
    # every FQN the parsed lineage resolves against. Left null, the edges land nowhere.
    row = Row(
        user_name=None,
        database_name="H00",
        schema_name="GE370603",
        aborted=None,
        query_text=statement,
        start_time=datetime.datetime(2026, 9, 10, 12, 0),
        duration=1.0,
        end_time=datetime.datetime(2026, 9, 10, 12, 0),
    )

    mock_connection = MagicMock()
    mock_connection.execute.return_value = iter([row])
    source.engine.connect.return_value.__enter__ = Mock(return_value=mock_connection)
    source.engine.connect.return_value.__exit__ = Mock()

    with patch.object(SaphanaLineageSource, "get_engine", return_value=iter([source.engine])):
        queries = list(source.yield_table_query())

    assert len(queries) == 1
    assert queries[0].query == statement
    assert queries[0].databaseName == "H00"
    assert queries[0].databaseSchema == "GE370603"
    assert queries[0].serviceName == "test_sap_hana"
    # No HANA dialect exists, so the connector must hand the parser ANSI.
    assert queries[0].dialect == Dialect.ANSI.value


def test_view_pass_skips_repository_models() -> None:
    """The two passes must not both describe a _SYS_BIC view.

    On-premise surfaces calculation, analytic and attribute views as runtime views in
    _SYS_BIC. Where such a view carries a definition, the SQL pass would parse it while
    the CDATA pass emits XML lineage for the same entity, producing duplicate or
    conflicting edges.
    """
    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline())

    repository_view = TableView(
        table_name="pkg/CV_SALES", schema_name="_SYS_BIC", db_name="H00", view_definition="select 1 from dummy"
    )
    plain_view = TableView(
        table_name="LT_V_CHAINED", schema_name="GE370603", db_name="H00", view_definition="select 1 from dummy"
    )

    with patch.object(LineageSource, "view_lineage_producer", return_value=iter([repository_view, plain_view])):
        produced = list(source.view_lineage_producer())

    assert [view.table_name for view in produced] == ["LT_V_CHAINED"]
    assert len(source.status.filtered) == 1


def test_query_history_excludes_sap_internal_schemas() -> None:
    """SAP's own statements must not consume the result limit.

    The statement orders by execution time and truncates at resultLimit, and on an
    on-premise instance the internal statistics and task servers hold the bulk of the
    plan cache. Without this exclusion they crowd user statements out of the window.
    The guard has to sit outside the keyword group, which is a chain of ORs, or it
    would only apply to the last branch.
    """
    # Exactly the reserved prefix: SYS and SYSTEM are ordinary schemas a user can own.
    guard = "AND LEFT(SCHEMA_NAME, 5) <> '_SYS_'"
    assert guard in SAPHANA_QUERY_HISTORY_STATEMENT

    filters = SaphanaLineageSource.filters
    assert filters.count("(") == filters.count(")")
    assert filters.strip().endswith(")")

    sql = SAPHANA_QUERY_HISTORY_STATEMENT.format(
        filters=filters,
        start_time="2026-09-14 00:00:00",
        end_time="2026-09-15 00:00:00",
        result_limit=100,
    )
    assert sql.index(guard) > sql.index(filters.strip())


def _cdata_source_raising(error_code: int | None) -> SaphanaLineageSource:
    """A source whose _SYS_REPO read fails with a given HANA error code."""
    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline())

    orig = Mock()
    orig.errorcode = error_code
    connection = MagicMock()
    connection.execution_options.return_value.execute.side_effect = DBAPIError("SELECT 1", None, orig)
    source.engine.connect.return_value.__enter__ = Mock(return_value=connection)
    source.engine.connect.return_value.__exit__ = Mock(return_value=False)
    return source


@pytest.mark.parametrize("error_code", [362, 259])
def test_missing_sys_repo_is_not_a_failure(error_code: int) -> None:
    """A missing _SYS_REPO is the normal state on HANA Cloud, not an error.

    This is the whole Cloud path: the classic repository was never carried over, so the
    read always fails there and the SQL passes carry the entire result. Were this to
    escape, every Cloud run would abort instead of producing view and query lineage.
    """
    source = _cdata_source_raising(error_code)

    assert list(source.yield_cdata_lineage()) == []
    assert source.status.failures == []


def test_an_unexpected_repository_error_still_surfaces() -> None:
    """Only the two "it is not there" codes are swallowed.

    A dropped connection, a timeout or a missing privilege must not be reported as a
    clean run that happened to find no repository models.
    """
    source = _cdata_source_raising(258)

    with pytest.raises(DBAPIError):
        list(source.yield_cdata_lineage())


@pytest.mark.parametrize(
    ("statements_read", "expected"),
    [(2, "No lineage was created from 2 analysed queries"), (0, "no queries were found to analyse")],
)
def test_no_edge_warning_distinguishes_an_empty_source(statements_read: int, expected: str) -> None:
    """The two no-edge diagnoses must be told apart by statements read, not by queries.

    A CreateQueryRequest is only ever emitted next to an edge, so counting those can
    never reach the "read something, resolved nothing" case: the early return fires
    first. Counting what the producer returned reaches it, and the two cases send a
    reader to different places, an uningested schema against a source with nothing in it.
    """
    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline(processViewLineage=False))

    rows = [
        TableQuery(query="INSERT INTO A SELECT * FROM B", serviceName="test_sap_hana") for _ in range(statements_read)
    ]

    def drain_producer(*_, **__):
        # What the real pass does: pull every row, then emit no edge for any of them.
        list(source.query_lineage_producer())
        return iter([])

    with (
        patch.object(LineageSource, "query_lineage_producer", return_value=iter(rows)),
        patch.object(LineageSource, "_iter", side_effect=drain_producer),
        patch.object(saphana_lineage.logger, "warning") as warning,
    ):
        list(source._iter())

    assert source.statements_read == statements_read
    assert expected in warning.call_args[0][0] % warning.call_args[0][1:]


def test_a_plan_cache_statement_becomes_a_lineage_edge() -> None:
    """The whole query path, end to end, with nothing of ours mocked.

    Every other test here stubs out a stage: the parser tests call LineageParser
    directly, the orchestration tests patch LineageSource._iter, and the row test stops
    at yield_table_query. None of them would catch the stages in between breaking. This
    drives a real plan-cache row through the connector's own _iter and asserts an edge
    comes out, mocking only the two boundaries, the database and the OpenMetadata client.
    """
    # Module-level LRU shared by every test in the process, so a stale entry from an
    # earlier resolution would decide this one.
    sql_lineage.search_cache.clear()

    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline(processViewLineage=False, threads=1))

    statement = 'INSERT INTO "LT_ORDER_ARCHIVE" SELECT ORDER_ID, AMOUNT FROM "LT_ORDER"'

    class Row(dict):
        def _asdict(self):
            return dict(self)

    row = Row(
        user_name=None,
        database_name="H00",
        schema_name="GE370603",
        aborted=None,
        query_text=statement,
        start_time=datetime.datetime(2026, 9, 10, 12, 0),
        duration=1.0,
        end_time=datetime.datetime(2026, 9, 10, 12, 0),
    )

    mock_connection = MagicMock()
    mock_connection.execute.return_value = iter([row])
    source.engine.connect.return_value.__enter__ = Mock(return_value=mock_connection)
    source.engine.connect.return_value.__exit__ = Mock(return_value=False)

    def table(name: str) -> Table:
        fqn = f"test_sap_hana.H00.GE370603.{name}"
        return Table(
            id=uuid.uuid4(),
            name=name,
            fullyQualifiedName=fqn,
            # Column FQNs are what the column-level pairs are built from, so a column
            # carrying only a name yields an edge with no column lineage at all.
            columns=[
                Column(name=column, dataType=DataType.BIGINT, fullyQualifiedName=f"{fqn}.{column}")
                for column in ("ORDER_ID", "AMOUNT")
            ],
        )

    known = {"lt_order_archive": table("LT_ORDER_ARCHIVE"), "lt_order": table("LT_ORDER")}

    def resolve(fqn_search_string: str | None = None, **_) -> list[Table] | None:
        # Longest first, so LT_ORDER does not shadow LT_ORDER_ARCHIVE.
        for name in sorted(known, key=len, reverse=True):
            if name in (fqn_search_string or "").lower():
                return [known[name]]
        return None

    source.metadata.es_search_from_fqn.side_effect = resolve

    with patch.object(SaphanaLineageSource, "get_engine", return_value=iter([source.engine])):
        produced = list(source._iter())

    assert [either.left for either in produced if either.left] == []
    edges = [
        either.right
        for either in produced
        if isinstance(either.right, AddLineageRequest | OMetaLineageRequest | OMetaFQNLineageRequest)
    ]
    assert len(edges) == 1

    # Direction matters: the archive is written from the order table, not the reverse.
    edge = edges[0]
    assert isinstance(edge, OMetaFQNLineageRequest)
    assert edge.from_entity_fqn == "test_sap_hana.H00.GE370603.LT_ORDER"
    assert edge.to_entity_fqn == "test_sap_hana.H00.GE370603.LT_ORDER_ARCHIVE"
    # Sorted because the parser does not preserve the SELECT order.
    pairs = sorted(
        (model_str(column.toColumn), [model_str(source) for source in column.fromColumns or []])
        for column in (edge.lineage_details.columnsLineage or [])
    )
    assert pairs == [
        ("test_sap_hana.H00.GE370603.LT_ORDER_ARCHIVE.AMOUNT", ["test_sap_hana.H00.GE370603.LT_ORDER.AMOUNT"]),
        ("test_sap_hana.H00.GE370603.LT_ORDER_ARCHIVE.ORDER_ID", ["test_sap_hana.H00.GE370603.LT_ORDER.ORDER_ID"]),
    ]


def test_a_view_definition_becomes_a_lineage_edge() -> None:
    """The view path end to end, which is the whole of lineage on HANA Cloud.

    The plan-cache test covers the query path. This covers the other one, so a change
    that left Cloud view lineage empty cannot pass while the query path still works.
    """
    sql_lineage.search_cache.clear()

    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline(processQueryLineage=False, threads=1))

    # As metadata ingestion stores it: the dialect names the target, without which the
    # parser has nothing to attach column pairs to.
    view = TableView(
        table_name="LT_V_CUSTOMER_SIMPLE",
        schema_name="GE370603",
        db_name="H00",
        view_definition=(
            'CREATE VIEW "GE370603"."LT_V_CUSTOMER_SIMPLE" AS SELECT CUSTOMER_ID, CUSTOMER_NAME FROM "LT_CUSTOMER"'
        ),
    )

    def table(name: str) -> Table:
        fqn = f"test_sap_hana.H00.GE370603.{name}"
        return Table(
            id=uuid.uuid4(),
            name=name,
            fullyQualifiedName=fqn,
            columns=[
                Column(name=column, dataType=DataType.STRING, fullyQualifiedName=f"{fqn}.{column}")
                for column in ("CUSTOMER_ID", "CUSTOMER_NAME")
            ],
        )

    known = {"lt_v_customer_simple": table("LT_V_CUSTOMER_SIMPLE"), "lt_customer": table("LT_CUSTOMER")}

    def resolve(fqn_search_string: str | None = None, **_) -> list[Table] | None:
        for name in sorted(known, key=len, reverse=True):
            if name in (fqn_search_string or "").lower():
                return [known[name]]
        return None

    source.metadata.es_search_from_fqn.side_effect = resolve

    # The view pass resolves its own target by FQN rather than through the search index.
    def get_by_name(fqn: str | None = None, **_) -> Table | None:
        for name in sorted(known, key=len, reverse=True):
            if name in str(fqn).lower():
                return known[name]
        return None

    source.metadata.get_by_name.side_effect = get_by_name

    with patch.object(LineageSource, "view_lineage_producer", return_value=iter([view])):
        produced = list(source._iter())

    edges = [
        either.right
        for either in produced
        if isinstance(either.right, AddLineageRequest | OMetaLineageRequest | OMetaFQNLineageRequest)
    ]
    assert len(edges) == 1
    edge = edges[0]
    request = edge.lineage_request if isinstance(edge, OMetaLineageRequest) else edge
    assert isinstance(request, OMetaFQNLineageRequest)
    assert request.from_entity_fqn == "test_sap_hana.H00.GE370603.LT_CUSTOMER"
    assert request.to_entity_fqn == "test_sap_hana.H00.GE370603.LT_V_CUSTOMER_SIMPLE"

    # Column level lineage is the reason the definition is given a target at all, so a
    # table-level edge alone means the wrapping has stopped working.
    pairs = sorted(
        (model_str(column.toColumn), [model_str(source) for source in column.fromColumns or []])
        for column in (request.lineage_details.columnsLineage or [])
    )
    assert pairs == [
        (
            "test_sap_hana.H00.GE370603.LT_V_CUSTOMER_SIMPLE.CUSTOMER_ID",
            ["test_sap_hana.H00.GE370603.LT_CUSTOMER.CUSTOMER_ID"],
        ),
        (
            "test_sap_hana.H00.GE370603.LT_V_CUSTOMER_SIMPLE.CUSTOMER_NAME",
            ["test_sap_hana.H00.GE370603.LT_CUSTOMER.CUSTOMER_NAME"],
        ),
    ]


def test_a_non_database_failure_is_not_disguised_as_a_privilege_error() -> None:
    """The query guard covers the database read, not the parsing that follows it.

    yield_query_lineage also runs the parser and the lineage pipeline. A guard catching
    everything would report a parser regression as a missing CATALOG READ and drop the
    rest of the run's query lineage, which is the kind of failure that has to be loud.
    """
    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline())

    def explode(*_, **__):
        raise RuntimeError("the parser blew up")

    with (
        patch.object(LineageSource, "yield_query_lineage", side_effect=explode),
        pytest.raises(RuntimeError, match="the parser blew up"),
    ):
        list(source.yield_query_lineage())


def test_no_lineage_warning_names_the_disabled_passes() -> None:
    """Neither pass ran, so neither pass is worth diagnosing.

    Telling an operator to check CATALOG READ, or that only view definitions were read,
    is wrong when the pipeline was configured to read nothing at all. The configuration
    itself is the finding, so the warning says so.
    """
    source = _lineage_source_with(
        DatabaseServiceQueryLineagePipeline(processViewLineage=False, processQueryLineage=False)
    )

    # The real base _iter runs. With both passes off it has no database work to do, so
    # patching it out would only hide a regression in that gating.
    with patch.object(saphana_lineage.logger, "warning") as warning:
        assert list(source._iter()) == []

    assert "both View Lineage and Query Lineage are turned off" in warning.call_args[0][0]


def test_one_bad_statement_does_not_silence_the_diagnosis() -> None:
    """A single unparseable statement is not a reason to withhold the advice.

    Only a pass that failed outright has explained itself. One statement failing among
    many says nothing about why the others produced no edges, and the tables being
    uningested stays the likeliest cause, so the guidance still has to appear.
    """
    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline(processViewLineage=False))

    rows = [TableQuery(query="INSERT INTO A SELECT * FROM B", serviceName="test_sap_hana") for _ in range(3)]
    failure = Either(left=StackTraceError(name="one statement", error="could not parse"))

    # Routed through the query pass rather than injected into _iter, because that is the
    # only place the failure can be told apart from a view one.
    def query_pass(*_, **__):
        list(source.query_lineage_producer())
        return iter([failure])

    with (
        patch.object(LineageSource, "query_lineage_producer", return_value=iter(rows)),
        patch.object(LineageSource, "yield_query_lineage", side_effect=query_pass),
        patch.object(saphana_lineage.logger, "warning") as warning,
    ):
        list(source._iter())

    message = warning.call_args[0][0] % warning.call_args[0][1:]
    assert "No lineage was created from 3 analysed queries" in message
    assert "1 of which reported an error above" in message
    assert "run metadata ingestion for this service first" in message


def test_a_view_failure_is_not_counted_as_a_failed_query() -> None:
    """Both passes report failures the same way, so attribution has to be deliberate.

    _iter sees one interleaved stream, where a failed view definition and a failed
    statement are indistinguishable. Counting there would let the warning tell an
    operator that a query failed when no query did.
    """
    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline())

    rows = [TableQuery(query="INSERT INTO A SELECT * FROM B", serviceName="test_sap_hana")]
    view_failure = Either(left=StackTraceError(name="a view", error="could not parse the definition"))

    def query_pass(*_, **__):
        list(source.query_lineage_producer())
        return iter([])

    with (
        patch.object(LineageSource, "query_lineage_producer", return_value=iter(rows)),
        patch.object(LineageSource, "yield_query_lineage", side_effect=query_pass),
        # The shared view pass, so the failure reaches _iter the way a real one would.
        patch.object(LineageSource, "yield_view_lineage", return_value=iter([view_failure])),
        patch.object(SaphanaLineageSource, "yield_cdata_lineage", return_value=iter([])),
        patch.object(saphana_lineage.logger, "warning") as warning,
    ):
        list(source._iter())

    assert source.query_failures == 0
    assert "reported an error above" not in warning.call_args[0][0]


def test_a_reported_query_failure_is_not_talked_over() -> None:
    """A surfaced failure already carries the real cause.

    The no-edge diagnosis guesses at a cause. Running it after the query pass has
    already reported one would hand the operator a second, less accurate explanation.
    """
    source = _lineage_source_with(DatabaseServiceQueryLineagePipeline(processViewLineage=False))

    def explode(*_, **__):
        raise ProgrammingError("SELECT 1", None, Exception("insufficient privilege: SYS.M_SQL_PLAN_CACHE"))

    with (
        patch.object(LineageSource, "yield_query_lineage", side_effect=explode),
        patch.object(saphana_lineage.logger, "warning") as warning,
    ):
        results = list(source._iter())

    assert any(either.left is not None for either in results)
    warning.assert_not_called()


@pytest.mark.parametrize(
    ("stored", "expected"),
    [
        (
            "SELECT A FROM T",
            'CREATE VIEW "GE370603"."LT_V" AS SELECT A FROM T',
        ),
        # Already named, so prefixing again would nest one CREATE inside another.
        (
            "CREATE VIEW X AS SELECT A FROM T",
            "CREATE VIEW X AS SELECT A FROM T",
        ),
        ("CREATE OR REPLACE VIEW X AS SELECT A FROM T", "CREATE OR REPLACE VIEW X AS SELECT A FROM T"),
        # The words also occur inside data. Reading this as a name would skip the prefix
        # and cost the view exactly the column lineage the prefix exists to add.
        (
            "SELECT 'CREATE VIEW x AS' AS LABEL FROM T",
            'CREATE VIEW "GE370603"."LT_V" AS SELECT \'CREATE VIEW x AS\' AS LABEL FROM T',
        ),
        ("  CREATE VIEW X AS SELECT A FROM T", "  CREATE VIEW X AS SELECT A FROM T"),
        # The upstream method raises rather than returning nothing, so this only guards
        # against that changing under us.
        ("", ""),
    ],
)
def test_view_definitions_are_given_a_target(stored: str, expected: str) -> None:
    """SYS.VIEWS.DEFINITION stores the SELECT body without the CREATE VIEW that names it.

    The parser only derives column-level pairs once a statement has a target, so a bare
    SELECT costs every SAP HANA view its column lineage. Vertica and Redshift prefix the
    same way for the same reason.
    """
    dialect = HANAHDBCLIDialect()
    dialect.default_schema_name = "GE370603"

    with patch.object(saphana_metadata, "_sqlalchemy_hana_get_view_definition", return_value=stored) as upstream:
        result = saphana_metadata._get_view_definition(dialect, MagicMock(), "LT_V", schema="GE370603")

    assert upstream.called
    assert result == expected


@pytest.mark.parametrize(
    ("schema", "view", "expected"),
    [
        ("GE370603", "my-view", '"GE370603"."my-view"'),
        # A double quote inside a name would otherwise close the identifier early and
        # leave the parser with SQL it cannot read, costing that view its lineage.
        ('sales"north', 'v"1', '"sales""north"."v""1"'),
    ],
)
def test_awkward_view_names_survive_the_prefix(schema: str, view: str, expected: str) -> None:
    """HANA allows hyphens and embedded quotes, so the prefix has to escape them.

    Quoting by hand would turn `sales"north` into `"sales"north"`, which ends the
    identifier at the second quote. The dialect's preparer doubles it instead.
    """
    dialect = HANAHDBCLIDialect()
    dialect.default_schema_name = schema

    with patch.object(saphana_metadata, "_sqlalchemy_hana_get_view_definition", return_value="SELECT A FROM T"):
        result = saphana_metadata._get_view_definition(dialect, MagicMock(), view, schema=schema)

    assert result == f"CREATE VIEW {expected} AS SELECT A FROM T"
    # The point of escaping is that the parser can still read it.
    assert LineageParser(result, Dialect.ANSI, timeout_seconds=30).target_tables


def test_a_named_view_definition_yields_column_pairs() -> None:
    """The prefix exists for column lineage, so assert that is what it buys.

    A bare SELECT resolves no target, and the shared path then emits a table-level edge
    with no column pairs at all. This is the behaviour the whole change turns on.
    """
    bare = 'SELECT CUSTOMER_ID, CUSTOMER_NAME FROM "LT_CUSTOMER"'
    named = f'CREATE VIEW "GE370603"."LT_V" AS {bare}'

    assert LineageParser(bare, Dialect.ANSI, timeout_seconds=30).target_tables == []
    assert not LineageParser(bare, Dialect.ANSI, timeout_seconds=30).column_lineage

    parsed = LineageParser(named, Dialect.ANSI, timeout_seconds=30)
    assert [str(target) for target in parsed.target_tables] == ["ge370603.lt_v"]
    assert len(parsed.column_lineage) == 2
