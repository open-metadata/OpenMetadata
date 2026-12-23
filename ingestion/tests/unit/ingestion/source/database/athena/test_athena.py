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
Test athena source
"""

import hashlib
import json
import unittest
from copy import deepcopy
from datetime import datetime
from types import SimpleNamespace
from unittest.mock import MagicMock, PropertyMock, patch
from urllib.parse import urlsplit
from uuid import UUID

import pytest
from pydantic import AnyUrl
from requests import Response
from sqlalchemy.types import INTEGER

from metadata.generated.schema.api.data.createDatabase import CreateDatabaseRequest
from metadata.generated.schema.entity.data.container import (
    Container,
    ContainerDataModel,
    FileFormat,
)
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import (
    Column,
    ColumnName,
    Constraint,
    DataType,
    Table,
    TableType,
)
from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import (
    OpenMetadataConnection,
)
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseConnection,
    DatabaseService,
    DatabaseServiceType,
)
from metadata.generated.schema.entity.services.storageService import StorageServiceType
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.basic import (
    EntityName,
    FullyQualifiedEntityName,
    Href,
    Markdown,
    SourceUrl,
    Timestamp,
    Uuid,
)
from metadata.generated.schema.type.entityLineage import ColumnLineage
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.api.models import Either
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.sink.metadata_rest import MetadataRestSink, MetadataRestSinkConfig
from metadata.ingestion.source.database.athena.metadata import AthenaSource
from metadata.ingestion.source.database.athena.models import AthenaStatus
from metadata.ingestion.source.database.athena.usage import AthenaUsageSource
from metadata.ingestion.source.database.athena.utils import get_columns
from metadata.ingestion.source.database.common_db_source import TableNameAndType
from metadata.ingestion.source.database.custom_property_extension_mixin import (
    PROPERTY_NAME_MAX_LENGTH,
)

EXPECTED_DATABASE_NAMES = ["mydatabase"]
MOCK_DATABASE_SCHEMA = DatabaseSchema(
    id="2aaa012e-099a-11ed-861d-0242ac120056",
    name="sample_instance",
    fullyQualifiedName="sample_athena_schema.sample_db.sample_instance",
    displayName="default",
    description="",
    database=EntityReference(
        id="2aaa012e-099a-11ed-861d-0242ac120002",
        type="database",
    ),
    service=EntityReference(
        id="85811038-099a-11ed-861d-0242ac120002",
        type="databaseService",
    ),
)
MOCK_DATABASE_SERVICE = DatabaseService(
    id="85811038-099a-11ed-861d-0242ac120002",
    name="sample_athena_service",
    connection=DatabaseConnection(),
    serviceType=DatabaseServiceType.Glue,
)
MOCK_DATABASE = Database(
    id="2aaa012e-099a-11ed-861d-0242ac120002",
    name="sample_db",
    fullyQualifiedName="test_athena.sample_db",
    displayName="sample_db",
    description="",
    service=EntityReference(
        id="85811038-099a-11ed-861d-0242ac120002",
        type="databaseService",
    ),
)
MOCK_TABLE_NAME = "sample_table"
EXPECTED_DATABASES = [
    Either(
        right=CreateDatabaseRequest(
            name=EntityName("sample_db"),
            service=FullyQualifiedEntityName("sample_athena_service"),
            default=False,
        ),
    )
]
EXPECTED_QUERY_TABLE_NAMES_TYPES = [TableNameAndType(name="sample_table", type_=TableType.External)]
MOCK_LOCATION_ENTITY = [
    Container(
        id=Uuid(UUID("9c489754-bb60-435b-b2a5-0e43100cf950")),
        name=EntityName("dbt-testing/mayur/customers.csv"),
        fullyQualifiedName=FullyQualifiedEntityName('s3_local.awsdatalake-testing."dbt-testing/mayur/customers.csv"'),
        updatedAt=Timestamp(1717070902713),
        updatedBy="admin",
        href=Href(
            root=AnyUrl(
                "http://localhost:8585/api/v1/containers/9c489754-bb60-435b-b2a5-0e43100cf950",
            )
        ),
        service=EntityReference(
            id=Uuid(UUID("dd91cca3-cc54-4776-9efa-48f845cdfb92")),
            type="storageService",
            name="s3_local",
            fullyQualifiedName="s3_local",
            description=Markdown(""),
            displayName="s3_local",
            deleted=False,
            href=Href(
                root=AnyUrl(
                    "http://localhost:8585/api/v1/services/storageServices/dd91cca3-cc54-4776-9efa-48f845cdfb92",
                )
            ),
        ),
        dataModel=ContainerDataModel(
            isPartitioned=False,
            columns=[
                Column(
                    name=ColumnName("CUSTOMERID"),
                    displayName="CUSTOMERID",
                    dataType=DataType.INT,
                    dataTypeDisplay="INT",
                    fullyQualifiedName=FullyQualifiedEntityName(
                        's3_local.awsdatalake-testing."dbt-testing/mayur/customers.csv".CUSTOMERID'
                    ),
                ),
            ],
        ),
        prefix="/dbt-testing/mayur/customers.csv",
        numberOfObjects=2103.0,
        size=652260394.0,
        fileFormats=[FileFormat.csv],
        serviceType=StorageServiceType.S3,
        deleted=False,
        sourceUrl=SourceUrl(
            "https://s3.console.aws.amazon.com/s3/buckets/awsdatalake-testing?region=us-east-2&prefix=dbt-testing/mayur/customers.csv/&showversions=false"
        ),
        fullPath="s3://awsdatalake-testing/dbt-testing/mayur/customers.csv",
        sourceHash="22b1c2f2e7feeaa8f37c6649e01f027d",
    )
]

MOCK_TABLE_ENTITY = [
    Table(
        id=Uuid(UUID("2c040cf8-432d-4597-9517-4794d6142da3")),
        name=EntityName("demo_data_ext_tbl3"),
        fullyQualifiedName=FullyQualifiedEntityName("local_athena.demo.default.demo_data_ext_tbl3"),
        updatedAt=Timestamp(1717071974350),
        updatedBy="admin",
        href=Href(
            root=AnyUrl(
                "http://localhost:8585/api/v1/tables/2c040cf8-432d-4597-9517-4794d6142da3",
            )
        ),
        tableType=TableType.Regular,
        columns=[
            Column(
                name=ColumnName("CUSTOMERID"),
                dataType=DataType.INT,
                dataLength=1,
                dataTypeDisplay="int",
                fullyQualifiedName=FullyQualifiedEntityName("local_athena.demo.default.demo_data_ext_tbl3.CUSTOMERID"),
                constraint=Constraint.NULL,
            ),
        ],
        databaseSchema=EntityReference(
            id=Uuid(UUID("b03b0229-8a9f-497a-a675-74cb24a9be74")),
            type="databaseSchema",
            name="default",
            fullyQualifiedName="local_athena.demo.default",
            displayName="default",
            deleted=False,
            href=Href(
                root=AnyUrl(
                    "http://localhost:8585/api/v1/databaseSchemas/b03b0229-8a9f-497a-a675-74cb24a9be74",
                )
            ),
        ),
        database=EntityReference(
            id=Uuid(UUID("f054c55c-34bf-4c5f-addd-5cc26c7c832a")),
            type="database",
            name="demo",
            fullyQualifiedName="local_athena.demo",
            displayName="demo",
            deleted=False,
            href=Href(
                root=AnyUrl(
                    "http://localhost:8585/api/v1/databases/f054c55c-34bf-4c5f-addd-5cc26c7c832a",
                )
            ),
        ),
        service=EntityReference(
            id=Uuid(UUID("5e98afd3-7257-4c35-a560-f4c25b0f4b97")),
            type="databaseService",
            name="local_athena",
            fullyQualifiedName="local_athena",
            displayName="local_athena",
            deleted=False,
            href=Href(
                root=AnyUrl(
                    "http://localhost:8585/api/v1/services/databaseServices/5e98afd3-7257-4c35-a560-f4c25b0f4b97",
                )
            ),
        ),
        serviceType=DatabaseServiceType.Athena,
        deleted=False,
        sourceHash="824e80b1c79b0c4ae0acd99d2338e149",
    )
]
EXPECTED_COLUMN_LINEAGE = [
    ColumnLineage(
        fromColumns=[
            FullyQualifiedEntityName('s3_local.awsdatalake-testing."dbt-testing/mayur/customers.csv".CUSTOMERID')
        ],
        toColumn=FullyQualifiedEntityName("local_athena.demo.default.demo_data_ext_tbl3.CUSTOMERID"),
    )
]

mock_athena_config = {
    "source": {
        "type": "Athena",
        "serviceName": "test_athena",
        "serviceConnection": {
            "config": {
                "type": "Athena",
                "databaseName": "mydatabase",
                "awsConfig": {
                    "awsAccessKeyId": "dummy",
                    "awsSecretAccessKey": "dummy",
                    "awsRegion": "us-east-2",
                },
                "s3StagingDir": "https://s3-directory-for-datasource.com",
                "workgroup": "workgroup name",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "athena"},
        }
    },
}

S3_TABLES_CATALOG_ID = "s3tablescatalog/my-bucket"


def _athena_config_with_catalog_id(catalog_id):
    config = deepcopy(mock_athena_config)
    config["source"]["serviceConnection"]["config"]["catalogId"] = catalog_id
    return config


class TestAthenaService(unittest.TestCase):
    @patch("metadata.ingestion.source.database.database_service.DatabaseServiceSource.test_connection")
    def setUp(self, test_connection) -> None:
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_athena_config)
        self.athena_source = AthenaSource.create(
            mock_athena_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        self.athena_source.context.get().__dict__["database_schema"] = MOCK_DATABASE_SCHEMA.name.root
        self.athena_source.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
        self.athena_source.context.get().__dict__["database"] = MOCK_DATABASE.name.root

    def test_get_database_name(self):
        assert list(self.athena_source.get_database_names()) == EXPECTED_DATABASE_NAMES

    def test_query_table_names_and_types(self):
        mock_glue_client = MagicMock()
        mock_paginator = MagicMock()
        mock_paginator.paginate.return_value = [{"TableList": [{"Name": MOCK_TABLE_NAME, "Parameters": {}}]}]
        mock_glue_client.get_paginator.return_value = mock_paginator
        self.athena_source.glue_client = mock_glue_client
        assert (
            self.athena_source.query_table_names_and_types(MOCK_DATABASE_SCHEMA.name.root)
            == EXPECTED_QUERY_TABLE_NAMES_TYPES
        )

    def test_query_table_names_and_types_iceberg(self):
        mock_glue_client = MagicMock()
        mock_paginator = MagicMock()
        mock_paginator.paginate.return_value = [
            {
                "TableList": [
                    {
                        "Name": MOCK_TABLE_NAME,
                        "Parameters": {"table_type": "ICEBERG"},
                    }
                ]
            }
        ]
        mock_glue_client.get_paginator.return_value = mock_paginator
        self.athena_source.glue_client = mock_glue_client
        assert self.athena_source.query_table_names_and_types(MOCK_DATABASE_SCHEMA.name.root) == [
            TableNameAndType(name=MOCK_TABLE_NAME, type_=TableType.Iceberg)
        ]

    def test_yield_database(self):
        assert list(self.athena_source.yield_database(database_name=MOCK_DATABASE.name.root)) == EXPECTED_DATABASES

    def test_column_lineage(self):
        columns_list = [column.name.root for column in MOCK_TABLE_ENTITY[0].columns]
        column_lineage = self.athena_source._get_column_lineage(
            MOCK_LOCATION_ENTITY[0].dataModel, MOCK_TABLE_ENTITY[0], columns_list
        )
        assert column_lineage == EXPECTED_COLUMN_LINEAGE


SUBMISSION_DT = datetime(2024, 1, 2, 10, 0, 0)
COMPLETION_DT = datetime(2024, 1, 2, 10, 5, 0)


class TestAthenaUsageYieldTableQueries:
    def _make_source(self):
        source = MagicMock()
        source.dialect.value = "athena"
        source.config.serviceName = "test_athena"
        source.start = datetime(2024, 1, 1)
        return source

    def _make_query_list(self, status):
        query = MagicMock()
        query.Query = "SELECT 1"
        query.Status = status
        query.Statistics = None
        return [query]

    def test_end_time_uses_completion_datetime_when_present(self):
        status = MagicMock()
        status.State = "SUCCEEDED"
        status.SubmissionDateTime = SUBMISSION_DT
        status.CompletionDateTime = COMPLETION_DT

        source = self._make_source()
        source.get_queries.return_value = [self._make_query_list(status)]

        results = list(AthenaUsageSource.yield_table_queries(source))

        assert len(results) == 1
        assert len(results[0].queries) == 1
        assert results[0].queries[0].endTime == COMPLETION_DT.isoformat(" ", "seconds")

    def test_end_time_falls_back_to_submission_when_completion_missing(self):
        status = AthenaStatus(State="SUCCEEDED", SubmissionDateTime=SUBMISSION_DT)

        source = self._make_source()
        source.get_queries.return_value = [self._make_query_list(status)]

        results = list(AthenaUsageSource.yield_table_queries(source))

        assert len(results) == 1
        assert len(results[0].queries) == 1
        assert results[0].queries[0].endTime == SUBMISSION_DT.isoformat(" ", "seconds")


@pytest.fixture
def athena_source():
    """A minimally-wired AthenaSource with context populated and a dummy type ref."""
    from metadata.generated.schema.type.customProperty import PropertyType

    config = OpenMetadataWorkflowConfig.model_validate(mock_athena_config)
    with patch(
        "metadata.ingestion.source.database.database_service.DatabaseServiceSource.test_connection",
        return_value=False,
    ):
        source = AthenaSource.create(
            mock_athena_config["source"],
            config.workflowConfig.openMetadataServerConfig,
        )

    source.context.get().__dict__["database_schema"] = MOCK_DATABASE_SCHEMA.name.root
    source.context.get().__dict__["database_service"] = MOCK_DATABASE_SERVICE.name.root
    source.context.get().__dict__["database"] = MOCK_DATABASE.name.root
    source._string_property_type_ref = PropertyType(
        EntityReference(id=UUID("00000000-0000-0000-0000-000000000001"), type="type")
    )
    source.source_config.includeCustomProperties = True
    return source


def _mock_query_rows(source, rows):
    """Wire source.engine.connect() as a context manager yielding the given rows."""
    mock_engine = MagicMock()
    mock_engine.connect.return_value.__enter__.return_value.execute.return_value = rows
    source.engine = mock_engine
    return mock_engine


def _get_request(mock_metadata, call_index=0):
    """Pull the CreateCustomPropertyRequest from a create_or_update_custom_property call."""
    return mock_metadata.create_or_update_custom_property.call_args_list[call_index].args[0].createCustomPropertyRequest


def _disambiguated(base, raw):
    """A name the sanitizer had to rewrite carries a digest of the raw key, so two source keys
    that reduce to the same base stay distinct."""
    return f"{base}_{hashlib.md5(raw.encode('utf-8'), usedforsecurity=False).hexdigest()[:8]}"


class TestGetTableExtensionsEarlyExits:
    """Cover the early-return branches of get_table_extensions."""

    def test_returns_none_when_include_custom_properties_disabled(self, athena_source):
        athena_source.source_config.includeCustomProperties = False
        with patch.object(athena_source, "_fetch_iceberg_properties") as mock_fetch:
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)
        assert result is None
        mock_fetch.assert_not_called()

    def test_returns_none_without_type_ref(self, athena_source):
        athena_source._string_property_type_ref = None
        assert athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg) is None

    def test_returns_none_for_external_table(self, athena_source):
        assert athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.External) is None

    def test_returns_none_for_regular_table(self, athena_source):
        assert athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Regular) is None

    def test_returns_none_when_table_type_is_none(self, athena_source):
        assert athena_source.get_table_extensions(MOCK_TABLE_NAME) is None

    def test_returns_none_when_query_yields_no_properties(self, athena_source):
        with patch.object(athena_source, "_fetch_iceberg_properties", return_value={}):
            assert athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg) is None

    def test_returns_none_when_all_values_filtered_out(self, athena_source):
        props = {"k1": None, "k2": ""}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata"),
        ):
            assert athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg) is None


class TestGetTableExtensionsSanitization:
    """Property name sanitization and display-name preservation."""

    def test_dot_is_preserved(self, athena_source):
        props = {"myprop.owner": "team-a"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {"myprop.owner": "team-a"}
        request = _get_request(mock_metadata)
        assert request.name.root == "myprop.owner"
        assert request.displayName == "myprop.owner"

    def test_hyphen_is_preserved(self, athena_source):
        props = {"myprop-owner": "x"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {"myprop-owner": "x"}
        request = _get_request(mock_metadata)
        assert request.name.root == "myprop-owner"

    def test_allowed_punctuation_combined_preserved(self, athena_source):
        """Dots and hyphens together are allowed — name passes through untouched."""
        props = {"myprop.airflow-dag-id": "scrape-dag"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {"myprop.airflow-dag-id": "scrape-dag"}
        request = _get_request(mock_metadata)
        assert request.name.root == "myprop.airflow-dag-id"
        assert request.displayName == "myprop.airflow-dag-id"

    def test_other_special_chars_still_replaced(self, athena_source):
        """Everything outside [A-Za-z0-9_.-] gets replaced with __."""
        props = {"myprop/airflow:dag id@prod": "v"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {_disambiguated("myprop__airflow__dag__id__prod", "myprop/airflow:dag id@prod"): "v"}
        request = _get_request(mock_metadata)
        assert request.displayName == "myprop/airflow:dag id@prod"

    def test_mixed_allowed_and_disallowed_chars(self, athena_source):
        """Allowed chars (. -) stay; disallowed chars (/ space) get replaced."""
        props = {"myprop.data/type-v1 beta": "v"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata"),
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {_disambiguated("myprop.data__type-v1__beta", "myprop.data/type-v1 beta"): "v"}

    def test_already_valid_name_unchanged(self, athena_source):
        props = {"simple_key": "value"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {"simple_key": "value"}
        request = _get_request(mock_metadata)
        assert request.name.root == "simple_key"
        assert request.displayName == "simple_key"

    def test_alphanumeric_and_underscore_preserved(self, athena_source):
        props = {"abc123_XYZ": "v"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata"),
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)
        assert result == {"abc123_XYZ": "v"}

    def test_sanitized_name_at_256_chars_not_hashed(self, athena_source):
        name = "a" * 256
        props = {name: "value"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {name: "value"}
        request = _get_request(mock_metadata)
        assert request.displayName == name

    def test_long_sanitized_name_is_md5_hashed(self, athena_source):
        original = "myprop." + ("a" * 260)
        props = {original: "value"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        expected_hash = hashlib.md5(original.encode("utf-8"), usedforsecurity=False).hexdigest()
        assert result == {expected_hash: "value"}
        request = _get_request(mock_metadata)
        assert request.name.root == expected_hash
        assert request.displayName == original

    def test_hashed_name_is_stable_for_same_input(self, athena_source):
        """Same long original name must always map to the same hash."""
        original = "x." + ("b" * 300)
        props_first = {original: "v1"}
        props_second = {original: "v2"}

        with (
            patch.object(
                athena_source,
                "_fetch_iceberg_properties",
                side_effect=[props_first, props_second],
            ),
            patch.object(athena_source, "metadata"),
        ):
            r1 = athena_source.get_table_extensions("t1", TableType.Iceberg)
            r2 = athena_source.get_table_extensions("t2", TableType.Iceberg)

        assert list(r1.keys()) == list(r2.keys())

    def test_leading_underscore_is_prefixed(self, athena_source):
        """The server requires an alphanumeric first character; a name that fails the pattern is
        rejected at registration and the property is silently lost."""
        props = {"_internal": "value"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {_disambiguated("p__internal", "_internal"): "value"}
        assert _get_request(mock_metadata).displayName == "_internal"

    def test_leading_dot_is_prefixed(self, athena_source):
        props = {".hidden": "value"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata"),
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {_disambiguated("p_.hidden", ".hidden"): "value"}

    def test_leading_invalid_char_is_prefixed_after_substitution(self, athena_source):
        """`/` maps to `__`, which would still leave a non-alphanumeric first character."""
        props = {"/foo": "value"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata"),
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {_disambiguated("p___foo", "/foo"): "value"}

    def test_alphanumeric_leading_name_is_untouched(self, athena_source):
        """Names that already satisfy the server pattern must keep the name they have today."""
        props = {"write.format.default": "parquet"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata"),
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {"write.format.default": "parquet"}

    def test_name_pushed_over_the_limit_by_the_prefix_is_hashed(self, athena_source):
        """The prefix is applied before the length check, so it cannot produce an over-long name."""
        original = "_" + ("a" * PROPERTY_NAME_MAX_LENGTH)
        props = {original: "value"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata"),
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        expected_hash = hashlib.md5(original.encode("utf-8"), usedforsecurity=False).hexdigest()
        assert result == {expected_hash: "value"}


class TestGetTableExtensionsValueFiltering:
    """Filter out null and empty-string property values."""

    def test_skips_none_valued_property(self, athena_source):
        props = {"k1": "v1", "k2": None}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {"k1": "v1"}
        assert mock_metadata.create_or_update_custom_property.call_count == 1

    def test_skips_empty_string_valued_property(self, athena_source):
        props = {"k1": "v1", "k2": ""}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata"),
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)
        assert result == {"k1": "v1"}

    def test_keeps_string_zero(self, athena_source):
        """'0' is falsy-ish in some checks but is a legitimate value."""
        props = {"k": "0"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata"),
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)
        assert result == {"k": "0"}

    def test_keeps_whitespace_value(self, athena_source):
        """A single space is not an empty string and should pass through."""
        props = {"k": " "}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata"),
        ):
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)
        assert result == {"k": " "}


class TestGetTableExtensionsDedup:
    """_processed_prop prevents redundant custom-property registration."""

    def test_same_prop_across_tables_registered_once(self, athena_source):
        props = {"shared_key": "v"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            athena_source.get_table_extensions("tbl1", TableType.Iceberg)
            athena_source.get_table_extensions("tbl2", TableType.Iceberg)

        assert mock_metadata.create_or_update_custom_property.call_count == 1
        assert "Table:shared_key" in athena_source._processed_prop

    def test_distinct_props_each_registered_once(self, athena_source):
        with (
            patch.object(
                athena_source,
                "_fetch_iceberg_properties",
                side_effect=[{"k1": "a"}, {"k2": "b"}],
            ),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            athena_source.get_table_extensions("tbl1", TableType.Iceberg)
            athena_source.get_table_extensions("tbl2", TableType.Iceberg)

        assert mock_metadata.create_or_update_custom_property.call_count == 2

    def test_registration_failure_does_not_mark_prop_processed(self, athena_source):
        """A failed registration must not be cached — so a retry on the next table can succeed."""
        props = {"k1": "v1"}
        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            mock_metadata.create_or_update_custom_property.side_effect = Exception("boom")
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result is None
        assert "Table:k1" not in athena_source._processed_prop

    def test_registration_failure_for_one_prop_does_not_block_others(self, athena_source):
        """Registration errors on one prop don't prevent others from being returned."""
        props = {"bad_prop": "x", "good_prop": "y"}
        call_flag = {"first": True}

        def side_effect(_):
            if call_flag["first"]:
                call_flag["first"] = False
                raise Exception("boom")  # noqa: TRY002
            return

        with (
            patch.object(athena_source, "_fetch_iceberg_properties", return_value=props),
            patch.object(athena_source, "metadata") as mock_metadata,
        ):
            mock_metadata.create_or_update_custom_property.side_effect = side_effect
            result = athena_source.get_table_extensions(MOCK_TABLE_NAME, TableType.Iceberg)

        assert result == {"good_prop": "y"}


class TestFetchIcebergProperties:
    """Unit tests for the $properties query helper."""

    def test_returns_properties_from_query(self, athena_source):
        _mock_query_rows(
            athena_source,
            [("myprop.owner", "team-a"), ("myprop.source", "ex")],
        )

        result = athena_source._fetch_iceberg_properties(MOCK_DATABASE_SCHEMA.name.root, MOCK_TABLE_NAME)
        assert result == {"myprop.owner": "team-a", "myprop.source": "ex"}

    def test_returns_empty_dict_on_exception(self, athena_source):
        mock_engine = MagicMock()
        mock_engine.connect.side_effect = Exception("connection refused")
        athena_source.engine = mock_engine

        result = athena_source._fetch_iceberg_properties(MOCK_DATABASE_SCHEMA.name.root, MOCK_TABLE_NAME)
        assert result == {}

    def test_filters_null_key_and_null_value_rows(self, athena_source):
        _mock_query_rows(
            athena_source,
            [
                ("k1", "v1"),
                (None, "no_key"),
                ("k2", None),
                ("k3", "v3"),
            ],
        )

        result = athena_source._fetch_iceberg_properties(MOCK_DATABASE_SCHEMA.name.root, MOCK_TABLE_NAME)
        assert result == {"k1": "v1", "k3": "v3"}

    def test_query_targets_dollar_properties_metatable(self, athena_source):
        mock_engine = _mock_query_rows(athena_source, [])

        athena_source._fetch_iceberg_properties("my_schema", "my_table")

        execute_call = mock_engine.connect.return_value.__enter__.return_value.execute
        executed_sql = str(execute_call.call_args.args[0])
        assert "my_schema" in executed_sql
        assert "my_table$properties" in executed_sql
        assert "key" in executed_sql
        assert "value" in executed_sql

    def test_values_are_coerced_to_string(self, athena_source):
        _mock_query_rows(athena_source, [("k_int", 42), ("k_bool", True)])

        result = athena_source._fetch_iceberg_properties(MOCK_DATABASE_SCHEMA.name.root, MOCK_TABLE_NAME)
        assert result == {"k_int": "42", "k_bool": "True"}


class TestQueryTableNamesAndTypesIcebergConstant:
    """Iceberg detection uses the shared ICEBERG_TABLE_TYPE constant."""

    def test_constant_value_matches_glue_parameter(self):
        from metadata.ingestion.source.database.athena.metadata import (
            ICEBERG_TABLE_TYPE,
        )

        assert ICEBERG_TABLE_TYPE == "ICEBERG"


def _make_source_with_glue(config, table_list, metadata=None):
    """Build an AthenaSource from config and attach a Glue client whose
    get_tables paginator yields a single page with the given TableList."""
    workflow_config = OpenMetadataWorkflowConfig.model_validate(config)
    with patch(
        "metadata.ingestion.source.database.database_service.DatabaseServiceSource.test_connection",
        return_value=False,
    ):
        source = AthenaSource.create(
            config["source"],
            metadata or workflow_config.workflowConfig.openMetadataServerConfig,
        )
    mock_paginator = MagicMock()
    mock_paginator.paginate.return_value = [{"TableList": table_list}]
    mock_glue_client = MagicMock()
    mock_glue_client.get_paginator.return_value = mock_paginator
    source.glue_client = mock_glue_client
    return source, mock_paginator


class TestQueryTableNamesAndTypesCatalogId:
    """get_tables enumeration must target the configured catalogId.

    Regression coverage for S3 Tables / cross-account Glue catalogs, where
    omitting CatalogId queries the default catalog and returns 0 tables.
    """

    def test_catalog_id_passed_to_paginate_when_configured(self):
        config = _athena_config_with_catalog_id(S3_TABLES_CATALOG_ID)
        source, mock_paginator = _make_source_with_glue(config, [{"Name": MOCK_TABLE_NAME, "Parameters": {}}])

        result = source.query_table_names_and_types(MOCK_DATABASE_SCHEMA.name.root)

        assert result == EXPECTED_QUERY_TABLE_NAMES_TYPES
        mock_paginator.paginate.assert_called_once_with(
            DatabaseName=MOCK_DATABASE_SCHEMA.name.root,
            CatalogId=S3_TABLES_CATALOG_ID,
        )

    def test_catalog_id_omitted_when_not_configured(self):
        source, mock_paginator = _make_source_with_glue(
            deepcopy(mock_athena_config), [{"Name": MOCK_TABLE_NAME, "Parameters": {}}]
        )

        result = source.query_table_names_and_types(MOCK_DATABASE_SCHEMA.name.root)

        assert result == EXPECTED_QUERY_TABLE_NAMES_TYPES
        mock_paginator.paginate.assert_called_once_with(DatabaseName=MOCK_DATABASE_SCHEMA.name.root)
        assert "CatalogId" not in mock_paginator.paginate.call_args.kwargs

    def test_empty_table_list_returns_empty_without_inspector_fallback(self):
        """A successful Glue call with an empty TableList is returned as-is;
        the inspector fallback only fires on exception or missing Glue client."""
        config = _athena_config_with_catalog_id(S3_TABLES_CATALOG_ID)
        source, _ = _make_source_with_glue(config, [])
        mock_inspector = MagicMock()

        with patch.object(type(source), "inspector", new_callable=PropertyMock, return_value=mock_inspector):
            result = source.query_table_names_and_types(MOCK_DATABASE_SCHEMA.name.root)

        assert result == []
        mock_inspector.get_table_names.assert_not_called()

    def test_falls_back_to_inspector_when_glue_call_raises(self):
        config = _athena_config_with_catalog_id(S3_TABLES_CATALOG_ID)
        source, mock_paginator = _make_source_with_glue(config, [])
        mock_paginator.paginate.side_effect = Exception("AccessDenied")
        mock_inspector = MagicMock()
        mock_inspector.get_table_names.return_value = [MOCK_TABLE_NAME]

        with patch.object(type(source), "inspector", new_callable=PropertyMock, return_value=mock_inspector):
            result = source.query_table_names_and_types(MOCK_DATABASE_SCHEMA.name.root)

        assert result == EXPECTED_QUERY_TABLE_NAMES_TYPES
        mock_inspector.get_table_names.assert_called_once_with(MOCK_DATABASE_SCHEMA.name.root)


class TestQueryTableNamesAndTypesDelta:
    """Delta Lake detection from the Glue table Parameters."""

    @pytest.mark.parametrize(
        "parameters",
        [
            # Captured byte-for-byte from a real AWS Glue get_table response, written by the Athena
            # CREATE EXTERNAL TABLE ... TBLPROPERTIES ('table_type'='DELTA') DDL against a live
            # delta-rs table. Athena writes table_type in lowercase ("delta") and also
            # spark.sql.sources.provider=delta, so the match must be case-insensitive.
            {
                "EXTERNAL": "TRUE",
                "spark.sql.sources.schema.part.0": (
                    '{"type":"struct","fields":[{"name":"id","type":"long",'
                    '"nullable":true,"metadata":{}},{"name":"name","type":"string",'
                    '"nullable":true,"metadata":{}}]}'
                ),
                "spark.sql.partitionProvider": "catalog",
                "spark.sql.sources.schema.numParts": "1",
                "spark.sql.sources.provider": "delta",
                "delta.lastUpdateVersion": "0",
                "delta.lastCommitTimestamp": "1791387883367",
                "table_type": "delta",
            },
            # Either marker alone is enough.
            {"table_type": "DELTA"},
            {"spark.sql.sources.provider": "delta"},
        ],
        ids=["athena_ddl_capture", "table_type_only", "provider_only"],
    )
    def test_delta_table_types_as_delta_lake(self, parameters):
        source, _ = _make_source_with_glue(
            deepcopy(mock_athena_config),
            [{"Name": MOCK_TABLE_NAME, "Parameters": parameters}],
        )

        assert source.query_table_names_and_types(MOCK_DATABASE_SCHEMA.name.root) == [
            TableNameAndType(name=MOCK_TABLE_NAME, type_=TableType.DeltaLake)
        ]

    def test_iceberg_wins_over_delta(self):
        # A UniForm table can carry both markers. The Iceberg check runs first, so it stays Iceberg.
        source, _ = _make_source_with_glue(
            deepcopy(mock_athena_config),
            [
                {
                    "Name": MOCK_TABLE_NAME,
                    "Parameters": {
                        "table_type": "ICEBERG",
                        "spark.sql.sources.provider": "delta",
                    },
                }
            ],
        )

        assert source.query_table_names_and_types(MOCK_DATABASE_SCHEMA.name.root) == [
            TableNameAndType(name=MOCK_TABLE_NAME, type_=TableType.Iceberg)
        ]


class TestAthenaColumnDeduplication:
    @staticmethod
    def _column(name, type_="string", comment=None):
        return SimpleNamespace(name=name, type=type_, comment=comment)

    @staticmethod
    def _dialect(metadata):
        dialect = SimpleNamespace()
        dialect._get_table = MagicMock(return_value=metadata)
        dialect._get_column_type = MagicMock(return_value="string")
        dialect._raw_connection = MagicMock(return_value=SimpleNamespace(schema_name="sample_schema"))
        return dialect

    def test_standard_get_columns_preserves_partition_for_exact_duplicate(self):
        metadata = SimpleNamespace(
            partition_keys=[self._column("time_period")],
            columns=[
                self._column("event_id"),
                self._column("time_period"),
            ],
            parameters={},
        )

        result = get_columns(self._dialect(metadata), MagicMock(), "sample_table")

        # Partition keys come after the data columns, as in Athena's DESCRIBE and SELECT *.
        assert [col["name"] for col in result] == ["event_id", "time_period"]
        assert result[1]["dialect_options"]["awsathena_partition"] is True

    def test_standard_get_columns_logs_dropped_duplicate(self):
        metadata = SimpleNamespace(
            partition_keys=[self._column("time_period", "date")],
            columns=[
                self._column("time_period", "string"),
            ],
            parameters={},
        )

        with patch("metadata.ingestion.source.database.athena.utils.logger.warning") as warning:
            result = get_columns(self._dialect(metadata), MagicMock(), "sample_table")

        assert [col["name"] for col in result] == ["time_period"]
        assert result[0]["dialect_options"]["awsathena_partition"] is True
        warning.assert_called_once_with(
            "Table '%s': dropping duplicate Athena column '%s' (type %s); keeping the first definition",
            "sample_table",
            "time_period",
            "string",
        )

    def test_standard_get_columns_keeps_case_distinct_regular_column(self):
        metadata = SimpleNamespace(
            partition_keys=[self._column("dt")],
            columns=[
                self._column("DT"),
            ],
            parameters={},
        )

        result = get_columns(self._dialect(metadata), MagicMock(), "sample_table")

        assert [col["name"] for col in result] == ["DT", "dt"]
        assert result[0]["dialect_options"]["awsathena_partition"] is None
        assert result[1]["dialect_options"]["awsathena_partition"] is True

    def test_iceberg_get_columns_preserves_partition_for_exact_duplicate(self):
        metadata = SimpleNamespace(
            partition_keys=[self._column("time_period")],
            columns=[],
            parameters={"table_type": "ICEBERG"},
        )
        glue_client = MagicMock()
        glue_client.get_table.return_value = {
            "Table": {
                "StorageDescriptor": {
                    "Columns": [
                        {"Name": "event_id", "Type": "string"},
                        {"Name": "time_period", "Type": "string"},
                    ]
                }
            }
        }

        result = get_columns(
            self._dialect(metadata),
            MagicMock(),
            "sample_table",
            schema="sample_schema",
            glue_client=glue_client,
        )

        # Partition keys come after the data columns, as in Athena's DESCRIBE and SELECT *.
        assert [col["name"] for col in result] == ["event_id", "time_period"]
        assert result[1]["dialect_options"]["awsathena_partition"] is True

    def test_iceberg_get_columns_keeps_case_distinct_physical_column(self):
        metadata = SimpleNamespace(
            partition_keys=[self._column("ts_day")],
            columns=[],
            parameters={"table_type": "ICEBERG"},
        )
        glue_client = MagicMock()
        glue_client.get_table.return_value = {
            "Table": {
                "StorageDescriptor": {
                    "Columns": [
                        {"Name": "TS_DAY", "Type": "string"},
                    ]
                }
            }
        }

        result = get_columns(
            self._dialect(metadata),
            MagicMock(),
            "sample_table",
            schema="sample_schema",
            glue_client=glue_client,
        )

        assert [col["name"] for col in result] == ["TS_DAY", "ts_day"]
        assert result[0]["dialect_options"]["awsathena_partition"] is None
        assert result[1]["dialect_options"]["awsathena_partition"] is True


class TestIncludeCustomPropertiesSchema:
    """The includeCustomProperties config flag defaults to False."""

    def test_default_is_false(self):
        from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
            DatabaseServiceMetadataPipeline,
        )

        pipeline = DatabaseServiceMetadataPipeline()
        assert pipeline.includeCustomProperties is False

    def test_can_be_enabled(self):
        from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
            DatabaseServiceMetadataPipeline,
        )

        pipeline = DatabaseServiceMetadataPipeline(includeCustomProperties=True)
        assert pipeline.includeCustomProperties is True


class TestAthenaPrepareTypeRef:
    """prepare() resolves the string property type once per workflow, and only when enabled."""

    def test_prepare_fetches_type_ref_when_enabled(self, athena_source):
        athena_source._string_property_type_ref = None

        with patch.object(athena_source, "metadata") as mock_metadata:
            athena_source.prepare()

        assert mock_metadata.get_property_type_ref.call_count == 1

    def test_prepare_skips_fetch_when_disabled(self, athena_source):
        """A disabled pipeline must not call the server at all."""
        athena_source.source_config.includeCustomProperties = False

        with patch.object(athena_source, "metadata") as mock_metadata:
            athena_source.prepare()

        assert mock_metadata.get_property_type_ref.call_count == 0


class TestQueryTableNamesAndTypesLeavesViewsToTheViewPass:
    """Glue lists Athena views as VIRTUAL_VIEW; the table pass must not emit them."""

    def test_virtual_views_are_skipped_including_iceberg_views(self):
        source, _ = _make_source_with_glue(
            deepcopy(mock_athena_config),
            [
                {"Name": "plain_table", "TableType": "EXTERNAL_TABLE", "Parameters": {}},
                {"Name": "plain_view", "TableType": "VIRTUAL_VIEW", "Parameters": {}},
                {"Name": "iceberg_table", "TableType": "EXTERNAL_TABLE", "Parameters": {"table_type": "ICEBERG"}},
                {"Name": "iceberg_view", "TableType": "VIRTUAL_VIEW", "Parameters": {"table_type": "ICEBERG"}},
            ],
        )

        assert source.query_table_names_and_types(MOCK_DATABASE_SCHEMA.name.root) == [
            TableNameAndType(name="plain_table", type_=TableType.External),
            TableNameAndType(name="iceberg_table", type_=TableType.Iceberg),
        ]


MOCK_VIEW_NAME = "sample_view"
MOCK_VIEW_DEFINITION = (
    f'CREATE VIEW "{MOCK_DATABASE_SCHEMA.name.root}"."{MOCK_VIEW_NAME}" AS SELECT id FROM {MOCK_TABLE_NAME}'
)
MOCK_HIVE_VIEW = {
    "TableType": "VIRTUAL_VIEW",
    "Parameters": {},
    "ViewOriginalText": "SELECT secret_token FROM private_data",
    "ViewExpandedText": "SELECT secret_token FROM private_data",
}
MOCK_SPARK_VIEW = {
    "TableType": "VIRTUAL_VIEW",
    "Parameters": {"spark.sql.create.version": "3.5.0"},
    "ViewOriginalText": "SELECT secret_token FROM private_data",
    "ViewExpandedText": "SELECT secret_token FROM private_data",
}
MOCK_ATHENA_VIEW = {
    "TableType": "VIRTUAL_VIEW",
    "Parameters": {"presto_view": "true"},
    "ViewOriginalText": "/* Presto View: encoded */",
}
GLUE_TABLE_AND_VIEW = [
    {"Name": MOCK_TABLE_NAME, "TableType": "EXTERNAL_TABLE", "Parameters": {}},
    {"Name": MOCK_VIEW_NAME, "TableType": "VIRTUAL_VIEW", "Parameters": {}},
]


class BulkTablesCatalog:
    """Stands in for the OpenMetadata server. Keeps every /tables/bulk payload exactly as sent,
    so an entity emitted twice in one run stays visible instead of collapsing into one record."""

    def __init__(self):
        self.bulk_payloads: list[list[dict]] = []

    @property
    def sent_tables(self) -> list[dict]:
        return [table for payload in self.bulk_payloads for table in payload]

    def request(self, method, url, **kwargs):
        path = urlsplit(url).path
        if method.upper() == "GET" and path.endswith("/search/fieldQuery"):
            body = {"hits": {"hits": [], "total": {"value": 0}}}
        elif method.upper() == "PUT" and path.endswith("/tables/bulk"):
            payload = kwargs.get("json")
            if payload is None:
                payload = json.loads(kwargs["data"])
            self.bulk_payloads.append(payload)
            body = {
                "status": "success",
                "numberOfRowsProcessed": len(payload),
                "numberOfRowsFailed": 0,
                "successRequest": [],
                "failedRequest": [],
            }
        else:
            raise AssertionError(f"Unexpected HTTP request: {method} {path}")

        response = Response()
        response.status_code = 200
        response._content = json.dumps(body).encode()
        response.headers["Content-Type"] = "application/json"
        response.url = url
        return response


@pytest.fixture
def bulk_tables_catalog(monkeypatch):
    catalog = BulkTablesCatalog()
    monkeypatch.setattr("requests.Session.request", lambda _, *args, **kwargs: catalog.request(*args, **kwargs))
    return catalog


def _inspector_for_table_and_view(partitioned_tables: set[str] | frozenset[str] = frozenset(), view_error=None):
    columns = [{"name": "id", "type": INTEGER(), "nullable": True, "default": None, "comment": None}]
    inspector = MagicMock()
    inspector.get_view_names.return_value = [MOCK_VIEW_NAME]

    def get_columns(table_name, *_args, only_partition_columns=False, **_kwargs):
        partition_column = {"name": "day", "type": INTEGER(), "nullable": True, "default": None, "comment": None}
        if only_partition_columns:
            return [partition_column] if table_name in partitioned_tables else []
        return columns + ([partition_column] if table_name in partitioned_tables else [])

    inspector.get_columns.side_effect = get_columns
    inspector.get_view_definition.return_value = MOCK_VIEW_DEFINITION
    inspector.get_view_definition.side_effect = view_error
    inspector.get_table_comment.return_value = {"text": None}
    inspector.get_table_options.return_value = {}
    inspector.get_unique_constraints.return_value = []
    inspector.get_foreign_keys.return_value = []
    inspector.get_pk_constraint.return_value = {}
    return inspector


def _ingest_tables_through_bulk_sink(
    include_views: bool,
    glue_tables=None,
    partitioned_tables: set[str] | frozenset[str] = frozenset(),
    glue_view_metadata=None,
    view_error=None,
) -> AthenaSource:
    """Run Athena's table and view passes for one schema into the real REST sink, which flushes
    them as a single /tables/bulk request: the shape in which a duplicate FQN flips its type."""
    config = deepcopy(mock_athena_config)
    config["source"]["sourceConfig"]["config"]["includeViews"] = include_views
    metadata = OpenMetadata(
        OpenMetadataConnection(
            hostPort="http://localhost:8585/api",
            authProvider="openmetadata",
            securityConfig={"jwtToken": "athena"},
            enableVersionValidation=False,
        ),
        additional_client_config_arguments={"retry": 0, "retry_wait": 0},
    )
    try:
        source, _ = _make_source_with_glue(
            config, GLUE_TABLE_AND_VIEW if glue_tables is None else glue_tables, metadata=metadata
        )
        assert source.glue_client is not None
        if glue_view_metadata is not None:
            source.glue_client.get_table.return_value = {"Table": glue_view_metadata}
        source.context.get().upsert("database_schema", MOCK_DATABASE_SCHEMA.name.root)
        source.context.get().upsert("database_service", MOCK_DATABASE_SERVICE.name.root)
        source.context.get().upsert("database", MOCK_DATABASE.name.root)
        sink = MetadataRestSink(MetadataRestSinkConfig(), metadata)

        with patch.object(
            type(source),
            "inspector",
            new_callable=PropertyMock,
            return_value=_inspector_for_table_and_view(partitioned_tables, view_error),
        ):
            for table_name_and_type in source.get_tables_name_and_type():
                for record in source.yield_table(table_name_and_type):
                    assert record.left is None
                    sink.run(record.right)
        sink.close()

        assert source.status.failures == sink.status.failures == []
        return source
    finally:
        metadata.close()


class TestAthenaViewsReachTheBulkPayloadOnce:
    """collate#5937: each view reaches the sink once, typed View with its definition, and only when
    includeViews is on. Drives the real producers and sink; asserts on the /tables/bulk payload."""

    def test_view_is_sent_once_as_view_with_its_definition(self, bulk_tables_catalog):
        _ingest_tables_through_bulk_sink(include_views=True)

        sent = bulk_tables_catalog.sent_tables
        assert sorted(table["name"] for table in sent) == sorted([MOCK_TABLE_NAME, MOCK_VIEW_NAME])
        by_name = {table["name"]: table for table in sent}
        assert by_name[MOCK_VIEW_NAME]["tableType"] == TableType.View.value
        assert by_name[MOCK_VIEW_NAME]["schemaDefinition"] == MOCK_VIEW_DEFINITION
        assert by_name[MOCK_TABLE_NAME]["tableType"] == TableType.External.value

    def test_include_views_false_sends_only_the_table(self, bulk_tables_catalog):
        _ingest_tables_through_bulk_sink(include_views=False)

        sent = bulk_tables_catalog.sent_tables
        assert [(table["name"], table["tableType"]) for table in sent] == [(MOCK_TABLE_NAME, TableType.External.value)]

    @pytest.mark.parametrize("include_views", [True, False])
    def test_rerun_sends_the_same_payload_and_never_a_view_as_external(self, bulk_tables_catalog, include_views):
        _ingest_tables_through_bulk_sink(include_views=include_views)
        first_run = list(bulk_tables_catalog.bulk_payloads)
        bulk_tables_catalog.bulk_payloads.clear()

        _ingest_tables_through_bulk_sink(include_views=include_views)

        assert bulk_tables_catalog.bulk_payloads == first_run
        assert len(first_run) == 1
        assert all(
            table["tableType"] == TableType.View.value for table in first_run[0] if table["name"] == MOCK_VIEW_NAME
        )


class TestAthenaPartitionedTableType:
    @pytest.mark.parametrize(
        ("parameters", "partitioned", "expected_type"),
        [
            ({"table_type": "ICEBERG"}, False, TableType.Iceberg),
            ({"table_type": "ICEBERG"}, True, TableType.Iceberg),
            ({"table_type": "DELTA"}, False, TableType.DeltaLake),
            ({"table_type": "delta", "spark.sql.sources.provider": "delta"}, True, TableType.DeltaLake),
            ({"spark.sql.sources.provider": "delta"}, True, TableType.DeltaLake),
            ({}, True, TableType.Partitioned),
        ],
    )
    def test_final_bulk_payload_preserves_table_type_and_partition_metadata(
        self, bulk_tables_catalog, parameters, partitioned, expected_type
    ):
        glue_tables = [{"Name": MOCK_TABLE_NAME, "TableType": "EXTERNAL_TABLE", "Parameters": parameters}]
        _ingest_tables_through_bulk_sink(
            include_views=False,
            glue_tables=glue_tables,
            partitioned_tables={MOCK_TABLE_NAME} if partitioned else frozenset(),
        )

        (table,) = bulk_tables_catalog.sent_tables
        assert table["tableType"] == expected_type.value
        if partitioned:
            assert table["tablePartition"]["columns"][0]["columnName"] == "day"
        else:
            assert table.get("tablePartition") is None


class TestAthenaHiveViewDefinitionWarning:
    @pytest.mark.parametrize("glue_view_metadata", [MOCK_HIVE_VIEW, MOCK_SPARK_VIEW], ids=["hive", "spark"])
    def test_hive_view_is_emitted_without_definition_and_with_safe_fqn_warning(
        self, bulk_tables_catalog, caplog, glue_view_metadata
    ):
        source = _ingest_tables_through_bulk_sink(
            include_views=True,
            glue_view_metadata=glue_view_metadata,
            view_error=RuntimeError("SHOW CREATE VIEW unsupported for Hive view"),
        )

        by_name = {table["name"]: table for table in bulk_tables_catalog.sent_tables}
        assert by_name[MOCK_VIEW_NAME]["tableType"] == TableType.View.value
        assert by_name[MOCK_VIEW_NAME].get("schemaDefinition") is None
        assert len(source.status.warnings) == 1
        (warning,) = source.status.warnings
        assert list(warning) == ["sample_athena_service.sample_db.sample_instance.sample_view"]
        assert "SHOW CREATE VIEW" in next(iter(warning.values()))
        assert "secret_token" not in str(warning)
        assert "secret_token" not in caplog.text

    @pytest.mark.parametrize(
        "view_metadata",
        [
            MOCK_ATHENA_VIEW,
            {
                "TableType": "VIRTUAL_VIEW",
                "Parameters": {},
                "ViewOriginalText": "SELECT id FROM source_table",
                "ViewDefinition": {"Representations": []},
            },
        ],
    )
    def test_supported_view_keeps_fetched_definition_without_warning(self, bulk_tables_catalog, view_metadata):
        source = _ingest_tables_through_bulk_sink(include_views=True, glue_view_metadata=view_metadata)

        by_name = {table["name"]: table for table in bulk_tables_catalog.sent_tables}
        assert by_name[MOCK_VIEW_NAME]["schemaDefinition"] == MOCK_VIEW_DEFINITION
        assert source.status.warnings == []

    def test_unexpected_definition_failure_keeps_existing_semantics(self, bulk_tables_catalog):
        source = _ingest_tables_through_bulk_sink(
            include_views=True,
            glue_view_metadata=MOCK_ATHENA_VIEW,
            view_error=RuntimeError("transient query failure"),
        )

        by_name = {table["name"]: table for table in bulk_tables_catalog.sent_tables}
        assert by_name[MOCK_VIEW_NAME].get("schemaDefinition") is None
        assert source.status.warnings == []
        assert source.status.failures == []

    def test_glue_metadata_failure_falls_back_to_athena_definition(self):
        source, _ = _make_source_with_glue(deepcopy(mock_athena_config), [])
        assert source.glue_client is not None
        source.glue_client.get_table.side_effect = RuntimeError("Glue unavailable")
        inspector = MagicMock()
        inspector.get_view_definition.return_value = MOCK_VIEW_DEFINITION

        assert (
            source.get_schema_definition(TableType.View, MOCK_VIEW_NAME, MOCK_DATABASE_SCHEMA.name.root, inspector)
            == MOCK_VIEW_DEFINITION
        )
        assert source.status.warnings == []

    def test_many_hive_views_have_bounded_warnings(self):
        source, _ = _make_source_with_glue(deepcopy(mock_athena_config), [])
        source.context.get().upsert("database_schema", MOCK_DATABASE_SCHEMA.name.root)
        source.context.get().upsert("database_service", MOCK_DATABASE_SERVICE.name.root)
        source.context.get().upsert("database", MOCK_DATABASE.name.root)
        assert source.glue_client is not None
        source.glue_client.get_table.return_value = {"Table": MOCK_HIVE_VIEW}
        inspector = MagicMock()
        inspector.get_view_definition.side_effect = RuntimeError("SHOW CREATE VIEW unsupported for Hive view")

        for index in range(250):
            assert (
                source.get_schema_definition(
                    TableType.View, f"hive_view_{index}", MOCK_DATABASE_SCHEMA.name.root, inspector
                )
                is None
            )

        assert len(source.status.warnings) == 101
        assert list(source.status.warnings[0]) == ["sample_athena_service.sample_db.sample_instance.hive_view_0"]
        assert "additional" in str(source.status.warnings[-1]).lower()
