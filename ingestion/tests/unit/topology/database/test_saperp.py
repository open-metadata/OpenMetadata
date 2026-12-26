#  Copyright 2024 Collate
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
TestCase for SAP ERP using the topology
"""

import json
from pathlib import Path
from unittest import TestCase
from unittest.mock import patch

from metadata.generated.schema.api.data.createTable import CreateTableRequest
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import (
    Column,
    ColumnName,
    TableConstraint,
)
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseConnection,
    DatabaseService,
    DatabaseServiceType,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.basic import (
    EntityName,
    FullyQualifiedEntityName,
    Markdown,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.saperp.client import SapErpClient
from metadata.ingestion.source.database.saperp.metadata import SaperpSource
from metadata.ingestion.source.database.saperp.models import SapErpColumn, SapErpTable

mock_saperp_config = {
    "source": {
        "type": "SapErp",
        "serviceName": "local_saperp",
        "serviceConnection": {
            "config": {
                "type": "SapErp",
                "hostPort": "https://test.com",
                "apiKey": "test_api_key",
                "databaseName": "saperp_database",
                "databaseSchema": "saperp_database_schema",
                "paginationLimit": 100,
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "loggerLevel": "DEBUG",
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {
                "jwtToken": "eyJraWQiOiJHYjM4OWEtOWY3Ni1nZGpzLWE5MmotMDI0MmJrOTQzNTYiLCJ0eXAiOiJKV1QiLCJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJhZG1pbiIsImlzQm90IjpmYWxzZSwiaXNzIjoib3Blbi1tZXRhZGF0YS5vcmciLCJpYXQiOjE2NjM5Mzg0NjIsImVtYWlsIjoiYWRtaW5Ab3Blbm1ldGFkYXRhLm9yZyJ9.tS8um_5DKu7HgzGBzS1VTA5uUjKWOCU0B_j08WXBiEC0mr0zNREkqVfwFDD-d24HlNEbrqioLsBuFRiwIWKc1m_ZlVQbG7P36RUxhuv2vbSp80FKyNM-Tj93FDzq91jsyNmsQhyNv_fNr3TXfzzSPjHt8Go0FMMP66weoKMgW2PbXlhVKwEuXUHyakLLzewm9UMeQaEiRzhiTMU3UkLXcKbYEJJvfNFcLwSl9W8JCO_l0Yj3ud-qt_nQYEZwqW6u5nfdQllN133iikV4fM5QZsMCnm8Rq1mvLR0y9bmJiD7fwM1tmJ791TUWqmKaTnP49U493VanKpUAfzIiOiIbhg"
            },
        },
    },
}

MOCK_DATABASE_SERVICE = DatabaseService(
    id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb",
    name="saperp_source_test",
    connection=DatabaseConnection(),
    serviceType=DatabaseServiceType.SapErp,
)

MOCK_DATABASE = Database(
    id="a58b1856-729c-493b-bc87-6d2269b43ec0",
    name="saperp_database",
    fullyQualifiedName="saperp_source_test.saperp_database",
    displayName="saperp_database",
    description="",
    service=EntityReference(id="85811038-099a-11ed-861d-0242ac120002", type="databaseService"),
)

MOCK_DATABASE_SCHEMA = DatabaseSchema(
    id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb",
    name="saperp_database_schema",
    fullyQualifiedName="saperp_source_test.saperp_database.saperp_database_schema",
    service=EntityReference(id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb", type="database"),
    database=EntityReference(
        id="a58b1856-729c-493b-bc87-6d2269b43ec0",
        type="database",
    ),
)

EXPECTED_TABLES_AND_COLUMNS = [
    CreateTableRequest(
        name=EntityName(root="T001B_PS"),
        description=Markdown(root="Account Assignment Objects in General Ledger"),
        tableType="Regular",
        columns=[
            Column(
                name=ColumnName(root="BUKRS"),
                displayName="Pstng period variant",
                dataType="CHAR",
                dataLength=4,
                dataTypeDisplay="CHAR(4)",
                description=Markdown(root="Posting Period Variant"),
                ordinalPosition=3,
            ),
            Column(
                name=ColumnName(root="FIELD"),
                displayName="GL Field Name",
                dataType="CHAR",
                dataLength=30,
                dataTypeDisplay="CHAR(30)",
                description=Markdown(root="General Ledger Field Name"),
                ordinalPosition=4,
            ),
            Column(
                name=ColumnName(root="MANDT"),
                displayName="Client",
                dataType="INT",
                dataLength=3,
                dataTypeDisplay="CLNT(3)",
                description=Markdown(root="Client"),
                ordinalPosition=1,
            ),
            Column(
                name=ColumnName(root="RRCTY"),
                displayName="Record Type",
                dataType="CHAR",
                dataLength=1,
                dataTypeDisplay="CHAR(1)",
                description=Markdown(root="Record Type"),
                ordinalPosition=2,
            ),
        ],
        tableConstraints=[
            TableConstraint(
                constraintType="PRIMARY_KEY",
                columns=["BUKRS", "FIELD", "MANDT", "RRCTY"],
            )
        ],
        databaseSchema=FullyQualifiedEntityName(root="saperp_source_test.saperp_database.saperp_database_schema"),
    ),
    CreateTableRequest(
        name=EntityName(root="T001B_PS_PER"),
        description=Markdown(root="Permitted Posting Periods for Account Assignment Objects"),
        tableType="Regular",
        columns=[
            Column(
                name=ColumnName(root="BKONT"),
                displayName="To Account Assmnt",
                dataType="CHAR",
                dataLength=30,
                dataTypeDisplay="CHAR(30)",
                description=Markdown(root="To Account Assignment"),
                ordinalPosition=5,
            ),
            Column(
                name=ColumnName(root="BRGRU"),
                displayName="Authorization Group",
                dataType="CHAR",
                dataLength=4,
                dataTypeDisplay="CHAR(4)",
                description=Markdown(root="Authorization Group"),
                constraint="NOT_NULL",
                ordinalPosition=15,
            ),
            Column(
                name=ColumnName(root="BUKRS"),
                displayName="Pstng period variant",
                dataType="CHAR",
                dataLength=4,
                dataTypeDisplay="CHAR(4)",
                description=Markdown(root="Posting Period Variant"),
                ordinalPosition=3,
            ),
        ],
        tableConstraints=[
            TableConstraint(
                constraintType="PRIMARY_KEY",
                columns=["BKONT", "BUKRS"],
            )
        ],
        databaseSchema=FullyQualifiedEntityName(root="saperp_source_test.saperp_database.saperp_database_schema"),
    ),
]


def read_datasets(file_name: str) -> dict:
    mock_file_path = Path(__file__).parent.parent.parent / f"resources/datasets/saperp/{file_name}"
    with open(mock_file_path, encoding="UTF-8") as file:  # noqa: PTH123
        return json.load(file)


def mock_list_tables(self):  # pylint: disable=unused-argument
    tables = read_datasets("tables.json")
    return [SapErpTable(**table) for table in tables]


def mock_list_columns(self, table_name: str):  # pylint: disable=unused-argument
    columns = read_datasets("columns.json")
    return [SapErpColumn(**column) for column in columns if column["tabname"] == table_name]


def _build_sap_column(
    fieldname: str,
    datatype: str | None,
    leng: str | None,
    decimals: str | None,
    pos: int = 1,
    scrtext_l: str | None = None,
    i_ddtext: str | None = None,
    keyflag: bool = False,
    notnull: str | None = None,
) -> SapErpColumn:
    """Build a minimal SapErpColumn for unit testing column parsing."""
    return SapErpColumn(
        tabname="TEST_TABLE",
        fieldname=fieldname,
        datatype=datatype,
        leng=leng,
        decimals=decimals,
        POS=pos,
        scrtext_l=scrtext_l or fieldname,
        i_ddtext=i_ddtext or fieldname,
        keyflag=keyflag,
        notnull=notnull,
    )


class SapErpUnitTest(TestCase):
    """
    Implements the necessary methods to extract
    Alation Unit Test
    """

    @patch("metadata.ingestion.source.database.saperp.metadata.SaperpSource.test_connection")
    def setUp(self, test_connection) -> None:
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_saperp_config)
        self.saperp = SaperpSource.create(
            mock_saperp_config["source"],
            OpenMetadata(self.config.workflowConfig.openMetadataServerConfig),
        )
        self.saperp.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        self.saperp.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        self.saperp.context.get().__dict__["database_schema"] = MOCK_DATABASE_SCHEMA.name.root

    @patch.object(SapErpClient, "list_tables", mock_list_tables)
    @patch.object(SapErpClient, "list_columns", mock_list_columns)
    def test_yield_table(self):
        """
        Test the yield table
        """
        tables = self.saperp.get_tables_name_and_type()
        returned_tables = []
        for table in tables:
            returned_tables.extend([either.right for either in self.saperp.yield_table(table)])
        for _, (expected, original) in enumerate(zip(EXPECTED_TABLES_AND_COLUMNS, returned_tables)):  # noqa: B905
            self.assertEqual(expected, original)

    @patch.object(SapErpClient, "list_columns")
    def test_precision_scale_not_set_when_length_missing(self, mock_list_columns):
        """
        Regression test for the bug where a DEC column with a decimal count
        but a missing/blank ``leng`` value was ingested with ``precision=1``
        (the coerced ``dataLength`` fallback) alongside a non-zero ``scale``.

        Before the fix the coercion ``col_data_length = 1 if col_data_length
        is None else col_data_length`` ran *before* the precision/scale guard,
        so the guard could never see the unknown-length case. When ``scale >= 2``
        the server rejects the whole ``createTable`` request
        ("Scale can't be greater than the precision"); when ``scale == 1`` the
        bogus ``precision=1, scale=1`` is silently persisted.
        """
        mock_list_columns.return_value = [
            # Bug trigger: leng missing, decimals present -> must NOT set precision/scale.
            _build_sap_column("NO_LEN_DEC", "DEC", None, "000002", pos=1),
            # Silent-corruption variant: scale would be 1 -> also no precision/scale.
            _build_sap_column("NO_LEN_SCALE1", "DEC", "", "000001", pos=2),
            # Happy path: real length + decimals -> precision/scale from real length.
            _build_sap_column("FULL_DEC", "DEC", "000030", "000002", pos=3),
            # Length only, no decimals -> no precision/scale.
            _build_sap_column("LEN_ONLY", "CHAR", "000004", None, pos=4),
            # Neither length nor decimals -> dataLength fallback to 1, no precision/scale.
            _build_sap_column("NEITHER", "CHAR", None, None, pos=5),
        ]
        columns = self.saperp.get_columns_and_constraints(table_name="TEST_TABLE").columns

        # NO_LEN_DEC: length unknown -> dataLength=1 fallback, NO precision/scale,
        # dataTypeDisplay without length (consistent with dataLength being a fallback).
        assert columns[0].name.root == "NO_LEN_DEC"
        assert columns[0].dataLength == 1
        assert columns[0].precision is None
        assert columns[0].scale is None
        assert columns[0].dataTypeDisplay == "DEC"

        # NO_LEN_SCALE1: same trigger with scale=1 -> no precision/scale.
        assert columns[1].name.root == "NO_LEN_SCALE1"
        assert columns[1].dataLength == 1
        assert columns[1].precision is None
        assert columns[1].scale is None

        # FULL_DEC: real length + decimals -> precision/scale set from real length.
        assert columns[2].name.root == "FULL_DEC"
        assert columns[2].dataLength == 30
        assert columns[2].precision == 30
        assert columns[2].scale == 2
        assert columns[2].dataTypeDisplay == "DEC(30,2)"

        # LEN_ONLY: length present, no decimals -> no precision/scale.
        assert columns[3].name.root == "LEN_ONLY"
        assert columns[3].dataLength == 4
        assert columns[3].precision is None
        assert columns[3].scale is None
        assert columns[3].dataTypeDisplay == "CHAR(4)"

        # NEITHER: dataLength fallback to 1, no precision/scale.
        assert columns[4].name.root == "NEITHER"
        assert columns[4].dataLength == 1
        assert columns[4].precision is None
        assert columns[4].scale is None
        assert columns[4].dataTypeDisplay == "CHAR"
