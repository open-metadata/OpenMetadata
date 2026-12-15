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
"""Paired stage markers at the sample and tag publishing boundaries."""

import logging
from unittest.mock import Mock
from uuid import uuid4

import pytest

from metadata.generated.schema.entity.data.table import Table, TableData
from metadata.generated.schema.type.tagLabel import LabelType, State, TagLabel, TagSource
from metadata.ingestion.models.table_metadata import ColumnTag
from metadata.ingestion.sink.metadata_rest import MetadataRestSink, MetadataRestSinkConfig
from metadata.sampler.models import SampleData, SamplerResponse
from metadata.utils.auto_classification_logging import auto_classification_logging


@pytest.mark.parametrize("error", [None, RuntimeError("synthetic catalog failure")])
def test_catalog_sample_and_tag_markers_preserve_results_and_errors(caplog, error):
    metadata = Mock()
    metadata.patch_column_tags.side_effect = error
    sink = MetadataRestSink(MetadataRestSinkConfig(bulk_sink_batch_size=1), metadata)
    entity = Table(id=uuid4(), name="private_table", fullyQualifiedName="service.db.schema.private_table", columns=[])
    record = SamplerResponse(
        entity=entity,
        sample_data=SampleData(data=TableData(columns=["email"], rows=[["private@example.com"]]), store=True),
        column_tags=[
            ColumnTag(
                column_fqn="service.db.schema.private_table.email",
                tag_label=TagLabel(
                    tagFQN="PII.Email",
                    source=TagSource.Classification,
                    labelType=LabelType.Generated,
                    state=State.Suggested,
                ),
            )
        ],
    )
    with caplog.at_level(logging.DEBUG, logger="metadata.Diagnostics"), auto_classification_logging():
        if error is not None:
            with pytest.raises(RuntimeError) as raised:
                sink.write_sampler_response(record)
            assert raised.value is error
        else:
            assert sink.write_sampler_response(record).right is entity
    emitted = [r.getMessage() for r in caplog.records if r.getMessage().startswith("auto_classification.stage")]
    stages = [message.split()[3].removeprefix("stage=") for message in emitted]
    assert stages == ["catalog_sample_write", "catalog_sample_write", "catalog_tag_write", "catalog_tag_write"]
    assert all("private" not in message and "PII.Email" not in message for message in emitted)


@pytest.mark.parametrize("sample_success,tags_success", [(True, True), (False, True), (True, False)])
def test_checkpoint_completion_requires_both_catalog_acknowledgments(sample_success, tags_success):
    from metadata.sampler.models import CompletionEvidence

    metadata = Mock()
    metadata.patch_column_tags.return_value = object() if tags_success else None
    sink = MetadataRestSink(MetadataRestSinkConfig(bulk_sink_batch_size=1), metadata)
    sink._ingest_entity_sample_data = Mock(return_value=sample_success)
    entity = Table(id=uuid4(), name="table", fullyQualifiedName="svc.db.schema.table", columns=[])
    response = SamplerResponse(
        entity=entity,
        sample_data=SampleData(data=TableData(columns=["email"], rows=[["synthetic"]]), store=True),
        column_tags=[
            ColumnTag(
                column_fqn="svc.db.schema.table.email",
                tag_label=TagLabel(
                    tagFQN="PII.Email",
                    source=TagSource.Classification,
                    labelType=LabelType.Generated,
                    state=State.Suggested,
                ),
            )
        ],
        completion=CompletionEvidence(classified=True),
    )
    assert sink.run(response) is entity
    assert response.completion.sample_written is sample_success
    assert response.completion.tags_written is tags_success
    assert sink.status.counts()["errors"] == (0 if sample_success else 1)
    assert sink.status.counts()["warnings"] == (0 if tags_success else 1)
    assert "completion" not in response.model_dump()
