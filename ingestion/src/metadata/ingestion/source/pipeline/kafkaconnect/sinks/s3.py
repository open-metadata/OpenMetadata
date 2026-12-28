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
Dataset resolution for the Confluent S3 Sink.

The connector writes each topic's records under <topics.dir>/<topic>/ in its bucket, and
topics.dir defaults to "topics". Every topic therefore lands in a prefix of its own. The
key-list strategy takes topics.dir itself as the one target, which is absent from the default
config, empty when the sink writes at the bucket root, and otherwise a directory holding every
topic's data.

Other vendors ship a sink whose class is also named S3SinkConnector, configured with s3.bucket
and a layout of their own. Only Confluent's s3.bucket.name identifies the topics.dir layout, so
any other config keeps the key-list strategy.
"""

from metadata.ingestion.source.pipeline.kafkaconnect.models import (
    KafkaConnectDatasetDetails,
    KafkaConnectTopics,
)
from metadata.ingestion.source.pipeline.kafkaconnect.sinks.base import (
    DefaultResolver,
    sink_resolver_registry,
)
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

BUCKET_KEY = "s3.bucket.name"
TOPICS_DIR_KEY = "topics.dir"
DEFAULT_TOPICS_DIR = "topics"


class S3SinkResolver(DefaultResolver):
    """One container per topic: <bucket>/<topics.dir>/<topic>, or <bucket>/<topic>."""

    def resolve_datasets(
        self,
        config: dict,
        topics: list[KafkaConnectTopics] | None = None,
    ) -> list[KafkaConnectDatasetDetails]:
        bucket = config.get(BUCKET_KEY)
        topic_names = self._topic_names(config, topics)
        if not bucket or not topic_names:
            logger.debug("S3 sink names no %s or no topic; resolving its target from the config keys", BUCKET_KEY)
            return super().resolve_datasets(config, topics)

        topics_dir = (config.get(TOPICS_DIR_KEY, DEFAULT_TOPICS_DIR) or "").strip("/")
        return [
            KafkaConnectDatasetDetails(
                parent_container=bucket,
                container_name=f"{topics_dir}/{topic}" if topics_dir else topic,
                source_topic=topic,
            )
            for topic in topic_names
        ]


@sink_resolver_registry.add("S3_SINK")  # Confluent Cloud managed plugin name
@sink_resolver_registry.add("S3SinkConnector")  # self-managed Java class
def _s3_sink_resolver() -> S3SinkResolver:
    return S3SinkResolver()
