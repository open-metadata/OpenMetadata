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
Test the Salesforce Data 360 pipeline lineage source
"""

import copy
from unittest.mock import patch
from uuid import uuid4

import pytest

from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.basic import FullyQualifiedEntityName
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.pipeline.data360pipeline.exceptions import (
    ResourceNotFoundException,
)
from metadata.ingestion.source.pipeline.data360pipeline.lineage import (
    Data360PipelineLineageSource,
)
from metadata.ingestion.source.pipeline.data360pipeline.models import (
    AdvancedAttributes,
    ConnectorDetails,
    ConnectorInfo,
    DataStreamDetails,
)

MOCK_CONFIG = {
    "source": {
        "type": "data360pipeline",
        "serviceName": "local_data360pipeline",
        "serviceConnection": {
            "config": {
                "type": "Data360Pipeline",
                "consumerKey": "consumer_key",
                "consumerSecret": "consumer_secret",
                "salesforceDomain": "mycompany.my",
                "data360DbServiceName": "local_data360",
                "serviceMapping": '{"S3_Connector": "local_s3"}',
                "includeBulkLineage": True,
            }
        },
        "sourceConfig": {"config": {"type": "PipelineMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "data360pipeline"},
        }
    },
}


def _build_source(**connection_overrides) -> Data360PipelineLineageSource:
    config_dict = copy.deepcopy(MOCK_CONFIG)
    config_dict["source"]["serviceConnection"]["config"].update(connection_overrides)
    with (
        patch("metadata.ingestion.source.pipeline.data360pipeline.base.Data360PipelineBaseSource.test_connection"),
        patch("metadata.ingestion.source.pipeline.data360pipeline.connection.Salesforce"),
    ):
        config = OpenMetadataWorkflowConfig.model_validate(config_dict)
        return Data360PipelineLineageSource.create(
            config_dict["source"],
            OpenMetadata(config=config.workflowConfig.openMetadataServerConfig),
        )


class TestLineageConfiguration:
    def test_service_mapping_is_read_from_the_service_connection(self):
        # It used to be read off `source_config`, which has no such field, so every
        # DataStream lineage attempt raised AttributeError.
        source = _build_source()
        assert source.service_mapping == {"S3_Connector": "local_s3"}

    def test_service_mapping_defaults_to_empty_when_unset(self):
        source = _build_source(serviceMapping=None)
        assert source.service_mapping == {}

    def test_invalid_service_mapping_json_is_reported_not_raised(self):
        source = _build_source(serviceMapping="{not json")
        assert source.service_mapping == {}
        assert len(source.status.failures) == 1

    def test_bulk_lineage_is_skipped_when_the_connection_disables_it(self):
        source = _build_source(includeBulkLineage=False)
        with patch.object(source, "_yield_dlo_to_dmo_lineage") as mock_bulk:
            assert list(source.yield_pipeline_bulk_lineage_details()) == []
        mock_bulk.assert_not_called()

    def test_bulk_lineage_runs_when_the_connection_enables_it(self):
        source = _build_source(includeBulkLineage=True)
        with patch.object(source, "_yield_dlo_to_dmo_lineage", return_value=iter([])) as mock_bulk:
            list(source.yield_pipeline_bulk_lineage_details())
        mock_bulk.assert_called_once()

    def test_the_sql_parser_needs_no_source_config_knobs(self):
        # `parsingTimeoutLimit` / `parsingDialect` are not fields of
        # PipelineServiceMetadataPipeline; the parser's own defaults are used.
        source = _build_source()
        parser = source._get_lineage_parser(query="SELECT a FROM account_dlm", name="revenue_cio")
        assert parser.source_tables


class TestLineageSourceDoesNotDelete:
    def test_stale_pipelines_are_left_to_the_metadata_agent(self):
        # The lineage bot may not delete pipelines, so trying failed every lineage run.
        source = _build_source()
        source.pipeline_source_state = set()
        with patch("metadata.ingestion.source.pipeline.pipeline_service.delete_entity_from_source") as mock_delete:
            assert list(source.mark_pipelines_as_deleted()) == []
        mock_delete.assert_not_called()


class TestAdvancedAttributes:
    def test_the_api_schema_field_populates_source_schema(self):
        # `schema` shadows BaseModel.schema, so the field is aliased. The alias has
        # to keep working or Snowflake/Iceberg DataStream lineage loses its schema.
        attributes = AdvancedAttributes(schema="PUBLIC", database="ANALYTICS", object="ORDERS")
        assert attributes.source_schema == "PUBLIC"
        assert attributes.database == "ANALYTICS"


class TestSourceEntityResolution:
    def test_a_datastream_without_connector_info_is_reported(self):
        source = _build_source()
        with pytest.raises(ResourceNotFoundException, match="connectorInfo"):
            source._get_source_entity(DataStreamDetails(name="ds1"))

    def test_an_unmapped_file_connector_names_the_missing_mapping(self):
        source = _build_source(serviceMapping="{}")
        details = DataStreamDetails(
            name="ds1",
            connectorInfo=ConnectorInfo(
                connectorType="AwsS3",
                connectorDetails=ConnectorDetails(name="S3_Connector"),
            ),
            advancedAttributes=AdvancedAttributes(fileName="orders.csv"),
        )
        with pytest.raises(ResourceNotFoundException, match="serviceMapping"):
            source._get_source_entity(details)

    def test_an_unknown_connector_type_reports_the_details_it_had(self):
        source = _build_source()
        details = DataStreamDetails(
            name="ds1",
            connectorInfo=ConnectorInfo(connectorType="SomethingNew"),
        )
        with pytest.raises(ResourceNotFoundException, match="SomethingNew"):
            source._get_source_entity(details)


def _table(name: str, fqn: str | None = None) -> Table:
    return Table(
        id=uuid4(),
        name=name,
        columns=[],
        fullyQualifiedName=FullyQualifiedEntityName(fqn) if fqn else None,
    )


class TestDcObjectTableEntityResolution:
    def test_an_unknown_suffix_is_a_resolution_failure_not_a_value_error(self):
        # `get_schema_name` raises ValueError for any name not ending in
        # dll/dlm/cio. That ValueError used to escape every per-object
        # `except ResourceNotFoundException` handler in lineage.py and abort the
        # whole lineage run. It must now surface as a normal resolution failure so
        # callers keep their skip-one-object-and-continue semantics.
        source = _build_source()
        with pytest.raises(ResourceNotFoundException, match="Cannot infer schema"):
            source._get_dc_object_table_entity(dc_obj_name="weird_source_no_suffix", dataspace_name="ds1")

    def test_a_valid_suffix_resolves_the_table_entity(self):
        source = _build_source()
        account = _table("Account_dlm")
        with patch(
            "metadata.ingestion.source.pipeline.data360pipeline.lineage.search_table_entities",
            return_value=[account],
        ):
            assert source._get_dc_object_table_entity(dc_obj_name="Account_dlm", dataspace_name="ds1") is account

    def test_a_missing_table_raises_resource_not_found(self):
        source = _build_source()
        with (
            patch(
                "metadata.ingestion.source.pipeline.data360pipeline.lineage.search_table_entities",
                return_value=[],
            ),
            pytest.raises(ResourceNotFoundException, match="Could not find"),
        ):
            source._get_dc_object_table_entity(dc_obj_name="Account_dlm", dataspace_name="ds1")


class TestDloToDmoLineageIsolation:
    def test_one_bad_suffix_mapping_does_not_abort_the_remaining_lineage(self):
        # Regression: a single DMO mapping whose sourceEntityDeveloperName lacks the
        # dll/dlm/cio suffix used to raise ValueError out of `_get_dc_object_table_entity`,
        # escape `get_dlo_dmo_lineage`'s `except ResourceNotFoundException`, and hit the
        # blanket `except Exception` in `yield_pipeline_bulk_lineage_details`. That dropped
        # lineage for every remaining DMO table and replaced it with one generic
        # "Unexpected error while yielding bulk lineage" record. The bad object must be
        # skipped with a warning and the rest of the run must continue.
        source = _build_source()

        dmo_one = _table(
            "Account_dlm",
            fqn="local_data360.ds1.Data Model Objects.Account_dlm",
        )
        dmo_two = _table(
            "Contact_dlm",
            fqn="local_data360.ds1.Data Model Objects.Contact_dlm",
        )
        database = Database(
            id=uuid4(),
            name="ds1",
            service=EntityReference(id=uuid4(), type="databaseService"),
        )

        def list_all_entities(entity, params=None, **_):
            if entity is Database:
                return [database]
            return [dmo_one, dmo_two]

        # First DMO has one good (dll-suffixed) source and one bad (no suffix);
        # the second DMO has only a good source. Both DMOs must yield lineage.
        dmo_mappings = {
            "Account_dlm": {
                "objectSourceTargetMaps": [
                    {
                        "sourceEntityDeveloperName": "Account_dll",
                        "status": "ACTIVE",
                        "fieldMappings": [],
                    },
                    {
                        "sourceEntityDeveloperName": "weird_source_no_suffix",
                        "status": "ACTIVE",
                        "fieldMappings": [],
                    },
                ]
            },
            "Contact_dlm": {
                "objectSourceTargetMaps": [
                    {
                        "sourceEntityDeveloperName": "Contact_dll",
                        "status": "ACTIVE",
                        "fieldMappings": [],
                    },
                ]
            },
        }

        def fake_get_dmo_mappings(client, dataspace_name, dmo_name, log_warning):
            return dmo_mappings.get(dmo_name)

        dlo_tables = {
            "Account_dll": [_table("Account_dll")],
            "Contact_dll": [_table("Contact_dll")],
        }

        def fake_search_table_entities(metadata, service_names, database, database_schema, table, **_):
            return dlo_tables.get(table, [])

        with (
            patch.object(source.metadata, "list_all_entities", side_effect=list_all_entities),
            patch(
                "metadata.ingestion.source.pipeline.data360pipeline.lineage.get_dmo_mappings",
                side_effect=fake_get_dmo_mappings,
            ),
            patch(
                "metadata.ingestion.source.pipeline.data360pipeline.lineage.search_table_entities",
                side_effect=fake_search_table_entities,
            ),
        ):
            results = list(source.yield_pipeline_bulk_lineage_details())

        rights = [r for r in results if r.right is not None]
        lefts = [r for r in results if r.left is not None]
        # Both good DMO mappings produce lineage edges; the bad-suffix mapping is skipped.
        assert len(rights) == 2
        # No generic "Unexpected error while yielding bulk lineage" record remains.
        assert len(lefts) == 0
        # The Account edge is yielded before the bad mapping is encountered, proving the
        # generator did not abort at the first bad object.
        assert rights[0].right.edge.toEntity.id == dmo_one.id
        assert rights[1].right.edge.toEntity.id == dmo_two.id
