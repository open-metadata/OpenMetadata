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
"""Verify Auto Classification stage logging on the workflow execution path."""

import logging
from copy import deepcopy
from uuid import uuid4

import pytest

from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import OpenMetadataConnection
from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
    DatabaseServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    LogLevels,
    OpenMetadataWorkflowConfig,
    SourceConfig,
    WorkflowConfig,
)
from metadata.generated.schema.metadataIngestion.workflow import Source as SourceConfigModel
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import Sink, Source
from metadata.pii.base_processor import AutoClassificationProcessor
from metadata.sampler.models import SamplerResponse
from metadata.workflow.classification import AutoClassificationWorkflow
from metadata.workflow.profiler import ProfilerWorkflow

config = OpenMetadataWorkflowConfig(
    source=SourceConfigModel(
        type="postgres",
        serviceName="test",
        sourceConfig=SourceConfig(config=DatabaseServiceAutoClassificationPipeline()),
    ),
    workflowConfig=WorkflowConfig(
        openMetadataServerConfig=OpenMetadataConnection(
            hostPort="http://localhost:8585/api",
            authProvider="openmetadata",
            securityConfig={"jwtToken": "test-token"},
            forceEntityOverwriting=True,
        )
    ),
)


def sample_record():
    return SamplerResponse(
        entity=Table(
            id=uuid4(),
            name="table",
            fullyQualifiedName="svc.db.schema.table",
            columns=[Column(name="email", dataType=DataType.STRING, fullyQualifiedName="svc.db.schema.table.email")],
        )
    )


class SampleSource(Source):
    count = 5

    def _iter(self):
        for _ in range(self.count):
            yield Either(right=sample_record())

    def prepare(self):
        pass

    def test_connection(self):
        pass

    def close(self):
        pass

    @classmethod
    def create(cls, config_dict, metadata):
        return cls()


class RecordingSink(Sink):
    def __init__(self):
        super().__init__()
        self.received = []

    def _run(self, record):
        self.received.append(record)
        return Either(right=record)

    def close(self):
        pass

    @classmethod
    def create(cls, config_dict, metadata):
        return cls()


@pytest.mark.parametrize("level", [LogLevels.DEBUG, LogLevels.INFO])
def test_workflow_stage_logging_follows_actual_debug_config_and_scope(caplog, level):
    workflow_config = deepcopy(config)
    workflow_config.workflowConfig.loggerLevel = level
    with caplog.at_level(logging.DEBUG, logger="metadata"):
        workflow = WiredWorkflow(config=workflow_config)
        workflow.timer.trigger()
        try:
            workflow.source.count = 2
            workflow.execute_internal()
            assert len(workflow.steps[-1].received) == 2
            emitted = [r.getMessage() for r in caplog.records if r.getMessage().startswith("auto_classification.stage")]
            stages = [message.split()[3].removeprefix("stage=") for message in emitted]
            expected = ["source_connection", "source_connection", "classifier_setup", "classifier_setup"] + [
                "asset_classification"
            ] * 4
            assert stages == (expected if level is LogLevels.DEBUG else [])
            caplog.clear()
            # The ordinary profiler's inherited executor uses the same steps without opting in.
            ProfilerWorkflow.execute_internal(workflow)
            assert len(workflow.steps[-1].received) == 4
            assert not any(r.getMessage().startswith("auto_classification.stage") for r in caplog.records)
        finally:
            workflow.stop()


class HealthyClassificationProcessor(AutoClassificationProcessor):
    def create_column_tag_labels(self, column, sample_data):
        return []


class WiredWorkflow(AutoClassificationWorkflow):
    def test_connection(self):
        pass

    def _get_source_class(self):
        return SampleSource

    def _get_sink(self):
        return RecordingSink()

    def _get_sampler_processor(self):
        return RecordingSink()

    def _get_pii_processor(self):
        assert self.config.source.sourceConfig.config.enableAutoClassification
        return HealthyClassificationProcessor(self.config, self.metadata)
