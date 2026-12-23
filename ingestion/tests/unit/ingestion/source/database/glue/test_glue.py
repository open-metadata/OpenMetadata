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
Test Glue using the topology
"""

import base64
import hashlib
import json
import logging
import textwrap
import time
from copy import deepcopy
from pathlib import Path
from unittest import TestCase
from unittest.mock import Mock, patch
from uuid import UUID, uuid4

import pytest

from metadata.generated.schema.entity.data.container import Container, ContainerDataModel
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import (
    Column,
    DataType,
    FileFormat,
    PartitionIntervalTypes,
    Table,
    TableType,
)
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseConnection,
    DatabaseService,
    DatabaseServiceType,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.customProperty import PropertyType
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.api.status import Status
from metadata.ingestion.lineage.sql_lineage import get_column_fqn
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.column_helpers import truncate_column_name
from metadata.ingestion.source.database.glue.metadata import GlueSource
from metadata.ingestion.source.database.glue.models import (
    Column as GlueColumn,
)
from metadata.ingestion.source.database.glue.models import (
    DatabasePage,
    GlueSchema,
    GlueTable,
    SerializationDetails,
    StorageDetails,
    TablePage,
    TableParameters,
)
from metadata.ingestion.source.database.glue.utils import get_schema_definition
from metadata.utils.logger import StatusWarningHandler, ingestion_logger

mock_file_path = Path(__file__).resolve().parents[4] / "resources/datasets/glue_db_dataset.json"


def _disambiguated(base, raw):
    """A name the sanitizer had to rewrite carries a digest of the raw key, so two source keys
    that reduce to the same base stay distinct."""
    return f"{base}_{hashlib.md5(raw.encode('utf-8'), usedforsecurity=False).hexdigest()[:8]}"


with open(mock_file_path) as file:  # noqa: PTH123
    mock_data: dict = json.load(file)

mock_glue_config = {
    "source": {
        "type": "glue",
        "serviceName": "local_glue",
        "serviceConnection": {
            "config": {
                "type": "Glue",
                "awsConfig": {
                    "awsAccessKeyId": "aws_access_key_id",
                    "awsSecretAccessKey": "aws_secret_access_key",
                    "awsRegion": "us-east-2",
                    "endPointURL": "https://endpoint.com/",
                },
            },
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "glue"},
        }
    },
}


def mock_fqn_build(*args, **kwargs) -> str:
    return ".".join((kwargs[key] for key in kwargs if key.endswith("_name")))  # noqa: UP034


MOCK_CUSTOM_DB_NAME = "NEW_DB"

mock_glue_config_db_test = deepcopy(mock_glue_config)
mock_glue_config_db_test["source"]["serviceConnection"]["config"]["databaseName"] = MOCK_CUSTOM_DB_NAME

MOCK_DATABASE_SERVICE = DatabaseService(
    id="85811038-099a-11ed-861d-0242ac120002",
    name="glue_source",
    connection=DatabaseConnection(),
    serviceType=DatabaseServiceType.Glue,
)

MOCK_DATABASE = Database(
    id="2aaa012e-099a-11ed-861d-0242ac120002",
    name="118146679784",
    fullyQualifiedName="glue_source.118146679784",
    displayName="118146679784",
    description="",
    service=EntityReference(
        id="85811038-099a-11ed-861d-0242ac120002",
        type="databaseService",
    ),
)

MOCK_DATABASE_SCHEMA = DatabaseSchema(
    id="2aaa012e-099a-11ed-861d-0242ac120056",
    name="default",
    fullyQualifiedName="glue_source.118146679784.default",
    displayName="default",
    description="",
    database=EntityReference(
        id="2aaa012e-099a-11ed-861d-0242ac120002",
        type="database",
    ),
    service=EntityReference(
        id="2aaa012e-099a-11ed-861d-0242ac120002",
        type="database",
    ),
)

EXPECTED_DATABASE_NAMES = ["118146679784"]

EXPECTED_DATABASE_SCHEMA_NAMES = [
    "default",
    "mydatabase",
    "testdatalake_db",
    "zipcode-db",
]

EXPECTED_TABLE_NAMES = ["cloudfront_logs", "cloudfront_logs2", "map_table"]

EXPECTED_TABLE_TYPES = [TableType.External, TableType.Iceberg, TableType.View]

EXPECTED_FILE_FORMATS = [None, FileFormat.tsv, FileFormat.parquet]

EXPECTED_LOCATION_PATHS = [
    "s3://athena-examples-MyRegion/cloudfront/plaintext",
    "s3://athena-postgres/",
    "s3://athena-postgres/map-test",
]


class GlueUnitTest(TestCase):
    @patch("metadata.ingestion.source.database.glue.metadata.GlueSource.test_connection")
    def setUp(self, test_connection) -> None:
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_glue_config)
        self.glue_source = GlueSource.create(
            mock_glue_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        self.glue_source.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        self.glue_source.context.get().__dict__["database"] = MOCK_DATABASE.name.root
        self.glue_source.context.get().__dict__["database_schema"] = MOCK_DATABASE_SCHEMA.name.root
        self.glue_source._get_glue_database_and_schemas = lambda: [
            DatabasePage(**mock_data.get("mock_database_paginator"))
        ]
        self.glue_source._get_glue_tables = lambda: [TablePage(**mock_data.get("mock_table_paginator"))]

    def get_table_requests(self):
        tables = self.glue_source.get_tables_name_and_type()
        for table in tables:
            yield next(self.glue_source.yield_table(table)).right

    def test_database_names(self):
        assert EXPECTED_DATABASE_NAMES == list(self.glue_source.get_database_names())  # noqa: SIM300

    @patch("metadata.ingestion.source.database.glue.metadata.GlueSource.test_connection")
    def test_custom_db_name(self, test_connection):
        test_connection.return_value = False
        glue_source_new = GlueSource.create(
            mock_glue_config_db_test["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        self.assertEqual(list(glue_source_new.get_database_names()), [MOCK_CUSTOM_DB_NAME])

    def test_database_schema_names(self):
        assert EXPECTED_DATABASE_SCHEMA_NAMES == list(self.glue_source.get_database_schema_names())  # noqa: SIM300

    def test_database_schema_names_filters_other_catalogs_before_schema_filter(self):
        self.glue_source.source_config.schemaFilterPattern = FilterPattern(includes=["default"])
        self.glue_source._get_glue_database_and_schemas = lambda: [
            DatabasePage(
                DatabaseList=[
                    GlueSchema(
                        CatalogId=MOCK_DATABASE.name.root,
                        Name="default",
                        Description="current catalog schema",
                    ),
                    GlueSchema(
                        CatalogId="different-catalog",
                        Name="default",
                        Description="other catalog schema",
                    ),
                ]
            )
        ]

        assert ["default"] == list(self.glue_source.get_database_schema_names())  # noqa: SIM300

    @patch("metadata.ingestion.source.database.glue.metadata.fqn")
    def test_table_names(self, fqn):
        fqn.build = mock_fqn_build
        for table_and_table_type in list(self.glue_source.get_tables_name_and_type()):
            table_and_table_type[0]
            assert table_and_table_type[0] in EXPECTED_TABLE_NAMES
            assert table_and_table_type[1] in EXPECTED_TABLE_TYPES

    @patch("metadata.ingestion.source.database.glue.metadata.fqn")
    def test_file_formats(self, fqn):
        fqn.build = mock_fqn_build
        assert list(map(lambda x: x.fileFormat, self.get_table_requests())) == EXPECTED_FILE_FORMATS  # noqa: C417

    @patch("metadata.ingestion.source.database.glue.metadata.fqn")
    def test_location_paths(self, fqn):
        fqn.build = mock_fqn_build
        assert list(map(lambda x: x.locationPath, self.get_table_requests())) == EXPECTED_LOCATION_PATHS  # noqa: C417

    def test_iceberg_column_filtering_logic(self):
        """Test the Iceberg column filtering logic directly"""

        # Create mock Glue column data (as returned by boto3)
        current_column = {
            "Name": "current_col",
            "Type": "int",
            "Comment": "Current column",
            "Parameters": {"iceberg.field.current": "true"},
        }
        non_current_column = {
            "Name": "non_current_col",
            "Type": "string",
            "Comment": "Non-current column",
            "Parameters": {"iceberg.field.current": "false"},
        }
        column_without_params = {
            "Name": "normal_col",
            "Type": "boolean",
            "Comment": "Normal column",
            "Parameters": {},
        }

        # Test the filtering logic directly (same logic as in get_columns function)
        current_columns = []
        for col in [current_column, non_current_column, column_without_params]:
            col_name = col["Name"]
            col_type = col["Type"]  # noqa: F841
            col_comment = col.get("Comment", "")  # noqa: F841
            col_parameters = col.get("Parameters", {})

            # Check if this is a non-current Iceberg column
            iceberg_current = col_parameters.get("iceberg.field.current", "true")
            is_current = iceberg_current != "false"

            if is_current:
                current_columns.append(col_name)

        # Verify that only current columns are returned
        current_column_names = current_columns

        # Should include current_col and normal_col, but not non_current_col
        self.assertIn("current_col", current_column_names)
        self.assertIn("normal_col", current_column_names)
        self.assertNotIn("non_current_col", current_column_names)

        # Verify that exactly 2 columns are returned (current_col and normal_col)
        self.assertEqual(len(current_columns), 2)

    def test_iceberg_table_detection(self):
        """Test that Iceberg tables are correctly detected"""

        # Test with Iceberg table
        mock_iceberg_table = Mock()
        mock_iceberg_table.Parameters = Mock()
        mock_iceberg_table.Parameters.table_type = "ICEBERG"

        # Test with non-Iceberg table
        mock_regular_table = Mock()
        mock_regular_table.Parameters = Mock()
        mock_regular_table.Parameters.table_type = "EXTERNAL_TABLE"

        # Test with table without parameters
        mock_no_params_table = Mock()
        mock_no_params_table.Parameters = None

        # Test the detection logic
        is_iceberg_1 = mock_iceberg_table.Parameters and mock_iceberg_table.Parameters.table_type == "ICEBERG"
        is_iceberg_2 = mock_regular_table.Parameters and mock_regular_table.Parameters.table_type == "ICEBERG"
        is_iceberg_3 = mock_no_params_table.Parameters and mock_no_params_table.Parameters.table_type == "ICEBERG"

        self.assertTrue(is_iceberg_1)
        self.assertFalse(is_iceberg_2)
        self.assertFalse(is_iceberg_3)

        # The source applies the same detection when listing a table's columns: only an
        # Iceberg table drops a field Glue flags as retired (iceberg.field.current=false).
        storage = StorageDetails(
            Columns=[
                GlueColumn(Name="id", Type="int"),
                GlueColumn(Name="retired", Type="int", Parameters={"iceberg.field.current": "false"}),
            ]
        )
        for table, expected_columns in [
            (GlueTable(Name="iceberg", Parameters=TableParameters(table_type="ICEBERG")), ["id"]),
            (GlueTable(Name="external", Parameters=TableParameters(table_type="EXTERNAL_TABLE")), ["id", "retired"]),
            (GlueTable(Name="no_params", Parameters=None), ["id", "retired"]),
        ]:
            self.glue_source.context.get().__dict__["table_data"] = table
            self.assertEqual([column.Name for column in self.glue_source._iter_columns(storage)], expected_columns)

    def _custom_db_name_source(self, pages):
        """A source configured with a custom databaseName, reading the given catalog pages."""
        with patch(
            "metadata.ingestion.source.database.glue.metadata.GlueSource.test_connection",
            return_value=False,
        ):
            source = GlueSource.create(
                mock_glue_config_db_test["source"],
                self.config.workflowConfig.openMetadataServerConfig,
            )
        source.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        source.context.get().__dict__["database"] = MOCK_CUSTOM_DB_NAME
        source._get_glue_database_and_schemas = lambda: pages
        return source

    def test_custom_db_name_still_discovers_schemas(self):
        """databaseName names the OpenMetadata database, it does not select a Glue catalog.

        The catalog check compares against a Glue CatalogId, so a custom name matched
        nothing and every schema was dropped while the run still reported Success.
        """
        source = self._custom_db_name_source([DatabasePage(**mock_data.get("mock_database_paginator"))])

        assert EXPECTED_DATABASE_SCHEMA_NAMES == list(source.get_database_schema_names())  # noqa: SIM300
        assert source.status.failures == []
        assert source.status.warnings == []

    def test_custom_db_name_merges_catalogs_and_warns(self):
        """One name means one database, so catalogs merge. Say so, rather than dropping them."""
        source = self._custom_db_name_source(
            [
                DatabasePage(
                    DatabaseList=[
                        GlueSchema(
                            CatalogId=MOCK_DATABASE.name.root,
                            Name="default",
                            Description="current catalog schema",
                        ),
                        GlueSchema(
                            CatalogId="different-catalog",
                            Name="foreign_schema",
                            Description="other catalog schema",
                        ),
                    ]
                )
            ]
        )

        assert ["default", "foreign_schema"] == list(source.get_database_schema_names())  # noqa: SIM300
        assert len(source.status.warnings) == 1
        assert "more than one catalog" in source.status.warnings[0][MOCK_CUSTOM_DB_NAME]

    def test_schema_without_catalog_id_is_not_counted_as_another_catalog(self):
        """A missing CatalogId is not a second catalog, so it must not warn about merging."""
        source = self._custom_db_name_source(
            [
                DatabasePage(
                    DatabaseList=[
                        GlueSchema(CatalogId=MOCK_DATABASE.name.root, Name="default"),
                        GlueSchema(Name="schema_without_catalog"),
                    ]
                )
            ]
        )

        assert ["default", "schema_without_catalog"] == list(source.get_database_schema_names())  # noqa: SIM300
        assert source.status.warnings == []

    def test_tables_are_read_from_the_schema_own_catalog(self):
        """A schema from another catalog must not have its tables read from the caller's."""
        source = self._custom_db_name_source(
            [
                DatabasePage(
                    DatabaseList=[
                        GlueSchema(CatalogId="different-catalog", Name="foreign_schema"),
                    ]
                )
            ]
        )
        assert ["foreign_schema"] == list(source.get_database_schema_names())  # noqa: SIM300

        paginator = Mock()
        paginator.paginate.return_value = [mock_data.get("mock_table_paginator")]
        source.glue = Mock()
        source.glue.get_paginator.return_value = paginator
        source.context.get().__dict__["database_schema"] = "foreign_schema"

        list(source._get_glue_tables())

        paginator.paginate.assert_called_once_with(DatabaseName="foreign_schema", CatalogId="different-catalog")

    def test_iceberg_columns_are_filtered_in_any_catalog_without_a_lookup(self):
        """Iceberg filtering must not depend on a per-table GetTable.

        A schema owned by another catalog is what the old lookup got wrong, and its broad
        fallback then served the unfiltered columns. The flags ride along on the GetTables
        listing, so the filter now works from data already in hand, in any catalog.
        """
        source = self._custom_db_name_source(
            [
                DatabasePage(
                    DatabaseList=[
                        GlueSchema(CatalogId="different-catalog", Name="foreign_schema"),
                    ]
                )
            ]
        )
        assert ["foreign_schema"] == list(source.get_database_schema_names())  # noqa: SIM300

        iceberg_table = GlueTable(
            Name="iceberg_table",
            Parameters=TableParameters(table_type="ICEBERG"),
            StorageDescriptor=StorageDetails(
                Columns=[
                    GlueColumn(Name="event_id", Type="string"),
                    GlueColumn(
                        Name="retired_col",
                        Type="string",
                        Parameters={"iceberg.field.current": "false"},
                    ),
                ]
            ),
        )
        source.context.get().__dict__["database_schema"] = "foreign_schema"
        # The topology context is shared, so a stray table_data leaks into later tests.
        source.context.get().__dict__["table_data"] = iceberg_table
        self.addCleanup(source.context.get().__dict__.pop, "table_data", None)
        source.glue = Mock()

        columns = list(source.get_columns(iceberg_table.StorageDescriptor))

        assert [column.name.root for column in columns] == ["event_id"]
        source.glue.get_table.assert_not_called()


@pytest.fixture
def glue_source():
    with patch.object(GlueSource, "test_connection", return_value=False):
        workflow_config = OpenMetadataWorkflowConfig.model_validate(mock_glue_config)
        source = GlueSource.create(
            mock_glue_config["source"],
            workflow_config.workflowConfig.openMetadataServerConfig,
        )
    # The topology context is process wide, so a leftover Glue table_data here would be
    # picked up by the next connector's tests. Restore whatever was there afterwards.
    context = source.context.get().__dict__
    original_context = context.copy()
    context["database_service"] = MOCK_DATABASE_SERVICE.name.root
    context["database"] = MOCK_DATABASE.name.root
    context["database_schema"] = MOCK_DATABASE_SCHEMA.name.root
    yield source
    context.clear()
    context.update(original_context)


class TestGlueColumnDeduplication:
    """Glue may return a partition key in StorageDescriptor.Columns as well as in PartitionKeys.

    Emitting it twice makes the server reject the whole table with
    400 'Column name <name> is repeated', so the table is never ingested.
    """

    @pytest.fixture
    def source(self, glue_source):
        return glue_source

    @staticmethod
    def _glue_table(columns, partition_keys, is_iceberg=False) -> GlueTable:
        return GlueTable(
            Name="sample_partitioned_table",
            TableType="EXTERNAL_TABLE",
            Parameters=TableParameters(table_type="ICEBERG") if is_iceberg else None,
            StorageDescriptor=StorageDetails(
                Columns=[GlueColumn(Name=name, Type="string") for name in columns],
                Location="s3://sample-bucket/sample_partitioned_table/",
                SerdeInfo=SerializationDetails(
                    SerializationLibrary="org.apache.hadoop.hive.serde2.lazy.LazySimpleSerDe"
                ),
            ),
            PartitionKeys=[GlueColumn(Name=name, Type="string") for name in partition_keys],
        )

    @staticmethod
    def _column_names(source, table):
        source.context.get().__dict__["table_data"] = table
        return [column.name.root for column in source.get_columns(table.StorageDescriptor)]

    @pytest.mark.parametrize(
        "columns,partition_keys,expected",
        [
            (["event_id", "load_date"], ["load_date"], ["event_id", "load_date"]),
            (["event_id"], ["load_date"], ["event_id", "load_date"]),
            (["event_id", "DT"], ["dt"], ["event_id", "DT", "dt"]),
        ],
        # case_distinct_kept guards the dedup key itself: comparison stays case sensitive so a
        # future case-insensitive tweak cannot silently merge two columns. Glue lowercases column
        # names on write, so this shape is defensive rather than something Glue can hand us.
        ids=["partition_key_repeated", "partition_key_only", "case_distinct_kept"],
    )
    def test_standard_path_emits_each_column_once(self, source, columns, partition_keys, expected):
        assert self._column_names(source, self._glue_table(columns, partition_keys)) == expected

    def test_iceberg_path_drops_partition_field_repeated_in_columns(self, source):
        table = self._glue_table(["event_id", "bucket_key"], ["bucket_key"], is_iceberg=True)

        assert self._column_names(source, table) == ["event_id", "bucket_key"]

    def test_iceberg_columns_are_deduplicated_without_a_glue_call(self, source):
        """Dedup and the retired-column filter both read the listing already in hand.

        Nothing is fetched per table, so no permission failure can drop the source back to
        an unfiltered column list the way the old GetTable fallback did.
        """
        table = self._glue_table(["event_id", "bucket_key"], ["bucket_key"], is_iceberg=True)
        table.StorageDescriptor.Columns.append(
            GlueColumn(Name="retired_col", Type="string", Parameters={"iceberg.field.current": "false"})
        )

        with patch.object(source, "glue") as glue_client:
            names = self._column_names(source, table)

        assert names == ["event_id", "bucket_key"]
        glue_client.get_table.assert_not_called()

    def test_columns_colliding_after_truncation_are_deduplicated(self, source):
        """Emitted names are truncated to 256 chars, so two longer Glue names can collide there
        and hit the same server-side validation."""
        prefix = "a" * 256
        table = self._glue_table([f"{prefix}_first", f"{prefix}_second"], [])

        assert self._column_names(source, table) == [prefix]

    def test_repeated_partition_key_is_not_reported_as_a_warning(self, source, caplog):
        """Glue repeating a partition key is routine and needs no operator action. Warnings from
        the source are counted into the workflow summary, so this must stay at debug."""
        table = self._glue_table(["event_id", "load_date"], ["load_date"])

        with caplog.at_level(logging.WARNING):
            assert self._column_names(source, table) == ["event_id", "load_date"]

        assert caplog.records == []


class TestGlueNullColumnLists:
    """Glue sends an explicit null, not an empty list, for a table with no columns or no
    partition keys - the same shape yield_table already guards against for StorageDescriptor.
    Unpacking that null raises TypeError and loses the whole table."""

    @staticmethod
    def _names(glue_source, table) -> list[str]:
        glue_source.context.get().__dict__["table_data"] = table
        return [column.name.root for column in glue_source.get_columns(table.StorageDescriptor)]

    @pytest.mark.parametrize(
        "columns,partition_keys,expected",
        [
            (None, None, []),
            (None, [GlueColumn(Name="load_date", Type="string")], ["load_date"]),
            ([GlueColumn(Name="event_id", Type="string")], None, ["event_id"]),
        ],
        ids=["both_null", "columns_null", "partition_keys_null"],
    )
    def test_a_null_list_is_read_as_empty(self, glue_source, columns, partition_keys, expected):
        table = GlueTable(
            Name="events",
            StorageDescriptor=StorageDetails(Columns=columns),
            PartitionKeys=partition_keys,
        )

        assert self._names(glue_source, table) == expected


class TestGlueIcebergRetiredColumns:
    """Iceberg keeps a dropped field in the table schema flagged iceberg.field.current=false.

    Emitting it would show a column that no longer exists as live. GetTables returns the flag
    on every StorageDescriptor column, so the filter needs no GetTable call and no glue:GetTable grant.
    """

    @staticmethod
    def _table(columns, partition_keys=(), is_iceberg=True) -> GlueTable:
        def _column(spec) -> GlueColumn:
            name, current = spec if isinstance(spec, tuple) else (spec, None)
            parameters = None if current is None else {"iceberg.field.current": current}
            return GlueColumn(Name=name, Type="string", Parameters=parameters)

        return GlueTable(
            Name="events",
            TableType="EXTERNAL_TABLE",
            Parameters=TableParameters(table_type="ICEBERG") if is_iceberg else None,
            StorageDescriptor=StorageDetails(Columns=[_column(spec) for spec in columns]),
            # Glue rejects parameters on a partition key, so a key is only ever a name and a type.
            PartitionKeys=[GlueColumn(Name=name, Type="string") for name in partition_keys],
        )

    @staticmethod
    def _names(glue_source, table) -> list[str]:
        glue_source.context.get().__dict__["table_data"] = table
        return [column.name.root for column in glue_source.get_columns(table.StorageDescriptor)]

    def test_retired_column_is_dropped(self, glue_source):
        table = self._table([("event_id", "true"), ("old_col", "false")])

        assert self._names(glue_source, table) == ["event_id"]

    def test_partition_keys_of_an_iceberg_table_are_kept(self, glue_source):
        table = self._table([("event_id", "true"), ("old_col", "false")], partition_keys=["dt"])

        assert self._names(glue_source, table) == ["event_id", "dt"]

    @pytest.mark.parametrize(
        "flag",
        [None, "true", "TRUE", ""],
        ids=["no_parameters", "true", "uppercase_true", "empty"],
    )
    def test_anything_but_false_is_current(self, glue_source, flag):
        """Only an explicit "false" retires a field; Iceberg leaves live fields unannotated."""
        table = self._table([("event_id", flag)])

        assert self._names(glue_source, table) == ["event_id"]

    def test_a_non_iceberg_table_keeps_a_column_carrying_the_flag(self, glue_source):
        """The flag is meaningless outside Iceberg, so it must not filter an ordinary table."""
        table = self._table([("event_id", "true"), ("old_col", "false")], is_iceberg=False)

        assert self._names(glue_source, table) == ["event_id", "old_col"]

    def test_filtering_issues_no_glue_api_call(self, glue_source):
        """The regression guard for the silent degradation: with nothing fetched per table,
        a missing permission cannot fall back to an unfiltered schema."""
        table = self._table([("event_id", "true"), ("old_col", "false")])

        with patch.object(glue_source, "glue") as glue_client:
            assert self._names(glue_source, table) == ["event_id"]

        glue_client.get_table.assert_not_called()


class TestGlueDecimalColumns:
    """dataLength is the length of a char/varchar/binary (entity/data/table.json), so a
    decimal's digits belong in precision and scale instead."""

    @staticmethod
    def _column(glue_source, column_type: str):
        return glue_source._get_column_object(GlueColumn(Name="amount", Type=column_type))

    def test_precision_and_scale_are_emitted(self, glue_source):
        column = self._column(glue_source, "decimal(10,2)")

        assert (column.precision, column.scale) == (10, 2)
        assert column.dataTypeDisplay == "decimal(10,2)"

    def test_precision_is_not_reported_as_a_character_length(self, glue_source):
        assert self._column(glue_source, "decimal(10,2)").dataLength is None

    def test_precision_only_leaves_the_scale_unset(self, glue_source):
        column = self._column(glue_source, "decimal(10)")

        assert (column.precision, column.scale, column.dataLength) == (10, None, None)

    def test_a_bare_decimal_carries_neither(self, glue_source):
        column = self._column(glue_source, "decimal")

        assert (column.precision, column.scale, column.dataLength) == (None, None, None)

    def test_numeric_is_treated_the_same(self, glue_source):
        column = self._column(glue_source, "numeric(38,10)")

        assert (column.precision, column.scale) == (38, 10)

    def test_character_length_still_reaches_data_length(self, glue_source):
        column = self._column(glue_source, "varchar(50)")

        assert column.dataLength == 50
        assert (column.precision, column.scale) == (None, None)

    def test_a_nested_decimal_is_unchanged(self, glue_source):
        """Array parsing reports the element type only, and must keep doing so."""
        column = self._column(glue_source, "array<decimal(10,2)>")

        assert column.dataType.value == "ARRAY"
        assert column.arrayDataType.value == "DECIMAL"
        assert column.dataTypeDisplay == "array<decimal(10,2)>"


class TestGlueUnparseableColumnType:
    """A type outside the Hive grammar, like the unnamed [...] group in a DynamoDB-sourced table,
    must cost that one column its type, not drop the table with every other column (#37023)."""

    BAD_STRUCT = "struct<first:string,last:string,[X:string,y:string>,other:string>"

    @staticmethod
    def _request(source, columns, partition_keys=()):
        table = GlueTable(
            Name="dynamo_export",
            TableType="EXTERNAL_TABLE",
            StorageDescriptor=StorageDetails(Columns=[GlueColumn(Name=n, Type=t) for n, t in columns]),
            PartitionKeys=[GlueColumn(Name=n, Type=t) for n, t in partition_keys],
        )
        source.context.get().__dict__["table_data"] = table
        # Step.run attaches this handler in a real run, so status.warnings is the run summary's count.
        source._activate_handler()
        try:
            with patch("metadata.ingestion.source.database.glue.metadata.fqn") as mock_fqn:
                mock_fqn.build = mock_fqn_build
                return next(source.yield_table((table.Name, TableType.External))).right
        finally:
            source._deactivate_handler()

    def test_bad_column_degrades_and_the_rest_of_the_table_is_ingested(self, glue_source):
        request = self._request(
            glue_source,
            [("good_a", "string"), ("bad_struct", self.BAD_STRUCT), ("good_b", "int")],
        )

        assert [column.name.root for column in request.columns] == ["good_a", "bad_struct", "good_b"]
        bad = request.columns[1]
        assert bad.dataType is DataType.UNKNOWN
        assert bad.dataTypeDisplay == self.BAD_STRUCT
        assert bad.children is None
        assert [column.dataType for column in (request.columns[0], request.columns[2])] == [
            DataType.STRING,
            DataType.INT,
        ]
        assert glue_source.status.failures == []
        assert len(glue_source.status.warnings) == 1
        [reason] = glue_source.status.warnings[0].values()
        assert "Table [dynamo_export]" in reason
        assert "Column [bad_struct]" in reason

    def test_bad_partition_key_degrades(self, glue_source):
        request = self._request(glue_source, [("id", "string")], partition_keys=[("bad_key", self.BAD_STRUCT)])

        assert [(column.name.root, column.dataType) for column in request.columns] == [
            ("id", DataType.STRING),
            ("bad_key", DataType.UNKNOWN),
        ]

    def test_union_with_a_bad_member_degrades(self, glue_source):
        request = self._request(glue_source, [("u", "uniontype<int, struct<[x:string]>>")])

        assert request.columns[0].dataType is DataType.UNKNOWN
        assert request.columns[0].dataTypeDisplay == "uniontype<int,struct<[x:string]>>"

    def test_a_degraded_column_is_still_deduplicated(self, glue_source):
        request = self._request(glue_source, [("dt", self.BAD_STRUCT)], partition_keys=[("dt", self.BAD_STRUCT)])

        assert [column.name.root for column in request.columns] == ["dt"]
        assert len(glue_source.status.warnings) == 1

    def test_a_valid_struct_still_parses(self, glue_source):
        request = self._request(
            glue_source, [("parent", "struct<first:string,last:string,emails:array<string>,other:string>")]
        )
        column = request.columns[0]

        assert column.dataType is DataType.STRUCT
        assert [child.name.root for child in column.children] == ["first", "last", "emails", "other"]
        assert glue_source.status.warnings == []


class TestGlueViewModel:
    """The view text has to survive parsing before anything downstream can use it.

    GlueTable leaves pydantic's extra="ignore" default in place, so a field the model does not
    declare is dropped without a word when boto3's response is fed in.
    """

    def test_view_text_survives_model_parsing(self):
        page = TablePage(
            TableList=[
                {
                    "Name": "hive_view",
                    "TableType": "VIRTUAL_VIEW",
                    "ViewOriginalText": "SELECT id FROM events",
                    "ViewExpandedText": "SELECT `events`.`id` FROM `default`.`events`",
                }
            ]
        )

        table = page.TableList[0]
        assert table.ViewOriginalText == "SELECT id FROM events"
        assert table.ViewExpandedText == "SELECT `events`.`id` FROM `default`.`events`"


def _blob(sql: str, **extra) -> str:
    """The base64 document a Presto/Trino view carries, built the way Athena builds it."""
    return base64.b64encode(json.dumps({"originalSql": sql, **extra}).encode()).decode()


def _view(original=None, expanded=None, name="sample_view") -> GlueTable:
    return GlueTable(
        Name=name,
        TableType="VIRTUAL_VIEW",
        ViewOriginalText=original,
        ViewExpandedText=expanded,
    )


class TestGlueSchemaDefinition:
    """Glue stores a Hive view as plain SQL and a Presto/Trino view as a comment wrapping a
    base64 document, and hands back only the raw text either way, so the source has to work
    out which one it is holding."""

    @pytest.mark.parametrize(
        "table,expected",
        [
            (
                _view(original=f"/* Presto View: {_blob('SELECT id FROM events')} */"),
                "CREATE VIEW default.sample_view AS SELECT id FROM events",
            ),
            (
                _view(original=f"/* Trino View: {_blob('SELECT 1')} */"),
                "CREATE VIEW default.sample_view AS SELECT 1",
            ),
            (
                _view(original=f"/* Presto Materialized View: {_blob('SELECT 2')} */"),
                "CREATE VIEW default.sample_view AS SELECT 2",
            ),
            (
                _view(original=f"/* Presto View: {_blob('SELECT 3').rstrip('=')} */"),
                "CREATE VIEW default.sample_view AS SELECT 3",
            ),
            (
                _view(original="/* Presto View: " + "\n".join(textwrap.wrap(_blob("SELECT 4"), 8)) + " */"),
                "CREATE VIEW default.sample_view AS SELECT 4",
            ),
            (
                _view(original="SELECT id FROM events"),
                "CREATE VIEW default.sample_view AS SELECT id FROM events",
            ),
            (
                _view(original="CREATE VIEW default.sample_view AS SELECT 1"),
                "CREATE VIEW default.sample_view AS SELECT 1",
            ),
            (
                _view(original="CREATE OR REPLACE VIEW default.sample_view AS SELECT 1"),
                "CREATE OR REPLACE VIEW default.sample_view AS SELECT 1",
            ),
            (
                _view(original="", expanded="SELECT `events`.`id` FROM `default`.`events`"),
                "CREATE VIEW default.sample_view AS SELECT `events`.`id` FROM `default`.`events`",
            ),
            (
                _view(original="   \n\t ", expanded="SELECT 1"),
                "CREATE VIEW default.sample_view AS SELECT 1",
            ),
            (_view(original=None, expanded="/* Presto View */"), None),
            (_view(original="-- generated by Athena"), None),
            (_view(original="/* Presto View */\n-- nothing else here"), None),
            (_view(), None),
        ],
        ids=[
            "presto_blob",
            "trino_blob",
            "presto_materialized_blob",
            "blob_padding_stripped",
            "blob_wrapped_lines",
            "hive_plain_select_wrapped",
            "already_create_view",
            "create_or_replace_view",
            "original_empty_uses_expanded",
            "original_whitespace_uses_expanded",
            "expanded_marker_only_is_not_a_definition",
            "line_comment_only_is_not_a_definition",
            "mixed_comments_only_is_not_a_definition",
            "both_absent",
        ],
    )
    def test_schema_definition(self, table, expected):
        assert get_schema_definition(table, "default", table.Name) == expected

    def test_hyphenated_names_are_quoted(self):
        """Glue allows a hyphen in a database name, and an unquoted one is not parseable SQL."""
        table = _view(original="SELECT 1", name="my-view")

        assert (
            get_schema_definition(table, "zipcode-db", table.Name) == 'CREATE VIEW "zipcode-db"."my-view" AS SELECT 1'
        )

    def test_quote_in_a_name_is_doubled(self):
        table = _view(original="SELECT 1", name='odd"name')

        assert get_schema_definition(table, "default", table.Name) == 'CREATE VIEW default."odd""name" AS SELECT 1'


class TestGlueSchemaDefinitionWarnings:
    """A view whose text Glue simply does not store needs no operator action, so that stays at
    debug. A payload Glue did hand us that we could not decode is the only case worth a warning."""

    @pytest.mark.parametrize(
        "original",
        [
            "/* Presto View: bm90IGpzb24= */",
            "/* Presto View: " + base64.b64encode(json.dumps({"foo": "bar"}).encode()).decode() + " */",
            "/* Presto View: " + base64.b64encode(b"\xff\xfe").decode() + " */",
            "/* Presto View: not!valid!base64 */",
        ],
        ids=["not_json", "no_original_sql", "not_utf8", "not_base64"],
    )
    def test_unreadable_payload_warns(self, original, caplog):
        with caplog.at_level(logging.WARNING):
            assert get_schema_definition(_view(original=original), "default", "sample_view") is None

        assert len(caplog.records) == 1

    def test_missing_definition_is_not_a_warning(self, caplog):
        with caplog.at_level(logging.WARNING):
            assert get_schema_definition(_view(expanded="/* Presto View */"), "default", "sample_view") is None

        assert caplog.records == []

    @staticmethod
    def _warnings_in_the_run_summary(table):
        """Count what the workflow summary would report for this table.

        Every WARNING on the ingestion logger reaches Status through StatusWarningHandler, which
        Step attaches for the length of a run, so this is the summary the operator actually sees.
        """
        status = Status()
        handler = StatusWarningHandler(status)
        ingestion_logger().addHandler(handler)
        try:
            assert get_schema_definition(table, "default", "sample_view") is None
        finally:
            ingestion_logger().removeHandler(handler)
        return status.warnings

    def test_an_unreadable_payload_is_counted_in_the_run_summary(self):
        """Deliberate: a payload Glue handed us and we could not read is a data problem the
        operator can act on, so it belongs in the count."""
        assert len(self._warnings_in_the_run_summary(_view(original="/* Presto View: not!valid!base64 */"))) == 1

    def test_a_view_glue_holds_no_text_for_is_not_counted_in_the_run_summary(self):
        """Nothing to act on, so it must not inflate the count on a catalog full of such views."""
        assert self._warnings_in_the_run_summary(_view(expanded="/* Presto View */")) == []


class TestGlueViewRequest:
    """The definition has to reach CreateTableRequest, and only for views."""

    @staticmethod
    def _request(source, table, table_type):
        source.context.get().__dict__["table_data"] = table
        with patch("metadata.ingestion.source.database.glue.metadata.fqn") as mock_fqn:
            mock_fqn.build = mock_fqn_build
            return next(source.yield_table((table.Name, table_type))).right

    def test_view_request_carries_the_schema_definition(self, glue_source):
        table = _view(original=f"/* Presto View: {_blob('SELECT id FROM events')} */", name="presto_view")

        request = self._request(glue_source, table, TableType.View)

        assert request.tableType is TableType.View
        assert request.schemaDefinition.root == "CREATE VIEW default.presto_view AS SELECT id FROM events"

    def test_view_without_a_definition_is_still_ingested(self, glue_source):
        request = self._request(glue_source, _view(expanded="/* Presto View */"), TableType.View)

        assert request is not None
        assert request.schemaDefinition is None
        assert glue_source.status.failures == []

    def test_view_with_a_null_storage_descriptor_is_still_ingested(self, glue_source):
        table = _view(original="SELECT 1")
        table.StorageDescriptor = None

        request = self._request(glue_source, table, TableType.View)

        assert request.schemaDefinition.root == "CREATE VIEW default.sample_view AS SELECT 1"
        assert request.locationPath is None

    @pytest.mark.parametrize(
        "table_type",
        [TableType.Regular, TableType.External, TableType.Iceberg],
        ids=["regular", "external", "iceberg"],
    )
    def test_non_view_tables_get_no_schema_definition(self, glue_source, table_type):
        """View text on a table Glue did not type as a view must not change what we send."""
        table = _view(original="SELECT 1", name="ordinary_table")
        table.TableType = "EXTERNAL_TABLE"

        assert self._request(glue_source, table, table_type).schemaDefinition is None


class TestGlueIcebergView:
    """Glue types an Iceberg view as VIRTUAL_VIEW and also stamps table_type=ICEBERG on it, and
    the Iceberg branch wins the type ladder, so keying the definition off TableType.View alone
    would leave exactly this shape without one."""

    @staticmethod
    def _iceberg_view() -> GlueTable:
        return GlueTable(
            Name="iceberg_view",
            TableType="VIRTUAL_VIEW",
            Parameters=TableParameters(table_type="ICEBERG"),
            ViewOriginalText="SELECT id FROM events",
        )

    def test_iceberg_view_is_typed_iceberg(self, glue_source):
        glue_source._get_glue_tables = lambda: [TablePage(TableList=[self._iceberg_view()])]

        with patch("metadata.ingestion.source.database.glue.metadata.fqn") as mock_fqn:
            mock_fqn.build = mock_fqn_build
            assert list(glue_source.get_tables_name_and_type()) == [("iceberg_view", TableType.Iceberg)]

    def test_iceberg_view_still_carries_its_definition(self, glue_source):
        request = TestGlueViewRequest._request(glue_source, self._iceberg_view(), TableType.Iceberg)

        assert request.tableType is TableType.Iceberg
        assert request.schemaDefinition.root == "CREATE VIEW default.iceberg_view AS SELECT id FROM events"

    def test_an_iceberg_table_is_still_left_alone(self, glue_source):
        """The Iceberg branch is reached by ordinary tables too, which must stay unchanged."""
        table = GlueTable(
            Name="iceberg_table",
            TableType="EXTERNAL_TABLE",
            Parameters=TableParameters(table_type="ICEBERG"),
            ViewOriginalText="SELECT 1",
        )

        request = TestGlueViewRequest._request(glue_source, table, TableType.Iceberg)

        assert request.schemaDefinition is None


class TestGlueIncludeFlags:
    """Glue ingested every table and view whatever these flags said, unlike the generic path."""

    @staticmethod
    def _tables() -> list[GlueTable]:
        return [
            GlueTable(Name="ordinary_table", TableType="EXTERNAL_TABLE"),
            GlueTable(Name="a_view", TableType="VIRTUAL_VIEW", ViewOriginalText="SELECT 1"),
            GlueTable(
                Name="iceberg_view",
                TableType="VIRTUAL_VIEW",
                Parameters=TableParameters(table_type="ICEBERG"),
            ),
        ]

    def _names(self, source, **flags):
        for flag, value in flags.items():
            setattr(source.source_config, flag, value)
        tables = self._tables()
        source._get_glue_tables = lambda: [TablePage(TableList=tables)]
        with patch("metadata.ingestion.source.database.glue.metadata.fqn") as mock_fqn:
            mock_fqn.build = mock_fqn_build
            return [name for name, _ in source.get_tables_name_and_type()]

    def test_both_flags_on_is_the_default_and_keeps_everything(self, glue_source):
        assert self._names(glue_source) == ["ordinary_table", "a_view", "iceberg_view"]

    def test_include_views_off_drops_every_view_format(self, glue_source):
        assert self._names(glue_source, includeViews=False) == ["ordinary_table"]

    def test_include_tables_off_keeps_only_views(self, glue_source):
        assert self._names(glue_source, includeTables=False) == ["a_view", "iceberg_view"]

    def test_both_off_yields_nothing(self, glue_source):
        assert self._names(glue_source, includeTables=False, includeViews=False) == []


class TestGlueViewDefinitionEdges:
    """Cases where a definition that looks fine still resolves to the wrong lineage, or to none."""

    def test_a_select_mentioning_create_view_is_still_wrapped(self):
        """The header check has to read the head of the statement. Matching anywhere would take
        the text inside this literal for a header and leave the SELECT without a target."""
        table = _view(original="SELECT 'CREATE VIEW' AS ddl FROM audit_log")

        assert get_schema_definition(table, "default", "sample_view") == (
            "CREATE VIEW default.sample_view AS SELECT 'CREATE VIEW' AS ddl FROM audit_log"
        )

    @pytest.mark.parametrize(
        "original",
        [
            "\n  CREATE VIEW default.sample_view AS SELECT 1",
            "/* a leading comment */ CREATE VIEW default.sample_view AS SELECT 1",
            "-- a leading line comment\nCREATE VIEW default.sample_view AS SELECT 1",
        ],
        ids=["leading_whitespace", "leading_block_comment", "leading_line_comment"],
    )
    def test_a_real_header_is_never_wrapped_twice(self, original):
        definition = get_schema_definition(_view(original=original), "default", "sample_view")

        assert definition == original.strip()
        assert definition.count("CREATE VIEW") == 1

    def test_the_statement_names_the_table_under_its_stored_name(self, glue_source):
        """standardize_table_name truncates to 128 chars, so naming the raw Glue name here would
        point the lineage target at an entity the catalog does not hold. This one has to run the
        whole path, because the truncation happens in get_tables_name_and_type."""
        long_name = "v" * 200
        glue_source._get_glue_tables = lambda: [TablePage(TableList=[_view(original="SELECT 1", name=long_name)])]

        with patch("metadata.ingestion.source.database.glue.metadata.fqn") as mock_fqn:
            mock_fqn.build = mock_fqn_build
            requests = [
                next(glue_source.yield_table(name_and_type)).right
                for name_and_type in glue_source.get_tables_name_and_type()
            ]

        stored_name = requests[0].name.root
        assert stored_name == long_name[:128]
        assert requests[0].schemaDefinition.root == f"CREATE VIEW default.{stored_name} AS SELECT 1"

    def test_a_view_with_a_null_serde_info_is_still_ingested(self, glue_source):
        """StorageDetails() defaults SerdeInfo to a non-null value, so only an explicit null
        reaches the guard in get_format."""
        table = _view(original="SELECT 1")
        table.StorageDescriptor = StorageDetails(SerdeInfo=None)

        request = TestGlueViewRequest._request(glue_source, table, TableType.View)

        assert request.fileFormat is None
        assert request.schemaDefinition.root == "CREATE VIEW default.sample_view AS SELECT 1"

    def test_a_comment_heavy_definition_does_not_hang_the_header_check(self):
        """A repeated group whose body can also match the "*/" that ends it backtracks
        exponentially: this input took ~1s at 98 chars and doubled every 8 more, so a view
        definition of a couple of hundred characters would have hung the ingestion worker."""
        adversarial = "/*" + "*//*" * 400

        start = time.perf_counter()
        definition = get_schema_definition(_view(original=adversarial), "default", "sample_view")
        elapsed = time.perf_counter() - start

        assert elapsed < 5
        # The trailing "/*" is never closed, so this is not comment-only and gets wrapped.
        assert definition.startswith("CREATE VIEW default.sample_view AS /*")

    def test_an_unterminated_presto_header_does_not_hang_the_payload_match(self):
        """Trimming the payload with \\s* on both sides put three quantifiers on one run of
        whitespace, so a header that never closes cost O(n^3): ~0.27s at 800 spaces, and eight
        minutes at 16k. The trailing "!" is there to survive the strip in _read_definition."""
        adversarial = "/* Presto View:" + " " * 20000 + "!"

        start = time.perf_counter()
        definition = get_schema_definition(_view(original=adversarial), "default", "sample_view")
        elapsed = time.perf_counter() - start

        assert elapsed < 5
        # Not a payload and not comment-only, so it is wrapped like any other text.
        assert definition.startswith("CREATE VIEW default.sample_view AS /* Presto View:")

    def test_create_viewsomething_is_not_read_as_a_header(self):
        table = _view(original="CREATE VIEWS FROM whatever")

        assert get_schema_definition(table, "default", "sample_view") == (
            "CREATE VIEW default.sample_view AS CREATE VIEWS FROM whatever"
        )


@pytest.fixture
def custom_property_source():
    """GlueSource with custom properties enabled and the catalog pages wired to the JSON fixture."""
    with patch.object(GlueSource, "test_connection", return_value=False):
        workflow_config = OpenMetadataWorkflowConfig.model_validate(mock_glue_config)
        glue_source = GlueSource.create(
            mock_glue_config["source"],
            workflow_config.workflowConfig.openMetadataServerConfig,
        )
    # The topology context is process wide, so a leftover table_data here would be picked up by
    # the next connector's tests. Restore whatever was there afterwards.
    context = glue_source.context.get().__dict__
    original_context = context.copy()
    context["database_service"] = MOCK_DATABASE_SERVICE.name.root
    context["database"] = MOCK_DATABASE.name.root
    context["database_schema"] = MOCK_DATABASE_SCHEMA.name.root
    glue_source.source_config.includeCustomProperties = True
    glue_source._string_property_type_ref = PropertyType(
        EntityReference(id=UUID("00000000-0000-0000-0000-000000000001"), type="type")
    )
    glue_source._get_glue_tables = lambda: [TablePage(**mock_data.get("mock_table_paginator"))]
    yield glue_source
    context.clear()
    context.update(original_context)


def _glue_table_with_params(params: dict | None, name: str = "tbl") -> GlueTable:
    return GlueTable(
        Name=name,
        TableType="EXTERNAL_TABLE",
        Parameters=TableParameters(**params) if params is not None else None,
        StorageDescriptor=StorageDetails(Columns=[GlueColumn(Name="id", Type="string")]),
    )


class TestTableParametersPreservesUnknownKeys:
    """Glue parameters other than table_type must survive model validation, or there is nothing
    to ingest as custom properties."""

    def test_unknown_parameters_are_preserved(self):
        params = TableParameters(table_type="ICEBERG", EXTERNAL="TRUE")

        assert params.model_dump() == {"table_type": "ICEBERG", "EXTERNAL": "TRUE"}

    def test_table_type_attribute_access_still_works(self):
        """The shape used to detect Iceberg tables in get_tables_name_and_type and _iter_columns."""
        params = TableParameters(table_type="ICEBERG", EXTERNAL="TRUE")

        assert params.table_type == "ICEBERG"

    def test_absent_table_type_dumps_as_none(self):
        """The falsy-value filter relies on this to keep table_type out of non-Iceberg extensions."""
        assert TableParameters(EXTERNAL="TRUE").model_dump() == {
            "table_type": None,
            "EXTERNAL": "TRUE",
        }

    def test_dotted_parameter_keys_survive(self):
        params = TableParameters(**{"skip.header.line.count": "2"})

        assert params.model_dump()["skip.header.line.count"] == "2"

    def test_table_page_round_trips_parameters(self):
        """The regression guard for the root cause: TablePage validation used to drop these."""
        page = TablePage(**mock_data.get("mock_table_paginator"))
        by_name = {table.Name: table for table in page.TableList}

        assert by_name["cloudfront_logs2"].Parameters.model_dump()["skip.header.line.count"] == "2"
        assert by_name["cloudfront_logs"].Parameters.model_dump()["EXTERNAL"] == "TRUE"


class TestGlueGetTableExtensionsEarlyExits:
    def test_returns_none_when_flag_disabled(self, custom_property_source):
        """GlueUnitTest drives yield_table against a real OpenMetadata object, so the flag check
        has to come before anything that would touch self.metadata."""
        custom_property_source.source_config.includeCustomProperties = False
        table = _glue_table_with_params({"EXTERNAL": "TRUE"})

        with patch.object(custom_property_source, "metadata") as mock_metadata:
            assert custom_property_source.get_table_extensions(table) is None

        assert mock_metadata.create_or_update_custom_property.call_count == 0

    def test_returns_none_without_type_ref(self, custom_property_source):
        custom_property_source._string_property_type_ref = None
        table = _glue_table_with_params({"EXTERNAL": "TRUE"})

        assert custom_property_source.get_table_extensions(table) is None

    def test_returns_none_when_table_has_no_parameters(self, custom_property_source):
        table = _glue_table_with_params(None)

        assert custom_property_source.get_table_extensions(table) is None

    def test_returns_none_when_all_values_filtered_out(self, custom_property_source):
        table = _glue_table_with_params({})

        with patch.object(custom_property_source, "metadata"):
            assert custom_property_source.get_table_extensions(table) is None


class TestGlueAppliesToAllTableTypes:
    """Unlike Athena, whose $properties metatable is Iceberg-only, every Glue table carries
    Parameters, so the extension is built regardless of table type."""

    @pytest.mark.parametrize(
        "table_type",
        [TableType.Regular, TableType.External, TableType.View, TableType.Iceberg],
    )
    def test_extension_built_for_every_table_type(self, custom_property_source, table_type):
        table = _glue_table_with_params({"EXTERNAL": "TRUE"})
        table.TableType = table_type.value

        with patch.object(custom_property_source, "metadata"):
            assert custom_property_source.get_table_extensions(table) == {"EXTERNAL": "TRUE"}


class TestGlueCustomPropertyValues:
    def test_non_string_value_is_coerced(self, custom_property_source):
        """Custom properties are registered as `string`; the server validates each value against
        that schema and rejects the whole table on a mismatch."""
        table = _glue_table_with_params({"retention_days": 5})

        with patch.object(custom_property_source, "metadata"):
            assert custom_property_source.get_table_extensions(table) == {"retention_days": "5"}

    def test_table_type_is_dropped_when_absent(self, custom_property_source):
        table = _glue_table_with_params({"EXTERNAL": "TRUE"})

        with patch.object(custom_property_source, "metadata"):
            assert "table_type" not in custom_property_source.get_table_extensions(table)

    def test_table_type_is_kept_when_present(self, custom_property_source):
        """table_type is a genuine Glue parameter key, so it is ingested like any other."""
        table = _glue_table_with_params({"table_type": "ICEBERG"})

        with patch.object(custom_property_source, "metadata"):
            assert custom_property_source.get_table_extensions(table) == {"table_type": "ICEBERG"}

    def test_dotted_key_is_preserved_verbatim(self, custom_property_source):
        table = _glue_table_with_params({"skip.header.line.count": "2"})

        with patch.object(custom_property_source, "metadata"):
            assert custom_property_source.get_table_extensions(table) == {"skip.header.line.count": "2"}

    def test_invalid_chars_are_sanitized(self, custom_property_source):
        table = _glue_table_with_params({"owner/team": "data-eng"})

        with patch.object(custom_property_source, "metadata") as mock_metadata:
            assert custom_property_source.get_table_extensions(table) == {
                _disambiguated("owner__team", "owner/team"): "data-eng"
            }

        request = mock_metadata.create_or_update_custom_property.call_args_list[0].args[0]
        assert request.createCustomPropertyRequest.displayName == "owner/team"

    def test_registration_failure_drops_only_that_property(self, custom_property_source):
        """An unregistered key in the extension fails the whole table server side, so a property
        whose definition could not be created must not be emitted."""
        table = _glue_table_with_params({"bad": "x", "good": "y"})

        def fail_on_bad(ometa_custom_property):
            if ometa_custom_property.createCustomPropertyRequest.displayName == "bad":
                raise RuntimeError("boom")

        with patch.object(custom_property_source, "metadata") as mock_metadata:
            mock_metadata.create_or_update_custom_property.side_effect = fail_on_bad
            result = custom_property_source.get_table_extensions(table)

        assert result == {"good": "y"}
        assert "Table:bad" not in custom_property_source._processed_prop

    def test_shared_key_registered_once_across_tables(self, custom_property_source):
        with patch.object(custom_property_source, "metadata") as mock_metadata:
            table = _glue_table_with_params({"EXTERNAL": "TRUE"}, "t1")
            custom_property_source.get_table_extensions(table)
            table = _glue_table_with_params({"EXTERNAL": "TRUE"}, "t2")
            custom_property_source.get_table_extensions(table)

        assert mock_metadata.create_or_update_custom_property.call_count == 1

    def test_leading_underscore_key_is_prefixed(self, custom_property_source):
        """Glue parameter keys are operator-authored, so underscore-prefixed names are routine and
        would otherwise be rejected by the server's customPropertyName pattern."""
        table = _glue_table_with_params({"_internal_owner": "data-eng"})

        with patch.object(custom_property_source, "metadata") as mock_metadata:
            assert custom_property_source.get_table_extensions(table) == {
                _disambiguated("p__internal_owner", "_internal_owner"): "data-eng"
            }

        request = mock_metadata.create_or_update_custom_property.call_args_list[0].args[0]
        assert request.createCustomPropertyRequest.displayName == "_internal_owner"


class TestGluePrepareLoadsTypeRef:
    def test_prepare_fetches_type_ref_when_enabled(self, custom_property_source):
        custom_property_source._string_property_type_ref = None

        with patch.object(custom_property_source, "metadata") as mock_metadata:
            custom_property_source.prepare()

        assert mock_metadata.get_property_type_ref.call_count == 1

    def test_prepare_skips_fetch_when_disabled(self, custom_property_source):
        """A disabled pipeline must not call the server at all."""
        custom_property_source.source_config.includeCustomProperties = False

        with patch.object(custom_property_source, "metadata") as mock_metadata:
            custom_property_source.prepare()

        assert mock_metadata.get_property_type_ref.call_count == 0


class TestGlueYieldTableExtension:
    """End to end through the real fixture: the extension must reach CreateTableRequest."""

    @staticmethod
    def _requests(source):
        # get_tables_name_and_type stashes table_data on the context as it yields, so the producer
        # has to be consumed lazily rather than materialised first.
        with patch.object(source, "metadata"):
            for table_name_and_type in source.get_tables_name_and_type():
                yield next(source.yield_table(table_name_and_type)).right

    def test_extension_attached_to_create_table_request(self, custom_property_source):
        with patch(
            "metadata.ingestion.source.database.glue.metadata.fqn.build",
            side_effect=mock_fqn_build,
        ):
            by_name = {r.name.root: r for r in self._requests(custom_property_source)}

        assert by_name["cloudfront_logs"].extension.root == {
            "EXTERNAL": "TRUE",
            "transient_lastDdlTime": "1652441537",
        }
        assert by_name["cloudfront_logs2"].extension.root["skip.header.line.count"] == "2"

    def test_extension_is_none_when_flag_disabled(self, custom_property_source):
        custom_property_source.source_config.includeCustomProperties = False

        with patch(
            "metadata.ingestion.source.database.glue.metadata.fqn.build",
            side_effect=mock_fqn_build,
        ):
            requests = list(self._requests(custom_property_source))

        assert all(request.extension is None for request in requests)


LINEAGE_TABLE_FQN = "glue_source.118146679784.default.events"
LINEAGE_CONTAINER_FQN = "s3_local.bucket.events"
LINEAGE_CONTAINER_PATH = "s3://bucket/events"


class _ContainerIndex:
    """The container search as the server runs it, an exact match on fullPath."""

    def __init__(self, *containers: Container):
        self._containers = {container.fullPath: container for container in containers}
        self.searched_paths: list[str] = []

    def search(self, full_path: str, **_) -> list[Container] | None:
        self.searched_paths.append(full_path)
        container = self._containers.get(full_path)
        return [container] if container else None


def _container_at(full_path: str, columns: list[Column] | None = None) -> Container:
    """A container recorded the way the S3 connector writes it."""
    return Container(
        id=uuid4(),
        name="events",
        fullPath=full_path,
        service=EntityReference(id=uuid4(), type="storageService"),
        dataModel=ContainerDataModel(isPartitioned=True, columns=columns or []),
    )


def _events_table(columns: list[Column] | None = None) -> Table:
    return Table(
        id=uuid4(),
        name="events",
        fullyQualifiedName=LINEAGE_TABLE_FQN,
        columns=columns or [_table_column("event_id")],
    )


def _lineage_requests(glue_source, index: _ContainerIndex, table: Table):
    """Run the lineage step with only the two searches stubbed, and return the requests and the stub."""
    with patch.object(glue_source, "metadata") as metadata:
        metadata.es_search_container_by_path.side_effect = index.search
        metadata.es_search_from_fqn.side_effect = lambda *, fqn_search_string, **_: (
            [table] if fqn_search_string == LINEAGE_TABLE_FQN else None
        )
        requests = [either.right for either in glue_source.yield_external_table_lineage()]
    return requests, metadata


def _table_column(name: str) -> Column:
    return Column(name=name, dataType=DataType.STRING, fullyQualifiedName=f"{LINEAGE_TABLE_FQN}.{name}")


def _container_column(name: str, display_name: str | None = None, *, has_fqn: bool = True) -> Column:
    return Column(
        name=name,
        displayName=display_name,
        dataType=DataType.STRING,
        fullyQualifiedName=f"{LINEAGE_CONTAINER_FQN}.{name}" if has_fqn else None,
    )


def _edge(container_column: str, table_column: str | None = None) -> tuple[str, str]:
    return (
        f"{LINEAGE_CONTAINER_FQN}.{container_column}",
        f"{LINEAGE_TABLE_FQN}.{table_column or container_column}",
    )


class TestGlueExternalTableColumnLineage:
    """A storage connector lists partition columns first and leaves their displayName unset, so
    matching on displayName alone failed on the first column and the edge lost every column.

    Only the two search lookups are stubbed, and each test reads the lineage request the source
    emits rather than the matching helper's return value.
    """

    @staticmethod
    def _emit(glue_source, container_columns, table_columns):
        index = _ContainerIndex(_container_at(LINEAGE_CONTAINER_PATH, container_columns))
        requests, _ = _lineage_requests(glue_source, index, _events_table(table_columns))
        return requests

    @staticmethod
    def _column_edges(request) -> set[tuple[str, str]]:
        return {
            (model_str(lineage.fromColumns[0]), model_str(lineage.toColumn))
            for lineage in request.edge.lineageDetails.columnsLineage or []
        }

    def _edges_for(self, glue_source, container_columns, table_column_names) -> set[tuple[str, str]]:
        glue_source.external_location_map[(MOCK_DATABASE.name.root, MOCK_DATABASE_SCHEMA.name.root, "events")] = (
            LINEAGE_CONTAINER_PATH
        )
        [request] = self._emit(glue_source, container_columns, [_table_column(name) for name in table_column_names])
        return self._column_edges(request)

    def test_a_partition_column_without_a_display_name_matches_by_name(self, glue_source):
        edges = self._edges_for(
            glue_source,
            [_container_column("dt"), _container_column("event_id", "event_id")],
            ["event_id", "dt"],
        )

        assert edges == {_edge("event_id"), _edge("dt")}

    def test_the_name_fallback_ignores_case(self, glue_source):
        """A partition column keeps the case it was declared with, while Glue lower cases."""
        edges = self._edges_for(glue_source, [_container_column("Region")], ["region"])

        assert edges == {_edge("Region", "region")}

    def test_a_column_whose_display_name_differs_from_name_matches_by_name(self, glue_source):
        """A container column may carry a displayName that diverges from its name (e.g. a JSON
        schema "title", or the raw name preserved by truncate_column_name). The table column names
        the container column by name, so the edge must be emitted rather than dropped when
        displayName is set but does not equal the table column's name."""
        edges = self._edges_for(
            glue_source,
            [_container_column("event_id", "Event Identifier")],
            ["event_id"],
        )

        assert edges == {_edge("event_id")}

    def test_a_truncated_container_column_matches_its_truncated_table_name(self, glue_source):
        """truncate_column_name sets name=raw[:256] and displayName=raw, so a column whose raw name
        exceeds 256 characters reaches the container with name != displayName. Glue truncates the
        table column the same way, so the table column's name equals the container's truncated name
        and the column-lineage edge must still be emitted."""
        raw = "x" * 300
        truncated = truncate_column_name(raw)
        edges = self._edges_for(
            glue_source,
            [_container_column(truncated, raw)],
            [truncated],
        )

        assert edges == {_edge(truncated)}

    def test_a_display_name_match_still_resolves_when_name_differs(self, glue_source):
        """The displayName branch must keep working when it is the one that matches: a table column
        named with the container's displayName resolves even though the container's name differs."""
        edges = self._edges_for(
            glue_source,
            [_container_column("internal_id", "Event Identifier")],
            ["Event Identifier"],
        )

        assert edges == {_edge("internal_id", "Event Identifier")}

    def test_an_unresolvable_column_costs_only_its_own_edge(self, glue_source):
        edges = self._edges_for(
            glue_source,
            [
                _container_column("malformed", "malformed", has_fqn=False),
                _container_column("event_id", "event_id"),
            ],
            ["malformed", "event_id", "only_in_glue"],
        )

        assert edges == {_edge("event_id")}

    def test_a_column_that_fails_to_resolve_costs_only_its_own_edge(self, glue_source):
        """No payload we know of makes a column raise any more, so the failure is injected: an
        error on one column must still leave the other edges in place."""

        def fail_on_broken(*, table_entity, column):
            if column == "broken":
                raise ValueError("unreadable column")
            return get_column_fqn(table_entity=table_entity, column=column)

        with patch(
            "metadata.ingestion.source.database.external_table_lineage_mixin.get_column_fqn",
            side_effect=fail_on_broken,
        ):
            edges = self._edges_for(
                glue_source,
                [_container_column("broken", "broken"), _container_column("event_id", "event_id")],
                ["broken", "event_id"],
            )

        assert edges == {_edge("event_id")}

    def test_a_partitioned_glue_table_gets_an_edge_for_its_partition_key(self, glue_source):
        table = GlueTable(
            Name="events",
            TableType="EXTERNAL_TABLE",
            StorageDescriptor=StorageDetails(
                Columns=[GlueColumn(Name="event_id", Type="string")],
                Location="s3a://bucket/events",
            ),
            PartitionKeys=[GlueColumn(Name="dt", Type="string")],
        )
        glue_source.context.get().__dict__["table_data"] = table
        with patch("metadata.ingestion.source.database.glue.metadata.fqn") as mock_fqn:
            mock_fqn.build = mock_fqn_build
            table_request = next(glue_source.yield_table(("events", TableType.External))).right
        # The table search hands back what the server stored, which is the columns Glue sent.
        stored_columns = [_table_column(model_str(column.name)) for column in table_request.columns]

        [request] = self._emit(
            glue_source,
            [_container_column("dt"), _container_column("event_id", "event_id")],
            stored_columns,
        )

        assert (request.edge.fromEntity.type, request.edge.toEntity.type) == ("container", "table")
        assert self._column_edges(request) == {_edge("event_id"), _edge("dt")}


class TestGlueExternalTableContainerMatch:
    """Glue usually reports a table location with a trailing separator (s3://bucket/events/), while
    the S3 connector records the container without one, and the container search is an exact
    match, so the edge was never emitted.

    Each test sends a Glue table through yield_table, which records its location, and reads the
    lineage the source emits against containers recorded the way the S3 connector writes them.
    """

    @staticmethod
    def _ingest(glue_source, location: str):
        glue_source.context.get().__dict__["table_data"] = GlueTable(
            Name="events",
            TableType="EXTERNAL_TABLE",
            StorageDescriptor=StorageDetails(
                Columns=[GlueColumn(Name="event_id", Type="string")],
                Location=location,
            ),
        )
        with patch("metadata.ingestion.source.database.glue.metadata.fqn") as mock_fqn:
            mock_fqn.build = mock_fqn_build
            return next(glue_source.yield_table(("events", TableType.External))).right

    @staticmethod
    def _lineage(glue_source, *containers: Container):
        requests, _ = _lineage_requests(glue_source, _ContainerIndex(*containers), _events_table())
        return requests

    @pytest.mark.parametrize(
        "location",
        ["s3://bucket/events/", "s3://bucket/events", "s3a://bucket/events/", "S3A://bucket/events"],
    )
    def test_equivalent_locations_resolve_the_same_container(self, glue_source, location):
        events = _container_at("s3://bucket/events")
        self._ingest(glue_source, location)

        [request] = self._lineage(glue_source, events, _container_at("s3://bucket"))

        assert request.edge.fromEntity.id == events.id
        assert request.edge.toEntity.type == "table"

    def test_a_bucket_root_location_resolves_the_bucket_container(self, glue_source):
        bucket = _container_at("s3://bucket")
        self._ingest(glue_source, "s3://bucket/")

        [request] = self._lineage(glue_source, bucket, _container_at("s3://bucket/events"))

        assert request.edge.fromEntity.id == bucket.id

    def test_prefix_similar_or_parent_containers_do_not_match(self, glue_source):
        self._ingest(glue_source, "s3://bucket/events/")

        requests = self._lineage(
            glue_source,
            _container_at("s3://bucket/events_archive"),
            _container_at("s3://bucket/event"),
            _container_at("s3://bucket"),
            _container_at("s3://other/events"),
        )

        assert requests == []

    def test_a_container_recorded_with_a_trailing_slash_still_matches(self, glue_source):
        events = _container_at("s3://bucket/events/")
        self._ingest(glue_source, "s3://bucket/events")

        [request] = self._lineage(glue_source, events)

        assert request.edge.fromEntity.id == events.id

    def test_a_container_without_its_table_gets_no_edge(self, glue_source):
        """The table search only finds the events table, so a location recorded for any other
        table leaves the edge without its target."""
        glue_source.external_location_map[(MOCK_DATABASE.name.root, MOCK_DATABASE_SCHEMA.name.root, "orders")] = (
            "s3://bucket/events/"
        )

        assert self._lineage(glue_source, _container_at("s3://bucket/events")) == []

    def test_no_container_means_no_table_search(self, glue_source):
        self._ingest(glue_source, "s3://bucket/events/")
        index = _ContainerIndex()

        requests, metadata = _lineage_requests(glue_source, index, _events_table())

        assert requests == []
        assert index.searched_paths == ["s3://bucket/events", "s3://bucket/events/"]
        metadata.es_search_from_fqn.assert_not_called()

    def test_the_location_path_is_sent_as_glue_reported_it(self, glue_source):
        table_request = self._ingest(glue_source, "s3a://bucket/events/")

        assert table_request.locationPath == "s3a://bucket/events/"


class TestGlueDeltaDetection:
    """Delta Lake tables carry a marker in Glue Parameters: table_type=DELTA (Athena DDL) or
    spark.sql.sources.provider=delta (Spark/crawler). Producers disagree on case, so both keys are
    compared case-insensitively. The Iceberg branch is checked first, so a table carrying both
    markers stays Iceberg.

    These run the real detection through GlueSource.get_tables_name_and_type, so they exercise
    production code rather than reimplementing the condition on mocks. The Parameters fed in are the
    exact shapes used in the live Glue ingestion run."""

    @staticmethod
    def _table(params: dict | None, table_type: str = "EXTERNAL_TABLE", **extra) -> GlueTable:
        return GlueTable(
            Name="probe",
            TableType=table_type,
            Parameters=TableParameters(**params) if params is not None else None,
            StorageDescriptor=StorageDetails(Columns=[GlueColumn(Name="id", Type="int")]),
            **extra,
        )

    @staticmethod
    def _detect(source, table: GlueTable) -> TableType:
        source._get_glue_tables = lambda: [TablePage(TableList=[table])]
        with patch("metadata.ingestion.source.database.glue.metadata.fqn") as mock_fqn:
            mock_fqn.build = mock_fqn_build
            ((_, table_type),) = list(source.get_tables_name_and_type())
        return table_type

    @pytest.mark.parametrize(
        "params",
        [
            {"table_type": "DELTA"},  # (a) Athena DDL, upper case
            {"table_type": "delta"},  # (b) lower case
            {"spark.sql.sources.provider": "delta"},  # (c) Spark/crawler, lower case
            {"spark.sql.sources.provider": "DELTA"},  # (d) upper case
        ],
        ids=["table_type_upper", "table_type_lower", "provider_lower", "provider_upper"],
    )
    def test_delta_marker_types_the_table_deltalake(self, glue_source, params):
        assert self._detect(glue_source, self._table(params)) is TableType.DeltaLake

    def test_spark_registered_placeholder_is_deltalake(self, glue_source):
        """(e) A Spark-registered Delta table carries the placeholder schema Glue stores: a single
        col array<string> and empty PartitionKeys. Detection is right; the column list is not."""
        table = GlueTable(
            Name="probe",
            TableType="EXTERNAL_TABLE",
            Parameters=TableParameters(
                **{"spark.sql.sources.provider": "delta", "spark.sql.sources.schema.numParts": "1"}
            ),
            StorageDescriptor=StorageDetails(Columns=[GlueColumn(Name="col", Type="array<string>")]),
            PartitionKeys=[],
        )

        assert self._detect(glue_source, table) is TableType.DeltaLake

    def test_plain_external_table_stays_external(self, glue_source):
        """(f) No Delta or Iceberg marker: the Glue TableType decides, as before."""
        assert self._detect(glue_source, self._table({"EXTERNAL": "TRUE"})) is TableType.External

    def test_iceberg_table_stays_iceberg(self, glue_source):
        """(g) The Iceberg branch is untouched and still wins for a table_type=ICEBERG table."""
        assert self._detect(glue_source, self._table({"table_type": "ICEBERG"})) is TableType.Iceberg

    def test_iceberg_view_stays_iceberg(self, glue_source):
        """(h) An Iceberg VIRTUAL_VIEW keeps its Iceberg type; the Delta branch does not touch it."""
        table = self._table(
            {"table_type": "ICEBERG"},
            table_type="VIRTUAL_VIEW",
            ViewOriginalText="SELECT id FROM events",
        )

        assert self._detect(glue_source, table) is TableType.Iceberg

    def test_delta_marked_view_stays_view(self, glue_source):
        """A VIRTUAL_VIEW is never typed DeltaLake, even if a producer stamps a Delta marker on it."""
        table = self._table(
            {"spark.sql.sources.provider": "delta"},
            table_type="VIRTUAL_VIEW",
            ViewOriginalText="SELECT id FROM events",
        )

        assert self._detect(glue_source, table) is TableType.View

    def test_iceberg_wins_when_both_markers_present(self, glue_source):
        """(i) A UniForm table can carry table_type=ICEBERG and spark.sql.sources.provider=delta.
        The Iceberg check runs first, so precedence stays with Iceberg."""
        table = self._table({"table_type": "ICEBERG", "spark.sql.sources.provider": "delta"})

        assert self._detect(glue_source, table) is TableType.Iceberg

    def test_no_parameters_stays_regular_or_external(self, glue_source):
        """A table with no Parameters must not trip the Delta branch."""
        assert self._detect(glue_source, self._table(None)) is TableType.External


class TestGluePartitionKeys:
    """Glue PartitionKeys were ingested as plain columns but never as the table's partition, so the
    UI showed no partition column for a partitioned Glue table."""

    @staticmethod
    def _ingest(glue_source, partition_keys):
        glue_source.context.get().__dict__["table_data"] = GlueTable(
            Name="events",
            TableType="EXTERNAL_TABLE",
            StorageDescriptor=StorageDetails(
                Columns=[GlueColumn(Name="event_id", Type="string")],
                Location="s3://bucket/events/",
            ),
            PartitionKeys=partition_keys,
        )
        with patch("metadata.ingestion.source.database.glue.metadata.fqn") as mock_fqn:
            mock_fqn.build = mock_fqn_build
            return next(glue_source.yield_table(("events", TableType.External))).right

    def test_partition_keys_become_the_table_partition(self, glue_source):
        request = self._ingest(
            glue_source,
            [GlueColumn(Name="base_ts", Type="string"), GlueColumn(Name="region", Type="string")],
        )

        partition = [(c.columnName, c.intervalType) for c in request.tablePartition.columns]
        assert partition == [
            ("base_ts", PartitionIntervalTypes.COLUMN_VALUE),
            ("region", PartitionIntervalTypes.COLUMN_VALUE),
        ]
        assert [model_str(c.name) for c in request.columns] == ["event_id", "base_ts", "region"]
        assert request.tableType is TableType.External

    @pytest.mark.parametrize("partition_keys", [[], None], ids=["empty", "null"])
    def test_unpartitioned_table_has_no_partition(self, glue_source, partition_keys):
        assert self._ingest(glue_source, partition_keys).tablePartition is None
