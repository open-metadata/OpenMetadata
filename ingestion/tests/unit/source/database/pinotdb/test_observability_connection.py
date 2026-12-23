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
"""Verify PinotDB connection arguments used by profiling and data quality."""

from uuid import uuid4

import pytest

from metadata.data_quality.source.test_suite import TestSuiteSource
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.services.connections.database.pinotDBConnection import (
    PinotDBConnection,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseConnection
from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.profiler.source.database.pinotdb.profiler_source import PinotProfilerSource


@pytest.fixture(
    params=[
        (None, {"use_multistage_engine": True}),
        ({}, {"use_multistage_engine": True}),
        ({"timeout": 30}, {"timeout": 30, "use_multistage_engine": True}),
        ({"use_multistage_engine": True}, {"use_multistage_engine": True}),
        (
            {"timeout": 30, "use_multistage_engine": False},
            {"timeout": 30, "use_multistage_engine": False},
        ),
        (
            {"timeout": 30, "use_multistage_engine": "false"},
            {"timeout": 30, "use_multistage_engine": "false"},
        ),
    ],
    ids=["omitted", "empty", "unrelated-argument", "enabled", "disabled", "disabled-string"],
)
def pinot_connection(request):
    arguments, expected = request.param
    connection = PinotDBConnection(
        hostPort="localhost:8099",
        pinotControllerHost="localhost:9000",
        connectionArguments=arguments,
    )
    return connection, expected


def test_profiler_preserves_pinot_connection_arguments(pinot_connection):
    connection, expected = pinot_connection
    config = OpenMetadataWorkflowConfig.model_validate(
        {
            "source": {
                "type": "pinotdb",
                "serviceName": "pinot",
                "sourceConfig": {"config": {"type": "Profiler"}},
                "serviceConnection": {"config": connection.model_dump()},
            },
            "workflowConfig": {"openMetadataServerConfig": {"hostPort": "http://localhost:8585/api"}},
        }
    )
    database = Database(
        id=uuid4(),
        name="default",
        service=EntityReference(id=uuid4(), name="pinot", type="databaseService"),
    )
    source = PinotProfilerSource.__new__(PinotProfilerSource)
    original_config = config.source.serviceConnection.root.config.model_dump()

    copied = source._copy_service_config(config, database)

    assert copied.connectionArguments.root == expected
    assert config.source.serviceConnection.root.config.model_dump() == original_config


def test_data_quality_preserves_pinot_connection_arguments(pinot_connection):
    connection, expected = pinot_connection
    service_connection = DatabaseConnection(config=connection)
    source = TestSuiteSource.__new__(TestSuiteSource)

    source._apply_service_connection_modifiers(service_connection)

    assert service_connection.config.connectionArguments.root == expected
