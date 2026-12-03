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

"""The classification processor owns each Kafka sampler's TLS lifetime."""

from pathlib import Path
from unittest.mock import MagicMock
from uuid import uuid4

import pytest

from metadata.generated.schema.entity.data.topic import Topic
from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
from metadata.profiler.api.models import ProfilerProcessorConfig
from metadata.profiler.source.metadata import ProfilerSourceAndEntity
from metadata.profiler.source.profiler_source_interface import ProfilerSourceInterface
from metadata.sampler.messaging.kafka import sampler as kafka_module
from metadata.sampler.messaging.kafka.sampler import KafkaSampler
from metadata.sampler.processor import SamplerProcessor


@pytest.mark.parametrize("sampling_fails", [False, True])
@pytest.mark.parametrize("cleanup_fails", [False, True])
def test_processor_releases_real_kafka_tls_and_reports_primary_error(monkeypatch, sampling_fails, cleanup_fails):
    config = OpenMetadataWorkflowConfig.model_validate(
        {
            "source": {
                "type": "kafka",
                "serviceName": "broker",
                "serviceConnection": {
                    "config": {
                        "type": "Kafka",
                        "bootstrapServers": "broker:9093",
                        "securityProtocol": "SSL",
                        "consumerConfigSSL": {"caCertificate": "ca", "sslCertificate": "certificate", "sslKey": "key"},
                    }
                },
                "sourceConfig": {"config": {"type": "AutoClassification", "sampleDataCount": 1}},
            },
            "workflowConfig": {
                "openMetadataServerConfig": {
                    "hostPort": "http://metadata:8585/api",
                    "authProvider": "openmetadata",
                    "securityConfig": {"jwtToken": "test"},
                }
            },
        }
    )
    topic = Topic.model_validate(
        {
            "id": str(uuid4()),
            "name": "events",
            "fullyQualifiedName": "broker.events",
            "partitions": 1,
            "service": {"id": str(uuid4()), "type": "messagingService"},
            "messageSchema": {"schemaFields": [{"name": "value", "dataType": "STRING"}]},
        }
    )
    paths = []
    order = []

    class Message:
        def error(self):
            return None

        def value(self):
            return b'{"value": "sample"}'

    class Consumer:
        def __init__(self, settings):
            paths.extend(
                Path(settings[key]) for key in ("ssl.ca.location", "ssl.certificate.location", "ssl.key.location")
            )
            assert all(path.is_file() for path in paths)

        def subscribe(self, topics):
            assert topics == ["events"]

        def poll(self, timeout):
            return Message()

        def close(self):
            assert all(path.is_file() for path in paths)
            order.append("consumer")
            if sampling_fails:
                raise RuntimeError("sampling-close-failure")

    original_close = KafkaSampler.close

    def close(sampler):
        order.append("sampler")
        assert all(path.is_file() for path in paths)
        original_close(sampler)
        assert all(not path.exists() for path in paths)
        if cleanup_fails:
            raise RuntimeError("sampler-cleanup-failure")

    monkeypatch.setattr(kafka_module, "Consumer", Consumer)
    monkeypatch.setattr(KafkaSampler, "close", close)
    metadata = MagicMock()
    metadata.get_profiler_config_settings.return_value = None
    processor = SamplerProcessor(config, metadata, profiler_config_class=ProfilerProcessorConfig)
    assert processor.sampler_class is KafkaSampler
    record = ProfilerSourceAndEntity(profiler_source=MagicMock(spec=ProfilerSourceInterface), entity=topic)
    try:
        result = processor.run(record)
        assert paths
        assert all(not path.exists() for path in paths)
        assert order == ["consumer", "sampler"]
        if sampling_fails or cleanup_fails:
            assert result is None
            assert len(processor.status.failures) == 1
            expected = "sampling-close-failure" if sampling_fails else "sampler-cleanup-failure"
            assert expected in processor.status.failures[0].error
            if sampling_fails:
                assert "sampler-cleanup-failure" not in processor.status.failures[0].error
        else:
            assert result.sample_data.data.rows == [["sample"]]
            assert processor.status.failures == []
    finally:
        # Baseline RED execution must not retain the files it demonstrates leaking.
        for path in paths:
            path.unlink(missing_ok=True)
